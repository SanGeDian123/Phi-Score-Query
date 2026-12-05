//! PSQ-owned chart taxonomy, authenticated community votes, and best-score analysis.
use crate::{
    AppConfig,
    error::AppError,
    features::{auth::bearer::BearerAuthState, stats::storage::StatsStorage},
    state::AppState,
};
use axum::{
    Extension, Json, Router,
    extract::{Query, State},
    http::HeaderMap,
    routing::{get, post, put},
};
use serde::{Deserialize, Serialize};
use sqlx::{Row, SqlitePool};
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    sync::{Arc, LazyLock},
    time::Duration,
};

static WRITE_LOCK: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
static ANALYSIS_CACHE: LazyLock<moka::future::Cache<String, Analysis>> = LazyLock::new(|| {
    moka::future::Cache::builder()
        .max_capacity(256)
        .time_to_live(Duration::from_secs(60))
        .build()
});
const ALGORITHM: &str = "best30-tags-v6-tag-rankings";
fn db(e: sqlx::Error) -> AppError {
    AppError::Internal(format!("chart tags: {e}"))
}
fn invalid(s: &str) -> AppError {
    AppError::Validation(s.into())
}
fn user(b: &BearerAuthState) -> Result<&str, AppError> {
    match b {
        BearerAuthState::Valid(c) => Ok(&c.claims.sub),
        _ => Err(AppError::Auth("请先登录".into())),
    }
}
fn storage(s: &AppState) -> Result<&StatsStorage, AppError> {
    s.stats_storage
        .as_deref()
        .ok_or_else(|| invalid("谱面标签服务尚未启用"))
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Dimension {
    pub id: String,
    pub name: String,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Tag {
    pub id: String,
    pub name: String,
    pub description: String,
    pub weights: BTreeMap<String, f64>,
    pub active: bool,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Catalog {
    pub version: i64,
    pub data_version: i64,
    pub dimensions: Vec<Dimension>,
    pub tags: Vec<Tag>,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Tally {
    pub song_id: String,
    pub difficulty: String,
    pub tag_id: String,
    pub agree: i64,
    pub disagree: i64,
    pub mine: i64,
}
#[derive(Debug, Deserialize)]
pub struct ChartQuery {
    pub song_id: String,
    pub difficulty: Option<String>,
}
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct VoteRequest {
    pub song_id: String,
    pub difficulty: String,
    pub tag_id: String,
    pub value: i64,
}
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct ProposalRequest {
    pub song_id: String,
    pub difficulty: String,
    pub name: String,
    pub dimension_id: String,
}

pub async fn init(pool: &SqlitePool) -> Result<(), AppError> {
    sqlx::raw_sql("CREATE TABLE IF NOT EXISTS chart_tag_catalog (id INTEGER PRIMARY KEY CHECK(id=1), version INTEGER NOT NULL, data_version INTEGER NOT NULL, json TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS chart_tag_votes (user_hash TEXT NOT NULL, song_id TEXT NOT NULL, difficulty TEXT NOT NULL, tag_id TEXT NOT NULL, value INTEGER NOT NULL CHECK(value IN (-1,1)), updated_at INTEGER NOT NULL, PRIMARY KEY(user_hash,song_id,difficulty,tag_id));
      CREATE INDEX IF NOT EXISTS chart_tag_chart ON chart_tag_votes(song_id,difficulty,tag_id);
      CREATE TABLE IF NOT EXISTS chart_tag_proposals (id TEXT PRIMARY KEY, user_hash TEXT NOT NULL, song_id TEXT NOT NULL, difficulty TEXT NOT NULL, name TEXT NOT NULL, dimension_id TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'pending', created_at INTEGER NOT NULL);
      CREATE INDEX IF NOT EXISTS chart_tag_proposal_user ON chart_tag_proposals(user_hash,created_at);")
      .execute(pool).await.map_err(db)?;
    let initial = defaults();
    sqlx::query("INSERT OR IGNORE INTO chart_tag_catalog VALUES(1,1,1,?)")
        .bind(serde_json::to_string(&initial).expect("taxonomy serialization"))
        .execute(pool)
        .await
        .map_err(db)?;
    Ok(())
}
fn defaults() -> Catalog {
    let groups = [
        (
            "reading",
            "读谱",
            vec![
                ("speed", "变速", "音符速度变化"),
                ("lines", "判定线干扰", "多线或判定线运动干扰读谱"),
                ("hidden", "音符遮挡", "音符隐藏或被遮挡"),
                ("rhythm", "变拍", "节拍与节奏型变化"),
            ],
        ),
        (
            "stamina",
            "底力",
            vec![
                ("stream", "交互", "双手连续交替击打"),
                ("jacks", "纵连", "同一位置连续击打"),
                ("burst", "爆发", "短时间高密度击打"),
                ("endurance", "耐力", "持续高密度击打"),
            ],
        ),
        (
            "coordination",
            "协调",
            vec![
                ("switch", "换手", "击打任务在双手之间切换"),
                ("cross", "交叉手", "双手交叉完成击打"),
                ("asymmetric", "双手异构", "双手同时执行不同节奏或动作"),
                ("occupied", "Hold 占手", "按住长条时完成其他击打"),
            ],
        ),
        (
            "fingers",
            "多指",
            vec![
                ("triple", "三押", "同时处理三个击打位置"),
                ("quad", "四押", "同时处理四个击打位置"),
                ("multi-stream", "多指交互", "使用多指连续交替击打"),
                ("finger-switch", "多指轮指", "多个手指轮流击打"),
            ],
        ),
        (
            "aim",
            "定位",
            vec![
                ("span", "大跨度", "击打位置跨度较大"),
                ("jump", "跳跃定位", "连续音符在远距离位置间跳转"),
                ("chord-move", "双押位移", "双押位置连续移动"),
                ("edge", "边缘定位", "处理画面边缘的击打位置"),
            ],
        ),
    ];
    let mut c = Catalog {
        version: 1,
        data_version: 1,
        dimensions: vec![],
        tags: vec![],
    };
    for (id, name, tags) in groups {
        c.dimensions.push(Dimension {
            id: id.into(),
            name: name.into(),
        });
        for (tid, tname, description) in tags {
            c.tags.push(Tag {
                id: tid.into(),
                name: tname.into(),
                description: description.into(),
                weights: BTreeMap::from([(id.into(), 1.0)]),
                active: true,
            });
        }
    }
    c
}
fn clean_name(v: &str) -> Result<String, AppError> {
    let s = v.split_whitespace().collect::<Vec<_>>().join(" ");
    if s.is_empty() || s.chars().count() > 24 || v.chars().any(char::is_control) {
        return Err(invalid("名称需为 1–24 个字符，不能含控制字符"));
    }
    Ok(s)
}
fn validate_catalog(c: &mut Catalog) -> Result<(), AppError> {
    if !(3..=8).contains(&c.dimensions.len()) || c.tags.len() > 2000 {
        return Err(invalid("需要 3–8 个维度，标签至多 2000 个"));
    }
    let mut ids = HashSet::new();
    let mut names = HashSet::new();
    for d in &mut c.dimensions {
        d.name = clean_name(&d.name)?;
        if d.id.is_empty()
            || d.id.len() > 80
            || !ids.insert(d.id.clone())
            || !names.insert(d.name.to_lowercase())
        {
            return Err(invalid("维度 ID 和名称不能重复"));
        }
    }
    let mut tids = HashSet::new();
    let mut tnames = HashSet::new();
    for t in &mut c.tags {
        t.name = clean_name(&t.name)?;
        if t.id.is_empty()
            || t.id.len() > 80
            || !tids.insert(&t.id)
            || !tnames.insert(t.name.to_lowercase())
            || t.description.chars().count() > 240
        {
            return Err(invalid("标签 ID 或名称重复，或定义过长"));
        }
        if t.weights.is_empty()
            || t.weights
                .iter()
                .any(|(id, w)| !ids.contains(id) || !w.is_finite() || *w <= 0.0 || *w > 1.0)
        {
            return Err(invalid("标签必须映射到有效维度，权重在 0–1 之间"));
        }
    }
    Ok(())
}
async fn read_catalog(pool: &SqlitePool) -> Result<Catalog, AppError> {
    let r = sqlx::query("SELECT version,data_version,json FROM chart_tag_catalog WHERE id=1")
        .fetch_one(pool)
        .await
        .map_err(db)?;
    let mut c: Catalog =
        serde_json::from_str(r.get("json")).map_err(|e| AppError::Internal(e.to_string()))?;
    c.version = r.get("version");
    c.data_version = r.get("data_version");
    Ok(c)
}
async fn tallies(
    pool: &SqlitePool,
    viewer: &str,
    song: Option<&str>,
) -> Result<Vec<Tally>, AppError> {
    let rows=sqlx::query("SELECT song_id,difficulty,tag_id,SUM(value=1) a,SUM(value=-1) b,MAX(CASE WHEN user_hash=? AND value=1 THEN 1 ELSE 0 END) positive,MIN(CASE WHEN user_hash=? AND value=-1 THEN -1 ELSE 0 END) negative FROM chart_tag_votes WHERE (? IS NULL OR song_id=?) GROUP BY song_id,difficulty,tag_id")
        .bind(viewer).bind(viewer).bind(song).bind(song).fetch_all(pool).await.map_err(db)?;
    Ok(rows
        .into_iter()
        .map(|r| Tally {
            song_id: r.get("song_id"),
            difficulty: r.get("difficulty"),
            tag_id: r.get("tag_id"),
            agree: r.get("a"),
            disagree: r.get("b"),
            mine: r.get::<i64, _>("positive") + r.get::<i64, _>("negative"),
        })
        .collect())
}
fn check_chart(s: &AppState, id: &str, diff: &str) -> Result<(), AppError> {
    let catalog = s.song_catalog.snapshot();
    let song = catalog.by_id.get(id).ok_or_else(|| invalid("曲目不存在"))?;
    let exists = match diff {
        "EZ" => song.chart_constants.ez,
        "HD" => song.chart_constants.hd,
        "IN" => song.chart_constants.in_level,
        "AT" => song.chart_constants.at,
        _ => None,
    };
    if !exists.is_some_and(|v| v.is_finite() && v > 0.0) {
        return Err(invalid("谱面不存在"));
    }
    Ok(())
}
async fn can_write(s: &AppState, b: &BearerAuthState) -> Result<String, AppError> {
    let uid = user(b)?.to_string();
    let store = storage(s)?;
    store.ensure_user_not_banned(&uid).await?;
    if store.is_user_publicly_restricted(&uid).await? {
        return Err(invalid("当前账号无法补充公开标签"));
    }
    Ok(uid)
}
async fn catalog(State(s): State<AppState>) -> Result<Json<Catalog>, AppError> {
    Ok(Json(read_catalog(storage(&s)?.chart_tag_pool()).await?))
}
async fn summary(State(s): State<AppState>) -> Result<Json<serde_json::Value>, AppError> {
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let c = read_catalog(p).await?;
    let active: HashSet<_> = c
        .tags
        .iter()
        .filter(|t| t.active)
        .map(|t| t.id.as_str())
        .collect();
    let items: Vec<_> = tallies(p, "", None)
        .await?
        .into_iter()
        .filter(|t| t.agree > t.disagree && active.contains(t.tag_id.as_str()))
        .collect();
    Ok(Json(
        serde_json::json!({"version":c.version,"dataVersion":c.data_version,"items":items}),
    ))
}
async fn chart(
    State(s): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Query(q): Query<ChartQuery>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = user(&b)?;
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let c = read_catalog(p).await?;
    let items: Vec<_> = tallies(p, uid, Some(&q.song_id))
        .await?
        .into_iter()
        .filter(|t| q.difficulty.as_ref().is_none_or(|d| t.difficulty == *d))
        .collect();
    Ok(Json(
        serde_json::json!({"version":c.version,"dataVersion":c.data_version,"items":items}),
    ))
}
async fn vote(
    State(s): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Json(v): Json<VoteRequest>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = can_write(&s, &b).await?;
    write_vote(&s, &uid, v).await
}
fn admin_voter(cfg: &AppConfig, headers: &HeaderMap) -> Result<String, AppError> {
    use sha2::{Digest, Sha256};
    let token = crate::features::leaderboard::handler::admin::require_admin_with_cfg(cfg, headers)?;
    Ok(format!(
        "chart-tag-admin:{:x}",
        Sha256::digest(token.as_bytes())
    ))
}
const VISITOR_TTL: u64 = 365 * 86400;
#[derive(Serialize, Deserialize)]
struct VisitorClaims {
    sub: String,
    exp: u64,
    iss: String,
    aud: String,
}
fn visitor_claims(cfg: &AppConfig, headers: &HeaderMap) -> Result<VisitorClaims, AppError> {
    let token = headers
        .get("X-Chart-Tag-Visitor")
        .and_then(|v| v.to_str().ok())
        .filter(|v| v.len() <= 2048)
        .ok_or_else(|| AppError::Auth("请刷新页面以恢复匿名投票标识".into()))?;
    let key = crate::features::auth::bearer::resolve_jwt_secret(&cfg.session)?;
    let mut validation = jsonwebtoken::Validation::new(jsonwebtoken::Algorithm::HS256);
    validation.set_issuer(&["psq-chart-tags"]);
    validation.set_audience(&["chart-tag-visitor-v1"]);
    let claims = jsonwebtoken::decode::<VisitorClaims>(
        token,
        &jsonwebtoken::DecodingKey::from_secret(key.as_bytes()),
        &validation,
    )
    .map_err(|_| AppError::Auth("匿名投票标识已失效，请刷新页面".into()))?
    .claims;
    if uuid::Uuid::parse_str(&claims.sub).is_err() {
        return Err(AppError::Auth("无效匿名投票标识".into()));
    }
    Ok(claims)
}
fn visitor_uid(cfg: &AppConfig, headers: &HeaderMap) -> Result<String, AppError> {
    Ok(format!(
        "chart-tag-visitor:{}",
        visitor_claims(cfg, headers)?.sub
    ))
}
async fn visitor_session(
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, AppError> {
    let sub = visitor_claims(&cfg, &headers)
        .map(|c| c.sub)
        .unwrap_or_else(|_| uuid::Uuid::new_v4().to_string());
    let key = crate::features::auth::bearer::resolve_jwt_secret(&cfg.session)?;
    let claims = VisitorClaims {
        sub,
        exp: chrono::Utc::now().timestamp() as u64 + VISITOR_TTL,
        iss: "psq-chart-tags".into(),
        aud: "chart-tag-visitor-v1".into(),
    };
    let token = jsonwebtoken::encode(
        &jsonwebtoken::Header::new(jsonwebtoken::Algorithm::HS256),
        &claims,
        &jsonwebtoken::EncodingKey::from_secret(key.as_bytes()),
    )
    .map_err(|e| AppError::Internal(e.to_string()))?;
    Ok(Json(
        serde_json::json!({"token":token,"expiresIn":VISITOR_TTL}),
    ))
}
async fn visitor_chart(
    State(s): State<AppState>,
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
    Query(q): Query<ChartQuery>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = visitor_uid(&cfg, &headers)?;
    if let Some(d) = &q.difficulty {
        check_chart(&s, &q.song_id, &d.to_ascii_uppercase())?;
    }
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let c = read_catalog(p).await?;
    let items: Vec<_> = tallies(p, &uid, Some(&q.song_id))
        .await?
        .into_iter()
        .filter(|t| {
            q.difficulty
                .as_ref()
                .is_none_or(|d| t.difficulty.eq_ignore_ascii_case(d))
        })
        .collect();
    Ok(Json(
        serde_json::json!({"version":c.version,"dataVersion":c.data_version,"items":items}),
    ))
}
async fn visitor_vote(
    State(s): State<AppState>,
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
    Json(v): Json<VoteRequest>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = visitor_uid(&cfg, &headers)?;
    write_vote(&s, &uid, v).await
}
async fn visitor_propose(
    State(s): State<AppState>,
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
    Json(r): Json<ProposalRequest>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = visitor_uid(&cfg, &headers)?;
    write_proposal(&s, &uid, r).await
}
async fn admin_chart(
    State(s): State<AppState>,
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
    Query(q): Query<ChartQuery>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = admin_voter(&cfg, &headers)?;
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let c = read_catalog(p).await?;
    let items: Vec<_> = tallies(p, &uid, Some(&q.song_id))
        .await?
        .into_iter()
        .filter(|t| {
            q.difficulty
                .as_ref()
                .is_none_or(|d| t.difficulty.eq_ignore_ascii_case(d))
        })
        .collect();
    Ok(Json(
        serde_json::json!({"version":c.version,"dataVersion":c.data_version,"items":items}),
    ))
}
async fn admin_vote(
    State(s): State<AppState>,
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
    Json(v): Json<VoteRequest>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = admin_voter(&cfg, &headers)?;
    write_vote(&s, &uid, v).await
}
async fn write_vote(
    s: &AppState,
    uid: &str,
    mut v: VoteRequest,
) -> Result<Json<serde_json::Value>, AppError> {
    v.difficulty = v.difficulty.to_ascii_uppercase();
    check_chart(s, &v.song_id, &v.difficulty)?;
    if !(-1..=1).contains(&v.value) {
        return Err(invalid("无效投票"));
    }
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(s)?.chart_tag_pool();
    let c = read_catalog(p).await?;
    if !c.tags.iter().any(|t| t.id == v.tag_id && t.active) {
        return Err(invalid("标签不存在或已停用"));
    }
    let mut tx = p.begin().await.map_err(db)?;
    let previous:Option<i64>=sqlx::query_scalar("SELECT value FROM chart_tag_votes WHERE user_hash=? AND song_id=? AND difficulty=? AND tag_id=?").bind(&uid).bind(&v.song_id).bind(&v.difficulty).bind(&v.tag_id).fetch_optional(&mut *tx).await.map_err(db)?;
    if previous.unwrap_or(0) != v.value {
        if v.value == 0 {
            sqlx::query("DELETE FROM chart_tag_votes WHERE user_hash=? AND song_id=? AND difficulty=? AND tag_id=?").bind(&uid).bind(&v.song_id).bind(&v.difficulty).bind(&v.tag_id).execute(&mut *tx).await.map_err(db)?;
        } else {
            sqlx::query("INSERT INTO chart_tag_votes VALUES(?,?,?,?,?,?) ON CONFLICT(user_hash,song_id,difficulty,tag_id) DO UPDATE SET value=excluded.value,updated_at=excluded.updated_at")
            .bind(&uid).bind(&v.song_id).bind(&v.difficulty).bind(&v.tag_id).bind(v.value).bind(chrono::Utc::now().timestamp_micros()).execute(&mut *tx).await.map_err(db)?;
        }
        sqlx::query("UPDATE chart_tag_catalog SET data_version=data_version+1 WHERE id=1")
            .execute(&mut *tx)
            .await
            .map_err(db)?;
    }
    tx.commit().await.map_err(db)?;
    Ok(Json(
        serde_json::json!({"items":tallies(p,&uid,Some(&v.song_id)).await?,"version":c.version,"dataVersion":read_catalog(p).await?.data_version}),
    ))
}
async fn propose(
    State(s): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Json(r): Json<ProposalRequest>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = can_write(&s, &b).await?;
    write_proposal(&s, &uid, r).await
}
async fn write_proposal(
    s: &AppState,
    uid: &str,
    mut r: ProposalRequest,
) -> Result<Json<serde_json::Value>, AppError> {
    r.name = clean_name(&r.name)?;
    r.difficulty = r.difficulty.to_ascii_uppercase();
    check_chart(&s, &r.song_id, &r.difficulty)?;
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let c = read_catalog(p).await?;
    if !c.dimensions.iter().any(|d| d.id == r.dimension_id) {
        return Err(invalid("维度不存在"));
    }
    if c.tags
        .iter()
        .any(|t| t.name.to_lowercase() == r.name.to_lowercase())
    {
        return Err(invalid("已有同名标签，请直接投票"));
    }
    let existing:Option<String>=sqlx::query_scalar("SELECT id FROM chart_tag_proposals WHERE user_hash=? AND song_id=? AND difficulty=? AND lower(name)=lower(?) AND status='pending'").bind(&uid).bind(&r.song_id).bind(&r.difficulty).bind(&r.name).fetch_optional(p).await.map_err(db)?;
    if let Some(id) = existing {
        return Ok(Json(serde_json::json!({"id":id,"status":"pending"})));
    }
    let count: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM chart_tag_proposals WHERE user_hash=? AND created_at>?",
    )
    .bind(&uid)
    .bind(chrono::Utc::now().timestamp() - 86400)
    .fetch_one(p)
    .await
    .map_err(db)?;
    if count >= 20 {
        return Err(invalid("今天提交的新标签已达上限"));
    }
    let id = uuid::Uuid::new_v4().to_string();
    sqlx::query("INSERT INTO chart_tag_proposals(id,user_hash,song_id,difficulty,name,dimension_id,created_at) VALUES(?,?,?,?,?,?,?)").bind(&id).bind(uid).bind(r.song_id).bind(r.difficulty).bind(r.name).bind(r.dimension_id).bind(chrono::Utc::now().timestamp()).execute(p).await.map_err(db)?;
    Ok(Json(serde_json::json!({"id":id,"status":"pending"})))
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Representative {
    pub(crate) song_id: String,
    pub(crate) song_name: String,
    pub(crate) difficulty: String,
    pub(crate) rks: f64,
}
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Contribution {
    #[serde(flatten)]
    pub(crate) chart: Representative,
    pub(crate) weight: f64,
}
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Axis {
    pub(crate) id: String,
    pub(crate) name: String,
    pub(crate) score: Option<f64>,
    pub(crate) sample_count: usize,
    pub(crate) supporter_count: usize,
    pub(crate) preliminary: bool,
    pub(crate) representatives: Vec<Representative>,
    pub(crate) contributors: Vec<Contribution>,
}
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Analysis {
    pub(crate) algorithm_version: String,
    pub(crate) version: i64,
    pub(crate) data_version: i64,
    pub(crate) save_updated_at: Option<String>,
    pub(crate) sample_count: usize,
    pub(crate) covered_count: usize,
    pub(crate) axis_max: f64,
    pub(crate) axes: Vec<Axis>,
    pub(crate) strengths: Vec<String>,
    pub(crate) weaknesses: Vec<String>,
    pub(crate) tag_stats: Vec<TagStat>,
    pub(crate) strongest_tags: Vec<String>,
    pub(crate) weakest_tags: Vec<String>,
    pub(crate) tag_status: String,
    pub(crate) tag_sample_count: usize,
    pub(crate) tag_suggestions: Vec<Representative>,
}
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TagStat {
    pub(crate) id: String,
    pub(crate) name: String,
    pub(crate) score: Option<f64>,
    pub(crate) sample_count: usize,
    pub(crate) supporter_count: usize,
    pub(crate) preliminary: bool,
    pub(crate) ranking_score: f64,
    pub(crate) difficulty_matched: bool,
    pub(crate) representatives: Vec<Representative>,
}
#[derive(Clone, Debug)]
struct Sample {
    song_id: String,
    song_name: String,
    difficulty: String,
    rks: f64,
    constant: f64,
}
fn confidence(t: &Tally) -> f64 {
    (t.agree - t.disagree) as f64 / (t.agree as f64 + t.disagree as f64 + 2.0)
}
#[cfg(test)]
fn compute(
    c: &Catalog,
    tallies: &[Tally],
    samples: &[Sample],
    supporters: &[(String, String, String, String)],
    max: f64,
) -> Analysis {
    compute_with_pool(c, tallies, samples, samples, supporters, max)
}
fn compute_with_pool(
    c: &Catalog,
    tallies: &[Tally],
    samples: &[Sample],
    pool: &[Sample],
    supporters: &[(String, String, String, String)],
    max: f64,
) -> Analysis {
    let active: HashMap<_, _> = c
        .tags
        .iter()
        .filter(|t| t.active)
        .map(|t| (t.id.as_str(), t))
        .collect();
    let mut covered = HashSet::new();
    let mut axes = vec![];
    let dimension_ids: HashSet<_> = c.dimensions.iter().map(|d| d.id.as_str()).collect();
    // One vote tally per distinct, published tag. Normalize by mapping mass, rather than
    // confidence mass, so disputed tags retain their lower absolute confidence.
    let chart_tags: Vec<Vec<_>> = samples.iter().map(|sample| {
        let mut seen = HashSet::new();
        tallies.iter().filter_map(|t| {
            if t.song_id != sample.song_id || t.difficulty != sample.difficulty
                || t.agree <= t.disagree || !seen.insert(t.tag_id.as_str()) { return None; }
            active.get(t.tag_id.as_str()).map(|tag| (t, *tag,
                confidence(t)))
        }).collect()
    }).collect();
    // Relative requirements use confidence-adjusted totals within this chart.
    // The axis score still uses the original, unadjusted mapping mass as its denominator.
    let chart_weights: Vec<_> = chart_tags.iter().map(|tags| {
        let mut totals = HashMap::new();
        let mut mass = 0.0;
        for (_, tag, confidence) in tags {
            for (axis, mapping) in &tag.weights {
                if dimension_ids.contains(axis.as_str()) {
                    *totals.entry(axis.as_str()).or_insert(0.0) += confidence * mapping;
                    mass += mapping;
                }
            }
        }
        let total: f64 = c.dimensions.iter().filter_map(|d| totals.get(d.id.as_str())).sum();
        let highest = totals.values().copied().fold(0.0, f64::max);
        (totals, mass, total, highest)
    }).collect();
    let mut voters_by_tag = HashMap::new();
    for (song, diff, tag, user) in supporters {
        voters_by_tag.entry((song.as_str(), diff.as_str(), tag.as_str()))
            .or_insert_with(Vec::new).push(user.as_str());
    }
    for d in &c.dimensions {
        let mut weighted = 0.0;
        let mut weight = 0.0;
        let mut reps = vec![];
        let mut users = HashSet::new();
        let mut candidates = Vec::new();
        for ((sample, tags), (totals, mass, total, highest)) in samples.iter().zip(&chart_tags).zip(&chart_weights) {
            let Some(raw) = totals.get(d.id.as_str()) else { continue };
            let w = raw / mass;
            let mut chart_users = HashSet::new();
            for (t, tag, _) in tags {
                if tag.weights.contains_key(&d.id) {
                    let key = (t.song_id.as_str(), t.difficulty.as_str(), t.tag_id.as_str());
                    if let Some(voters) = voters_by_tag.get(&key) {
                        chart_users.extend(voters.iter().copied());
                    }
                }
            }
            users.extend(chart_users.iter().copied());
            let share = raw / total;
            let relative = raw / highest;
            const EPS: f64 = 1e-12;
            if chart_users.len() >= 2 && share + EPS >= 0.30 && relative + EPS >= 0.60 {
                candidates.push((relative + EPS >= 1.0, share, sample));
            }
            covered.insert((&sample.song_id, &sample.difficulty));
            weighted += w * sample.rks;
            weight += w;
            reps.push(Contribution { chart: representative(sample), weight: w });
        }
        candidates.sort_by(|(primary_a, share_a, a), (primary_b, share_b, b)| {
            primary_b.cmp(primary_a)
                .then_with(|| b.rks.total_cmp(&a.rks))
                .then_with(|| share_b.total_cmp(share_a))
                .then_with(|| a.song_id.cmp(&b.song_id))
                .then_with(|| a.difficulty.cmp(&b.difficulty))
        });
        let count = reps.len();
        reps.sort_by(|a, b| {
            b.chart.rks
                .total_cmp(&a.chart.rks)
                .then(a.chart.song_id.cmp(&b.chart.song_id))
                .then(a.chart.difficulty.cmp(&b.chart.difficulty))
        });
        axes.push(Axis {
            id: d.id.clone(),
            name: d.name.clone(),
            score: (weight > 0.0).then(|| weighted / weight),
            sample_count: count,
            supporter_count: users.len(),
            preliminary: count < 3 || users.len() < 3,
            representatives: candidates.iter().take(3).map(|(_, _, s)| representative(s)).collect(),
            contributors: reps,
        });
    }
    let mut reliable: Vec<_> = axes
        .iter()
        .filter(|a| !a.preliminary && a.score.is_some())
        .collect();
    reliable.sort_by(|a, b| b.score.unwrap().total_cmp(&a.score.unwrap()));
    let (strengths, weaknesses) = if reliable.len() >= 2
        && reliable.first().unwrap().score.unwrap() - reliable.last().unwrap().score.unwrap()
            >= 0.05
    {
        (
            vec![reliable[0].id.clone()],
            vec![reliable.last().unwrap().id.clone()],
        )
    } else {
        (vec![], vec![])
    };
    let (tag_stats, strongest_tags, weakest_tags, tag_status, tag_sample_count) =
        detail_tags(c, tallies, pool, supporters);
    Analysis {
        algorithm_version: ALGORITHM.into(),
        version: c.version,
        data_version: c.data_version,
        save_updated_at: None,
        sample_count: samples.len(),
        covered_count: covered.len(),
        axis_max: max.ceil().max(1.0),
        axes,
        strengths,
        weaknesses,
        tag_stats,
        strongest_tags,
        weakest_tags,
        tag_status,
        tag_sample_count,
        tag_suggestions: pool.iter().take(3).map(representative).collect(),
    }
}

fn representative(s: &Sample) -> Representative {
    Representative { song_id: s.song_id.clone(), song_name: s.song_name.clone(),
        difficulty: s.difficulty.clone(), rks: s.rks }
}

/// Fine tags use up to five best played charts, independently of the radar's best30.
/// Absolute equivalent RKS is kept separate from difficulty-adjusted relative ranking.
fn detail_tags(c: &Catalog, tallies: &[Tally], pool: &[Sample],
    supporters: &[(String, String, String, String)],
) -> (Vec<TagStat>, Vec<String>, Vec<String>, String, usize) {
    let mut votes = HashMap::new();
    for t in tallies.iter().filter(|t| t.agree > t.disagree) {
        votes.entry((t.song_id.as_str(), t.difficulty.as_str(), t.tag_id.as_str())).or_insert(t);
    }
    let mut pool: Vec<_> = pool.iter().filter(|s| s.rks.is_finite() && s.rks >= 0.0
        && s.constant.is_finite() && s.constant > 0.0).collect();
    pool.sort_by(|a,b| b.rks.total_cmp(&a.rks).then(a.song_id.cmp(&b.song_id)).then(a.difficulty.cmp(&b.difficulty)));
    let mut seen = HashSet::new();
    pool.retain(|s| seen.insert((s.song_id.as_str(),s.difficulty.as_str())));
    let mut covered = HashSet::new();
    let mut stats = Vec::new();
    for tag in c.tags.iter().filter(|t| t.active) {
        let chosen: Vec<_> = pool.iter().filter_map(|s| {
            votes.get(&(s.song_id.as_str(),s.difficulty.as_str(),tag.id.as_str())).map(|t| (*s,*t))
        }).take(5).collect();
        if chosen.is_empty() { continue; }
        let mut sum = 0.0;
        let mut mass = 0.0;
        let mut delta = 0.0;
        let mut matched = true;
        let mut users = HashSet::new();
        for (sample,t) in &chosen {
            let w = confidence(t);
            // Use other techniques at nearby constants as the player's own baseline.
            // Normalize their RKS by constant to remove the small difference within the band.
            let neighbors: Vec<_> = pool.iter().filter(|other| {
                (other.constant - sample.constant).abs() <= 0.3 + 1e-9
                && !votes.contains_key(&(other.song_id.as_str(),other.difficulty.as_str(),tag.id.as_str()))
            }).take(5).collect();
            if neighbors.len() >= 3 {
                let baseline = neighbors.iter().map(|s| (s.rks / s.constant).clamp(0.0,1.0)).sum::<f64>()
                    / neighbors.len() as f64 * sample.constant;
                delta += (sample.rks - baseline) * w;
            } else {
                matched = false;
            }
            sum += sample.rks * w;
            mass += w;
            covered.insert((sample.song_id.as_str(),sample.difficulty.as_str()));
            for (sid,diff,tid,uid) in supporters {
                if sid == &sample.song_id && diff == &sample.difficulty && tid == &tag.id { users.insert(uid); }
            }
        }
        stats.push(TagStat { id: tag.id.clone(), name: tag.name.clone(), score: Some(sum / mass),
            sample_count: chosen.len(), supporter_count: users.len(),
            preliminary: chosen.len() < 3 || users.len() < 3 || !matched,
            // Two neutral pseudo-observations shrink scarce or disputed evidence toward zero.
            ranking_score: if matched { delta / (mass + 2.0) } else { 0.0 }, difficulty_matched: matched,
            representatives: chosen.iter().map(|(s,_)| representative(s)).collect() });
    }
    stats.sort_by(|a,b| b.ranking_score.total_cmp(&a.ranking_score).then(a.id.cmp(&b.id)));
    const MIN_RKS_DELTA: f64 = 0.05;
    let strong: Vec<_> = stats.iter()
        .filter(|tag| !tag.preliminary && tag.ranking_score >= MIN_RKS_DELTA)
        .take(3).map(|tag| tag.id.clone()).collect();
    let weak: Vec<_> = stats.iter().rev()
        .filter(|tag| !tag.preliminary && tag.ranking_score <= -MIN_RKS_DELTA)
        .take(3).map(|tag| tag.id.clone()).collect();
    let status = if stats.is_empty() {
        if pool.is_empty() { "no_scores" } else { "no_tags" }
    } else if !strong.is_empty() || !weak.is_empty() {
        "ready"
    } else if stats.iter().any(|tag| !tag.preliminary) {
        "close"
    } else {
        "insufficient_evidence"
    };
    (stats, strong, weak, status.into(), covered.len())
}
fn select_samples(
    ranked: &[crate::features::rks::engine::ChartRankingScore],
    catalog: &crate::features::song::models::SongCatalog,
) -> Vec<Sample> {
    let mut seen = HashSet::new();
    ranked
        .iter()
        .filter(|r| seen.insert((r.song_id.clone(), r.difficulty.to_string())))
        .filter_map(|r| {
            catalog.by_id.get(&r.song_id).map(|song| Sample {
                song_id: r.song_id.clone(),
                song_name: song.name.clone(),
                difficulty: r.difficulty.to_string(),
                rks: r.rks,
                constant: constant_for(&song.chart_constants, &r.difficulty.to_string()).unwrap_or(0.0),
            })
        })
        .collect()
}
fn constant_for(c: &crate::startup::chart_loader::ChartConstants, difficulty: &str) -> Option<f64> {
    match difficulty { "EZ" => c.ez, "HD" => c.hd, "IN" => c.in_level, "AT" => c.at, _ => None }
        .map(f64::from).filter(|v| v.is_finite() && *v > 0.0)
}
fn full_save_samples(
    records: &HashMap<String, Vec<crate::save_contract::DifficultyRecord>>,
    constants: &crate::startup::chart_loader::ChartConstantsMap,
    catalog: &crate::features::song::models::SongCatalog,
) -> Vec<Sample> {
    let mut by_chart: HashMap<(String,String),Sample> = HashMap::new();
    for (id, records) in records {
        let (Some(song),Some(c)) = (catalog.by_id.get(id),constants.get(id)) else { continue; };
        for record in records {
            if record.score == 0 || !record.accuracy.is_finite() || !(0.0..=100.0).contains(&record.accuracy) { continue; }
            let difficulty = record.difficulty.to_string();
            let Some(constant) = constant_for(c,&difficulty) else { continue; };
            let rks = crate::features::rks::engine::calculate_single_chart_rks(f64::from(record.accuracy)/100.0,constant as f32);
            let sample = Sample { song_id: id.clone(),song_name: song.name.clone(),difficulty: difficulty.clone(),rks,constant };
            let entry = by_chart.entry((id.clone(),difficulty)).or_insert_with(|| sample.clone());
            if rks > entry.rks { *entry = sample; }
        }
    }
    let mut samples: Vec<_> = by_chart.into_values().collect();
    samples.sort_by(|a,b| b.rks.total_cmp(&a.rks).then(a.song_id.cmp(&b.song_id)).then(a.difficulty.cmp(&b.difficulty)));
    samples
}
async fn analysis(
    State(s): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
) -> Result<Json<Analysis>, AppError> {
    let (result, _) = load_analysis(&s, &b).await?;
    Ok(Json(result))
}

/// Both the screen and image use the same authenticated save, taxonomy snapshot and calculation.
pub(crate) async fn load_analysis(
    s: &AppState,
    b: &BearerAuthState,
) -> Result<(Analysis, Arc<crate::save_contract::ParsedSave>), AppError> {
    let uid = user(&b)?;
    storage(&s)?.ensure_user_not_banned(uid).await?;
    let parsed = crate::features::save::handler::load_parsed_save_for_feature(&s, &b, "cn").await?;
    let constants = s.chart_constants.snapshot();
    let catalog = s.song_catalog.snapshot();
    let ranked =
        crate::features::rks::engine::calculate_player_rks(&parsed.game_record, &constants);
    let samples = select_samples(&ranked.b30_charts, &catalog);
    let pool = full_save_samples(&parsed.game_record, &constants, &catalog);
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let c = read_catalog(p).await?;
    let max = catalog
        .by_id
        .values()
        .flat_map(|song| {
            [
                song.chart_constants.ez,
                song.chart_constants.hd,
                song.chart_constants.in_level,
                song.chart_constants.at,
            ]
        })
        .flatten()
        .map(f64::from)
        .filter(|v| v.is_finite())
        .fold(1.0, f64::max);
    let key = format!(
        "{uid}|{:?}|{}|{}|{ALGORITHM}|{max}|{:?}",
        parsed.updated_at, c.version, c.data_version, pool
    );
    if let Some(cached) = ANALYSIS_CACHE.get(&key).await {
        return Ok((cached, parsed));
    }
    let all = tallies(p, "", None).await?;
    let chosen: HashSet<_> = pool
        .iter()
        .map(|r| (r.song_id.as_str(), r.difficulty.as_str()))
        .collect();
    let tallies: Vec<_> = all
        .into_iter()
        .filter(|t| chosen.contains(&(t.song_id.as_str(), t.difficulty.as_str())))
        .collect();
    let mut supporters = vec![];
    let rows = sqlx::query("SELECT song_id,difficulty,tag_id,user_hash FROM chart_tag_votes WHERE value=1")
        .fetch_all(p).await.map_err(db)?;
    for row in rows {
        let sid: String = row.get("song_id");
        let diff: String = row.get("difficulty");
        if chosen.contains(&(sid.as_str(), diff.as_str())) {
            supporters.push((
                sid,
                diff,
                row.get("tag_id"),
                row.get("user_hash"),
            ));
        }
    }
    let mut result = compute_with_pool(&c, &tallies, &samples, &pool, &supporters, max);
    result.save_updated_at = parsed.updated_at.clone();
    ANALYSIS_CACHE.insert(key, result.clone()).await;
    Ok((result, parsed))
}

async fn admin_get(
    State(s): State<AppState>,
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, AppError> {
    crate::features::leaderboard::handler::admin::require_admin_with_cfg(&cfg, &headers)?;
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let c = read_catalog(p).await?;
    let rows=sqlx::query("SELECT id,song_id,difficulty,name,dimension_id,created_at FROM chart_tag_proposals WHERE status='pending' ORDER BY created_at LIMIT 500").fetch_all(p).await.map_err(db)?;
    let proposals:Vec<_>=rows.iter().map(|r|serde_json::json!({"id":r.get::<String,_>("id"),"songId":r.get::<String,_>("song_id"),"difficulty":r.get::<String,_>("difficulty"),"name":r.get::<String,_>("name"),"dimensionId":r.get::<String,_>("dimension_id"),"createdAt":r.get::<i64,_>("created_at")})).collect();
    Ok(Json(serde_json::json!({"catalog":c,"proposals":proposals})))
}
async fn admin_save(
    State(s): State<AppState>,
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
    Json(mut c): Json<Catalog>,
) -> Result<Json<Catalog>, AppError> {
    crate::features::leaderboard::handler::admin::require_admin_with_cfg(&cfg, &headers)?;
    validate_catalog(&mut c)?;
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let existing = read_catalog(p).await?;
    if c.version != existing.version {
        return Err(invalid("词库已更新，请刷新后重试"));
    }
    // Removed IDs remain inactive so historical votes can never be reassigned by name.
    for old in existing.tags {
        if !c.tags.iter().any(|t| t.id == old.id) {
            return Err(invalid("请停用标签，不要直接删除；需要合并时使用合并操作"));
        }
    }
    c.version += 1;
    c.data_version = existing.data_version + 1;
    sqlx::query("UPDATE chart_tag_catalog SET version=?,data_version=?,json=? WHERE id=1")
        .bind(c.version)
        .bind(c.data_version)
        .bind(serde_json::to_string(&c).unwrap())
        .execute(p)
        .await
        .map_err(db)?;
    Ok(Json(c))
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AdminAction {
    action: String,
    id: String,
    target_id: Option<String>,
    description: Option<String>,
    weights: Option<BTreeMap<String, f64>>,
}
async fn admin_action(
    State(s): State<AppState>,
    Extension(cfg): Extension<Arc<AppConfig>>,
    headers: HeaderMap,
    Json(a): Json<AdminAction>,
) -> Result<Json<serde_json::Value>, AppError> {
    crate::features::leaderboard::handler::admin::require_admin_with_cfg(&cfg, &headers)?;
    let _guard = WRITE_LOCK.lock().await;
    let p = storage(&s)?.chart_tag_pool();
    let mut c = read_catalog(p).await?;
    let mut tx = p.begin().await.map_err(db)?;
    match a.action.as_str() {
        "merge" => {
            let target = a
                .target_id
                .as_deref()
                .ok_or_else(|| invalid("请选择目标标签"))?;
            if target == a.id || !c.tags.iter().any(|t| t.id == target && t.active) {
                return Err(invalid("合并目标无效"));
            }
            let old = c
                .tags
                .iter_mut()
                .find(|t| t.id == a.id && t.active)
                .ok_or_else(|| invalid("来源标签不存在"))?;
            old.active = false;
            sqlx::query("INSERT INTO chart_tag_votes SELECT user_hash,song_id,difficulty,?,value,updated_at FROM chart_tag_votes WHERE tag_id=? ON CONFLICT(user_hash,song_id,difficulty,tag_id) DO UPDATE SET value=excluded.value,updated_at=excluded.updated_at WHERE excluded.updated_at>chart_tag_votes.updated_at").bind(target).bind(&a.id).execute(&mut *tx).await.map_err(db)?;
            sqlx::query("DELETE FROM chart_tag_votes WHERE tag_id=?")
                .bind(&a.id)
                .execute(&mut *tx)
                .await
                .map_err(db)?;
        }
        "approve" | "reject" => {
            let r =
                sqlx::query("SELECT * FROM chart_tag_proposals WHERE id=? AND status='pending'")
                    .bind(&a.id)
                    .fetch_optional(&mut *tx)
                    .await
                    .map_err(db)?;
            let Some(r) = r else {
                return Ok(Json(serde_json::json!({"ok":true})));
            };
            if a.action == "approve" {
                let name: String = r.get("name");
                let dimension: String = r.get("dimension_id");
                let uid: String = r.get("user_hash");
                let sid: String = r.get("song_id");
                let diff: String = r.get("difficulty");
                check_chart(&s, &sid, &diff)?;
                let id = if let Some(t) = c
                    .tags
                    .iter()
                    .find(|t| t.name.to_lowercase() == name.to_lowercase() && t.active)
                {
                    t.id.clone()
                } else {
                    let id = format!("tag-{}", uuid::Uuid::new_v4());
                    c.tags.push(Tag {
                        id: id.clone(),
                        name,
                        description: a.description.unwrap_or_default(),
                        weights: a
                            .weights
                            .unwrap_or_else(|| BTreeMap::from([(dimension, 1.0)])),
                        active: true,
                    });
                    id
                };
                validate_catalog(&mut c)?;
                // Approval adds a support vote only when the author has not already voted.
                sqlx::query("INSERT OR IGNORE INTO chart_tag_votes VALUES(?,?,?,?,1,?)")
                    .bind(uid)
                    .bind(sid)
                    .bind(diff)
                    .bind(id)
                    .bind(chrono::Utc::now().timestamp_micros())
                    .execute(&mut *tx)
                    .await
                    .map_err(db)?;
            }
            sqlx::query("UPDATE chart_tag_proposals SET status=? WHERE id=?")
                .bind(if a.action == "approve" {
                    "approved"
                } else {
                    "rejected"
                })
                .bind(&a.id)
                .execute(&mut *tx)
                .await
                .map_err(db)?;
        }
        _ => return Err(invalid("不支持的操作")),
    }
    c.version += 1;
    c.data_version += 1;
    sqlx::query("UPDATE chart_tag_catalog SET version=?,data_version=?,json=? WHERE id=1")
        .bind(c.version)
        .bind(c.data_version)
        .bind(serde_json::to_string(&c).unwrap())
        .execute(&mut *tx)
        .await
        .map_err(db)?;
    tx.commit().await.map_err(db)?;
    Ok(Json(serde_json::json!({"ok":true})))
}
async fn no_store(mut response: axum::response::Response) -> axum::response::Response {
    response.headers_mut().insert(
        axum::http::header::CACHE_CONTROL,
        axum::http::HeaderValue::from_static("private, no-store"),
    );
    response
}
pub fn router(cfg: AppConfig) -> Router<AppState> {
    Router::new()
        .route("/chart-tags/catalog", get(catalog))
        .route("/chart-tags/summary", get(summary))
        .route("/chart-tags/community/session", post(visitor_session))
        .route("/chart-tags/community/proposals", post(visitor_propose))
        .route(
            "/chart-tags/community/chart",
            get(visitor_chart).put(visitor_vote),
        )
        .route("/chart-tags/chart", get(chart))
        .route("/chart-tags/vote", put(vote))
        .route("/chart-tags/proposals", post(propose))
        .route("/analysis/comprehensive", get(analysis))
        .route("/analysis/comprehensive/image", get(crate::features::image::handler::comprehensive::render))
        .route("/admin/chart-tags", get(admin_get).put(admin_save))
        .route("/admin/chart-tags/chart", get(admin_chart).put(admin_vote))
        .route("/admin/chart-tags/actions", post(admin_action))
        .layer(Extension(Arc::new(cfg)))
        .layer(axum::middleware::map_response(no_store))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn comprehensive_image_requires_an_account_before_loading_a_save() {
        let (state,_,_)=fixture().await;
        let result=crate::features::image::handler::comprehensive::render(State(state),Extension(BearerAuthState::Absent),Query(Default::default())).await;
        assert!(matches!(result,Err(AppError::Auth(_))));
    }
    async fn fixture() -> (AppState, Arc<AppConfig>, HeaderMap) {
        use crate::{
            features::{
                auth::{client::TapTapClient, qrcode_service::QrCodeService},
                song::models::{SongCatalog, SongInfo},
            },
            startup::chart_loader::ChartConstants,
            state::Reloadable,
        };
        let pool = sqlx::sqlite::SqlitePoolOptions::new()
            .max_connections(1)
            .connect("sqlite::memory:")
            .await
            .unwrap();
        let storage = Arc::new(StatsStorage { pool });
        storage.init_schema().await.unwrap();
        let mut cfg = AppConfig::default();
        cfg.leaderboard.admin_tokens = vec!["chart-tags-local-test".into()];
        let mut headers = HeaderMap::new();
        headers.insert("X-Admin-Token", "chart-tags-local-test".parse().unwrap());
        let constants = ChartConstants {
            ez: None,
            hd: None,
            in_level: Some(16.0),
            at: None,
        };
        let mut catalog = SongCatalog::default();
        catalog.by_id.insert(
            "s".into(),
            Arc::new(SongInfo {
                id: "s".into(),
                name: "Song".into(),
                composer: "".into(),
                illustrator: "".into(),
                chart_constants: constants.clone(),
            }),
        );
        let state = AppState {
            chart_constants: Reloadable::new(HashMap::from([("s".into(), constants)])),
            song_catalog: Reloadable::new(catalog),
            taptap_client: Arc::new(TapTapClient::new(&cfg.taptap).unwrap()),
            qrcode_service: Arc::new(QrCodeService::new()),
            stats: None,
            stats_storage: Some(storage),
            render_semaphore: Arc::new(tokio::sync::Semaphore::new(1)),
            bn_image_cache: moka::future::Cache::new(1),
            song_image_cache: moka::future::Cache::new(1),
        };
        (state, Arc::new(cfg), headers)
    }
    fn bearer(uid: &str) -> BearerAuthState {
        use crate::features::auth::bearer::{BearerAuthContext, SessionClaims};
        BearerAuthState::Valid(BearerAuthContext {
            token: "fixture-only".into(),
            claims: SessionClaims {
                sub: uid.into(),
                jti: "test".into(),
                iss: "test".into(),
                aud: "test".into(),
                iat: 0,
                exp: i64::MAX,
            },
        })
    }
    async fn cast(s: &AppState, uid: &str, tag: &str, value: i64) -> serde_json::Value {
        vote(
            State(s.clone()),
            Extension(bearer(uid)),
            Json(VoteRequest {
                song_id: "s".into(),
                difficulty: "IN".into(),
                tag_id: tag.into(),
                value,
            }),
        )
        .await
        .unwrap()
        .0
    }

    #[tokio::test]
    async fn visitor_ballots_are_independent_idempotent_and_survive_session_renewal() {
        let (s, cfg, _) = fixture().await;
        let mut settings = (*cfg).clone();
        settings.session.jwt_secret = "visitor-local-test-secret".into();
        let cfg = Arc::new(settings);
        async fn session(cfg: &Arc<AppConfig>, old: HeaderMap) -> HeaderMap {
            let result = visitor_session(Extension(cfg.clone()), old)
                .await
                .unwrap()
                .0;
            let mut headers = HeaderMap::new();
            headers.insert(
                "X-Chart-Tag-Visitor",
                result["token"].as_str().unwrap().parse().unwrap(),
            );
            headers
        }
        let first = session(&cfg, HeaderMap::new()).await;
        let other = session(&cfg, HeaderMap::new()).await;
        assert_ne!(
            visitor_uid(&cfg, &first).unwrap(),
            visitor_uid(&cfg, &other).unwrap()
        );
        let request = |value| VoteRequest {
            song_id: "s".into(),
            difficulty: "IN".into(),
            tag_id: "speed".into(),
            value,
        };
        cast(&s, "app-account", "speed", 1).await;
        let a = visitor_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            first.clone(),
            Json(request(1)),
        )
        .await
        .unwrap()
        .0;
        let b = visitor_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            first.clone(),
            Json(request(1)),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(a["dataVersion"], b["dataVersion"]);
        assert_eq!(b["items"][0]["agree"], 2);
        let _ = visitor_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            other.clone(),
            Json(request(1)),
        )
        .await
        .unwrap();
        let opposed = visitor_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            first.clone(),
            Json(request(-1)),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(opposed["items"][0]["agree"], 2);
        assert_eq!(opposed["items"][0]["disagree"], 1);
        let renewed = session(&cfg, first.clone()).await;
        assert_eq!(
            visitor_uid(&cfg, &first).unwrap(),
            visitor_uid(&cfg, &renewed).unwrap()
        );
        let result = visitor_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            renewed.clone(),
            Json(request(0)),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(result["items"][0]["agree"], 2);
        assert_eq!(result["items"][0]["mine"], 0);
        let read = visitor_chart(
            State(s),
            Extension(cfg),
            other,
            Query(ChartQuery {
                song_id: "s".into(),
                difficulty: Some("IN".into()),
            }),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(read["items"][0]["mine"], 1);
    }

    #[tokio::test]
    async fn visitor_proposals_stay_pending_until_admin_review() {
        let (s, cfg, admin) = fixture().await;
        let mut settings = (*cfg).clone();
        settings.session.jwt_secret = "visitor-local-test-secret".into();
        let cfg = Arc::new(settings);
        let result = visitor_session(Extension(cfg.clone()), HeaderMap::new())
            .await
            .unwrap()
            .0;
        let mut headers = HeaderMap::new();
        headers.insert(
            "X-Chart-Tag-Visitor",
            result["token"].as_str().unwrap().parse().unwrap(),
        );
        let request = || ProposalRequest {
            song_id: "s".into(),
            difficulty: "IN".into(),
            name: "匿名测试新标签".into(),
            dimension_id: "reading".into(),
        };
        let pending = visitor_propose(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(request()),
        )
        .await
        .unwrap()
        .0;
        let retry = visitor_propose(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(request()),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(pending["id"], retry["id"]);
        assert_eq!(pending["status"], "pending");
        let p = storage(&s).unwrap().chart_tag_pool();
        assert!(
            !read_catalog(p)
                .await
                .unwrap()
                .tags
                .iter()
                .any(|t| t.name == "匿名测试新标签")
        );
        assert!(tallies(p, "", None).await.unwrap().is_empty());
        let action = |status: &str| AdminAction {
            action: status.into(),
            id: pending["id"].as_str().unwrap().into(),
            target_id: None,
            description: Some("测试定义".into()),
            weights: None,
        };
        assert!(
            admin_action(
                State(s.clone()),
                Extension(cfg.clone()),
                headers.clone(),
                Json(action("approve"))
            )
            .await
            .is_err()
        );
        let _ = admin_action(
            State(s.clone()),
            Extension(cfg.clone()),
            admin,
            Json(action("approve")),
        )
        .await
        .unwrap();
        let uid = visitor_uid(&cfg, &headers).unwrap();
        let rows = tallies(p, &uid, None).await.unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].mine, 1);
    }
    #[tokio::test]
    async fn visitor_scope_cannot_impersonate_accounts_or_access_admin_apis() {
        let (s, cfg, admin) = fixture().await;
        let mut settings = (*cfg).clone();
        settings.session.jwt_secret = "visitor-local-test-secret".into();
        let cfg = Arc::new(settings);
        assert!(visitor_uid(&cfg, &admin).is_err());
        let result = visitor_session(Extension(cfg.clone()), HeaderMap::new())
            .await
            .unwrap()
            .0;
        let token = result["token"].as_str().unwrap();
        let mut headers = HeaderMap::new();
        headers.insert("X-Chart-Tag-Visitor", token.parse().unwrap());
        assert!(
            admin_get(State(s), Extension(cfg.clone()), headers.clone())
                .await
                .is_err()
        );
        let mut normal = jsonwebtoken::Validation::new(jsonwebtoken::Algorithm::HS256);
        normal.set_issuer(&[cfg.session.jwt_issuer.as_str()]);
        normal.set_audience(&[cfg.session.jwt_audience.as_str()]);
        assert!(
            jsonwebtoken::decode::<VisitorClaims>(
                token,
                &jsonwebtoken::DecodingKey::from_secret(cfg.session.jwt_secret.as_bytes()),
                &normal
            )
            .is_err()
        );
        let mut corrupt = token.as_bytes().to_vec();
        corrupt[5] = if corrupt[5] == b'A' { b'B' } else { b'A' };
        headers.insert(
            "X-Chart-Tag-Visitor",
            String::from_utf8(corrupt).unwrap().parse().unwrap(),
        );
        assert!(visitor_uid(&cfg, &headers).is_err());
        let expired = VisitorClaims {
            sub: uuid::Uuid::new_v4().to_string(),
            exp: 1,
            iss: "psq-chart-tags".into(),
            aud: "chart-tag-visitor-v1".into(),
        };
        let token = jsonwebtoken::encode(
            &jsonwebtoken::Header::default(),
            &expired,
            &jsonwebtoken::EncodingKey::from_secret(cfg.session.jwt_secret.as_bytes()),
        )
        .unwrap();
        headers.insert("X-Chart-Tag-Visitor", token.parse().unwrap());
        assert!(visitor_uid(&cfg, &headers).is_err());
    }
    #[tokio::test]
    async fn manager_votes_are_idempotent_and_preserve_community_votes() {
        let (s, cfg, headers) = fixture().await;
        cast(&s, "community-player", "speed", 1).await;
        let request = |value| VoteRequest {
            song_id: "s".into(),
            difficulty: "in".into(),
            tag_id: "speed".into(),
            value,
        };
        let first = admin_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(request(1)),
        )
        .await
        .unwrap()
        .0;
        let retry = admin_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(request(1)),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(first["dataVersion"], retry["dataVersion"]);
        assert_eq!(retry["items"][0]["agree"], 2);
        assert_eq!(retry["items"][0]["mine"], 1);
        let changed = admin_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(request(-1)),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(changed["items"][0]["agree"], 1);
        assert_eq!(changed["items"][0]["disagree"], 1);
        let removed = admin_vote(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(request(0)),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(removed["items"][0]["agree"], 1);
        assert_eq!(removed["items"][0]["mine"], 0);
        let read = admin_chart(
            State(s.clone()),
            Extension(cfg),
            headers,
            Query(ChartQuery {
                song_id: "s".into(),
                difficulty: Some("in".into()),
            }),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(read["items"][0]["agree"], 1);
        let stored: Vec<String> =
            sqlx::query_scalar("SELECT DISTINCT user_hash FROM chart_tag_votes")
                .fetch_all(storage(&s).unwrap().chart_tag_pool())
                .await
                .unwrap();
        assert_eq!(stored, vec!["community-player"]);
    }
    #[tokio::test]
    async fn manager_chart_access_requires_admin_and_valid_chart() {
        let (s, cfg, headers) = fixture().await;
        let request = || VoteRequest {
            song_id: "s".into(),
            difficulty: "IN".into(),
            tag_id: "speed".into(),
            value: 1,
        };
        assert!(
            admin_vote(
                State(s.clone()),
                Extension(cfg.clone()),
                HeaderMap::new(),
                Json(request())
            )
            .await
            .is_err()
        );
        assert!(
            admin_chart(
                State(s.clone()),
                Extension(cfg.clone()),
                HeaderMap::new(),
                Query(ChartQuery {
                    song_id: "s".into(),
                    difficulty: None
                })
            )
            .await
            .is_err()
        );
        let mut invalid = request();
        invalid.difficulty = "AT".into();
        assert!(
            admin_vote(
                State(s.clone()),
                Extension(cfg.clone()),
                headers.clone(),
                Json(invalid)
            )
            .await
            .is_err()
        );
        let uid = admin_voter(&cfg, &headers).unwrap();
        assert!(uid.starts_with("chart-tag-admin:"));
        assert!(!uid.contains("chart-tags-local-test"));
        let result = admin_vote(State(s.clone()), Extension(cfg), headers, Json(request()))
            .await
            .unwrap()
            .0;
        assert_eq!(result["items"][0]["agree"], 1);
        assert_eq!(result["items"][0]["mine"], 1);
    }
    #[tokio::test]
    async fn votes_are_idempotent_reversible_and_account_bound() {
        let (s, _, _) = fixture().await;
        assert!(
            vote(
                State(s.clone()),
                Extension(BearerAuthState::Absent),
                Json(VoteRequest {
                    song_id: "s".into(),
                    difficulty: "IN".into(),
                    tag_id: "speed".into(),
                    value: 1
                })
            )
            .await
            .is_err()
        );
        let a = cast(&s, "u", "speed", 1).await;
        let b = cast(&s, "u", "speed", 1).await;
        assert_eq!(a["dataVersion"], b["dataVersion"]);
        assert_eq!(b["items"][0]["agree"], 1);
        assert_eq!(b["items"][0]["mine"], 1);
        let b = cast(&s, "u", "speed", -1).await;
        assert_eq!(b["items"][0]["agree"], 0);
        assert_eq!(b["items"][0]["disagree"], 1);
        assert_eq!(b["items"][0]["mine"], -1);
        assert_eq!(
            cast(&s, "u", "speed", 0).await["items"]
                .as_array()
                .unwrap()
                .len(),
            0
        );
        let (_, _) = tokio::join!(cast(&s, "u", "speed", 1), cast(&s, "u", "speed", 1));
        assert_eq!(
            tallies(storage(&s).unwrap().chart_tag_pool(), "other", None)
                .await
                .unwrap()[0]
                .mine,
            0
        );
        assert_eq!(
            tallies(storage(&s).unwrap().chart_tag_pool(), "u", None)
                .await
                .unwrap()[0]
                .agree,
            1
        );
    }
    #[tokio::test]
    async fn proposal_approval_and_merge_preserve_latest_ballot() {
        let (s, cfg, headers) = fixture().await;
        let p = propose(
            State(s.clone()),
            Extension(bearer("u")),
            Json(ProposalRequest {
                song_id: "s".into(),
                difficulty: "IN".into(),
                name: "测试标签".into(),
                dimension_id: "reading".into(),
            }),
        )
        .await
        .unwrap()
        .0;
        assert!(
            tallies(storage(&s).unwrap().chart_tag_pool(), "u", None)
                .await
                .unwrap()
                .is_empty()
        );
        let id = p["id"].as_str().unwrap();
        let approve = || AdminAction {
            action: "approve".into(),
            id: id.into(),
            target_id: None,
            description: Some("测试定义".into()),
            weights: None,
        };
        let _ = admin_action(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(approve()),
        )
        .await
        .unwrap();
        let _ = admin_action(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(approve()),
        )
        .await
        .unwrap();
        let rows = tallies(storage(&s).unwrap().chart_tag_pool(), "u", None)
            .await
            .unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].agree, 1);
        cast(&s, "u", "speed", 1).await;
        cast(&s, "u", "lines", -1).await;
        let _ = admin_action(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(AdminAction {
                action: "merge".into(),
                id: "speed".into(),
                target_id: Some("lines".into()),
                description: None,
                weights: None,
            }),
        )
        .await
        .unwrap();
        let rows = tallies(storage(&s).unwrap().chart_tag_pool(), "u", None)
            .await
            .unwrap();
        assert!(!rows.iter().any(|r| r.tag_id == "speed"));
        assert_eq!(rows.iter().find(|r| r.tag_id == "lines").unwrap().mine, -1);
        assert!(
            admin_get(State(s), Extension(cfg), HeaderMap::new())
                .await
                .is_err()
        );
    }
    #[test]
    fn missing_and_sparse_axes_are_not_zero_or_weaknesses() {
        let c = defaults();
        let s = vec![Sample { constant: 18.0,
            song_id: "a".into(),
            song_name: "A".into(),
            difficulty: "IN".into(),
            rks: 15.0,
        }];
        let ts = vec![Tally {
            song_id: "a".into(),
            difficulty: "IN".into(),
            tag_id: "speed".into(),
            agree: 1,
            disagree: 0,
            mine: 0,
        }];
        let r = compute(&c, &ts, &s, &[], 18.2);
        assert_eq!(r.axes[0].score, Some(15.0));
        assert!(r.axes[0].preliminary);
        assert_eq!(r.axes[1].score, None);
        assert!(r.weaknesses.is_empty());
        assert_eq!(r.axis_max, 19.0);
    }
    #[test]
    fn multiple_tags_accumulate_without_duplicating_the_same_tag() {
        let c = defaults();
        let s = vec![
            Sample { constant: 18.0,
                song_id: "a".into(),
                song_name: "A".into(),
                difficulty: "IN".into(),
                rks: 16.0,
            },
            Sample { constant: 18.0,
                song_id: "b".into(),
                song_name: "B".into(),
                difficulty: "IN".into(),
                rks: 14.0,
            },
        ];
        let t = |sid: &str, tag: &str, a, b| Tally {
            song_id: sid.into(),
            difficulty: "IN".into(),
            tag_id: tag.into(),
            agree: a,
            disagree: b,
            mine: 0,
        };
        let r = compute(
            &c,
            &[
                t("a", "speed", 3, 1),
                t("a", "lines", 1, 0),
                t("b", "speed", 1, 0),
            ],
            &s,
            &[],
            18.0,
        );
        assert!((r.axes[0].score.unwrap() - 15.0).abs()<1e-10);
        let r = compute(&c, &[t("a", "speed", 1, 1)], &s, &[], 18.0);
        assert_eq!(r.axes[0].score, None);
    }
    #[test]
    fn three_stamina_tags_and_one_finger_tag_produce_75_25_shares() {
        let mut c=defaults();
        let samples=vec![Sample { constant: 18.0, song_id:"a".into(),song_name:"A".into(),difficulty:"IN".into(),rks:16.0}];
        let tally=|tag:&str| Tally{song_id:"a".into(),difficulty:"IN".into(),tag_id:tag.into(),agree:3,disagree:0,mine:0};
        let mut votes=vec![tally("stream"),tally("burst"),tally("endurance"),tally("triple")];
        votes.push(tally("stream")); // A repeated DTO does not create another tag.
        let supporters: Vec<_> = votes.iter().flat_map(|vote| ["a","b","c"].map(|uid|
            (vote.song_id.clone(), vote.difficulty.clone(), vote.tag_id.clone(), uid.into()))).collect();
        let result=compute(&c,&votes,&samples,&supporters,19.0);
        assert_eq!(result.axes[1].representatives.len(), 1);
        assert!(result.axes[3].representatives.is_empty());
        assert!((result.axes[1].contributors[0].weight-0.45).abs()<1e-10);
        assert!((result.axes[3].contributors[0].weight-0.15).abs()<1e-10);
        assert_eq!(result.axes[1].score,Some(16.0));
        assert_eq!(result.axes[3].score,Some(16.0));
        for vote in &mut votes {vote.agree=3;vote.disagree=1;}
        let result=compute(&c,&votes,&samples,&[],19.0);
        assert_eq!(result.axes[1].contributors[0].weight,0.25);
        assert!((result.axes[3].contributors[0].weight-1.0/12.0).abs()<1e-10);
        c.tags.iter_mut().find(|t|t.id=="burst").unwrap().active=false;
        votes.iter_mut().for_each(|t|t.disagree=0);
        let result=compute(&c,&votes,&samples,&[],19.0);
        assert!((result.axes[1].contributors[0].weight-0.4).abs()<1e-10);
        assert!(result.tag_stats.iter().all(|t|t.id!="burst"));
    }
    #[test]
    fn representatives_check_both_shares_distinct_voters_and_primary_priority() {
        let mut catalog = defaults();
        let mut samples = Vec::new();
        let mut votes = Vec::new();
        let mut supporters = Vec::new();
        for (id, reading, stamina, aim, rks) in [
            ("minor", 0.30, 0.70, 0.0, 18.0), ("secondary", 0.45, 0.55, 0.0, 17.0),
            ("boundary", 0.30, 0.50, 0.20, 16.0), ("tie", 0.5, 0.5, 0.0, 15.0),
            ("solo", 1.0, 0.0, 0.0, 15.0), ("one-voter", 1.0, 0.0, 0.0, 19.0),
        ] {
            samples.push(Sample {song_id:id.into(), song_name:id.into(), difficulty:"IN".into(), constant:19.0, rks});
            for suffix in ["a","b"] {
                let mut tag = catalog.tags[0].clone();
                tag.id = format!("{id}-{suffix}");
                tag.weights = [("reading",reading),("stamina",stamina),("aim",aim)].into_iter()
                    .filter(|(_, weight)| *weight > 0.0).map(|(axis,w)| (axis.into(),w)).collect();
                let voters = if id == "one-voter" { &["u1"][..] } else { &["u1","u2"][..] };
                votes.push(Tally {song_id:id.into(), difficulty:"IN".into(), tag_id:tag.id.clone(),
                    agree:voters.len() as i64, disagree:0, mine:0});
                supporters.extend(voters.iter().map(|uid| (id.into(),"IN".into(),tag.id.clone(),(*uid).into())));
                catalog.tags.push(tag);
            }
        }
        let result = compute(&catalog, &votes, &samples, &supporters, 19.0);
        let reading = &result.axes[0];
        assert_eq!(reading.sample_count, 6);
        assert_eq!(reading.representatives.iter().map(|r| r.song_id.as_str()).collect::<Vec<_>>(),
            ["solo","tie","secondary"]);
        // With the first three slots removed, only the exact 30% / 60% boundary qualifies.
        samples.retain(|s| matches!(s.song_id.as_str(), "minor" | "boundary" | "one-voter"));
        let result = compute(&catalog, &votes, &samples, &supporters, 19.0);
        assert_eq!(result.axes[0].representatives.len(), 1);
        assert_eq!(result.axes[0].representatives[0].song_id, "boundary");
    }

    #[test]
    fn detail_tag_rankings_are_reliable_disjoint_and_not_dimension_names() {
        let c=defaults();
        let mut samples=vec![];let mut votes=vec![];let mut users=vec![];
        for (i,tag) in ["speed","lines","hidden","stream","jacks","burst"].iter().enumerate() {
            let constant = 12.0 + i as f64;
            let baseline = constant * 0.90;
            for j in 0..3 {
                let control = format!("control-{i}-{j}");
                samples.push(Sample { constant, song_id:control.clone(),song_name:control,difficulty:"IN".into(),rks:baseline });
                let id=format!("s{i}-{j}");
                samples.push(Sample { constant, song_id:id.clone(),song_name:id.clone(),difficulty:"IN".into(),rks:baseline+[0.6,0.4,0.2,-0.2,-0.4,-0.6][i]});
                votes.push(Tally{song_id:id.clone(),difficulty:"IN".into(),tag_id:(*tag).into(),agree:3,disagree:0,mine:0});
                for u in ["u1","u2","u3"] {users.push((id.clone(),"IN".into(),(*tag).into(),u.into()));}
            }
        }
        let result=compute(&c,&votes,&samples,&users,19.0);
        assert_eq!(result.strongest_tags,vec!["speed","lines","hidden"]);
        assert_eq!(result.weakest_tags,vec!["burst","jacks","stream"]);
        assert!(result.strongest_tags.iter().all(|id|!result.weakest_tags.contains(id)));
        assert_eq!(result.tag_stats.iter().find(|t|t.id=="speed").unwrap().name,"变速");
        let sparse=compute(&c,&votes,&samples,&[],19.0);
        assert!(sparse.strongest_tags.is_empty() && sparse.weakest_tags.is_empty());
        assert_eq!(sparse.tag_status, "insufficient_evidence");
        assert!(sparse.tag_stats.iter().all(|t|t.preliminary));

        for (delta, expected) in [(0.2, (3, 0)), (-0.2, (0, 3)), (0.001, (0, 0))] {
            for sample in &mut samples {
                if !sample.song_id.starts_with("control-") { sample.rks = sample.constant * 0.90 + delta; }
            }
            let same_direction = compute(&c,&votes,&samples,&users,19.0);
            assert_eq!((same_direction.strongest_tags.len(), same_direction.weakest_tags.len()), expected);
            assert_eq!(same_direction.tag_status, if expected == (0, 0) { "close" } else { "ready" });
        }
    }
    #[test]
    fn comprehensive_preserves_all_contributors_and_selects_three_qualified_representatives() {
        let c=defaults();
        let samples: Vec<_>=(0..7).map(|i|Sample { constant: 18.0, song_id:format!("s{i}"),song_name:format!("Song {i}"),difficulty:"IN".into(),rks:16.0-i as f64*0.2}).collect();
        let votes: Vec<_>=samples.iter().map(|s|Tally{song_id:s.song_id.clone(),difficulty:"IN".into(),tag_id:"speed".into(),agree:3,disagree:1,mine:0}).collect();
        let supporters: Vec<_> = votes.iter().flat_map(|vote| ["a","b","c"].map(|uid|
            (vote.song_id.clone(), vote.difficulty.clone(), vote.tag_id.clone(), uid.into()))).collect();
        let result=compute(&c,&votes,&samples,&supporters,19.0);
        let axis=&result.axes[0];
        assert_eq!(axis.sample_count,7);
        assert_eq!(axis.contributors.len(),7);
        assert_eq!(axis.representatives.len(),3);
        assert!(axis.contributors.iter().all(|c|(c.weight-1.0/3.0).abs()<1e-10));
        assert_eq!(axis.contributors[6].chart.song_id,"s6");
        assert!((axis.score.unwrap()-15.4).abs()<1e-10);
        let json=serde_json::to_value(axis).unwrap();
        assert_eq!(json["contributors"][6]["songId"],"s6");
        assert!((json["contributors"][0]["weight"].as_f64().unwrap()-1.0/3.0).abs()<1e-10);
    }
    #[test]
    fn full_pool_adds_tags_outside_best30_caps_five_and_keeps_sparse_rankings() {
        let c=defaults();
        let pool: Vec<_>=(0..12).map(|i|Sample{song_id:format!("s{i}"),song_name:format!("S{i}"),difficulty:"IN".into(),constant:18.0,rks:17.0-i as f64*0.1}).collect();
        let votes: Vec<_>=pool.iter().enumerate().map(|(i,s)|Tally{song_id:s.song_id.clone(),difficulty:"IN".into(),tag_id:if i<6 {"speed"} else {"stream"}.into(),agree:1,disagree:0,mine:0}).collect();
        let users: Vec<_>=votes.iter().map(|v|(v.song_id.clone(),v.difficulty.clone(),v.tag_id.clone(),"one-user".into())).collect();
        let r=compute_with_pool(&c,&votes,&[],&pool,&users,19.0);
        assert_eq!(r.covered_count,0);
        assert_eq!(r.tag_stats.len(),2);
        assert!(r.strongest_tags.is_empty() && r.weakest_tags.is_empty());
        assert_eq!(r.tag_status, "insufficient_evidence");
        assert_eq!(r.tag_sample_count,10);
        for tag in &r.tag_stats {assert_eq!(tag.sample_count,5);assert_eq!(tag.supporter_count,1);assert!(tag.preliminary);}
        assert!((r.tag_stats[0].score.unwrap()-16.8).abs()<1e-10);
        let mut duplicate=pool.clone();duplicate.extend(pool.clone());
        let r2=compute_with_pool(&c,&votes,&[],&duplicate,&users,19.0);
        assert_eq!(r2.tag_sample_count,10);
        assert_eq!(r2.tag_stats[0].sample_count,5);
    }
    #[test]
    fn tag_states_explain_missing_scores_labels_and_difficulty_controls() {
        let c=defaults();
        let mut pool=vec![Sample{song_id:"a".into(),song_name:"A".into(),difficulty:"IN".into(),constant:18.0,rks:16.0},Sample{song_id:"b".into(),song_name:"B".into(),difficulty:"IN".into(),constant:18.0,rks:16.0}];
        let vote=|id:&str,tag:&str|Tally{song_id:id.into(),difficulty:"IN".into(),tag_id:tag.into(),agree:1,disagree:0,mine:0};
        assert_eq!(compute(&c,&[],&[],&[],19.0).tag_status,"no_scores");
        assert_eq!(compute(&c,&[],&pool,&[],19.0).tag_status,"no_tags");
        let a=vote("a","speed");let b=vote("b","stream");
        let one=compute(&c,&[a.clone()],&pool,&[],19.0);
        assert_eq!(one.tag_status,"insufficient_evidence");
        assert_eq!(one.tag_stats[0].score,Some(16.0));
        assert!(!one.tag_stats[0].difficulty_matched);
        assert_eq!(one.tag_stats[0].ranking_score,0.0);
        pool[0].rks+=0.001;
        let unmatched=compute(&c,&[a,b],&pool,&[],19.0);
        assert_eq!(unmatched.tag_status,"insufficient_evidence");
        assert!(unmatched.strongest_tags.is_empty() && unmatched.weakest_tags.is_empty());
        assert!(unmatched.tag_stats.iter().all(|tag| !tag.difficulty_matched));
    }
    #[test]
    fn difficulty_adjustment_does_not_penalize_easy_perfect_charts() {
        let c=defaults();let mut pool=vec![];let mut votes=vec![];let mut users=vec![];
        for (tag,constant,ratio) in [("speed",15.0,1.0),("stream",17.0,0.97)] {
            for i in 0..3 {
                let id=format!("{tag}{i}");
                pool.push(Sample{song_id:id.clone(),song_name:id.clone(),difficulty:"IN".into(),rks:constant*ratio,constant});
                votes.push(Tally{song_id:id.clone(),difficulty:"IN".into(),tag_id:tag.into(),agree:3,disagree:0,mine:0});
                for u in ["a","b","c"] {users.push((id.clone(),"IN".into(),tag.into(),u.into()));}
            }
            for i in 0..3 {let id=format!("control-{tag}{i}");pool.push(Sample{song_id:id.clone(),song_name:id,difficulty:"IN".into(),rks:constant*0.98,constant});}
        }
        let r=compute_with_pool(&c,&votes,&[],&pool,&users,19.0);
        assert_eq!(r.strongest_tags,vec!["speed"]);assert_eq!(r.weakest_tags,vec!["stream"]);
        assert!(r.tag_stats.iter().all(|t|t.difficulty_matched&&!t.preliminary));
        assert!(r.tag_stats[0].score.unwrap()<r.tag_stats[1].score.unwrap());
        assert!((confidence(&votes[0])-0.6).abs()<1e-10);
        votes[0].agree=1;assert!((confidence(&votes[0])-1.0/3.0).abs()<1e-10);
    }
    #[tokio::test]
    async fn full_save_uses_current_constants_and_keeps_low_grades() {
        use crate::save_contract::{Difficulty,DifficultyRecord};
        let (s,_,_)=fixture().await;let catalog=s.song_catalog.snapshot();let constants=s.chart_constants.snapshot();
        let (id,c)=constants.iter().find(|(id,c)|c.in_level.is_some()&&catalog.by_id.contains_key(*id)).unwrap();
        let record=DifficultyRecord{difficulty:Difficulty::IN,score:500000,accuracy:65.0,is_full_combo:false,chart_constant:Some(1.0),push_acc:None,push_acc_hint:None};
        let records=HashMap::from([(id.clone(),vec![record.clone(),record]),("unknown-song".into(),vec![])]);
        let pool=full_save_samples(&records,&constants,&catalog);
        assert_eq!(pool.len(),1);assert_eq!(pool[0].rks,0.0);assert_eq!(pool[0].constant,f64::from(c.in_level.unwrap()));
    }
    #[tokio::test]
    async fn schema_initialization_preserves_votes_and_catalog() {
        let p = SqlitePool::connect("sqlite::memory:").await.unwrap();
        init(&p).await.unwrap();
        sqlx::query("INSERT INTO chart_tag_votes VALUES('u','s','IN','speed',1,1)")
            .execute(&p)
            .await
            .unwrap();
        init(&p).await.unwrap();
        assert_eq!(tallies(&p, "u", None).await.unwrap()[0].mine, 1);
        let mut c = read_catalog(&p).await.unwrap();
        c.dimensions.pop();
        c.dimensions.pop();
        c.tags.retain(|t| {
            t.weights
                .keys()
                .all(|id| c.dimensions.iter().any(|d| &d.id == id))
        });
        assert!(validate_catalog(&mut c).is_ok());
        c.dimensions.pop();
        assert!(validate_catalog(&mut c).is_err());
    }
    #[tokio::test]
    async fn official_best30_selection_deduplicates_overlap_and_ignores_unknown_songs() {
        use crate::save_contract::{Difficulty, DifficultyRecord};
        let (s, _, _) = fixture().await;
        let make = || DifficultyRecord {
            difficulty: Difficulty::IN,
            score: 1_000_000,
            accuracy: 100.0,
            is_full_combo: true,
            chart_constant: None,
            push_acc: None,
            push_acc_hint: None,
        };
        let records = HashMap::from([("s".into(), vec![make()]), ("unknown".into(), vec![make()])]);
        let constants = s.chart_constants.snapshot();
        let ranked = crate::features::rks::engine::calculate_player_rks(&records, &constants);
        assert_eq!(ranked.b30_charts.len(), 2); // Same AP appears in both P3 and B27.
        let mut ranked = ranked.b30_charts;
        ranked.push(crate::features::rks::engine::ChartRankingScore {
            song_id: "unknown".into(),
            difficulty: Difficulty::IN,
            rks: 20.0,
        });
        let samples = select_samples(&ranked, &s.song_catalog.snapshot());
        assert_eq!(samples.len(), 1);
        assert_eq!(samples[0].rks, 16.0);
    }
    #[test]
    fn confidence_mapping_reliability_and_eight_dimensions() {
        let mut c = defaults();
        c.tags
            .iter_mut()
            .find(|t| t.id == "speed")
            .unwrap()
            .weights
            .insert("stamina".into(), 0.25);
        for i in 5..8 {
            c.dimensions.push(Dimension {
                id: format!("d{i}"),
                name: format!("能力{i}"),
            });
        }
        validate_catalog(&mut c).unwrap();
        let samples: Vec<_> = (0..3)
            .map(|i| Sample { constant: 18.0,
                song_id: format!("s{i}"),
                song_name: format!("S{i}"),
                difficulty: "IN".into(),
                rks: 14.0 + i as f64,
            })
            .collect();
        let mut ts = vec![];
        let mut supporters = vec![];
        for i in 0..3 {
            for (tag, a, b) in [("speed", 3, 1), ("endurance", 3, 0)] {
                ts.push(Tally {
                    song_id: format!("s{i}"),
                    difficulty: "IN".into(),
                    tag_id: tag.into(),
                    agree: a,
                    disagree: b,
                    mine: 0,
                });
                for uid in ["u1", "u2", "u3"] {
                    supporters.push((format!("s{i}"), "IN".into(), tag.into(), uid.into()));
                }
            }
        }
        // Give the highest-RKS chart less confidence: (14*.5+15*.5+16*.2)/1.2.
        ts.iter_mut()
            .find(|t| t.song_id == "s2" && t.tag_id == "speed")
            .unwrap()
            .disagree = 2;
        let r = compute(&c, &ts, &samples, &supporters, 18.2);
        assert_eq!(r.axes.len(), 8);
        assert!((r.axes[0].score.unwrap() - (14.0/3.0+15.0/3.0+16.0/7.0)/(2.0/3.0+1.0/7.0)).abs() < 1e-9);
        assert_eq!(r.axes[0].sample_count, 3);
        assert_eq!(r.axes[0].supporter_count, 3);
        assert!(!r.axes[0].preliminary);
        assert_eq!(r.strengths, vec!["stamina"]);
        assert_eq!(r.weaknesses, vec!["reading"]);
        assert!(r.axes[5].score.is_none());
        assert_eq!(r.covered_count, 3);
        let r = compute(
            &c,
            &ts,
            &samples,
            &supporters
                .into_iter()
                .filter(|r| r.3 != "u3")
                .collect::<Vec<_>>(),
            18.2,
        );
        assert!(r.axes[0].preliminary);
        assert!(r.weaknesses.is_empty());
    }
    #[tokio::test]
    async fn catalog_revision_changes_and_votes_survive_reopening_sqlite() {
        let path = std::env::temp_dir().join(format!("psq-chart-tags-{}.db", uuid::Uuid::new_v4()));
        let options = sqlx::sqlite::SqliteConnectOptions::new()
            .filename(&path)
            .create_if_missing(true);
        let p = SqlitePool::connect_with(options.clone()).await.unwrap();
        init(&p).await.unwrap();
        sqlx::query("INSERT INTO chart_tag_votes VALUES('u','s','IN','speed',1,1)")
            .execute(&p)
            .await
            .unwrap();
        p.close().await;
        let p = SqlitePool::connect_with(options).await.unwrap();
        init(&p).await.unwrap();
        assert_eq!(tallies(&p, "u", None).await.unwrap()[0].mine, 1);
        p.close().await;
        std::fs::remove_file(path).unwrap();
        let (s, cfg, headers) = fixture().await;
        let mut c = read_catalog(storage(&s).unwrap().chart_tag_pool())
            .await
            .unwrap();
        c.dimensions[0].name = "新读谱".into();
        let saved = admin_save(
            State(s.clone()),
            Extension(cfg.clone()),
            headers.clone(),
            Json(c.clone()),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(saved.version, c.version + 1);
        assert!(saved.data_version > c.data_version);
        assert!(
            admin_save(State(s), Extension(cfg), headers, Json(c))
                .await
                .is_err()
        );
    }
}
