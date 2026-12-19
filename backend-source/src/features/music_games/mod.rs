//! Server-authoritative letter / illustration games. Short-lived rooms live in this process.
use crate::{
    AppConfig, AppError,
    features::{
        auth::bearer::BearerAuthState,
        song::models::{SongCatalog, SongInfo},
    },
    state::AppState,
};
use axum::{
    Extension, Json, Router,
    extract::{Path, Query, State},
    http::header,
    response::IntoResponse,
    routing::{get, post},
};
use chrono::Utc;
use once_cell::sync::Lazy;
use rand::{Rng, seq::SliceRandom};
use serde::{Deserialize, Serialize};
use std::{
    collections::{HashMap, HashSet},
    io::Cursor,
    path::PathBuf,
    sync::Arc,
};
use tokio::sync::{Mutex, Semaphore};
use uuid::Uuid;

mod initials;

const MAX_ROOMS: usize = 512;
const MATCH_WAIT_MS: i64 = 300_000;
const LETTER_MS: i64 = 600_000;
const GUESS_MS: i64 = 270_000;
const ARTWORK_LOAD_MS: i64 = 90_000;
const TIP_MS: i64 = 20_000;
static ROOMS: Lazy<Mutex<HashMap<String, Room>>> = Lazy::new(|| Mutex::new(HashMap::new()));
static ART_WORKERS: Lazy<Arc<Semaphore>> = Lazy::new(|| Arc::new(Semaphore::new(2)));
static ART_SOURCES: Lazy<moka::future::Cache<String, axum::body::Bytes>> = Lazy::new(|| {
    moka::future::Cache::builder().max_capacity(32*1024*1024)
        .weigher(|_:&String,value:&axum::body::Bytes|value.len().min(u32::MAX as usize) as u32)
        .time_to_live(std::time::Duration::from_secs(600)).build()
});
static ART_CLUES: Lazy<moka::future::Cache<String, axum::body::Bytes>> = Lazy::new(|| {
    moka::future::Cache::builder().max_capacity(16 * 1024 * 1024)
        .weigher(|_: &String, value: &axum::body::Bytes| value.len().min(u32::MAX as usize) as u32)
        .time_to_live(std::time::Duration::from_secs(60)).build()
});

