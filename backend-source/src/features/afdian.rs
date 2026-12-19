//! Afdian reconciliation. An unsigned webhook is only a hint, never proof of purchase.
use super::user_moderation::admin;
use crate::{error::AppError, state::AppState};
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, Query, State},
    http::HeaderMap,
    routing::get,
    routing::post,
};
use md5::{Digest, Md5};
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::{Row, SqliteConnection, SqlitePool};
use std::{collections::HashSet, sync::Arc, time::Duration};
use tokio::sync::{Mutex, Notify};

pub(super) const SCHEMA: &str = r"
CREATE TABLE IF NOT EXISTS afd_cursor(
 id INTEGER PRIMARY KEY CHECK(id=1), creator TEXT NOT NULL, head TEXT NOT NULL, total INTEGER NOT NULL,
 synced INTEGER NOT NULL, auto INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS afd_orders(
 trade TEXT PRIMARY KEY, state TEXT NOT NULL DEFAULT 'queued', reason TEXT NOT NULL DEFAULT '',
 fresh INTEGER NOT NULL DEFAULT 0, automatic INTEGER NOT NULL DEFAULT 0,
 attempts INTEGER NOT NULL DEFAULT 0, due INTEGER NOT NULL DEFAULT 0,
 nickname TEXT, account TEXT, cents INTEGER, plan TEXT, verified INTEGER NOT NULL DEFAULT 0,
 revision INTEGER NOT NULL DEFAULT 0, updated INTEGER NOT NULL DEFAULT(unixepoch()));
CREATE INDEX IF NOT EXISTS afd_account ON afd_orders(account,state);
CREATE INDEX IF NOT EXISTS afd_updated ON afd_orders(updated);
CREATE INDEX IF NOT EXISTS afd_due ON afd_orders(state,due);
CREATE TABLE IF NOT EXISTS afd_sponsor_thanks(
 trade TEXT PRIMARY KEY, account TEXT NOT NULL, event_id TEXT NOT NULL UNIQUE,
 created INTEGER NOT NULL DEFAULT(unixepoch()));
CREATE INDEX IF NOT EXISTS afd_sponsor_thanks_account ON afd_sponsor_thanks(account,created);
CREATE TABLE IF NOT EXISTS afd_audit(
 trade TEXT NOT NULL, actor TEXT NOT NULL, action TEXT NOT NULL, account TEXT, at INTEGER DEFAULT(unixepoch()));
";
fn db(_: sqlx::Error) -> AppError {
    AppError::Internal("订单存储异常".into())
}
fn invalid() -> AppError {
    AppError::Validation("订单或账号不符合条件，请刷新核对".into())
}
fn unavailable() -> AppError {
    AppError::Network("爱发电查单失败或分页不一致".into())
}
type Result<T> = std::result::Result<T, AppError>;

struct Service {
    pool: SqlitePool,
    client: reqwest::Client,
    creator: String,
    token: String,
    auto: bool,
    any_paid: bool,
    plans: Vec<String>,
    amounts: Vec<i64>,
    wake: Notify,
    running: Mutex<Option<tokio::time::Instant>>,
    last_error: Mutex<bool>,
    #[cfg(test)]
    endpoint: String,
}
type Shared = Arc<Service>;
fn env(key: &str) -> String {
    std::env::var(format!("PSQ_AFDIAN_{key}"))
        .unwrap_or_default()
        .trim()
        .to_owned()
}
fn csv(key: &str) -> Vec<String> {
    env(key)
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(String::from)
        .collect()
}
pub fn router(state: &AppState, prefix: &str) -> Router<AppState> {
    let Some(storage) = &state.stats_storage else {
        return Router::new();
    };
    let Ok(client) = reqwest::Client::builder()
        .timeout(Duration::from_secs(8))
        .redirect(reqwest::redirect::Policy::none())
        .build()
    else {
        return Router::new();
    };
    let service = Arc::new(Service {
        pool: storage.pool.clone(),
        client,
        creator: env("USER_ID"),
        token: env("TOKEN"),
        auto: env("AUTO_GRANT") == "1",
        any_paid: env("ANY_PAID") == "1",
        plans: csv("PLANS"),
        amounts: csv("CENTS").iter().filter_map(|s| s.parse().ok()).collect(),
        wake: Notify::new(),
        running: Mutex::new(None),
        last_error: Mutex::new(false),
        #[cfg(test)]
        endpoint: "http://127.0.0.1:0".into(),
    });
    if service.enabled() {
        let worker = service.clone();
        tokio::spawn(async move {
            loop {
                if worker.pool.is_closed() {
                    break;
                }
                let _ = worker.sync().await;
                tokio::time::sleep(Duration::from_secs(15)).await;
                tokio::select! {_=worker.wake.notified()=>{},_=tokio::time::sleep(Duration::from_secs(285))=>{},_=worker.pool.close_event()=>break}
            }
        });
    }
    routes(service, prefix)
}
fn routes(service: Shared, prefix: &str) -> Router<AppState> {
    Router::new()
        .route("/afdian/webhook", post(webhook))
        .route(
            &format!("{prefix}/admin/users/management/afdian"),
            get(list).post(action),
        )
        .layer(DefaultBodyLimit::max(32768))
        .with_state(service)
}
fn trade(v: &Value) -> Result<&str> {
    v["out_trade_no"]
        .as_str()
        .filter(|s| (1..=64).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_digit()))
        .ok_or_else(invalid)
}
async fn webhook(State(s): State<Shared>, Json(body): Json<Value>) -> Result<Json<Value>> {
    if !s.enabled() || body["data"]["type"] != "order" {
        return Err(invalid());
    }
    let id = trade(&body["data"]["order"])?;
    let mut tx = s.pool.begin_with("BEGIN IMMEDIATE").await.map_err(db)?;
    let inserted = sqlx::query(
        "INSERT OR IGNORE INTO afd_orders(trade) SELECT ? WHERE
 (SELECT COUNT(*) FROM afd_orders WHERE state='queued')<500 AND
 (SELECT COUNT(*) FROM afd_orders WHERE updated>=unixepoch()-60)<100",
    )
    .bind(id)
    .execute(&mut *tx)
    .await
    .map_err(db)?
    .rows_affected();
    if inserted == 0
        && !sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT 1 FROM afd_orders WHERE trade=?)")
            .bind(id)
            .fetch_one(&mut *tx)
            .await
            .map_err(db)?
    {
        return Err(AppError::Conflict("队列繁忙".into()));
    }
    tx.commit().await.map_err(db)?;
    if inserted > 0 {
        s.wake.notify_one()
    }
    Ok(Json(json!({"ec":200,"em":""})))
}

