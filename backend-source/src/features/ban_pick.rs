use crate::{
    AppError,
    features::{auth::bearer::BearerAuthState, song::models::SongCatalog},
    state::AppState,
};
use axum::{
    Extension, Json, Router,
    extract::{Path, Query, State},
    routing::{get, post},
};
use chrono::Utc;
use once_cell::sync::Lazy;
use rand::{Rng, seq::SliceRandom};
use ring::pbkdf2;
#[cfg(test)]
mod tests;
use serde::{Deserialize, Serialize};
use sqlx::{Row as _, SqlitePool};
use std::{
    collections::{HashMap, HashSet},
    num::NonZeroU32,
};

const LEVELS: [&str; 4] = ["EZ", "HD", "IN", "AT"];
static RELEASES: Lazy<HashMap<String, [String; 4]>> = Lazy::new(|| {
    let mut reader = csv::Reader::from_reader(
        include_bytes!("../../resources/song_release_versions.csv").as_slice(),
    );
    reader
        .records()
        .map(|row| {
            let row = row.expect("invalid release metadata");
            (
                row[0].to_owned(),
                std::array::from_fn(|i| {
                    row.get(i + 2)
                        .filter(|v| !v.is_empty())
                        .unwrap_or(&row[1])
                        .to_owned()
                }),
            )
        })
        .collect()
});

#[derive(Deserialize, Serialize, Clone)]
#[serde(rename_all = "camelCase")]
struct Rules {
    players: usize,
    bans: usize,
    picks: usize,
    pick_first: bool,
    confirm: bool,
    levels: Vec<String>,
    min_constant: f32,
    max_constant: f32,
    min_version: Option<String>,
    max_version: Option<String>,
    sample: Option<usize>,
    random_count: usize,
    random_levels: Vec<String>,
}

#[derive(Deserialize, Serialize)]
struct Chart {
    id: String,
    name: String,
    level: String,
    constant: f32,
    version: Option<String>,
}

#[derive(Serialize, Deserialize, PartialEq, Debug)]
struct Move {
    seat: usize,
    kind: String,
    slot: usize,
}

#[derive(Serialize, Deserialize)]
struct Progress {
    rules: Rules,
    moves: Vec<Move>,
    confirmed: Vec<usize>,
}

fn invalid(s: &str) -> AppError {
    AppError::Validation(s.into())
}
fn version(v: &str) -> Option<[u32; 3]> {
    let parts: Vec<u32> = v
        .split('.')
        .map(str::parse)
        .collect::<Result<_, _>>()
        .ok()?;
    parts.try_into().ok()
}
impl Rules {
    fn validate(&self) -> Result<(), AppError> {
        if !(2..=8).contains(&self.players)
            || self.bans > 32
            || self.picks > 32
            || self.bans + self.picks == 0
            || self.random_count > 32
        {
            return Err(invalid(
                "人数须为 2–8，每人禁选及随机补曲数须为 0–32，禁选数不能同时为零",
            ));
        }
        if self.levels.is_empty()
            || self.levels.iter().any(|v| !LEVELS.contains(&v.as_str()))
            || self.random_count > 0
                && (self.random_levels.is_empty()
                    || self.random_levels.iter().any(|v| !self.levels.contains(v)))
        {
            return Err(invalid("请选择有效的谱面难度和随机范围"));
        }
        if !(0.0..=100.0).contains(&self.min_constant)
            || !(self.min_constant..=100.0).contains(&self.max_constant)
        {
            return Err(invalid("定数范围无效"));
        }
        for v in [&self.min_version, &self.max_version].into_iter().flatten() {
            if version(v).is_none() {
                return Err(invalid("版本格式无效"));
            }
        }
        if let (Some(a), Some(b)) = (&self.min_version, &self.max_version) {
            if version(a) > version(b) {
                return Err(invalid("起始版本晚于结束版本"));
            }
        }
        Ok(())
    }
    fn build_pool(&self, catalog: &SongCatalog) -> Result<Vec<Chart>, AppError> {
        self.validate()?;
        let mut charts = vec![];
        let low = self.min_version.as_deref().and_then(version);
        let high = self.max_version.as_deref().and_then(version);
        for song in catalog.by_id.values() {
            let c = &song.chart_constants;
            for (i, constant) in [c.ez, c.hd, c.in_level, c.at].into_iter().enumerate() {
                let Some(constant) = constant else { continue };
                let level = LEVELS[i];
                let release = RELEASES.get(&song.id).map(|r| &r[i]);
                let v = release.and_then(|s| version(s));
                if constant <= 0.0
                    || !(self.min_constant..=self.max_constant).contains(&constant)
                    || !self.levels.iter().any(|s| s == level)
                    || low.is_some_and(|l| v.is_none_or(|n| n < l))
                    || high.is_some_and(|h| v.is_none_or(|n| n > h))
                {
                    continue;
                }
                charts.push(Chart {
                    id: song.id.clone(),
                    name: song.name.clone(),
                    level: level.into(),
                    constant,
                    version: release.cloned(),
                });
            }
        }
        let size = self.sample.unwrap_or(charts.len());
        if size > charts.len() || size < self.players * (self.bans + self.picks) + self.random_count
        {
            return Err(invalid("候选谱面不足，或抽池数量超出曲目范围"));
        }
        let mut rng = rand::thread_rng();
        if self.sample.is_some() {
            charts.shuffle(&mut rng);
        }
        // Reserve enough eligible charts when sampling a restricted random tier.
        let (mut eligible, others): (Vec<_>, _) = charts
            .into_iter()
            .partition(|c| self.random_levels.contains(&c.level));
        if eligible.len() < self.random_count {
            return Err(invalid("随机补曲范围内的谱面不足"));
        }
        let mut rest = eligible.split_off(self.random_count);
        rest.extend(others);
        if self.sample.is_some() {
            rest.shuffle(&mut rng);
        }
        eligible.extend(rest.into_iter().take(size - self.random_count));
        eligible.sort_by(|a, b| {
            a.name
                .cmp(&b.name)
                .then(a.id.cmp(&b.id))
                .then(a.constant.total_cmp(&b.constant))
        });
        Ok(eligible)
    }
}

