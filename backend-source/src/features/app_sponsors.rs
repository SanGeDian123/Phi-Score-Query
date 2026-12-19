use std::collections::HashSet;

use axum::{
    Extension, Json, Router,
    extract::{DefaultBodyLimit, State},
    http::{HeaderMap, header},
    response::{IntoResponse, Response},
    routing::get,
};
use serde::{Deserialize, Serialize};
use sqlx::{QueryBuilder, Sqlite, SqlitePool};

use crate::{
    error::AppError, features::{auth::bearer::BearerAuthState, leaderboard::handler::admin::require_admin},
    state::AppState,
};

const MAX_NAMES: usize = 200;
const MAX_NAME_LENGTH: usize = 80;

#[derive(Deserialize, Serialize)]
struct SponsorRoster {
    revision: i64,
    names: Vec<String>,
}

#[derive(Serialize)]
struct PublicSponsors {
    names: Vec<String>,
}

pub fn router() -> Router<AppState> {
    Router::new()
        .route("/app/sponsors", get(public_roster))
        .route("/app/sponsors/me", get(my_sponsor_settings).put(update_my_sponsor_settings))
        .route("/app/sponsors/me/thanks", get(my_sponsor_thanks))
        .route("/admin/sponsors", get(admin_roster).put(update_roster))
        .layer(DefaultBodyLimit::max(128 * 1024))
}