fn signature(token: &str, params: &str, ts: i64, user: &str) -> String {
    format!(
        "{:x}",
        Md5::digest(format!("{token}params{params}ts{ts}user_id{user}"))
    )
}
impl Service {
    fn enabled(&self) -> bool {
        !self.creator.is_empty() && !self.token.is_empty()
    }
    async fn query(&self, params: Value) -> Result<Value> {
        #[cfg(not(test))]
        let url = "https://afdian.com/api/open/query-order";
        #[cfg(test)]
        let url = &self.endpoint;
        let params = params.to_string();
        let ts = chrono::Utc::now().timestamp();
        let sign = signature(&self.token, &params, ts, &self.creator);
        let mut res = self
            .client
            .post(url)
            .json(&json!({"ts":ts,"user_id":self.creator,"params":params,"sign":sign}))
            .send()
            .await
            .map_err(|_| unavailable())?;
        if !res.status().is_success() {
            return Err(unavailable());
        }
        let mut buf = Vec::new();
        while let Some(part) = res.chunk().await.map_err(|_| unavailable())? {
            if buf.len() + part.len() > 2_097_152 {
                return Err(unavailable());
            }
            buf.extend_from_slice(&part)
        }
        let mut body: Value = serde_json::from_slice(&buf).map_err(|_| unavailable())?;
        if body["ec"] != 200 || !body["data"]["list"].is_array() {
            return Err(unavailable());
        }
        Ok(body["data"].take())
    }
    async fn sync(&self) -> Result<()> {
        if !self.enabled() {
            return Err(invalid());
        }
        let mut last = self
            .running
            .try_lock()
            .map_err(|_| AppError::Conflict("正在同步".into()))?;
        if last.is_some_and(|t| t.elapsed() < Duration::from_secs(3)) {
            return Err(AppError::Conflict("同步过于频繁，请稍后再试".into()));
        }
        *last = Some(tokio::time::Instant::now());
        let result = self.reconcile().await;
        *self.last_error.lock().await = result.is_err();
        result
    }
    // The order contract has no creation timestamp. Require a contiguous delta
    // ending at the previous head and matching the server's change in total.
    async fn discover(&self) -> Result<()> {
        let old = sqlx::query_as::<_, (String, String, i64, bool)>(
            "SELECT creator,head,total,auto FROM afd_cursor",
        )
        .fetch_optional(&self.pool)
        .await
        .map_err(db)?;
        if old.as_ref().is_some_and(|x| x.0 != self.creator) {
            return Err(invalid());
        }
        let mut ids = Vec::new();
        let mut seen = HashSet::new();
        let mut total = None;
        let mut complete = false;
        for page in 1..=20 {
            let data = self.query(json!({"page":page})).await?;
            let count = data["total_count"]
                .as_i64()
                .filter(|n| *n >= 0)
                .ok_or_else(unavailable)?;
            if total.replace(count).is_some_and(|x| x != count) {
                return Err(unavailable());
            }
            let rows = data["list"].as_array().ok_or_else(unavailable)?;
            if rows.len() > 50 || (count == 0) != rows.is_empty() || rows.len() as i64 > count {
                return Err(unavailable());
            }
            for row in rows {
                let id = trade(row)?;
                if !seen.insert(id.to_owned()) {
                    return Err(unavailable());
                }
                if old.as_ref().is_some_and(|x| x.1 == id) {
                    complete = true;
                    break;
                }
                ids.push(id.to_owned())
            }
            if old.is_none() || complete || ids.len() as i64 >= count {
                break;
            }
            tokio::time::sleep(Duration::from_millis(500)).await;
        }
        let count = total.ok_or_else(unavailable)?;
        if let Some((_, _, previous, _)) = &old {
            if (*previous > 0 && !complete) || count - *previous != ids.len() as i64 {
                return Err(unavailable());
            }
        }
        let head = ids
            .first()
            .cloned()
            .or_else(|| old.as_ref().map(|x| x.1.clone()))
            .unwrap_or_default();
        let mut tx = self.pool.begin_with("BEGIN IMMEDIATE").await.map_err(db)?;
        if sqlx::query_as::<_, (String, String, i64, bool)>(
            "SELECT creator,head,total,auto FROM afd_cursor",
        )
        .fetch_optional(&mut *tx)
        .await
        .map_err(db)?
            != old
        {
            return Err(unavailable());
        }
        // Enabling automation must not release the backlog from reconciliation-only mode.
        let automatic = self.auto && old.as_ref().is_some_and(|cursor| cursor.3);
        if !self.auto {
            sqlx::query("UPDATE afd_orders SET automatic=0 WHERE state='queued'")
                .execute(&mut *tx)
                .await
                .map_err(db)?;
        }
        for id in ids {
            if old.is_none() {
                sqlx::query(
                    "INSERT INTO afd_orders(trade,state,reason) VALUES(?,'history','基线历史单')
 ON CONFLICT(trade) DO UPDATE SET state='history',reason='基线历史单' WHERE state='queued'",
                )
                .bind(id)
                .execute(&mut *tx)
                .await
                .map_err(db)?;
            } else {
                sqlx::query("INSERT INTO afd_orders(trade,fresh,automatic) VALUES(?,1,?)
 ON CONFLICT(trade) DO UPDATE SET fresh=1,automatic=excluded.automatic,due=0 WHERE fresh=0 AND state='queued'")
 .bind(id).bind(automatic).execute(&mut *tx).await.map_err(db)?;
            }
        }
        sqlx::query("INSERT OR REPLACE INTO afd_cursor VALUES(1,?,?,?,unixepoch(),?)")
            .bind(&self.creator)
            .bind(head)
            .bind(count)
            .bind(self.auto)
            .execute(&mut *tx)
            .await
            .map_err(db)?;
        tx.commit().await.map_err(db)
    }
    async fn reconcile(&self) -> Result<()> {
        self.discover().await?;
        let ids=sqlx::query_scalar::<_,String>("SELECT trade FROM afd_orders WHERE state='queued' AND due<=unixepoch() ORDER BY fresh DESC,due,rowid LIMIT 20").fetch_all(&self.pool).await.map_err(db)?;
        if ids.is_empty() {
            return Ok(());
        }
        let response = self.query(json!({"out_trade_no":ids.join(",")})).await;
        let mut failed = false;
        for id in ids {
            let mut matching = response
                .as_ref()
                .ok()
                .and_then(|v| v["list"].as_array())
                .into_iter()
                .flatten()
                .filter(|r| r["out_trade_no"] == id);
            if let (Some(row), None) = (matching.next(), matching.next()) {
                self.settle(&id, row).await?;
            } else {
                failed = true;
                sqlx::query("UPDATE afd_orders SET attempts=attempts+1,due=unixepoch()+(30 << attempts),
 state=CASE WHEN attempts>=4 THEN 'failed' ELSE 'queued' END,reason='查单失败',updated=unixepoch(),revision=revision+1 WHERE trade=? AND state='queued'")
 .bind(id).execute(&self.pool).await.map_err(db)?;
            }
        }
        if failed { Err(unavailable()) } else { Ok(()) }
    }
    async fn settle(&self, id: &str, row: &Value) -> Result<()> {
        if trade(row)? != id {
            return Err(invalid());
        }
        let amount = row["total_amount"].as_str().and_then(cents);
        let plan = row["plan_id"].as_str().filter(|p| p.len() <= 128);
        let verified = row["status"] == 2
            && row["product_type"] == 0
            && row["redeem_id"].as_str() == Some("")
            && plan.is_some()
            && amount.is_some_and(|a| {
                a > 0
                    && (self.any_paid
                        || self.amounts.contains(&a)
                        || self.plans.iter().any(|p| Some(p.as_str()) == plan))
            });
        let name = row["remark"].as_str().and_then(nickname);
        let mut tx = self.pool.begin_with("BEGIN IMMEDIATE").await.map_err(db)?;
        let Some((fresh, automatic)) = sqlx::query_as::<_, (bool, bool)>(
            "SELECT fresh,automatic FROM afd_orders WHERE trade=? AND state='queued'",
        )
        .bind(id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(db)?
        else {
            return Ok(());
        };
        let mut state = "review";
        let mut account = None;
        let reason = if !verified {
            "交易状态、类型或金额方案异常"
        } else if !fresh {
            state = "history";
            "未证明为基线后新单"
        } else if let Some(n) = name {
            let users = sqlx::query_scalar::<_, String>(
                "SELECT user_hash FROM user_profile WHERE nickname=? COLLATE BINARY LIMIT 2",
            )
            .bind(n)
            .fetch_all(&mut *tx)
            .await
            .map_err(db)?;
            match users.as_slice() {
                [] => "未找到昵称",
                [user] if !eligible(&mut tx, user).await? => "账号受限",
                [user] => {
                    account = Some(user.clone());
                    if self.auto && automatic {
                        state = "granted";
                        "自动发放"
                    } else {
                        "仅对账"
                    }
                }
                _ => "同名账号",
            }
        } else {
            "留言缺失或格式异常"
        };
        sqlx::query("UPDATE afd_orders SET state=?,reason=?,account=?,nickname=?,cents=?,plan=?,verified=?,updated=unixepoch(),revision=revision+1 WHERE trade=?")
 .bind(state).bind(reason).bind(&account).bind(name).bind(amount).bind(plan).bind(verified).bind(id).execute(&mut *tx).await.map_err(db)?;
        if state == "granted" {
            apply(&mut tx, id, "system", state, account.as_deref()).await?
        }
        tx.commit().await.map_err(db)
    }
}

fn nickname(raw: &str) -> Option<&str> {
    let s = raw.trim();
    let n = s.strip_prefix("PSQ昵称：").unwrap_or(s).trim();
    (!n.is_empty()
        && n.chars().count() <= 128
        && !n.contains(['\n', '\r', '\u{2028}', '\u{2029}'])
        && !n.chars().any(char::is_control))
    .then_some(n)
}
fn cents(raw: &str) -> Option<i64> {
    let (whole, part) = raw.split_once('.').unwrap_or((raw, "00"));
    if whole.is_empty()
        || part.len() != 2
        || !whole
            .bytes()
            .chain(part.bytes())
            .all(|b| b.is_ascii_digit())
    {
        return None;
    }
    whole
        .parse::<i64>()
        .ok()?
        .checked_mul(100)?
        .checked_add(part.parse().ok()?)
}
async fn eligible(conn: &mut SqliteConnection, id: &str) -> Result<bool> {
    if id.trim().is_empty() {
        return Ok(false);
    }
    sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM user_profile WHERE user_hash=?1 AND NOT EXISTS(SELECT 1 FROM publicly_restricted_users WHERE user_hash=?1))")
 .bind(id).fetch_one(conn).await.map_err(db)
}
// Snapshot legacy manual grants on first use. Never write show_gold_nickname.
async fn apply(
    conn: &mut SqliteConnection,
    trade: &str,
    actor: &str,
    state: &str,
    account: Option<&str>,
) -> Result<()> {
    sqlx::query("UPDATE user_profile SET manual_sponsor=COALESCE(manual_sponsor,is_sponsor),
 is_sponsor=(COALESCE(manual_sponsor,is_sponsor) OR EXISTS(SELECT 1 FROM afd_orders WHERE account=?1 AND state='granted')) WHERE user_hash=?1")
 .bind(account).execute(&mut *conn).await.map_err(db)?;
    if let (true, Some(account)) = (actor == "system" && state == "granted", account) {
        sqlx::query("INSERT INTO afd_sponsor_thanks(trade,account,event_id) VALUES(?,?,?)
            ON CONFLICT(trade) DO NOTHING")
            .bind(trade).bind(account).bind(uuid::Uuid::new_v4().to_string())
            .execute(&mut *conn).await.map_err(db)?;
    }
    sqlx::query("INSERT INTO afd_audit(trade,actor,action,account) VALUES(?,?,?,?)")
        .bind(trade)
        .bind(actor)
        .bind(state)
        .bind(account)
        .execute(conn)
        .await
        .map_err(db)?;
    Ok(())
}
#[derive(Deserialize)]
struct Page {
    #[serde(default)]
    page: u32,
}
async fn list(
    State(s): State<Shared>,
    headers: HeaderMap,
    Query(page): Query<Page>,
) -> Result<Json<Value>> {
    admin(&headers)?;
    let cursor = sqlx::query_as::<_, (i64, i64)>("SELECT total,synced FROM afd_cursor")
        .fetch_optional(&s.pool)
        .await
        .map_err(db)?;
    let rows =
        sqlx::query("SELECT * FROM afd_orders ORDER BY updated DESC,rowid DESC LIMIT 51 OFFSET ?")
            .bind(i64::from(page.page) * 50)
            .fetch_all(&s.pool)
            .await
            .map_err(db)?;
    let items:Vec<_>=rows.iter().take(50).map(|r|json!({
 "trade":r.get::<String,_>("trade"),"state":r.get::<String,_>("state"),"reason":r.get::<String,_>("reason"),
 "account":r.get::<Option<String>,_>("account"),"nickname":r.get::<Option<String>,_>("nickname"),
 "cents":r.get::<Option<i64>,_>("cents"),"plan":r.get::<Option<String>,_>("plan"),
 "verified":r.get::<bool,_>("verified"),"attempts":r.get::<i64,_>("attempts"),"revision":r.get::<i64,_>("revision")
 })).collect();
    Ok(Json(
        json!({"enabled":s.enabled(),"auto":s.enabled()&&s.auto,"cursor":cursor,"error":*s.last_error.lock().await,"items":items,"more":rows.len()>50}),
    ))
}
#[derive(Deserialize)]
struct Action {
    action: String,
    trade: Option<String>,
    account: Option<String>,
    revision: Option<i64>,
}
async fn action(
    State(s): State<Shared>,
    headers: HeaderMap,
    Json(a): Json<Action>,
) -> Result<Json<Value>> {
    let actor = admin(&headers)?;
    if a.action == "sync" {
        s.sync().await?
    } else {
        change(&s.pool, &actor, a).await?
    }
    Ok(Json(json!({"ok":true})))
}
async fn change(pool: &SqlitePool, actor: &str, a: Action) -> Result<()> {
    let id = a.trade.ok_or_else(invalid)?;
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await.map_err(db)?;
    let (state, old, verified) = sqlx::query_as::<_, (String, Option<String>, bool)>(
        "SELECT state,account,verified FROM afd_orders WHERE trade=? AND revision=?",
    )
    .bind(&id)
    .bind(a.revision)
    .fetch_optional(&mut *tx)
    .await
    .map_err(db)?
    .ok_or_else(invalid)?;
    let (next, user, reason) = match (state.as_str(), a.action.as_str()) {
        ("granted", "revoke") => ("revoked", old, "人工撤销"),
        ("review" | "revoked", "grant") if verified => {
            let user = a.account.ok_or_else(invalid)?;
            if !eligible(&mut tx, &user).await? {
                return Err(invalid());
            }
            ("granted", Some(user), "人工确认")
        }
        ("failed", "retry") => ("queued", None, "人工重试"),
        _ => return Err(invalid()),
    };
    sqlx::query("UPDATE afd_orders SET state=?,account=?,reason=?,revision=revision+1,attempts=0,due=0,updated=unixepoch() WHERE trade=?")
 .bind(next).bind(&user).bind(reason).bind(&id).execute(&mut *tx).await.map_err(db)?;
    apply(&mut tx, &id, actor, next, user.as_deref()).await?;
    tx.commit().await.map_err(db)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::features::auth::bearer::{BearerAuthContext, BearerAuthState, SessionClaims};
    use crate::features::stats::storage::StatsStorage;

    #[test]
    fn official_signature_and_strict_input() {
        assert_eq!(
            signature("123", r#"{"a":333}"#, 1624339905, "abc"),
            "a4acc28b81598b7e5d84ebdc3e91710c"
        );
        assert_eq!(nickname(" PSQ昵称： 𝄞e\u{301} 💫　"), Some("𝄞e\u{301} 💫"));
        assert_eq!(nickname("  A: #A  "), Some("A: #A"));
        assert_eq!(nickname("PSQ昵称： "), None);
        assert_eq!(nickname("A\nB"), None);
        assert_eq!(cents("5.00"), Some(500));
        assert_eq!(cents("5.001"), None);
    }
    async fn server(router: Router) -> String {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, router).await.unwrap() });
        url
    }
    fn order(id: &str, name: &str) -> Value {
        json!({"out_trade_no":id,"status":2,"remark":name,"total_amount":"5.00","product_type":0,"plan_id":"p","redeem_id":"","address_phone":"never-save"})
    }
    fn command(id: &str, revision: i64, action: &str, user: &str) -> Action {
        Action {
            action: action.into(),
            trade: Some(id.into()),
            revision: Some(revision),
            account: Some(user.into()),
        }
    }
    async fn status(pool: &SqlitePool, id: &str) -> String {
        sqlx::query_scalar("SELECT state FROM afd_orders WHERE trade=?")
            .bind(id)
            .fetch_one(pool)
            .await
            .unwrap()
    }
    async fn me(client: &reqwest::Client, url: &str) -> Value {
        client
            .get(format!("{url}/api/v2/app/sponsors/me"))
            .send()
            .await
            .unwrap()
            .json()
            .await
            .unwrap()
    }
    #[tokio::test]
    async fn signed_sync_replay_identity_and_revoke() {
        check_signed_sync_replay_identity_and_revoke(false).await;
    }
    #[tokio::test]
    async fn any_paid_accepts_custom_orders_with_the_same_safeguards() {
        check_signed_sync_replay_identity_and_revoke(true).await;
    }
    async fn check_signed_sync_replay_identity_and_revoke(any_paid: bool) {
        let path = std::env::temp_dir().join(format!("psq-afd-{}.sqlite", uuid::Uuid::now_v7()));
        let storage = Arc::new(
            StatsStorage::connect_sqlite(path.to_str().unwrap(), true)
                .await
                .unwrap(),
        );
        storage.init_schema().await.unwrap();
        let pool = &storage.pool;
        sqlx::query("INSERT INTO user_profile(user_hash,nickname,is_sponsor,show_gold_nickname,created_at,updated_at) VALUES
 ('u','𝄞é 💫',0,0,'',''),('v','Same',1,0,'',''),('w','Same',0,1,'','')").execute(pool).await.unwrap();
        let data = Arc::new(Mutex::new(vec![order("1", "𝄞é 💫")]));
        let orders = data.clone();
        let fail = Arc::new(std::sync::atomic::AtomicBool::new(true));
        let endpoint=server(Router::new().route("/",post(move|Json(body):Json<Value>|{
 let data=data.clone();let fail=fail.clone();
 async move{
 assert!(body.get("token").is_none());
 assert_eq!(body["sign"],signature("secret",body["params"].as_str().unwrap(),body["ts"].as_i64().unwrap(),"creator"));
 let params:Value=serde_json::from_str(body["params"].as_str().unwrap()).unwrap();
 if params.get("out_trade_no").is_some() && fail.swap(false,std::sync::atomic::Ordering::SeqCst){return Json(json!({"ec":400005}))}
 let rows=data.lock().await;
 Json(json!({"ec":200,"data":{"list":*rows,"total_count":rows.len(),"total_page":1}}))
 }
 }))).await;
        let s = Arc::new(Service {
            pool: pool.clone(),
            client: reqwest::Client::builder().no_proxy().build().unwrap(),
            creator: "creator".into(),
            token: "secret".into(),
            auto: true,
            any_paid,
            plans: vec![],
            amounts: if any_paid { vec![] } else { vec![500] },
            wake: Notify::new(),
            running: Mutex::new(None),
            last_error: Mutex::new(false),
            endpoint,
        });
        let state = AppState {
            chart_constants: crate::state::Reloadable::new(Default::default()),
            song_catalog: crate::state::Reloadable::new(Default::default()),
            taptap_client: Arc::new(
                crate::auth_services::TapTapClient::new(
                    &crate::config::TapTapMultiConfig::default(),
                )
                .unwrap(),
            ),
            qrcode_service: Arc::new(crate::auth_services::QrCodeService::new()),
            stats: None,
            stats_storage: Some(storage.clone()),
            render_semaphore: Arc::new(tokio::sync::Semaphore::new(1)),
            bn_image_cache: moka::future::Cache::new(1),
            song_image_cache: moka::future::Cache::new(1),
        };
        let bearer = BearerAuthState::Valid(BearerAuthContext {
            token: "fixture".into(),
            claims: SessionClaims {
                sub: "u".into(),
                jti: "t".into(),
                iss: "test".into(),
                aud: "test".into(),
                iat: 1,
                exp: i64::MAX,
            },
        });
        let url = server(
            routes(s.clone(), "/api/v2")
                .nest("/api/v2", crate::features::app_sponsors::router())
                .with_state(state)
                .layer(axum::Extension(bearer)),
        )
        .await;
        let callback = || {
            s.client
                .post(format!("{url}/afdian/webhook"))
                .json(&json!({"data":{"type":"order","order":order("2","Same")}}))
                .send()
        };
        s.reconcile().await.unwrap();
        assert_eq!(status(pool, "1").await, "history");
        let (a, b) = tokio::join!(callback(), callback());
        for res in [a, b] {
            assert_eq!(res.unwrap().json::<Value>().await.unwrap()["ec"], 200)
        }
        assert_eq!(status(pool, "2").await, "queued");
        assert_eq!(me(&s.client, &url).await["isSponsor"], false);
        let mut paid = order("2", "PSQ昵称：𝄞é 💫");
        if any_paid {
            paid["total_amount"] = json!("0.01");
            paid["plan_id"] = json!("");
        }
        orders.lock().await.insert(0, paid);
        assert!(s.reconcile().await.is_err());
        assert_eq!(status(pool, "2").await, "queued");
        sqlx::query("UPDATE afd_orders SET due=0")
            .execute(pool)
            .await
            .unwrap();
        s.reconcile().await.unwrap();
        assert_eq!(
            me(&s.client, &url).await,
            json!({"isSponsor":true,"showGoldNickname":false})
        );
        sqlx::query("UPDATE user_profile SET nickname='Renamed' WHERE user_hash='u'")
            .execute(pool)
            .await
            .unwrap();
        callback().await.unwrap();
        orders.lock().await.splice(
            0..0,
            [
                order("6", "𝄞é 💫"),
                order("5", "Same"),
                order("4", "Renamed"),
            ],
        );
        s.reconcile().await.unwrap();
        assert_eq!(status(pool, "5").await, "review");
        assert_eq!(status(pool, "6").await, "review");
        assert_eq!(status(pool, "4").await, "granted");
        let get_thanks = || async {
            s.client.get(format!("{url}/api/v2/app/sponsors/me/thanks"))
                .send().await.unwrap().error_for_status().unwrap()
                .json::<Vec<String>>().await.unwrap()
        };
        let first = get_thanks().await;
        assert_eq!(first.len(), 2);
        assert!(first.iter().all(|id| uuid::Uuid::parse_str(id).is_ok()));
        assert_eq!(get_thanks().await, first);
        let revoke = || change(pool, "admin", command("2", 2, "revoke", ""));
        let (x, y) = tokio::join!(revoke(), revoke());
        assert_ne!(x.is_ok(), y.is_ok());
        assert_eq!(me(&s.client, &url).await["isSponsor"], true);
        change(pool, "admin", command("4", 1, "revoke", ""))
            .await
            .unwrap();
        assert_eq!(me(&s.client, &url).await["isSponsor"], false);
        assert!(get_thanks().await.is_empty());
        change(pool, "admin", command("4", 2, "grant", "v"))
            .await
            .unwrap();
        change(pool, "admin", command("4", 3, "revoke", ""))
            .await
            .unwrap();
        assert!(
            sqlx::query_scalar::<_, bool>(
                "SELECT is_sponsor FROM user_profile WHERE user_hash='v'"
            )
            .fetch_one(pool)
            .await
            .unwrap()
        );
        assert_eq!(
            sqlx::query_scalar::<_, i64>(
                "SELECT COUNT(*) FROM afd_audit WHERE trade='2' AND action='granted'"
            )
            .fetch_one(pool)
            .await
            .unwrap(),
            1
        );
        sqlx::query("UPDATE afd_cursor SET auto=0")
            .execute(pool)
            .await
            .unwrap();
        orders.lock().await.insert(0, order("7", "Renamed"));
        s.sync().await.unwrap();
        assert!(s.sync().await.is_err());
        assert_eq!(status(pool, "7").await, "review");
        assert_eq!(me(&s.client, &url).await["isSponsor"], false);
        let mut refunded = order("8", "Renamed");
        refunded["status"] = json!(3);
        let mut wrong_amount = order("9", "Renamed");
        wrong_amount["total_amount"] = json!("0.00");
        let mut redeemed = order("13", "Renamed");
        redeemed["redeem_id"] = json!("voucher");
        let mut shop = order("14", "Renamed");
        shop["product_type"] = json!(1);
        orders
            .lock()
            .await
            .splice(0..0, [shop, redeemed, refunded, wrong_amount]);
        s.reconcile().await.unwrap();
        for id in ["8", "9", "13", "14"] {
            assert_eq!(status(pool, id).await, "review");
            assert!(
                change(pool, "admin", command(id, 1, "grant", "u"))
                    .await
                    .is_err()
            );
        }
        sqlx::query("INSERT INTO afd_orders(trade,fresh,automatic) VALUES('10',1,1)")
            .execute(pool)
            .await
            .unwrap();
        let row = order("10", "Renamed");
        let (a, b) = tokio::join!(s.settle("10", &row), s.settle("10", &row));
        a.unwrap();
        b.unwrap();
        assert_eq!(
            sqlx::query_scalar::<_, i64>("SELECT COUNT(*) FROM afd_audit WHERE trade='10'")
                .fetch_one(pool)
                .await
                .unwrap(),
            1
        );
        use crate::features::user_moderation::set_manual_sponsor;
        assert!(set_manual_sponsor(pool, "u", false).await.unwrap());
        assert!(set_manual_sponsor(pool, "u", true).await.unwrap());
        change(pool, "admin", command("10", 1, "revoke", ""))
            .await
            .unwrap();
        assert_eq!(me(&s.client, &url).await["isSponsor"], true);
        assert!(!set_manual_sponsor(pool, "u", false).await.unwrap());
        sqlx::query(
            "INSERT INTO user_access_restrictions(user_hash,restriction_type,updated_by,updated_at)
          VALUES('u','account_suspended','test','')",
        )
        .execute(pool)
        .await
        .unwrap();
        orders.lock().await.insert(0, order("12", "Renamed"));
        s.reconcile().await.unwrap();
        assert_eq!(status(pool, "12").await, "review");
        assert!(
            change(pool, "admin", command("12", 1, "grant", "u"))
                .await
                .is_err()
        );
        for _ in 0..5 {
            sqlx::query("INSERT OR IGNORE INTO afd_orders(trade) VALUES('11')")
                .execute(pool)
                .await
                .unwrap();
            sqlx::query("UPDATE afd_orders SET due=0 WHERE trade='11'")
                .execute(pool)
                .await
                .unwrap();
            assert!(s.reconcile().await.is_err());
        }
        assert_eq!(status(pool, "11").await, "failed");
        orders.lock().await.clear();
        assert!(s.reconcile().await.is_err());
        pool.close().await;
        std::fs::remove_file(path).unwrap();
    }
}