impl Progress {
    fn phase(&self, members: usize, now: i64, start: i64, end: i64) -> &'static str {
        let r = &self.rules;
        let stages = if r.pick_first {
            [("pick", r.picks), ("ban", r.bans)]
        } else {
            [("ban", r.bans), ("pick", r.picks)]
        };
        let stage = stages
            .into_iter()
            .find(|(k, n)| self.moves.iter().filter(|m| m.kind == *k).count() < n * r.players)
            .map(|(k, _)| k)
            .unwrap_or(if r.confirm && self.confirmed.len() < r.players {
                "confirm"
            } else {
                "done"
            });
        if stage == "done" {
            return stage;
        }
        if now >= end {
            return "expired";
        }
        if now < start || members < r.players {
            return "waiting";
        }
        stage
    }
    fn submit(
        &mut self,
        charts: &[Chart],
        seat: usize,
        phase: &str,
        input: &Action,
    ) -> Result<(), AppError> {
        if phase != input.kind {
            return Err(invalid("阶段已变化，请刷新后重试"));
        }
        if phase == "confirm" && !self.confirmed.contains(&seat) {
            self.confirmed.push(seat);
            return Ok(());
        }
        if !matches!(phase, "ban" | "pick") {
            return Err(invalid("当前无法提交"));
        }
        let quota = if phase == "ban" {
            self.rules.bans
        } else {
            self.rules.picks
        };
        if self
            .moves
            .iter()
            .filter(|m| m.seat == seat && m.kind == phase)
            .count()
            >= quota
        {
            return Err(invalid("本阶段配额已用完"));
        }
        let slot = input
            .slot
            .filter(|&s| s < charts.len())
            .ok_or_else(|| invalid("谱面不在候选池中"))?;
        let mut used: HashSet<_> = self.moves.iter().map(|m| m.slot).collect();
        if !used.insert(slot) {
            return Err(invalid("谱面已被禁用或选择"));
        }
        let mut random: Vec<_> = charts
            .iter()
            .enumerate()
            .filter(|(i, c)| !used.contains(i) && self.rules.random_levels.contains(&c.level))
            .map(|(i, _)| i)
            .collect();
        if random.len() < self.rules.random_count {
            return Err(invalid("该谱面须留给随机补曲"));
        }
        self.moves.push(Move {
            seat,
            kind: phase.into(),
            slot,
        });
        if self.moves.len() == self.rules.players * (self.rules.bans + self.rules.picks) {
            random.shuffle(&mut rand::thread_rng());
            self.moves.extend(
                random
                    .into_iter()
                    .take(self.rules.random_count)
                    .map(|slot| Move {
                        seat: 0,
                        kind: "random".into(),
                        slot,
                    }),
            );
        }
        Ok(())
    }
}