#[derive(Clone)]
struct Resources(PathBuf);
#[derive(Clone, Debug)]
struct Puzzle {
    song: Arc<SongInfo>,
    aliases: Vec<String>,
    artwork: Option<PathBuf>,
    solved_by: Option<String>,
    initials: Vec<Option<char>>,
}
#[derive(Clone, Debug)]
struct Player {
    id: String,
    name: String,
    avatar: Option<String>,
    score: u32,
    active: bool,
    last_action: i64,
    supports_rematch: bool,
}
#[derive(Debug)]
struct Room {
    id: String,
    code: Option<String>,
    max_players: usize,
    kind: String,
    mode: String,
    wait_for_artwork: bool,
    phase: String,
    host: String,
    players: Vec<Player>,
    puzzles: Vec<Puzzle>,
    opened: HashSet<String>,
    round: usize,
    started: i64,
    deadline: Option<i64>,
    expires: i64,
    stage: usize,
    crop: (f32, f32),
    reason: Option<String>,
    revision: u64,
    ready: HashSet<String>,
    artwork_ready: HashSet<String>,
    final_result: Option<ResultRecord>,
    scopes: Vec<String>,
    rematch_enabled: bool,
    match_number: u32,
    result_id: String,
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Create {
    kind: String,
    mode: String,
    #[serde(default = "default_count")]
    song_count: usize,
    #[serde(default = "default_players")]
    max_players: usize,
    #[serde(default)]
    wait_for_artwork: bool,
    #[serde(default)]
    scopes: Vec<String>,
    #[serde(default)]
    rematch_enabled: bool,
}
#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase")]
struct Join {
    #[serde(default)]
    wait_for_artwork: bool,
    #[serde(default)]
    rematch_enabled: bool,
}
fn default_count() -> usize {
    10
}
fn default_players() -> usize {
    8
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct BoardQuery {
    kind: String,
    board: String,
    #[serde(default = "default_count")]
    song_count: usize,
}
async fn leaderboard(
    State(state): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Query(q): Query<BoardQuery>,
) -> Result<Json<serde_json::Value>, AppError> {
    let uid = user(&b)?;
    let storage = state
        .stats_storage
        .as_ref()
        .ok_or_else(|| AppError::Validation("排行榜暂不可用".into()))?;
    Ok(Json(
        storage
            .music_game_leaderboard(uid, &q.kind, &q.board, q.song_count)
            .await?,
    ))
}
#[derive(Clone, Debug)]
struct ResultRecord {
    id: String,
    kind: String,
    mode: String,
    user: String,
    count: usize,
    elapsed: i64,
}
fn result_record(room: &Room, _time: i64) -> Option<ResultRecord> {
    room.final_result.clone()
}
fn compute_result(room: &Room, time: i64) -> Option<ResultRecord> {
    if room.phase != "finished"
        || (room.kind == "guess" && !room.scopes.is_empty())
        || !matches!(
            room.reason.as_deref(),
            Some("all_solved" | "all_revealed" | "correct" | "timeout")
        )
    {
        return None;
    }
    let winner = if room.mode == "single" {
        if !room
            .puzzles
            .iter()
            .all(|p| p.solved_by.as_deref() == Some(room.host.as_str()))
        {
            return None;
        }
        &room.players[0]
    } else {
        let score = room
            .players
            .iter()
            .filter(|p| p.active)
            .map(|p| p.score)
            .max()?;
        if score == 0
            || room
                .players
                .iter()
                .filter(|p| p.active && p.score == score)
                .count()
                != 1
        {
            return None;
        }
        room.players.iter().find(|p| p.active && p.score == score)?
    };
    Some(ResultRecord {
        id: room.result_id.clone(),
        kind: room.kind.clone(),
        mode: room.mode.clone(),
        user: winner.id.clone(),
        count: room.puzzles.len(),
        elapsed: (room.expires - 900_000 - room.started)
            .max(0)
            .min((time - room.started).max(0)),
    })
}
async fn persist(state: &AppState, record: Option<ResultRecord>) -> Result<(), AppError> {
    if let (Some(storage), Some(r)) = (&state.stats_storage, record) {
        storage
            .record_music_game_win(&r.id, &r.kind, &r.mode, &r.user, r.count, r.elapsed)
            .await?;
    }
    Ok(())
}
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Action {
    action: String,
    #[serde(default)]
    text: String,
    slot: Option<usize>,
    expected_round: Option<usize>,
    expected_match: Option<u32>,
    song_count: Option<usize>,
}
#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
struct PlayerView {
    #[serde(skip)]
    user_id: String,
    sponsor_highlight: bool,
    seat: usize,
    nickname: String,
    avatar: Option<String>,
    score: u32,
    is_me: bool,
    is_host: bool,
    active: bool,
}
#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
struct PuzzleView {
    #[serde(skip)]
    solver_id: Option<String>,
    solver_sponsor_highlight: bool,
    slot: usize,
    masked: String,
    solved: bool,
    answer: Option<String>,
    solved_by: Option<String>,
}
#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
struct GameView {
    game_id: String,
    kind: String,
    mode: String,
    phase: String,
    room_code: Option<String>,
    max_players: usize,
    song_count: usize,
    is_host: bool,
    players: Vec<PlayerView>,
    puzzles: Vec<PuzzleView>,
    opened: Vec<String>,
    round: usize,
    total_rounds: usize,
    deadline_at_epoch_ms: Option<i64>,
    server_now_epoch_ms: i64,
    stage: usize,
    revision: u64,
    finish_reason: Option<String>,
    feedback: Option<String>,
    my_round_ready: bool,
    opponent_round_ready: bool,
    artwork_ready: bool,
    #[serde(skip_serializing_if="Option::is_none")]
    artwork_source: Option<ArtworkSource>,
    scopes: Vec<String>,
    rematch_enabled: bool,
    match_number: u32,
}

#[derive(Serialize,Debug)]
#[serde(rename_all="camelCase")]
struct ArtworkSource {
    round: usize,
    crop_x: f32,
    crop_y: f32,
    thumbnail_key: String,
}

// A lookup hint for bundled thumbnails. Keep song IDs out of the status payload
// and rotate the key even for a rematch in the same room. Never use it to score.
fn thumbnail_key(game: &str, number: u32, round: usize, song: &str) -> String {
    use sha2::{Digest, Sha256};
    let hash = Sha256::digest(format!("psq-guess-v1\n{game}\n{number}\n{round}\n{song}"));
    hex::encode(&hash[..16])
}

pub fn router(config: &AppConfig) -> Router<AppState> {
    Router::new()
        .route("/games/music", post(create))
        .route("/games/music/leaderboard", get(leaderboard))
        .route("/games/music/scopes", get(scopes))
        .route("/games/music/join/:code", post(join))
        .route("/games/music/:id", get(status))
        .route("/games/music/:id/action", post(action))
        .route("/games/music/:id/artwork", get(artwork))
        .layer(Extension(Resources(config.illustration_path())))
}
fn user(bearer: &BearerAuthState) -> Result<&str, AppError> {
    match bearer {
        BearerAuthState::Valid(context) => Ok(&context.claims.sub),
        _ => Err(AppError::Auth("请先登录".into())),
    }
}
fn now() -> i64 {
    Utc::now().timestamp_millis()
}
fn normalize(s: &str) -> String {
    s.chars()
        .filter(|c| !c.is_whitespace())
        .flat_map(char::to_lowercase)
        .collect()
}
fn answer_key(text: &str) -> String {
    use unicode_normalization::UnicodeNormalization;
    text.nfkc().flat_map(char::to_lowercase).filter(|c| c.is_alphanumeric()).collect()
}
fn answer_matches(puzzle: &Puzzle, text: &str) -> bool {
    let key = answer_key(text);
    if key.is_empty() { return false; }
    let title = answer_key(&puzzle.song.name);
    let aliases: Vec<_> = puzzle.aliases.iter().map(|s| answer_key(s)).filter(|s| !s.is_empty()).collect();
    // Keep exact one-character names/aliases; partial matching needs a meaningful fragment.
    if key == title || key == answer_key(&puzzle.song.id) || aliases.contains(&key) { return true; }
    key.chars().count() >= 2 && (title.contains(&key) || aliases.iter().any(|s| s.contains(&key)))
}
fn reveal_key(ch: char) -> String {
    let ch = if matches!(ch, 'Ａ'..='Ｚ' | 'ａ'..='ｚ') {
        char::from_u32(ch as u32 - 0xfee0).unwrap_or(ch)
    } else {
        ch
    };
    ch.to_lowercase().collect()
}

fn open_character(puzzle: &Puzzle, index: usize, ch: char, opened: &HashSet<String>) -> bool {
    ch.is_whitespace()
        || opened.contains(&reveal_key(ch))
        || puzzle.initials.get(index).copied().flatten().is_some_and(|initial| {
            let mut buffer = [0; 4];
            let key: &str = initial.encode_utf8(&mut buffer);
            opened.contains(key)
        })
}
fn fully_open(puzzle: &Puzzle, opened: &HashSet<String>) -> bool {
    puzzle.song.name.chars().enumerate().all(|(index, ch)| open_character(puzzle, index, ch, opened))
}
fn art_path(root: &std::path::Path, id: &str) -> Option<PathBuf> {
    if id.starts_with('.') || id.contains(['/', '\\', ':', '\0']) {
        return None;
    }
    ["png", "jpg", "webp", "jpeg"]
        .iter()
        .map(|ext| root.join("ill").join(format!("{id}.{ext}")))
        .find(|p| p.is_file())
}

static SONG_SCOPES: Lazy<HashMap<&str, &str>> = Lazy::new(|| {
    include_str!("../../../resources/music_game_scopes.tsv")
        .lines()
        .filter(|line| !line.starts_with('#'))
        .filter_map(|line| line.split_once('\t'))
        .collect()
});

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ScopeView {
    id: &'static str,
    is_main: bool,
    song_count: usize,
}

async fn scopes(
    State(state): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Extension(root): Extension<Resources>,
) -> Result<Json<Vec<ScopeView>>, AppError> {
    user(&b)?;
    let catalog = state.song_catalog.snapshot();
    let mut names_by_scope: std::collections::BTreeMap<_, HashSet<_>> = Default::default();
    for song in catalog.by_id.values().filter(|song| !song.name.trim().is_empty()) {
        if let Some(&scope) = SONG_SCOPES.get(song.id.as_str()) {
            if art_path(&root.0, &song.id).is_some() {
                names_by_scope.entry(scope).or_default().insert(normalize(&song.name));
            }
        }
    }
    Ok(Json(names_by_scope.into_iter().map(|(id, names)| ScopeView {
        id,
        is_main: id == "Legacy" || id.starts_with("Chapter "),
        song_count: names.len(),
    }).collect()))
}

fn choose_puzzles(
    catalog: &SongCatalog,
    root: &std::path::Path,
    kind: &str,
    song_count: usize,
    scopes: &[String],
) -> Result<Vec<Puzzle>, AppError> {
    let count = if kind == "letter" { song_count } else { 5 };
    let mut pool: Vec<_> = catalog
        .by_id
        .values()
        .filter(|s| !s.name.trim().is_empty())
        .filter(|song| scopes.is_empty() || SONG_SCOPES.get(song.id.as_str())
            .is_some_and(|scope| scopes.iter().any(|selected| selected == scope)))
        .collect();
    pool.shuffle(&mut rand::thread_rng());
    // Avoid visually identical questions from duplicate title variants.
    let mut names = HashSet::new();
    let selected: Vec<_> = pool
        .into_iter()
        .filter_map(|song| {
            // Sampling before file lookup has the same distribution over
            // eligible songs. Stop touching the filesystem once the room is full.
            let art = art_path(root, &song.id);
            if (kind == "guess" && art.is_none()) || !names.insert(normalize(&song.name)) {
                return None;
            }
            Some((song, art))
        })
        .take(count)
        .map(|(s, art)| Puzzle {
            song: s.clone(),
            artwork: art,
            solved_by: None,
            initials: if kind == "letter" { initials::initials(s) } else { Vec::new() },
            aliases: catalog
                .by_nickname
                .iter()
                .filter(|(_, songs)| songs.iter().any(|v| v.id == s.id))
                .map(|(alias, _)| normalize(alias))
                .collect(),
        })
        .collect();
    if selected.len() < count {
        return Err(AppError::Validation(if !scopes.is_empty() {
            "选定范围内的可用曲绘不足 5 首，请增加章节或精选集".into()
        } else if kind == "guess" {
            "可用曲绘不足 5 首，请检查服务器曲绘资源".into()
        } else {
            format!("可用曲目不足 {count} 首")
        }));
    }
    Ok(selected)
}
fn member<'a>(room: &'a Room, uid: &str) -> Result<&'a Player, AppError> {
    room.players
        .iter()
        .find(|p| p.id == uid && p.active)
        .ok_or_else(|| AppError::Forbidden("你不在这个房间中".into()))
}
fn rematch_enabled(room: &Room) -> bool {
    room.rematch_enabled && room.players.iter().filter(|p| p.active).all(|p| p.supports_rematch)
}
fn begin(room: &mut Room, time: i64) {
    if room.kind == "guess" {
        prewarm_artwork(room.puzzles.get(room.round.saturating_sub(1)).and_then(|p| p.artwork.clone()));
    }
    room.phase = if room.kind == "guess" && room.wait_for_artwork { "loading" } else { "playing" }.into();
    room.started = time;
    room.artwork_ready.clear();
    room.deadline = Some(
        time + if room.kind == "letter" {
            LETTER_MS
        } else if room.wait_for_artwork {
            ARTWORK_LOAD_MS
        } else {
            GUESS_MS
        },
    );
    room.expires = time + 3_600_000;
    room.stage = 0;
    room.crop = (
        rand::thread_rng().gen_range(0.0..1.0),
        rand::thread_rng().gen_range(0.0..1.0),
    );
    room.reason = None;
    room.final_result = None;
    room.ready.clear();
    room.revision += 1;
}
fn finish(room: &mut Room, reason: &str, time: i64) {
    room.phase = "finished".into();
    room.reason = Some(reason.into());
    room.deadline = None;
    room.expires = time + 900_000;
    room.final_result = compute_result(room, time);
    room.revision += 1;
}
fn round_end(room: &mut Room, reason: &str, time: i64) {
    if room.round >= room.puzzles.len() {
        finish(room, reason, time);
    } else {
        room.phase = "round_result".into();
        if room.kind == "guess" { prewarm_artwork(room.puzzles.get(room.round).and_then(|p| p.artwork.clone())); }
        room.reason = Some(reason.into());
        room.deadline = Some(time + 120_000);
        room.revision += 1;
    }
}
fn advance(room: &mut Room, time: i64) {
    if room.deadline.is_some_and(|d| time >= d) {
        if room.phase == "playing" {
            if room.kind == "letter" {
                finish(room, "timeout", time);
            } else {
                round_end(room, "timeout", time);
            }
        } else if room.phase == "loading" {
            finish(room, "artwork_timeout", time);
        } else if room.phase == "round_result" {
            finish(room, "inactive", time);
        } else if room.phase == "lobby" {
            finish(room, "inactive", time);
        } else if room.phase == "waiting" {
            finish(room, "match_timeout", time);
        }
    }
    if room.phase == "playing" && room.kind == "guess" {
        let stage = ((time - room.started) / TIP_MS).clamp(0, 12) as usize;
        if stage > room.stage {
            room.stage = stage;
            room.revision += 1;
        }
    }
}
fn view(room: &Room, uid: &str, time: i64, feedback: Option<String>) -> GameView {
    let finished = room.phase == "finished";
    let puzzles = if room.phase == "lobby"
        || room.phase == "waiting"
        || matches!(room.reason.as_deref(), Some("match_timeout" | "cancelled"))
    {
        vec![]
    } else {
        room.puzzles
            .iter()
            .enumerate()
            .filter(|(i, _)| room.kind == "letter" || *i < room.round)
            .map(|(i, p)| {
                let revealed = finished
                    || p.solved_by.is_some()
                    || (room.kind == "letter" && fully_open(p, &room.opened))
                    || (room.kind == "guess"
                        && (i + 1 < room.round || room.phase == "round_result"));
                PuzzleView {
                    solver_id: p.solved_by.clone(),
                    solver_sponsor_highlight: false,
                    slot: i + 1,
                    solved: p.solved_by.is_some(),
                    answer: revealed.then(|| p.song.name.clone()),
                    masked: if revealed {
                        p.song.name.clone()
                    } else if room.kind == "guess" {
                        String::new()
                    } else {
                        p.song
                            .name
                            .chars()
                            .enumerate()
                            .map(|(index, c)| {
                                if open_character(p, index, c, &room.opened) {
                                    c
                                } else {
                                    '*'
                                }
                            })
                            .collect()
                    },
                    solved_by: p.solved_by.as_ref().and_then(|id| {
                        room.players
                            .iter()
                            .find(|v| &v.id == id)
                            .map(|v| v.name.clone())
                    }),
                }
            })
            .collect()
    };
    let mut opened: Vec<_> = room.opened.iter().cloned().collect();
    opened.sort();
    GameView {
        game_id: room.id.clone(),
        kind: room.kind.clone(),
        mode: room.mode.clone(),
        phase: room.phase.clone(),
        room_code: room.code.clone(),
        max_players: room.max_players,
        song_count: room.puzzles.len(),
        scopes: room.scopes.clone(),
        rematch_enabled: rematch_enabled(room),
        match_number: room.match_number,
        is_host: room.mode != "public" && room.host == uid,
        players: room
            .players
            .iter()
            .enumerate()
            .map(|(i, p)| PlayerView {
                user_id: p.id.clone(),
                sponsor_highlight: false,
                seat: i + 1,
                nickname: p.name.clone(),
                avatar: p.avatar.clone(),
                score: p.score,
                is_me: p.id == uid,
                is_host: room.mode == "room" && p.id == room.host,
                active: p.active,
            })
            .collect(),
        puzzles,
        opened,
        round: room.round,
        total_rounds: if room.kind == "letter" { 1 } else { 5 },
        deadline_at_epoch_ms: if room.phase == "loading" { None } else { room.deadline },
        server_now_epoch_ms: time,
        stage: room.stage,
        revision: room.revision,
        finish_reason: room.reason.clone(),
        feedback,
        artwork_ready: room.artwork_ready.contains(uid),
        artwork_source: room.round.checked_sub(1)
            .filter(|_| room.kind == "guess" && !matches!(room.phase.as_str(), "waiting" | "lobby")
                && !matches!(room.reason.as_deref(), Some("match_timeout" | "cancelled")))
            .and_then(|i| room.puzzles.get(i))
            .map(|p| ArtworkSource {
                round: room.round, crop_x: room.crop.0, crop_y: room.crop.1,
                thumbnail_key: thumbnail_key(&room.id, room.match_number, room.round, &p.song.id),
            }),
        my_round_ready: room.ready.contains(uid),
        opponent_round_ready: room
            .players
            .iter()
            .any(|p| p.id != uid && room.ready.contains(&p.id)),
    }
}
async fn game_response(state: &AppState, mut value: GameView) -> Result<Json<GameView>, AppError> {
    if let Some(storage) = &state.stats_storage {
        let badges = crate::features::app_sponsors::public_sponsor_highlights(
            &storage.pool, value.players.iter().map(|player| player.user_id.as_str()),
        ).await.unwrap_or_default();
        for player in &mut value.players {
            player.sponsor_highlight = badges.contains(&player.user_id);
        }
        for puzzle in &mut value.puzzles {
            puzzle.solver_sponsor_highlight = puzzle.solver_id.as_ref().is_some_and(|id| badges.contains(id));
        }
    }
    Ok(Json(value))
}