#[derive(Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
struct SponsorSettings {
    is_sponsor: bool,
    show_gold_nickname: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SponsorPreference {
    show_gold_nickname: bool,
}

fn signed_in_user(auth: &BearerAuthState) -> Result<&str, AppError> {
    match auth {
        BearerAuthState::Valid(ctx) => Ok(&ctx.claims.sub),
        _ => Err(AppError::Auth("请先登录".into())),
    }
}

async fn sponsor_thanks_for(pool: &SqlitePool, user: &str) -> Result<Vec<String>, AppError> {
    sqlx::query_scalar(
        "SELECT n.event_id FROM afd_sponsor_thanks n
         JOIN afd_orders o ON o.trade=n.trade AND o.account=n.account
         JOIN user_profile p ON p.user_hash=n.account
         WHERE n.account=? AND o.state='granted' AND o.verified=1 AND p.is_sponsor=1
           AND n.created>=unixepoch()-604800
         ORDER BY n.created DESC, n.event_id LIMIT 32",
    ).bind(user).fetch_all(pool).await.map_err(db_error)
}

async fn my_sponsor_thanks(
    State(state): State<AppState>,
    Extension(auth): Extension<BearerAuthState>,
) -> Result<Response, AppError> {
    let user = signed_in_user(&auth)?;
    Ok(no_store(sponsor_thanks_for(pool(&state)?, user).await?))
}

async fn my_sponsor_settings(
    State(state): State<AppState>,
    Extension(auth): Extension<BearerAuthState>,
) -> Result<Response, AppError> {
    let user = signed_in_user(&auth)?;
    let settings = sqlx::query_as::<_, (bool, bool)>(
        "SELECT is_sponsor, show_gold_nickname FROM user_profile WHERE user_hash=?",
    )
    .bind(user)
    .fetch_optional(pool(&state)?)
    .await
    .map_err(db_error)?
    .map(|(is_sponsor, show_gold_nickname)| SponsorSettings { is_sponsor, show_gold_nickname })
    .unwrap_or_default();
    Ok(no_store(settings))
}

async fn update_my_sponsor_settings(
    State(state): State<AppState>,
    Extension(auth): Extension<BearerAuthState>,
    Json(preference): Json<SponsorPreference>,
) -> Result<Response, AppError> {
    let user = signed_in_user(&auth)?;
    let settings = sqlx::query_as::<_, (bool, bool)>(
        "UPDATE user_profile SET show_gold_nickname=? WHERE user_hash=? AND is_sponsor=1
         RETURNING is_sponsor, show_gold_nickname",
    )
    .bind(preference.show_gold_nickname)
    .bind(user)
    .fetch_optional(pool(&state)?)
    .await
    .map_err(db_error)?
    .map(|(is_sponsor, show_gold_nickname)| SponsorSettings { is_sponsor, show_gold_nickname })
    .unwrap_or_default();
    Ok(no_store(settings))
}

pub(crate) async fn public_sponsor_highlights<'a>(
    pool: &SqlitePool,
    users: impl IntoIterator<Item = &'a str>,
) -> Result<HashSet<String>, AppError> {
    let users: HashSet<_> = users.into_iter().collect();
    if users.is_empty() { return Ok(HashSet::new()); }
    let mut query = QueryBuilder::<Sqlite>::new(
        "SELECT p.user_hash FROM user_profile p WHERE p.is_sponsor=1 AND p.show_gold_nickname=1
         AND NOT EXISTS (SELECT 1 FROM publicly_restricted_users b WHERE b.user_hash=p.user_hash)
         AND p.user_hash IN (",
    );
    let mut ids = query.separated(", ");
    for user in users { ids.push_bind(user); }
    ids.push_unseparated(")");
    let rows = query.build_query_scalar().fetch_all(pool).await.map_err(db_error)?;
    Ok(rows.into_iter().collect())
}

fn pool(state: &AppState) -> Result<&SqlitePool, AppError> {
    state
        .stats_storage
        .as_ref()
        .map(|storage| &storage.pool)
        .ok_or_else(|| AppError::Internal("赞助者名单存储未初始化".into()))
}

fn db_error(error: sqlx::Error) -> AppError {
    tracing::error!(%error, "sponsor roster storage error");
    AppError::Internal("无法访问赞助者名单".into())
}

fn no_store(data: impl Serialize) -> Response {
    ([(header::CACHE_CONTROL, "no-store")], Json(data)).into_response()
}

async fn public_roster(State(state): State<AppState>) -> Result<Response, AppError> {
    Ok(no_store(PublicSponsors {
        names: public_roster_names(pool(&state)?).await?,
    }))
}

async fn public_roster_names(pool: &SqlitePool) -> Result<Vec<String>, AppError> {
    let mut names = read_roster(pool).await?.names;
    // Only orders submitted under automatic processing can contribute a name.
    // Public account visibility is independent of the sponsor badge setting.
    let auto_names = sqlx::query_scalar::<_, String>(
        "SELECT p.nickname FROM afd_orders o
         JOIN user_profile p ON p.user_hash=o.account
         WHERE o.state='granted' AND o.verified=1 AND o.fresh=1 AND o.automatic=1
           AND p.is_public=1 AND p.is_sponsor=1 AND p.nickname IS NOT NULL
           AND NOT EXISTS (SELECT 1 FROM publicly_restricted_users r WHERE r.user_hash=p.user_hash)
         GROUP BY p.user_hash ORDER BY MIN(o.trade), p.user_hash",
    ).fetch_all(pool).await.map_err(db_error)?;
    let mut seen: HashSet<String> = names.iter().cloned().collect();
    for raw in auto_names {
        let name = raw.trim();
        if !name.is_empty() && name.chars().count() <= MAX_NAME_LENGTH
            && !name.chars().any(char::is_control) && seen.insert(name.to_owned()) {
            names.push(name.to_owned());
        }
    }
    Ok(names)
}

async fn admin_roster(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Response, AppError> {
    require_admin(&headers)?;
    Ok(no_store(read_roster(pool(&state)?).await?))
}

async fn update_roster(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(draft): Json<SponsorRoster>,
) -> Result<Response, AppError> {
    require_admin(&headers)?;
    Ok(no_store(save_roster(pool(&state)?, draft).await?))
}

async fn read_roster(pool: &SqlitePool) -> Result<SponsorRoster, AppError> {
    let (revision, names_json): (i64, String) =
        sqlx::query_as("SELECT revision, names_json FROM app_sponsors WHERE id = 1")
            .fetch_one(pool)
            .await
            .map_err(db_error)?;
    let names = serde_json::from_str(&names_json)
        .map_err(|_| AppError::Internal("无法读取赞助者名单".into()))?;
    Ok(SponsorRoster { revision, names })
}

fn normalize_names(names: &[String]) -> Result<Vec<String>, AppError> {
    if names.len() > MAX_NAMES {
        return Err(AppError::Validation(format!(
            "最多可填写 {MAX_NAMES} 位赞助者"
        )));
    }
    let mut seen = HashSet::with_capacity(names.len());
    let mut normalized = Vec::with_capacity(names.len());
    for raw in names {
        let name = raw.trim();
        if name.is_empty()
            || name.chars().count() > MAX_NAME_LENGTH
            || name.chars().any(char::is_control)
        {
            return Err(AppError::Validation(format!(
                "赞助者昵称须为 1–{MAX_NAME_LENGTH} 个字符，且不能包含控制字符"
            )));
        }
        if !seen.insert(name) {
            return Err(AppError::Validation(format!("赞助者昵称重复：{name}")));
        }
        normalized.push(name.to_owned());
    }
    Ok(normalized)
}

async fn save_roster(pool: &SqlitePool, draft: SponsorRoster) -> Result<SponsorRoster, AppError> {
    let names = normalize_names(&draft.names)?;
    let names_json = serde_json::to_string(&names)
        .map_err(|_| AppError::Internal("无法保存赞助者名单".into()))?;
    let revision = sqlx::query_scalar(
        "UPDATE app_sponsors SET names_json = ?, revision = revision + 1
         WHERE id = 1 AND revision = ? RETURNING revision",
    )
    .bind(names_json)
    .bind(draft.revision)
    .fetch_optional(pool)
    .await
    .map_err(db_error)?
    .ok_or_else(|| AppError::Conflict("名单已更新，请重新读取后再保存".into()))?;
    Ok(SponsorRoster { revision, names })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::features::stats::storage::StatsStorage;
    use uuid::Uuid;

    #[tokio::test]
    async fn thanks_are_private_and_exclude_revoked_and_old_events() {
        let options = sqlx::sqlite::SqliteConnectOptions::new().filename(":memory:");
        let db = sqlx::sqlite::SqlitePoolOptions::new().max_connections(1).connect_with(options).await.unwrap();
        sqlx::raw_sql(crate::features::afdian::SCHEMA).execute(&db).await.unwrap();
        sqlx::raw_sql("CREATE TABLE user_profile(user_hash TEXT PRIMARY KEY,is_sponsor INTEGER);
            INSERT INTO user_profile VALUES('a',1),('b',1);
            INSERT INTO afd_orders(trade,account,state,verified) VALUES
              ('1','a','granted',1),('2','a','revoked',1),('3','a','granted',1),
              ('4','b','granted',1),('5','a','granted',0),('6','a','granted',1);
            INSERT INTO afd_sponsor_thanks(trade,account,event_id,created) VALUES
              ('1','a','mine',unixepoch()),('2','a','revoked',unixepoch()),
              ('3','a','expired',unixepoch()-604801),('4','b','other',unixepoch()),
              ('5','a','unverified',unixepoch());").execute(&db).await.unwrap();
        assert_eq!(sponsor_thanks_for(&db,"a").await.unwrap(), ["mine"]);
        assert_eq!(sponsor_thanks_for(&db,"b").await.unwrap(), ["other"]);
        assert!(sponsor_thanks_for(&db,"stranger").await.unwrap().is_empty());
    }

    #[tokio::test]
    async fn automatic_public_roster_is_deduplicated_and_respects_privacy_and_revocation() {
        let path = std::env::temp_dir().join(format!("psq-auto-roster-{}.sqlite", Uuid::now_v7()));
        let db = StatsStorage::connect_sqlite(path.to_str().unwrap(), false).await.unwrap();
        db.init_schema().await.unwrap();
        save_roster(&db.pool, SponsorRoster { revision: 0, names: vec!["Manual".into(), "AlsoManual".into()] }).await.unwrap();
        sqlx::query("INSERT INTO user_profile (user_hash,nickname,is_public,is_sponsor,created_at,updated_at) VALUES
            ('ok','Public',1,1,'',''),('duplicate','AlsoManual',1,1,'',''),
            ('hidden','Private',0,1,'',''),('prev','Historical',1,1,'',''),
            ('pending','NotYet',1,1,'',''),('unverified','Unverified',1,1,'','')")
            .execute(&db.pool).await.unwrap();
        sqlx::query("INSERT INTO afd_orders (trade,state,verified,fresh,automatic,account) VALUES
            ('1','granted',1,1,1,'ok'),('2','granted',1,1,1,'ok'),
            ('3','granted',1,1,1,'duplicate'),('4','granted',1,1,1,'hidden'),
            ('5','granted',1,1,0,'prev'),('6','review',1,1,1,'pending'),
            ('7','granted',0,1,1,'unverified')")
            .execute(&db.pool).await.unwrap();
        assert_eq!(public_roster_names(&db.pool).await.unwrap(), ["Manual", "AlsoManual", "Public"]);
        sqlx::query("UPDATE afd_orders SET state='revoked' WHERE trade='1'").execute(&db.pool).await.unwrap();
        assert_eq!(public_roster_names(&db.pool).await.unwrap(), ["Manual", "AlsoManual", "Public"]);
        sqlx::query("UPDATE afd_orders SET state='revoked' WHERE trade='2'").execute(&db.pool).await.unwrap();
        assert_eq!(public_roster_names(&db.pool).await.unwrap(), ["Manual", "AlsoManual"]);
        assert_eq!(read_roster(&db.pool).await.unwrap().names, ["Manual", "AlsoManual"]);
        db.pool.close().await;
        std::fs::remove_file(path).unwrap();
    }

    #[tokio::test]
    async fn public_sponsor_highlights_follow_account_visibility_and_never_reveal_anonymous_checkins() {
        let path = std::env::temp_dir().join(format!("psq-sponsor-badges-{}.sqlite", Uuid::now_v7()));
        let storage = StatsStorage::connect_sqlite(path.to_str().unwrap(), false).await.unwrap();
        storage.init_schema().await.unwrap();
        sqlx::query(
            "INSERT INTO user_profile(user_hash,nickname,is_public,is_sponsor,created_at,updated_at)
             VALUES('sponsor','同名玩家',1,1,'',''),('regular','同名玩家',1,0,'',''),('private','私人昵称',0,1,'','')",
        ).execute(&storage.pool).await.unwrap();
        sqlx::query(
            "INSERT INTO daily_checkins(user_hash,date,coin,luck,record_json,checked_in_at,daily_order) VALUES
             ('sponsor','2026-12-05',20,50,'{}',1,1),('regular','2026-12-05',20,50,'{}',2,2),('private','2026-12-05',20,50,'{}',3,3)",
        ).execute(&storage.pool).await.unwrap();
        let rows = storage.checkin_time_leaderboard("2026-12-05").await.unwrap();
        assert!(rows[0].sponsor_highlight);
        assert_eq!(rows[0].nickname, rows[1].nickname);
        assert!(!rows[1].sponsor_highlight);
        assert_eq!(rows[2].nickname, "匿名玩家");
        assert!(!rows[2].sponsor_highlight);
        sqlx::query("UPDATE user_profile SET show_gold_nickname=0 WHERE user_hash='sponsor'")
            .execute(&storage.pool).await.unwrap();
        assert!(public_sponsor_highlights(&storage.pool, ["sponsor", "regular"]).await.unwrap().is_empty());
        let rows = storage.checkin_time_leaderboard("2026-12-05").await.unwrap();
        assert!(!rows[0].sponsor_highlight);
        storage.pool.close().await;
        std::fs::remove_file(path).unwrap();
    }

    #[tokio::test]
    async fn roster_preserves_order_on_restart_and_rejects_stale_edits() {
        let path = std::env::temp_dir().join(format!("psq-sponsors-{}.sqlite", Uuid::now_v7()));
        let db = StatsStorage::connect_sqlite(path.to_str().unwrap(), false)
            .await
            .unwrap();
        db.init_schema().await.unwrap();
        assert!(read_roster(&db.pool).await.unwrap().names.is_empty());
        let saved = save_roster(
            &db.pool,
            SponsorRoster {
                revision: 0,
                names: vec![" 示例乙 ".into(), "示例甲".into()],
            },
        )
        .await
        .unwrap();
        assert_eq!(saved.revision, 1);
        assert!(matches!(
            save_roster(
                &db.pool,
                SponsorRoster {
                    revision: 0,
                    names: vec![]
                }
            )
            .await,
            Err(AppError::Conflict(_))
        ));
        db.pool.close().await;
        let db = StatsStorage::connect_sqlite(path.to_str().unwrap(), false)
            .await
            .unwrap();
        db.init_schema().await.unwrap();
        let restored = read_roster(&db.pool).await.unwrap();
        assert_eq!(restored.revision, saved.revision);
        assert_eq!(restored.names, vec!["示例乙", "示例甲"]);
        let cleared = save_roster(
            &db.pool,
            SponsorRoster {
                revision: restored.revision,
                names: vec![],
            },
        )
        .await
        .unwrap();
        assert!(cleared.names.is_empty());
        db.pool.close().await;
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn invalid_and_duplicate_display_names_are_rejected() {
        for names in [
            vec!["控制\n字符".into()],
            vec![" 同名 ".into(), "同名".into()],
            vec!["　".into()],
            vec!["甲".repeat(MAX_NAME_LENGTH + 1)],
            vec!["甲".into(); MAX_NAMES + 1],
        ] {
            assert!(matches!(
                normalize_names(&names),
                Err(AppError::Validation(_))
            ));
        }
    }
}