#[derive(Deserialize)]
struct Create {
    #[serde(rename = "requestId")]
    request_id: String,
    rules: Rules,
    starts: i64,
    ends: i64,
    #[serde(default)]
    password: String,
}
#[derive(Deserialize)]
struct Join {
    #[serde(default)]
    password: String,
    #[serde(default)]
    nickname: String,
}
#[derive(Deserialize)]
struct Action {
    revision: i64,
    kind: String,
    slot: Option<usize>,
}
#[derive(Deserialize)]
struct Poll {
    #[serde(default)]
    full: bool,
}
struct Row {
    code: String,
    host: String,
    members: String,
    password_salt: Vec<u8>,
    password_hash: Vec<u8>,
    starts: i64,
    ends: i64,
    charts: String,
    progress: String,
    revision: i64,
}

#[derive(Deserialize, Serialize)]
struct Player {
    user: String,
    nickname: String,
}

#[derive(Deserialize, Serialize)]
struct RoomRoster {
    players: Vec<Player>,
}

#[derive(Deserialize)]
#[serde(untagged)]
enum StoredRoster {
    StaffRoom(RoomRoster),
    Legacy(Vec<String>),
}

fn nickname(raw: &str, seat: usize) -> Result<String, AppError> {
    let name = raw.trim();
    if name.chars().count() > 24 || name.chars().any(char::is_control) {
        return Err(invalid("选手昵称最多 24 个字符，且不能包含控制字符"));
    }
    Ok(if name.is_empty() {
        format!("选手 {seat}")
    } else {
        name.to_owned()
    })
}

fn player_seat(players: &[Player], uid: &str) -> Option<usize> {
    players.iter().position(|p| p.user == uid).map(|i| i + 1)
}

fn pack<T: Serialize>(v: &T) -> Result<String, AppError> {
    serde_json::to_string(v).map_err(|_| AppError::Internal("房间数据写入失败".into()))
}
fn unpack<T: serde::de::DeserializeOwned>(v: &str) -> Result<T, AppError> {
    serde_json::from_str(v).map_err(|_| AppError::Internal("房间数据读取失败".into()))
}
fn db(e: sqlx::Error) -> AppError {
    tracing::error!(%e,"BP storage");
    AppError::Internal("房间存储暂不可用".into())
}
fn storage(s: &AppState) -> Result<&SqlitePool, AppError> {
    s.stats_storage
        .as_ref()
        .map(|s| &s.pool)
        .ok_or_else(|| AppError::Internal("房间存储暂不可用".into()))
}
fn user(b: &BearerAuthState) -> Result<&str, AppError> {
    match b {
        BearerAuthState::Valid(b) => Ok(&b.claims.sub),
        _ => Err(AppError::Auth("请先登录".into())),
    }
}
fn now() -> i64 {
    Utc::now().timestamp_millis()
}
async fn read(pool: &SqlitePool, code: &str, full: bool) -> Result<Row, AppError> {
    if code.len() != 6 || !code.bytes().all(|c| c.is_ascii_digit()) {
        return Err(invalid("请输入六位加入码"));
    }
    let query = if full {
        "SELECT * FROM bp_rooms WHERE code=?"
    } else {
        "SELECT code,host,members,password_salt,password_hash,starts,ends,'' AS charts,progress,revision FROM bp_rooms WHERE code=?"
    };
    sqlx::query(query)
        .bind(code)
        .try_map(|r: sqlx::sqlite::SqliteRow| {
            Ok(Row {
                code: r.try_get("code")?,
                host: r.try_get("host")?,
                members: r.try_get("members")?,
                starts: r.try_get("starts")?,
                ends: r.try_get("ends")?,
                password_salt: r.try_get("password_salt")?,
                password_hash: r.try_get("password_hash")?,
                progress: r.try_get("progress")?,
                charts: r.try_get("charts")?,
                revision: r.try_get("revision")?,
            })
        })
        .fetch_optional(pool)
        .await
        .map_err(db)?
        .ok_or_else(|| AppError::NotFound("房间不存在".into()))
}
impl Row {
    fn view(&self, uid: &str) -> Result<Json<serde_json::Value>, AppError> {
        let p: Progress = unpack(&self.progress)?;
        let (seat, names, host_role, phase) = match unpack::<StoredRoster>(&self.members)? {
            StoredRoster::StaffRoom(roster) => {
                let seat = if uid == self.host {
                    Some(0)
                } else {
                    player_seat(&roster.players, uid)
                };
                let phase = p.phase(roster.players.len(), now(), self.starts, self.ends);
                let names = roster
                    .players
                    .into_iter()
                    .map(|p| p.nickname)
                    .collect::<Vec<_>>();
                (seat, names, Some("referee"), phase)
            }
            StoredRoster::Legacy(members) => {
                let seat = members.iter().position(|m| m == uid).map(|i| i + 1);
                let names = (1..=members.len()).map(|i| format!("选手 {i}")).collect();
                (seat, names, None, "archived")
            }
        };
        let seat = seat.ok_or_else(|| AppError::Forbidden("请先加入房间".into()))?;
        let charts: Option<Vec<Chart>> = if self.charts.is_empty() {
            None
        } else {
            Some(unpack(&self.charts)?)
        };
        Ok(Json(
            serde_json::json!({"code":self.code,"seat":seat,"members":names.len(),"playerNames":names,
            "hostRole":host_role,"starts":self.starts,"ends":self.ends,"revision":self.revision,
            "phase":phase,"rules":p.rules,"moves":p.moves,"confirmed":p.confirmed,"charts":charts}),
        ))
    }
}
type Reply = Result<Json<serde_json::Value>, AppError>;
pub fn router() -> Router<AppState> {
    Router::new()
        .route("/bp/rooms", post(create))
        .route("/bp/rooms/:code", get(status))
        .route("/bp/rooms/:code/join", post(join))
        .route("/bp/rooms/:code/action", post(action))
}