fn sweep(rooms: &mut HashMap<String, Room>, time: i64) {
    for room in rooms.values_mut() {
        advance(room, time);
    }
    rooms.retain(|_, r| r.expires > time);
}
fn existing(rooms: &HashMap<String, Room>, uid: &str) -> Option<String> {
    rooms
        .values()
        .find(|r| (r.phase != "finished" || rematch_enabled(r)) && member(r, uid).is_ok())
        .map(|r| r.id.clone())
}
async fn create(
    State(state): State<AppState>,
    Extension(b): Extension<BearerAuthState>,
    Extension(root): Extension<Resources>,
    Json(mut req): Json<Create>,
) -> Result<Json<GameView>, AppError> {
    let uid = user(&b)?;

    if !matches!(req.kind.as_str(), "letter" | "guess")
        || !matches!(req.mode.as_str(), "single" | "public" | "room")
    {
        return Err(AppError::Validation("游戏类型或模式无效".into()));
    }
    if !(1..=20).contains(&req.song_count) || !(2..=8).contains(&req.max_players) {
        return Err(AppError::Validation(
            "选曲数量为 1–20 首，房间人数为 2–8 人".into(),
        ));
    }
    if !req.scopes.is_empty() && (req.kind != "guess" || req.scopes.len() > 64
        || req.scopes.iter().any(|selected| !SONG_SCOPES.values().any(|known| selected == known))) {
        return Err(AppError::Validation("选曲范围无效".into()));
    }
    req.scopes.sort_unstable();
    req.scopes.dedup();
    let (name, avatar) = crate::features::game_identity::resolve(&state, &b, uid).await;
    let time = now();
    let mut rooms = ROOMS.lock().await;
    sweep(&mut rooms, time);
    if let Some(id) = existing(&rooms, uid) {
        let room = rooms.get_mut(&id).unwrap();
        advance(room, time);
        let result = view(room, uid, time, Some("已返回进行中的对局".into()));
        drop(rooms);
        return game_response(&state, result).await;
    }
    if req.mode == "public" {
        let waiting = rooms
            .values()
            .filter(|r| {
                r.mode == "public"
                    && r.kind == req.kind
                    && r.scopes == req.scopes
                    && r.wait_for_artwork == (req.kind == "guess" && req.wait_for_artwork)
                    && r.phase == "waiting"
                    && r.players.len() == 1
                    && r.players[0].active
            })
            .min_by_key(|r| r.started)
            .map(|r| r.id.clone());
        if let Some(id) = waiting {
            let room = rooms.get_mut(&id).unwrap();
            room.players.push(Player {
                id: uid.into(),
                name,
                avatar,
                score: 0,
                active: true,
                last_action: 0,
                supports_rematch: false,
            });
            begin(room, time);
            let result = view(room, uid, time, None);
            drop(rooms);
            return game_response(&state, result).await;
        }
    }
    if rooms.len() >= MAX_ROOMS {
        return Err(AppError::Conflict("对局数量已达上限，请稍后重试".into()));
    }
    let count = if req.mode == "public" {
        10
    } else {
        req.song_count
    };
    let puzzles = choose_puzzles(&state.song_catalog.snapshot(), &root.0, &req.kind, count, &req.scopes)?;
    let code = if req.mode == "room" {
        let mut code;
        loop {
            code = format!("{:06}", rand::thread_rng().gen_range(100_000..1_000_000));
            if !rooms.values().any(|r| r.code.as_ref() == Some(&code)) {
                break;
            }
        }
        Some(code)
    } else {
        None
    };
    let id = Uuid::new_v4().to_string();
    let mut room = Room {
        id: id.clone(),
        code,
        max_players: if req.mode == "room" {
            req.max_players
        } else {
            2
        },
        wait_for_artwork: req.kind == "guess" && req.wait_for_artwork,
        rematch_enabled: req.mode == "room" && req.rematch_enabled,
        kind: req.kind,
        phase: if req.mode == "room" {
            "lobby".into()
        } else {
            "waiting".into()
        },
        mode: req.mode,
        host: uid.into(),
        players: vec![Player {
            id: uid.into(),
            name,
            avatar,
            score: 0,
            active: true,
            last_action: 0,
            supports_rematch: req.rematch_enabled,
        }],
        puzzles,
        opened: HashSet::new(),
        round: 1,
        started: time,
        deadline: Some(time + MATCH_WAIT_MS),
        expires: time + MATCH_WAIT_MS + 900_000,
        stage: 0,
        crop: (0.0, 0.0),
        reason: None,
        revision: 1,
        ready: HashSet::new(),
        artwork_ready: HashSet::new(),
        final_result: None,
        scopes: req.scopes,
        match_number: 1,
        result_id: id,
    };
    if room.mode == "single" {
        begin(&mut room, time);
    }
    let result = view(&room, uid, time, None);
    rooms.insert(room.id.clone(), room);
    drop(rooms);
    game_response(&state, result).await
}
async fn join(
    State(state): State<AppState>,
    Path(code): Path<String>,
    Extension(b): Extension<BearerAuthState>,
    Json(req): Json<Join>,
) -> Result<Json<GameView>, AppError> {
    let uid = user(&b)?;

    if code.len() != 6 || !code.bytes().all(|c| c.is_ascii_digit()) {
        return Err(AppError::Validation("请输入 6 位房间号".into()));
    }
    let (name, avatar) = crate::features::game_identity::resolve(&state, &b, uid).await;
    let time = now();
    let mut rooms = ROOMS.lock().await;
    sweep(&mut rooms, time);
    let id = rooms
        .values()
        .find(|r| r.mode == "room" && r.code.as_ref() == Some(&code))
        .map(|r| r.id.clone())
        .ok_or_else(|| AppError::Validation("房间不存在或已过期".into()))?;
    if existing(&rooms, uid).is_some_and(|v| v != id) {
        return Err(AppError::Conflict("请先退出当前对局".into()));
    }
    let room = rooms.get_mut(&id).unwrap();
    if member(room, uid).is_ok() {
        let result = view(room, uid, time, None);
        drop(rooms);
        return game_response(&state, result).await;
    }
    if room.wait_for_artwork && !req.wait_for_artwork { return Err(AppError::Conflict("该房间需要 Pre-0.9.8.1 v115 或以上客户端".into())); }
    if req.rematch_enabled && rematch_enabled(room) && room.phase == "finished"
        && room.players.iter().filter(|p| p.active).count() < 2 {
        room.players.retain(|p| p.active);
    } else if room.phase != "lobby" {
        return Err(AppError::Conflict("房间已开始或人数已满".into()));
    }
    if room.players.len() >= room.max_players {
        return Err(AppError::Conflict("房间已开始或人数已满".into()));
    }
    room.players.push(Player {
        id: uid.into(),
        name,
        avatar,
        score: 0,
        active: true,
        last_action: 0,
        supports_rematch: req.rematch_enabled,
    });
    room.revision += 1;
    let result = view(room, uid, time, None);
    drop(rooms);
    game_response(&state, result).await
}
async fn status(
    State(state): State<AppState>,
    Path(id): Path<String>,
    Extension(b): Extension<BearerAuthState>,
) -> Result<Json<GameView>, AppError> {
    let uid = user(&b)?;
    let time = now();
    let mut rooms = ROOMS.lock().await;
    sweep(&mut rooms, time);
    let room = rooms
        .get_mut(&id)
        .ok_or_else(|| AppError::Validation("对局不存在或已过期".into()))?;
    member(room, uid)?;
    advance(room, time);
    let record = result_record(room, time);
    let value = view(room, uid, time, None);
    drop(rooms);
    persist(&state, record).await?;
    game_response(&state, value).await
}
fn apply(room: &mut Room, uid: &str, req: &Action, time: i64) -> Result<Option<String>, AppError> {
    member(room, uid)?;
    advance(room, time);
    if req.action != "leave" && (req.expected_match.is_some_and(|number| number != room.match_number)
        || (room.match_number > 1 && req.expected_match.is_none())) {
        return Ok(Some("对局已更新".into()));
    }
    // A delayed answer/confirmation belongs to the round the player actually saw.
    // Return the authoritative state without applying it to a newer round.
    if room.kind == "guess" && matches!(req.action.as_str(), "answer" | "next" | "artwork_ready") {
        if req.expected_round.is_some_and(|round| round != room.round) {
            return Ok(Some("轮次已更新".into()));
        }
        if req.action == "answer" && matches!(room.phase.as_str(), "round_result" | "finished") {
            return Ok(Some("本轮已结束".into()));
        }
    }
    let is_host = room.mode != "public" && room.host == uid;
    match req.action.as_str() {
        "artwork_ready" if room.kind == "guess" => {
            if req.slot != Some(room.round) { return Err(AppError::Conflict("曲绘轮次已更新".into())); }
            if matches!(room.phase.as_str(), "playing" | "round_result" | "finished") { return Ok(None); }
            if room.phase != "loading" { return Err(AppError::Conflict("当前不在曲绘加载阶段".into())); }
            if room.artwork_ready.insert(uid.into()) { room.revision += 1; }
            if room.players.iter().filter(|p| p.active).all(|p| room.artwork_ready.contains(&p.id)) {
                room.phase = "playing".into();
                room.started = time;
                room.deadline = Some(time + GUESS_MS);
                room.revision += 1;
            }
            return Ok(None);
        }

        "start" if is_host && room.phase == "lobby" => {
            if room.players.len() < 2 {
                return Err(AppError::Validation("至少需要 2 位玩家".into()));
            }
            begin(room, time);
            return Ok(None);
        }
        "leave" if room.phase == "lobby" => {
            room.players.retain(|p| p.id != uid);
            if room.host == uid {
                if let Some(p) = room.players.first() {
                    room.host = p.id.clone();
                } else {
                    room.expires = time;
                }
            }
            room.revision += 1;
            return Ok(None);
        }
        "leave" if room.mode == "room" && (room.phase != "finished" || rematch_enabled(room)) => {
            room.revision += 1;
            room.players
                .iter_mut()
                .find(|p| p.id == uid)
                .unwrap()
                .active = false;
            if room.host == uid {
                if let Some(p) = room.players.iter().find(|p| p.active) {
                    room.host = p.id.clone();
                }
            }
            if room.phase == "finished" {
                if !room.players.iter().any(|p| p.active) { room.expires = time; }
            } else if room.players.iter().filter(|p| p.active).count() < 2 {
                finish(room, "player_left", time);
            } else if room.phase == "loading" && room.players.iter().filter(|p| p.active).all(|p| room.artwork_ready.contains(&p.id)) {
                room.phase = "playing".into();
                room.started = time;
                room.deadline = Some(time + GUESS_MS);
            }
            return Ok(None);
        }
        "leave" => {
            let waiting = room.phase == "waiting";
            room.players
                .iter_mut()
                .find(|p| p.id == uid)
                .unwrap()
                .active = false;
            if room.phase != "finished" {
                finish(
                    room,
                    if waiting { "cancelled" } else { "player_left" },
                    time,
                );
            }
            room.revision += 1;
            return Ok(None);
        }
        "next" if room.phase == "round_result" && (room.mode != "room" || is_host) => {
            if room.mode == "public" {
                room.ready.insert(uid.into());
                room.revision += 1;
                if !room
                    .players
                    .iter()
                    .filter(|p| p.active)
                    .all(|p| room.ready.contains(&p.id))
                {
                    return Ok(None);
                }
            }
            room.round += 1;
            begin(room, time);
            return Ok(None);
        }
        "end" if is_host && matches!(room.phase.as_str(), "loading" | "playing" | "round_result") => {
            finish(room, "ended", time);
            return Ok(None);
        }
        _ => {}
    }
    if room.phase != "playing" {
        return Err(AppError::Conflict("当前状态无法执行此操作".into()));
    }
    if !matches!(req.action.as_str(), "answer" | "reveal" | "hint") {
        return Err(AppError::Forbidden("当前状态无法执行此操作".into()));
    }
    let index = room.players.iter().position(|p| p.id == uid).unwrap();
    if time - room.players[index].last_action < 1_000 {
        return Err(AppError::Conflict("操作太快，请稍后重试".into()));
    }
    if req.text.chars().count() > 200 {
        return Err(AppError::Validation("输入内容过长".into()));
    }
    let feedback;
    if req.action == "answer" {
        let slot = if room.kind == "letter" {
            req.slot
                .ok_or_else(|| AppError::Validation("请选择题号".into()))?
        } else {
            room.round
        };
        if slot == 0 || slot > room.puzzles.len() {
            return Err(AppError::Validation("题号无效".into()));
        }
        let answer = answer_key(&req.text);
        if answer.is_empty() {
            return Err(AppError::Validation("请输入曲名或别名".into()));
        }
        let puzzle = &mut room.puzzles[slot - 1];
        if puzzle.solved_by.is_some() || (room.kind == "letter" && fully_open(puzzle, &room.opened))
        {
            return Err(AppError::Conflict("这首曲目已经揭晓".into()));
        }
        room.players[index].last_action = time;
        if answer_matches(puzzle, &req.text) {
            puzzle.solved_by = Some(uid.into());
            room.players[index].score += if room.kind == "letter" {
                1
            } else {
                (100_i32 - room.stage as i32 * 7).max(10) as u32
            };
            feedback = Some(format!("答对了 · {}", puzzle.song.name));
            if room.kind == "guess" {
                round_end(room, "correct", time);
            } else if room
                .puzzles
                .iter()
                .all(|p| p.solved_by.is_some() || fully_open(p, &room.opened))
            {
                finish(room, "all_solved", time);
            }
        } else {
            feedback = Some("还没猜对，再试一次".into());
        }
    } else {
        if room.kind != "letter" {
            return Err(AppError::Validation("曲绘线索会随时间自动展开".into()));
        }
        let symbol = if req.action == "hint" {
            let candidates: Vec<_> = room
                .puzzles
                .iter()
                .filter(|p| p.solved_by.is_none())
                .flat_map(|p| {
                    p.song.name.chars().enumerate()
                        .filter(|&(index, ch)| !open_character(p, index, ch, &room.opened))
                        .map(|(_, ch)| ch)
                })
                .collect();
            candidates
                .choose(&mut rand::thread_rng())
                .map(|&c| reveal_key(c))
                .ok_or_else(|| AppError::Validation("没有可翻开的字符".into()))?
        } else {
            let text = req.text.trim();
            if text.chars().count() != 1 {
                return Err(AppError::Validation(
                    "请输入一个字母、数字、汉字或符号".into(),
                ));
            }
            reveal_key(text.chars().next().unwrap())
        };
        if !room.opened.insert(symbol.clone()) {
            return Err(AppError::Conflict("这个字符已经翻开".into()));
        }
        room.players[index].last_action = time;
        feedback = Some(format!("已翻开 {symbol}"));
        if room
            .puzzles
            .iter()
            .all(|p| p.solved_by.is_some() || fully_open(p, &room.opened))
        {
            finish(room, "all_revealed", time);
        }
    }
    room.revision += 1;
    Ok(feedback)
}
async fn action(
    State(state): State<AppState>,
    Path(id): Path<String>,
    Extension(b): Extension<BearerAuthState>,
    Extension(root): Extension<Resources>,
    Json(req): Json<Action>,
) -> Result<Json<GameView>, AppError> {
    let uid = user(&b)?;
    if req.action == "rematch" {
        let value = rematch(&state, &root, &id, uid, &req).await?;
        return game_response(&state, value).await;
    }
    let time = now();
    let mut rooms = ROOMS.lock().await;
    sweep(&mut rooms, time);
    let room = rooms
        .get_mut(&id)
        .ok_or_else(|| AppError::Validation("对局不存在或已过期".into()))?;
    let feedback = apply(room, uid, &req, time)?;
    let record = result_record(room, time);
    let value = view(room, uid, time, feedback);
    drop(rooms);
    persist(&state, record).await?;
    game_response(&state, value).await
}

fn can_rematch(room: &Room, uid: &str) -> Result<(), AppError> {
    member(room, uid)?;
    if !rematch_enabled(room) || room.host != uid || room.phase != "finished" {
        return Err(AppError::Forbidden("只有房主可以在结算后开始下一局".into()));
    }
    if room.players.iter().filter(|p| p.active).count() < 2 {
        return Err(AppError::Validation("至少需要 2 位玩家".into()));
    }
    Ok(())
}

async fn rematch(state: &AppState, root: &Resources, id: &str, uid: &str, req: &Action) -> Result<GameView, AppError> {
    let expected_match = req.expected_match.ok_or_else(|| AppError::Validation("缺少对局编号".into()))?;
    let (kind, count, scopes, result) = {
        let time = now();
        let mut rooms = ROOMS.lock().await;
        sweep(&mut rooms, time);
        let room = rooms.get(id).ok_or_else(|| AppError::Validation("对局不存在或已过期".into()))?;
        member(room, uid)?;
        if expected_match != room.match_number {
            return Ok(view(room, uid, time, Some("对局已更新".into())));
        }
        can_rematch(room, uid)?;
        let count = req.song_count.unwrap_or(room.puzzles.len());
        if !(1..=20).contains(&count) {
            return Err(AppError::Validation("选曲数量为 1–20 首".into()));
        }
        (room.kind.clone(), count, room.scopes.clone(), result_record(room, time))
    };
    persist(state, result).await?;
    let puzzles = choose_puzzles(&state.song_catalog.snapshot(), &root.0, &kind, count, &scopes)?;
    let time = now();
    let mut rooms = ROOMS.lock().await;
    sweep(&mut rooms, time);
    let room = rooms.get_mut(id).ok_or_else(|| AppError::Validation("对局不存在或已过期".into()))?;
    member(room, uid)?;
    if expected_match != room.match_number {
        return Ok(view(room, uid, time, Some("对局已更新".into())));
    }
    can_rematch(room, uid)?;
    room.puzzles = puzzles;
    room.players.retain(|p| p.active);
    for player in &mut room.players {
        player.score = 0;
        player.last_action = 0;
    }
    room.opened.clear();
    room.round = 1;
    room.match_number += 1;
    room.result_id = Uuid::new_v4().to_string();
    begin(room, time);
    Ok(view(room, uid, time, None))
}
fn decode_art_source(path: &std::path::Path) -> Result<image::DynamicImage, AppError> {
    let file =
        std::fs::File::open(path).map_err(|_| AppError::Validation("曲绘资源不可用".into()))?;
    let mut reader = image::ImageReader::new(std::io::BufReader::new(file))
        .with_guessed_format()
        .map_err(|e| AppError::Internal(e.to_string()))?;
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(8192);
    limits.max_image_height = Some(8192);
    limits.max_alloc = Some(96 * 1024 * 1024);
    reader.limits(limits);
    reader
        .decode()
        .map(|image| image.resize(960, 540, image::imageops::FilterType::Triangle))
        .map_err(|_| AppError::Validation("无法读取曲绘".into()))
}
/// Different clue stages and the JPEG prewarm share the same lossless
/// resized source. Check the file version on each new output-cache miss.
fn shared_art_source(path: &std::path::Path) -> Result<Arc<image::DynamicImage>, AppError> {
    type Key = (PathBuf, u64, std::time::SystemTime);
    static CACHE: Lazy<moka::sync::Cache<Key, Arc<image::DynamicImage>>> = Lazy::new(|| {
        moka::sync::Cache::builder()
            .max_capacity(12 * 1024 * 1024)
            .weigher(|_: &Key, value: &Arc<image::DynamicImage>| value.as_bytes().len() as u32)
            .time_to_idle(std::time::Duration::from_secs(90))
            .build()
    });
    let meta = std::fs::metadata(path).map_err(|_| AppError::Validation("曲绘资源不可用".into()))?;
    let Ok(modified) = meta.modified() else { return decode_art_source(path).map(Arc::new) };
    CACHE.try_get_with((path.to_owned(), meta.len(), modified), || decode_art_source(path).map(Arc::new))
        .map_err(|error| match error.as_ref() {
            AppError::Validation(message) => AppError::Validation(message.clone()),
            _ => AppError::Internal(error.to_string()),
        })
}