const ROUNDS: NonZeroU32 = NonZeroU32::new(100_000).unwrap();
async fn existing_create(
    pool: &SqlitePool,
    uid: &str,
    request: &str,
) -> Result<Option<String>, AppError> {
    sqlx::query_scalar("SELECT code FROM bp_rooms WHERE host=? AND request_id=?")
        .bind(uid)
        .bind(request)
        .fetch_optional(pool)
        .await
        .map_err(db)
}
async fn create(
    State(s): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Json(req): Json<Create>,
) -> Reply {
    let uid = user(&b)?;
    let pool = storage(&s)?;
    let request_id = uuid::Uuid::parse_str(&req.request_id)
        .map_err(|_| invalid("创建请求无效"))?
        .to_string();
    if let Some(code) = existing_create(pool, uid, &request_id).await? {
        return read(pool, &code, true).await?.view(uid);
    }
    if req.ends <= req.starts || req.ends <= now() || req.password.len() > 128 {
        return Err(invalid("请检查起止时间和密码长度"));
    }
    let charts = pack(&req.rules.build_pool(&s.song_catalog.snapshot())?)?;
    let salt = uuid::Uuid::new_v4().as_bytes().to_vec();
    let hash = if req.password.is_empty() {
        vec![]
    } else {
        let salt = salt.clone();
        tokio::task::spawn_blocking(move || {
            let mut out = vec![0; 32];
            pbkdf2::derive(
                pbkdf2::PBKDF2_HMAC_SHA256,
                ROUNDS,
                &salt,
                req.password.as_bytes(),
                &mut out,
            );
            out
        })
        .await
        .map_err(|_| AppError::Internal("密码处理失败".into()))?
    };
    let members = pack(&RoomRoster { players: vec![] })?;
    let progress = pack(&Progress {
        rules: req.rules,
        moves: vec![],
        confirmed: vec![],
    })?;
    sqlx::query("DELETE FROM bp_rooms WHERE ends < ?")
        .bind(now() - 7 * 86_400_000)
        .execute(pool)
        .await
        .map_err(db)?;
    for _ in 0..12 {
        let code = format!("{:06}", rand::thread_rng().gen_range(0..1_000_000));
        let inserted = sqlx::query(
            "INSERT OR IGNORE INTO bp_rooms
            (code, host, request_id, members, password_salt, password_hash, starts, ends, charts, progress)
            SELECT ?,?,?,?,?,?,?,?,?,? WHERE (SELECT COUNT(*) FROM bp_rooms WHERE host=? AND ends>?)<32"
        )
        .bind(&code).bind(uid).bind(&request_id).bind(&members).bind(&salt).bind(&hash)
        .bind(req.starts).bind(req.ends).bind(&charts).bind(&progress)
        .bind(uid).bind(now()).execute(pool).await.map_err(db)?;
        if inserted.rows_affected() == 1 {
            return read(pool, &code, true).await?.view(uid);
        }
        if let Some(code) = existing_create(pool, uid, &request_id).await? {
            return read(pool, &code, true).await?.view(uid);
        }
    }
    Err(invalid("暂时无法创建更多房间"))
}
async fn status(
    State(s): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Path(code): Path<String>,
    Query(q): Query<Poll>,
) -> Reply {
    let uid = user(&b)?;
    read(storage(&s)?, &code, q.full).await?.view(uid)
}
async fn join(
    State(s): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Path(code): Path<String>,
    Json(req): Json<Join>,
) -> Reply {
    let uid = user(&b)?;
    let pool = storage(&s)?;
    let row = read(pool, &code, true).await?;
    if uid == row.host {
        return Err(AppError::Forbidden("房间创建者不能以选手身份入座".into()));
    }
    let StoredRoster::StaffRoom(mut roster) = unpack(&row.members)? else {
        return Err(invalid("旧规则房间已归档"));
    };
    if player_seat(&roster.players, uid).is_some() {
        return row.view(uid);
    }
    let p: Progress = unpack(&row.progress)?;
    if row.ends <= now() || roster.players.len() >= p.rules.players {
        return Err(invalid("房间已满或已截止"));
    }
    let nickname = nickname(&req.nickname, roster.players.len() + 1)?;
    if roster
        .players
        .iter()
        .any(|player| player.nickname.eq_ignore_ascii_case(&nickname))
    {
        return Err(invalid("该昵称已被使用，请更换昵称"));
    }
    if !row.password_hash.is_empty() {
        if req.password.len() > 128 {
            return Err(invalid("房间密码错误"));
        }
        let ok = tokio::task::spawn_blocking(move || {
            pbkdf2::verify(
                pbkdf2::PBKDF2_HMAC_SHA256,
                ROUNDS,
                &row.password_salt,
                req.password.as_bytes(),
                &row.password_hash,
            )
            .is_ok()
        })
        .await
        .map_err(|_| AppError::Internal("密码处理失败".into()))?;
        if !ok {
            return Err(invalid("房间密码错误"));
        }
    }
    roster.players.push(Player {
        user: uid.to_owned(),
        nickname,
    });
    let result = sqlx::query(
        "UPDATE bp_rooms SET members=?,revision=revision+1 WHERE code=? AND revision=? AND ends>?",
    )
    .bind(pack(&roster)?)
    .bind(&code)
    .bind(row.revision)
    .bind(now())
    .execute(pool)
    .await
    .map_err(db)?;
    if result.rows_affected() == 0 {
        return Err(AppError::Conflict("房间已更新，请重新加入".into()));
    }
    read(pool, &code, true).await?.view(uid)
}
async fn action(
    State(s): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Path(code): Path<String>,
    Json(req): Json<Action>,
) -> Reply {
    let uid = user(&b)?;
    let pool = storage(&s)?;
    let row = read(pool, &code, true).await?;
    if uid == row.host {
        return Err(AppError::Forbidden("房间创建者不能提交选手操作".into()));
    }
    let StoredRoster::StaffRoom(roster) = unpack(&row.members)? else {
        return Err(invalid("旧规则房间已归档"));
    };
    let seat = player_seat(&roster.players, uid)
        .ok_or_else(|| AppError::Forbidden("请先加入房间".into()))?;
    let stale = || AppError::Conflict("房间已更新，请重新选择".into());
    if req.revision != row.revision {
        return Err(stale());
    }
    let mut p: Progress = unpack(&row.progress)?;
    let phase = p.phase(roster.players.len(), now(), row.starts, row.ends);
    p.submit(&unpack::<Vec<Chart>>(&row.charts)?, seat, phase, &req)?;
    let result = sqlx::query(
        "UPDATE bp_rooms SET progress=?,revision=revision+1 WHERE code=? AND revision=? AND ends>?",
    )
    .bind(pack(&p)?)
    .bind(&code)
    .bind(req.revision)
    .bind(now())
    .execute(pool)
    .await
    .map_err(db)?;
    if result.rows_affected() == 0 {
        return Err(stale());
    }
    read(pool, &code, false).await?.view(uid)
}