fn render_art(
    path: &std::path::Path, stage: usize, crop: (f32, f32), reveal: bool,
) -> Result<Vec<u8>, AppError> {
    let original = shared_art_source(path)?;
    let clue;
    let image = if reveal {
        original.as_ref()
    } else {
        let ratio = (0.14 + stage as f32 * 0.065).min(0.92);
        let w = (original.width() as f32 * ratio).max(1.0) as u32;
        let h = (original.height() as f32 * ratio).max(1.0) as u32;
        let x = ((original.width() - w) as f32 * crop.0) as u32;
        let y = ((original.height() - h) as f32 * crop.1) as u32;
        let cropped = original.crop_imm(x, y, w, h).resize_exact(
            720,
            405,
            image::imageops::FilterType::Triangle,
        );
        clue = if stage < 4 {
            cropped.blur((4 - stage) as f32 * 1.3)
        } else {
            cropped
        };
        &clue
    };
    let mut bytes = Cursor::new(Vec::new());
    image
        .write_to(&mut bytes, image::ImageFormat::Png)
        .map_err(|e| AppError::Internal(e.to_string()))?;
    Ok(bytes.into_inner())
}
fn artwork_cache_key(path: &std::path::Path) -> String { format!("guess-jpeg-v1:{}", path.display()) }
async fn prepared_artwork(path: PathBuf) -> Result<axum::body::Bytes, AppError> {
    ART_SOURCES.try_get_with(artwork_cache_key(&path), async move {
        let permit = tokio::time::timeout(std::time::Duration::from_secs(4), ART_WORKERS.clone().acquire_owned()).await
            .map_err(|_| AppError::RenderBusy("曲绘准备繁忙，请重试".into()))?
            .map_err(|e| AppError::Internal(e.to_string()))?;
        tokio::task::spawn_blocking(move || {
            let _permit = permit;
            let image = shared_art_source(&path)?;
            let rgb = image.as_rgb8();
            let converted;
            let rgb = match rgb { Some(rgb) => rgb, None => { converted = image.to_rgb8(); &converted } };
            let mut bytes = Vec::new();
            image::codecs::jpeg::JpegEncoder::new_with_quality(&mut bytes, 88).encode_image(rgb)
                .map_err(|e| AppError::Internal(e.to_string()))?;
            Ok::<_, AppError>(axum::body::Bytes::from(bytes))
        }).await.map_err(|e| AppError::Internal(e.to_string()))?
    }).await.map_err(shared_artwork_error)
}
fn shared_artwork_error(error: Arc<AppError>) -> AppError {
    match error.as_ref() {
        AppError::RenderBusy(message) => AppError::RenderBusy(message.clone()),
        _ => AppError::Internal(error.to_string()),
    }
}
fn prewarm_artwork(path: Option<PathBuf>) {
    if let (Some(path), Ok(runtime)) = (path, tokio::runtime::Handle::try_current()) {
        runtime.spawn(async move { let _ = prepared_artwork(path).await; });
    }
}
async fn prepared_clue(path: PathBuf, stage: usize, crop: (f32, f32), reveal: bool) -> Result<axum::body::Bytes, AppError> {
    let key = if reveal {
        format!("guess-png-v1:{}:answer", path.display())
    } else {
        format!("guess-png-v1:{}:{stage}:{}:{}", path.display(), crop.0.to_bits(), crop.1.to_bits())
    };
    ART_CLUES.try_get_with(key, async move {
        let permit = tokio::time::timeout(std::time::Duration::from_secs(4), ART_WORKERS.clone().acquire_owned()).await
            .map_err(|_| AppError::RenderBusy("曲绘加载繁忙，请重试".into()))?
            .map_err(|e| AppError::Internal(e.to_string()))?;
        tokio::task::spawn_blocking(move || {
            let _permit = permit;
            render_art(&path, stage, crop, reveal).map(axum::body::Bytes::from)
        }).await.map_err(|e| AppError::Internal(e.to_string()))?
    }).await.map_err(shared_artwork_error)
}
#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ArtworkQuery {
    source: Option<String>,
    round: Option<usize>,
    expected_match: Option<u32>,
}

async fn artwork(
    Path(id): Path<String>,
    Extension(b): Extension<BearerAuthState>,
    Query(query): Query<ArtworkQuery>,
) -> Result<impl IntoResponse, AppError> {
    let uid = user(&b)?;
    if query.source.as_deref().is_some_and(|s|s!="full") {
        return Err(AppError::Validation("未知曲绘模式".into()));
    }
    let full_source=query.source.as_deref()==Some("full");
    let (path, stage, crop, reveal) = {
        let mut rooms = ROOMS.lock().await;
        let room = rooms
            .get_mut(&id)
            .ok_or_else(|| AppError::Validation("对局不存在或已过期".into()))?;
        if room.expires <= now() {
            return Err(AppError::Validation("对局已过期".into()));
        }
        member(room, uid)?;
        advance(room, now());
        if query.expected_match.is_some_and(|number| number != room.match_number) {
            return Err(AppError::Conflict("对局已更新，请刷新对局".into()));
        }
        if room.kind != "guess"
            || room.phase == "waiting"
            || room.phase == "lobby"
            || matches!(room.reason.as_deref(), Some("match_timeout" | "cancelled"))
        {
            return Err(AppError::Validation("当前没有曲绘题目".into()));
        }
        if full_source && query.round!=Some(room.round) {
            return Err(AppError::Conflict("曲绘轮次已变化，请刷新对局".into()));
        }
        (
            room.puzzles[room.round - 1]
                .artwork
                .clone()
                .ok_or_else(|| AppError::Validation("缺少曲绘".into()))?,
            room.stage,
            room.crop,
            !matches!(room.phase.as_str(), "playing" | "loading"),
        )
    };
    if full_source {
        // Authenticate membership and current round before touching the shared source cache.
        let bytes=prepared_artwork(path).await?;
        return Ok(([(header::CONTENT_TYPE,"image/jpeg"),(header::CACHE_CONTROL,"private, no-store")],bytes));
    }
    let bytes = prepared_clue(path, stage, crop, reveal).await?;
    Ok((
        [
            (header::CONTENT_TYPE, "image/png"),
            (header::CACHE_CONTROL, "private, no-store"),
        ],
        axum::body::Bytes::from(bytes),
    ))
}

#[cfg(test)]
mod tests;
