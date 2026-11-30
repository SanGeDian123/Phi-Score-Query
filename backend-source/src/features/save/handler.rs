//! 存档 API 处理模块（features/save）
use axum::{
    Router,
    body::Bytes,
    extract::{Query, State},
    response::Response,
    routing::post,
};
use moka::future::Cache;
use once_cell::sync::OnceCell;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::{Duration, Instant};

use crate::error::AppError;
use crate::rks_contract::engine::{PlayerRksResult, calculate_player_rks};
use crate::state::AppState;
use crate::stats_contract::SubmissionRecord;

use super::{
    models::UnifiedSaveRequest,
    provider::{self, SaveSource},
};

mod response;

pub(crate) use self::response::compute_grade_counts;
pub use self::response::{SaveAndRksResponse, SaveApiResponse};
use self::response::{
    build_save_response, build_textual_details_from_rks, serialize_save_data_body,
};

// ── 内部阶段结果结构体 ──

struct SaveAuth {
    user_hash: Option<String>,
    user_kind: Option<String>,
    payload: UnifiedSaveRequest,
    taptap_version: Option<String>,
    auth_ms: i64,
}

pub(crate) fn official_avatar_name(value: &str) -> Option<String> {
    static OFFICIAL_AVATARS: OnceCell<HashSet<&'static str>> = OnceCell::new();
    let avatars = OFFICIAL_AVATARS.get_or_init(|| {
        include_str!("../../../info/avatar.txt")
            .lines()
            .map(str::trim)
            .filter(|name| !name.is_empty())
            .collect()
    });
    let value = value.trim();
    avatars.contains(value).then(|| value.to_string())
}

pub(super) struct SaveWithCache {
    pub(super) parsed: Arc<provider::ParsedSave>,
    pub(super) data_body: Bytes,
    pub(super) cache_status: &'static str,
    auth_ms: i64,
    source_ms: i64,
    meta_ms: i64,
    cache_lookup_ms: i64,
    decode_ms: i64,
}

pub(super) struct RksComputeResult {
    pub(super) game_record: HashMap<String, Vec<super::models::DifficultyRecord>>,
    pub(super) rks_game_record: HashMap<String, Vec<super::models::DifficultyRecord>>,
    pub(super) unknown_song_ids: Vec<String>,
    pub(super) rks: PlayerRksResult,
    best_top3_json: Option<String>,
    ap_top3_json: Option<String>,
    rks_comp_json: Option<String>,
    pub(super) calc_ms: i64,
}

// ── 内部工具函数 ──

/// /save 缓存项。
#[derive(Clone)]
struct SaveCacheEntry {
    parsed: Arc<provider::ParsedSave>,
    data_body_bytes: Bytes,
}

pub(super) fn duration_ms_i64(duration: Duration) -> i64 {
    i64::try_from(duration.as_millis()).unwrap_or(i64::MAX)
}

/// /save 缓存 key：同一用户 + 同一 updatedAt + 同一认证版本视为同一份存档结果。
fn build_save_cache_key(
    user_hash: Option<&str>,
    updated_at: Option<&str>,
    taptap_version: Option<&str>,
) -> Option<String> {
    let user_hash = user_hash?;
    let updated_at = updated_at?;
    let ver = taptap_version.unwrap_or("default");
    Some(format!("{user_hash}:{updated_at}:{ver}"))
}

fn save_cache() -> &'static Cache<String, SaveCacheEntry> {
    static CACHE: OnceCell<Cache<String, SaveCacheEntry>> = OnceCell::new();
    CACHE.get_or_init(|| {
        let cfg = &crate::config::AppConfig::global().save;
        Cache::builder()
            .max_capacity(cfg.cache_max_entries.max(1))
            .time_to_live(Duration::from_secs(cfg.cache_ttl_secs.max(1)))
            .time_to_idle(Duration::from_secs(cfg.cache_tti_secs.max(1)))
            .build()
    })
}

async fn shared_save_entry(
    key: Option<String>,
    load: impl std::future::Future<Output = Result<provider::ParsedSave, AppError>>,
) -> Result<SaveCacheEntry, AppError> {
    let create = async {
        let parsed = Arc::new(load.await?);
        let data_body_bytes = serialize_save_data_body(parsed.as_ref())?;
        Ok::<_, AppError>(SaveCacheEntry { parsed, data_body_bytes })
    };
    if let Some(key) = key {
        save_cache().try_get_with(key, create).await
            .map_err(|e| AppError::Internal(e.to_string()))
    } else { create.await }
}

/// Image endpoints have already authenticated the owner and fetched fresh upstream metadata.
/// Reuse /save's versioned decode and combine simultaneous B30/P30/Best N requests.
pub(crate) async fn parsed_image_save_from_meta(
    meta: provider::SaveMeta,
    chart_constants: Arc<crate::startup::chart_loader::ChartConstantsMap>,
    owner: Option<&str>,
    version: Option<&str>,
) -> Result<Arc<provider::ParsedSave>, AppError> {
    let key = crate::config::AppConfig::global().save.cache_enabled
        .then(|| build_save_cache_key(owner, meta.updated_at.as_deref(), version)).flatten();
    Ok(shared_save_entry(key, async move {
        provider::get_decrypted_save_from_meta(meta, chart_constants).await.map_err(Into::into)
    }).await?.parsed)
}

// Short-lived, owner/region-isolated snapshots for daily recommendations. Normal /save still
// validates upstream metadata and refreshes this cache on every successful read.
fn recent_feature_saves() -> &'static Cache<String, Arc<provider::ParsedSave>> {
    static CACHE: OnceCell<Cache<String, Arc<provider::ParsedSave>>> = OnceCell::new();
    CACHE.get_or_init(|| Cache::builder().max_capacity(256)
        .time_to_live(Duration::from_secs(600)).build())
}

fn recent_feature_key(user_hash: &str, version: Option<&str>) -> String {
    format!("{user_hash}:{}", version.unwrap_or("default"))
}

// ── Phase 1: 认证 + 身份推导 ──

async fn authenticate_for_save(
    state: &AppState,
    req: axum::extract::Request,
) -> Result<SaveAuth, AppError> {
    let t_auth_merge = Instant::now();

    let (mut payload, bearer_state) =
        match crate::session_auth::parse_json_with_bearer_state::<UnifiedSaveRequest>(req).await {
            Ok(v) => v,
            Err(e) => {
                tracing::info!(
                    target: "phi_backend::save::performance",
                    route = "/save",
                    phase = "auth_parse",
                    status = "failed",
                    dur_ms = t_auth_merge.elapsed().as_millis(),
                    "save performance"
                );
                return Err(e);
            }
        };
    if let Err(e) = crate::session_auth::merge_auth_from_bearer_if_missing(
        state.stats_storage.as_ref(),
        &bearer_state,
        &mut payload,
    )
    .await
    {
        tracing::info!(
            target: "phi_backend::save::performance",
            route = "/save",
            phase = "auth_merge",
            status = "failed",
            dur_ms = t_auth_merge.elapsed().as_millis(),
            "save performance"
        );
        return Err(e);
    }
    tracing::info!(
        target: "phi_backend::save::performance",
        route = "/save",
        phase = "auth_merge",
        status = "ok",
        dur_ms = t_auth_merge.elapsed().as_millis(),
        "save performance"
    );

    let t_auth = Instant::now();
    let salt = crate::config::AppConfig::global()
        .stats
        .user_hash_salt
        .as_deref();
    let (user_hash, user_kind) =
        crate::session_auth::derive_user_identity_with_bearer(salt, &payload, &bearer_state)?;
    if let (Some(storage), Some(user_hash_ref)) =
        (state.stats_storage.as_ref(), user_hash.as_deref())
    {
        storage.ensure_user_not_banned(user_hash_ref).await?;
    }
    let auth_ms = duration_ms_i64(t_auth.elapsed());
    let need_leaderboard = state.stats_storage.is_some() && user_hash.is_some();
    tracing::info!(
        target: "phi_backend::save::performance",
        route = "/save",
        phase = "identity_derive",
        status = "ok",
        need_leaderboard,
        dur_ms = auth_ms,
        "save performance"
    );

    let taptap_version = payload.taptap_version.clone();
    Ok(SaveAuth {
        user_hash,
        user_kind,
        payload,
        taptap_version,
        auth_ms,
    })
}

// ── Phase 3: 元数据获取 + 缓存 ──

async fn fetch_save_with_cache(
    source: SaveSource,
    taptap_version: Option<&str>,
    user_hash: Option<&str>,
    chart_constants: Arc<crate::startup::chart_loader::ChartConstantsMap>,
    stats: Option<&crate::stats_contract::StatsHandle>,
    auth_ms: i64,
    source_ms: i64,
) -> Result<SaveWithCache, AppError> {
    let save_cfg = &crate::config::AppConfig::global().save;

    let t_meta = Instant::now();
    let meta = match provider::fetch_save_meta(
        source,
        &crate::config::AppConfig::global().taptap,
        taptap_version,
    )
    .await
    {
        Ok(meta) => meta,
        Err(e) => {
            tracing::info!(
                target: "phi_backend::save::performance",
                route = "/save",
                phase = "fetch_meta",
                status = "failed",
                dur_ms = t_meta.elapsed().as_millis(),
                "save performance"
            );
            return Err(e.into());
        }
    };
    let meta_ms = duration_ms_i64(t_meta.elapsed());
    tracing::info!(
        target: "phi_backend::save::performance",
        route = "/save",
        phase = "fetch_meta",
        status = "ok",
        dur_ms = meta_ms,
        "save performance"
    );

    let mut cache_skip_reason: Option<&'static str> = None;
    if !save_cfg.cache_enabled {
        cache_skip_reason = Some("disabled");
    } else if user_hash.is_none() {
        cache_skip_reason = Some("missing_user_hash");
    } else if meta.updated_at.is_none() {
        cache_skip_reason = Some("missing_updated_at");
    }

    let cache_key = if save_cfg.cache_enabled {
        build_save_cache_key(user_hash, meta.updated_at.as_deref(), taptap_version)
    } else {
        None
    };

    let (parsed, data_body, cache_lookup_ms, decode_ms, cache_status) =
        if let Some(key) = cache_key.as_ref() {
            let t_cache = Instant::now();
            if let Some(entry) = save_cache().get(key).await {
                let cache_lookup_ms = duration_ms_i64(t_cache.elapsed());
                if let Some(stats) = stats {
                    let extra = serde_json::json!({
                        "status": "hit",
                        "version": taptap_version.unwrap_or("default")
                    });
                    stats.track_feature(
                        "save_cache",
                        "hit",
                        user_hash.map(str::to_string),
                        Some(extra),
                    );
                }
                let t_decode = Instant::now();
                let parsed = entry.parsed.clone();
                let data_body_bytes = entry.data_body_bytes.clone();
                let save_decode_ms = duration_ms_i64(t_decode.elapsed());
                (
                    parsed,
                    data_body_bytes,
                    cache_lookup_ms,
                    save_decode_ms,
                    "hit",
                )
            } else {
                let cache_lookup_ms = duration_ms_i64(t_cache.elapsed());
                if let Some(stats) = stats {
                    let extra = serde_json::json!({
                        "status": "miss",
                        "version": taptap_version.unwrap_or("default")
                    });
                    stats.track_feature(
                        "save_cache",
                        "miss",
                        user_hash.map(str::to_string),
                        Some(extra),
                    );
                }
                let t_decode = Instant::now();
                let entry = shared_save_entry(Some(key.clone()), async move {
                    provider::get_decrypted_save_from_meta(meta, chart_constants).await.map_err(Into::into)
                }).await?;
                let parsed = entry.parsed;
                let data_body_bytes = entry.data_body_bytes;
                let save_decode_ms = duration_ms_i64(t_decode.elapsed());
                (
                    parsed,
                    data_body_bytes,
                    cache_lookup_ms,
                    save_decode_ms,
                    "miss",
                )
            }
        } else {
            if let Some(stats) = stats {
                let extra = serde_json::json!({
                    "status": "skipped",
                    "reason": cache_skip_reason.unwrap_or("unknown"),
                    "version": taptap_version.unwrap_or("default")
                });
                stats.track_feature(
                    "save_cache",
                    "skipped",
                    user_hash.map(str::to_string),
                    Some(extra),
                );
            }
            let t_decode = Instant::now();
            let parsed = provider::get_decrypted_save_from_meta(meta, chart_constants).await?;
            let parsed = Arc::new(parsed);
            let data_body_bytes = serialize_save_data_body(parsed.as_ref())?;
            let save_decode_ms = duration_ms_i64(t_decode.elapsed());
            (parsed, data_body_bytes, 0_i64, save_decode_ms, "skipped")
        };

    let cache_lookup_status = if cache_status == "skipped" {
        "skipped"
    } else {
        "ok"
    };
    tracing::info!(
        target: "phi_backend::save::performance",
        route = "/save",
        phase = "cache_lookup",
        status = cache_lookup_status,
        cache_status,
        dur_ms = cache_lookup_ms,
        "save performance"
    );
    tracing::info!(
        target: "phi_backend::save::performance",
        route = "/save",
        phase = "decode_parse",
        status = "ok",
        cache_status,
        dur_ms = decode_ms,
        "save performance"
    );

    if let Some(owner) = user_hash {
        recent_feature_saves().insert(recent_feature_key(owner, taptap_version), parsed.clone()).await;
    }
    Ok(SaveWithCache {
        parsed,
        data_body,
        cache_status,
        auth_ms,
        source_ms,
        meta_ms,
        cache_lookup_ms,
        decode_ms,
    })
}

/// 为需要读取玩家存档的已认证功能复用 `/save` 的缓存、解密并发限制和身份校验。
///
/// 这避免各功能自行再次下载、解密同一份存档，尤其避免在普通 `/save` 请求并发时
/// 叠加额外的高内存解压任务。
pub(crate) async fn load_parsed_save_for_feature(
    state: &AppState,
    bearer: &crate::features::auth::bearer::BearerAuthState,
    taptap_version: &str,
) -> Result<Arc<provider::ParsedSave>, AppError> {
    load_feature_save(state, bearer, taptap_version, false).await
}

pub(crate) async fn load_parsed_save_for_checkin(
    state: &AppState,
    bearer: &crate::features::auth::bearer::BearerAuthState,
    taptap_version: &str,
) -> Result<Arc<provider::ParsedSave>, AppError> {
    load_feature_save(state, bearer, taptap_version, true).await
}

async fn load_feature_save(
    state: &AppState,
    bearer: &crate::features::auth::bearer::BearerAuthState,
    taptap_version: &str,
    allow_recent: bool,
) -> Result<Arc<provider::ParsedSave>, AppError> {
    let t_total = Instant::now();
    let mut payload = UnifiedSaveRequest {
        session_token: None,
        external_credentials: None,
        taptap_version: Some(taptap_version.to_string()),
    };
    crate::session_auth::merge_auth_from_bearer_if_missing(
        state.stats_storage.as_ref(),
        bearer,
        &mut payload,
    )
    .await?;

    let salt = crate::config::AppConfig::global()
        .stats
        .user_hash_salt
        .as_deref();
    let (user_hash, _) =
        crate::session_auth::derive_user_identity_with_bearer(salt, &payload, bearer)?;
    if let (Some(storage), Some(user_hash_ref)) =
        (state.stats_storage.as_ref(), user_hash.as_deref())
    {
        storage.ensure_user_not_banned(user_hash_ref).await?;
    }

    let source = validate_and_create_source(&payload)?;
    if allow_recent {
        if let Some(owner) = user_hash.as_deref() {
            if let Some(parsed) = recent_feature_saves().get(&recent_feature_key(owner, payload.taptap_version.as_deref())).await {
                tracing::debug!(target: "phi_backend::checkin::performance", "recent owner save reused");
                return Ok(parsed);
            }
        }
    }
    let chart_constants = state.chart_constants.snapshot();
    let data = fetch_save_with_cache(
        source,
        payload.taptap_version.as_deref(),
        user_hash.as_deref(),
        chart_constants,
        state.stats.as_ref(),
        0,
        0,
    )
    .await?;
    tracing::info!(
        target: "phi_backend::rks_guess::performance",
        phase = "load_save",
        cache_status = data.cache_status,
        total_dur_ms = duration_ms_i64(t_total.elapsed()),
        "RKS guess save loaded through shared save pipeline"
    );
    Ok(data.parsed)
}

// ── Phase 4a: RKS 计算 ──

async fn compute_rks_and_details(
    parsed: Arc<provider::ParsedSave>,
    state: AppState,
    calc_rks: bool,
    need_leaderboard: bool,
) -> Result<RksComputeResult, AppError> {
    let permit = super::save_rks_blocking_semaphore()
        .clone()
        .acquire_owned()
        .await
        .map_err(|e| AppError::Internal(format!("save blocking semaphore closed: {e}")))?;
    let t_calc = Instant::now();
    let chart_constants = state.chart_constants.snapshot();
    let known_song_ids: HashSet<String> = state
        .song_catalog
        .snapshot()
        .by_id
        .keys()
        .map(|song_id| song_id.to_ascii_lowercase())
        .collect();
    let join = tokio::task::spawn_blocking(move || {
        let _permit = permit;
        let game_record = parsed.game_record.clone();
        let mut unknown_song_ids: Vec<String> = game_record
            .keys()
            .filter(|song_id| {
                !song_id.trim().is_empty()
                    && !known_song_ids.contains(&song_id.to_ascii_lowercase())
            })
            .cloned()
            .collect();
        unknown_song_ids.sort_unstable();
        let mut rks_game_record: HashMap<_, _> = game_record
            .iter()
            .filter(|(song_id, _)| known_song_ids.contains(&song_id.to_ascii_lowercase()))
            .map(|(song_id, records)| (song_id.clone(), records.clone()))
            .collect();
        if calc_rks {
            crate::rks_contract::engine::fill_push_acc_for_game_record(&mut rks_game_record);
            let rks_res = calculate_player_rks(&rks_game_record, &chart_constants);
            let (best_top3_json, ap_top3_json, rks_comp_json) = if need_leaderboard {
                let (best_top3, ap_top3, rks_comp) =
                    build_textual_details_from_rks(&rks_game_record, &rks_res, &state);
                (
                    serde_json::to_string(&best_top3).ok(),
                    serde_json::to_string(&ap_top3).ok(),
                    serde_json::to_string(&rks_comp).ok(),
                )
            } else {
                (None, None, None)
            };
            (
                game_record,
                rks_game_record,
                unknown_song_ids,
                rks_res,
                best_top3_json,
                ap_top3_json,
                rks_comp_json,
            )
        } else {
            let rks_res = calculate_player_rks(&rks_game_record, &chart_constants);
            let (best_top3_json, ap_top3_json, rks_comp_json) = if need_leaderboard {
                let (best_top3, ap_top3, rks_comp) =
                    build_textual_details_from_rks(&rks_game_record, &rks_res, &state);
                (
                    serde_json::to_string(&best_top3).ok(),
                    serde_json::to_string(&ap_top3).ok(),
                    serde_json::to_string(&rks_comp).ok(),
                )
            } else {
                (None, None, None)
            };
            (
                game_record,
                rks_game_record,
                unknown_song_ids,
                rks_res,
                best_top3_json,
                ap_top3_json,
                rks_comp_json,
            )
        }
    })
    .await;
    let (
        game_record,
        rks_game_record,
        unknown_song_ids,
        rks,
        best_top3_json,
        ap_top3_json,
        rks_comp_json,
    ) = match join {
        Ok(v) => v,
        Err(e) => {
            tracing::info!(
                target: "phi_backend::save::performance",
                route = "/save",
                phase = "calc",
                status = "failed",
                dur_ms = t_calc.elapsed().as_millis(),
                "save performance"
            );
            let e_str = e.to_string();
            if let Ok(panic) = e.try_into_panic() {
                std::panic::resume_unwind(panic);
            }
            return Err(AppError::Internal(format!(
                "spawn_blocking cancelled: {e_str}"
            )));
        }
    };
    let calc_ms = duration_ms_i64(t_calc.elapsed());
    tracing::info!(
        target: "phi_backend::save::performance",
        route = "/save",
        phase = "calc",
        status = "ok",
        calc_rks,
        need_leaderboard,
        dur_ms = calc_ms,
        "save performance"
    );

    Ok(RksComputeResult {
        game_record,
        rks_game_record,
        unknown_song_ids,
        rks,
        best_top3_json,
        ap_top3_json,
        rks_comp_json,
        calc_ms,
    })
}

// ── Phase 4b: 排行榜写入（后台 best-effort） ──

async fn write_leaderboard_snapshot(
    storage: Arc<crate::stats_contract::StatsStorage>,
    user_hash: String,
    user_kind: Option<String>,
    rks_result: &PlayerRksResult,
    best_top3_json: Option<String>,
    ap_top3_json: Option<String>,
    rks_comp_json: Option<String>,
    nickname: Option<String>,
    avatar: Option<String>,
    challenge_mode_rank: Option<i64>,
    game_record: &HashMap<String, Vec<super::models::DifficultyRecord>>,
    rks_guess_clues_json: Option<String>,
    observed_at: String,
) -> Result<(), AppError> {
    let total_rks = rks_result.total_rks;
    let now = observed_at;
    let chart_samples: Vec<crate::stats_contract::ChartAchievementSample> = game_record
        .iter()
        .flat_map(|(song_id, records)| {
            records
                .iter()
                .map(|record| crate::stats_contract::ChartAchievementSample {
                    song_id: song_id.clone(),
                    difficulty: record.difficulty.to_string(),
                    score: i64::from(record.score),
                    is_full_combo: record.is_full_combo,
                    acc: f64::from(record.accuracy),
                })
        })
        .collect();
    let prev = match storage.get_prev_rks(&user_hash).await {
        Ok(v) => v,
        Err(e) => {
            tracing::warn!(
                target: "phi_backend::leaderboard",
                user_hash = %user_hash,
                "get_prev_rks failed (ignored): {e}"
            );
            None
        }
    };
    let prev_rks = prev.as_ref().map_or(0.0, |v| v.0);
    const RKS_JUMP_EPS: f64 = 1e-9;
    let rks_jump = if prev_rks > 0.0 {
        total_rks - prev_rks
    } else {
        0.0
    };
    let rks_jump = if rks_jump.abs() < RKS_JUMP_EPS {
        0.0
    } else {
        rks_jump
    };

    let mut suspicion = 0.0_f64;
    if total_rks > 20.0 {
        suspicion += 0.5;
    }
    if rks_jump > 1.0 {
        suspicion += 0.8;
    } else if rks_jump > 0.5 {
        suspicion += 0.3;
    }
    if let Some(kind) = user_kind.as_deref()
        && kind == "session_token"
    {
        suspicion = (suspicion - 0.2).max(0.0);
    }
    let hide = suspicion >= 1.0;

    // Persist public ranking data before returning /save; expensive sampling stays in the background.
    storage
        .upsert_leaderboard_rks(
            &user_hash,
            total_rks,
            user_kind.as_deref(),
            suspicion,
            hide,
            &now,
        )
        .await?;
    storage
        .upsert_details(
            &user_hash,
            rks_comp_json.as_deref(),
            best_top3_json.as_deref(),
            ap_top3_json.as_deref(),
            &now,
        )
        .await?;

    let cfg = crate::config::AppConfig::global();
    if cfg.leaderboard.allow_public
        && let Err(e) = storage
            .ensure_default_public_profile(
                &user_hash,
                user_kind.as_deref(),
                cfg.leaderboard.default_show_rks_composition,
                cfg.leaderboard.default_show_best_top3,
                cfg.leaderboard.default_show_ap_top3,
                &now,
            )
            .await
    {
        tracing::warn!(target: "phi_backend::leaderboard", user_hash = %user_hash, "ensure_default_public_profile failed (ignored): {e}");
    }
    if let Err(e) = storage
        .update_player_profile(
            &user_hash,
            nickname.as_deref(),
            avatar.as_deref(),
            challenge_mode_rank,
            &now,
        )
        .await
    {
        tracing::warn!(target: "phi_backend::leaderboard", user_hash = %user_hash, "update player profile failed (ignored): {e}");
    }
    tokio::spawn(async move {
        if let Err(e) = storage
            .insert_submission(SubmissionRecord {
                user_hash: &user_hash,
                total_rks,
                rks_jump,
                route: "/save",
                client_ip_hash: None,
                details_json: None,
                suspicion_score: suspicion,
                now_rfc3339: &now,
            })
            .await
        {
            tracing::warn!(target: "phi_backend::leaderboard", user_hash = %user_hash, "insert_submission failed (ignored): {e}");
        }
        if let Err(e) = storage
            .upsert_chart_achievement_samples(&user_hash, &chart_samples, &now)
            .await
        {
            tracing::warn!(target: "phi_backend::achievement", user_hash = %user_hash, "upsert chart achievement samples failed (ignored): {e}");
        }
        if let Some(clues_json) = rks_guess_clues_json.as_deref() {
            let rounded_rks = (total_rks * 100.0 + 0.5).floor() / 100.0;
            if let Err(e) = storage
                .upsert_rks_guess_snapshot(&user_hash, rounded_rks, clues_json, &now)
                .await
            {
                tracing::warn!(target: "phi_backend::rks_guess", user_hash = %user_hash, "upsert RKS guess snapshot failed (ignored): {e}");
            }
        }
    });
    Ok(())
}

// ── 主 Handler（编排器） ──

#[utoipa::path(
    post,
    path = "/save",
    summary = "获取并解析玩家存档",
    description = "支持两种认证方式（官方 sessionToken / 外部凭证）。默认仅返回解析后的存档；当 calculate_rks=true 时同时返回玩家 RKS 概览，并为每个谱面回填推分信息（push_acc + push_acc_hint）。",
    request_body = UnifiedSaveRequest,
    params(
        ("calculate_rks" = Option<bool>, Query, description = "是否计算玩家RKS（true=计算，默认不计算）"),
    ),
    responses(
        (status = 200, description = "成功解析存档；当 calculate_rks=true 时同时包含 rks 字段，并为每个谱面回填 push_acc 与 push_acc_hint（推分提示）", body = SaveApiResponse),
        (status = 400, description = "请求参数错误", body = crate::error::ProblemDetails, content_type = "application/problem+json"),
        (status = 401, description = "认证失败", body = crate::error::ProblemDetails, content_type = "application/problem+json"),
        (status = 422, description = "参数校验失败/存档数据无效（解密、校验或解析失败等）", body = crate::error::ProblemDetails, content_type = "application/problem+json"),
        (status = 502, description = "上游网络错误（非超时）", body = crate::error::ProblemDetails, content_type = "application/problem+json"),
        (status = 504, description = "上游超时", body = crate::error::ProblemDetails, content_type = "application/problem+json"),
        (status = 500, description = "服务器内部错误", body = crate::error::ProblemDetails, content_type = "application/problem+json")
    ),
    tag = "Save"
)]
pub async fn get_save_data(
    State(state): State<AppState>,
    Query(params): Query<std::collections::BTreeMap<String, String>>,
    req: axum::extract::Request,
) -> Result<Response, AppError> {
    let t_total = Instant::now();
    let observed_at = chrono::Utc::now().to_rfc3339_opts(chrono::SecondsFormat::Nanos, true);
    let legacy_notice = !crate::features::auth::bearer::supports_moderation_ui(req.headers())
        && params.get("calculate_rks").is_some_and(|value| value == "true");
    let legacy_session_id = req.extensions()
        .get::<crate::session_auth::BearerAuthState>()
        .and_then(|auth| match auth {
            crate::session_auth::BearerAuthState::Valid(context) => Some(context.claims.jti.clone()),
            _ => None,
        });

    // Phase 1: 认证 + 身份推导
    let auth = authenticate_for_save(&state, req).await?;

    // Phase 2: 存档源验证
    let t_source = Instant::now();
    let source = validate_and_create_source(&auth.payload)?;
    if legacy_notice
        && let (Some(storage), Some(user_hash)) = (state.stats_storage.as_ref(), auth.user_hash.as_deref())
        && let Some(notice) = storage
            .take_legacy_public_hidden_notice(user_hash, legacy_session_id.as_deref())
            .await?
    {
        // Old APP versions display this in the bottom snackbar after login.
        // The following refresh is served normally; public visibility stays restricted.
        return Err(AppError::Forbidden(notice));
    }
    let source_ms = duration_ms_i64(t_source.elapsed());
    tracing::info!(
        target: "phi_backend::save::performance",
        route = "/save", phase = "validate_source", status = "ok",
        dur_ms = source_ms, "save performance"
    );

    // Phase 3: 元数据获取 + 缓存
    let chart_constants = state.chart_constants.snapshot();
    let data = fetch_save_with_cache(
        source,
        auth.taptap_version.as_deref(),
        auth.user_hash.as_deref(),
        chart_constants,
        state.stats.as_ref(),
        auth.auth_ms,
        source_ms,
    )
    .await?;

    let player_nickname = if let Some(session_token) = auth.payload.session_token.as_deref() {
        crate::features::image::handler::nickname::fetch_nickname(
            session_token,
            auth.taptap_version.as_deref(),
        )
        .await
    } else {
        None
    };
    // user.dat 中的头像字段是完整官方名称；summary 中的短字段在部分存档会被解析成
    // "..." 或控制字符，因此仅在命中官方头像表时才允许写入排行榜。
    let player_avatar = data
        .parsed
        .user
        .as_ref()
        .and_then(|user| official_avatar_name(&user.avatar))
        .or_else(|| {
            data.parsed
                .summary_parsed
                .as_ref()
                .and_then(|summary| official_avatar_name(&summary.avatar))
        });
    let challenge_mode_rank = data
        .parsed
        .summary_parsed
        .as_ref()
        .map(|summary| i64::from(summary.challenge_mode_rank))
        .or_else(|| {
            data.parsed
                .game_progress
                .as_ref()
                .and_then(|progress| progress.challenge_mode_rank)
                .map(i64::from)
        });

    // 业务打点
    if let Some(stats) = state.stats.as_ref() {
        let extra = serde_json::json!({ "user_kind": auth.user_kind });
        stats.track_feature("save", "get_save", auth.user_hash.clone(), Some(extra));
    }

    let calc_rks = params.get("calculate_rks").is_some_and(|v| v == "true");
    let need_leaderboard = state.stats_storage.is_some() && auth.user_hash.is_some();
    let need_calc = calc_rks || need_leaderboard;

    // Phase 4: RKS 计算 + 排行榜写入
    let (rks_opt, calc_ms) = if need_calc {
        let result = compute_rks_and_details(
            data.parsed.clone(),
            state.clone(),
            calc_rks,
            need_leaderboard,
        )
        .await?;

        // 排行榜后台写入
        if let Some(storage) = state.stats_storage.as_ref()
            && let Some(ref user_hash_ref) = auth.user_hash
        {
            let rks_guess_clues_json =
                crate::features::rks_guess::serialize_snapshot_clues(
                    &state,
                    data.parsed.as_ref(),
                    &result.rks,
                )
                .map_err(|error| {
                    tracing::warn!(target: "phi_backend::rks_guess", "skip invalid anonymous snapshot: {error}");
                    error
                })
                .ok();
            write_leaderboard_snapshot(
                storage.clone(),
                user_hash_ref.clone(),
                auth.user_kind.clone(),
                &result.rks,
                result.best_top3_json.clone(),
                result.ap_top3_json.clone(),
                result.rks_comp_json.clone(),
                player_nickname.clone(),
                player_avatar.clone(),
                challenge_mode_rank,
                &result.rks_game_record,
                rks_guess_clues_json,
                observed_at,
            )
            .await?;
        }
        let calc_ms = result.calc_ms;
        (Some(result), calc_ms)
    } else {
        tracing::info!(
            target: "phi_backend::save::performance",
            route = "/save", phase = "calc", status = "skipped",
            calculate_rks = false, dur_ms = 0_i64, "save performance"
        );
        (None, 0_i64)
    };

    // Phase 5: 构建响应
    let response = if let Some(ref rks_result) = rks_opt {
        if calc_rks {
            // 包含 RKS 的复合响应
            build_save_response(
                &data,
                Some((rks_result, data.parsed.as_ref())),
                player_nickname.clone(),
            )?
        } else {
            // need_leaderboard 但不需要 RKS 响应
            build_save_response(&data, None, player_nickname.clone())?
        }
    } else {
        build_save_response(&data, None, player_nickname.clone())?
    };

    // 最终性能统计
    if let Some(stats) = state.stats.as_ref() {
        let extra = serde_json::json!({
            "cache_status": data.cache_status,
            "cache_lookup_ms": data.cache_lookup_ms,
            "save_decode_ms": data.decode_ms,
            "auth_ms": data.auth_ms,
            "source_ms": data.source_ms,
            "meta_ms": data.meta_ms,
            "calc_ms": calc_ms,
            "serialize_ms": 0_i64,
            "total_ms": duration_ms_i64(t_total.elapsed()),
            "calculate_rks": calc_rks,
            "version": auth.taptap_version.as_deref().unwrap_or("default")
        });
        stats.track_feature("save", "perf", auth.user_hash.clone(), Some(extra));
    }
    tracing::info!(
        target: "phi_backend::save::performance",
        route = "/save", phase = "total", status = "ok",
        calculate_rks = calc_rks,
        cache_status = data.cache_status,
        total_dur_ms = t_total.elapsed().as_millis(),
        "save performance"
    );

    Ok(response)
}

fn validate_and_create_source(payload: &UnifiedSaveRequest) -> Result<SaveSource, AppError> {
    match (&payload.session_token, &payload.external_credentials) {
        (Some(token), None) => {
            if token.is_empty() {
                return Err(AppError::SaveHandlerError(
                    "sessionToken 不能为空".to_string(),
                ));
            }
            Ok(SaveSource::official(token.clone()))
        }
        (None, Some(creds)) => {
            if !creds.is_valid() {
                return Err(AppError::SaveHandlerError(
                    "外部凭证无效：必须提供以下凭证之一：platform + platformId / sessiontoken / apiUserId"
                        .to_string(),
                ));
            }
            Ok(SaveSource::external(creds.clone()))
        }
        (Some(_), Some(_)) => Err(AppError::SaveHandlerError(
            "不能同时提供 sessionToken 和 externalCredentials，请只选择其中一种认证方式"
                .to_string(),
        )),
        (None, None) => Err(AppError::SaveHandlerError(
            "必须提供 sessionToken 或 externalCredentials 中的一项".to_string(),
        )),
    }
}

pub fn create_save_router() -> Router<AppState> {
    Router::<AppState>::new().route("/save", post(get_save_data))
}

#[cfg(test)]
mod tests {
    use super::{build_save_cache_key, official_avatar_name};

    async fn leaderboard_storage() -> std::sync::Arc<crate::stats_contract::StatsStorage> {
        let _ = crate::config::AppConfig::init_global();
        let pool = sqlx::sqlite::SqlitePoolOptions::new().max_connections(1)
            .connect("sqlite::memory:").await.unwrap();
        let storage = std::sync::Arc::new(crate::stats_contract::StatsStorage { pool });
        storage.init_schema().await.unwrap();
        storage
    }

    #[tokio::test]
    async fn leaderboard_snapshot_is_readable_immediately_after_save_write() {
        let storage = leaderboard_storage().await;
        for (second, score) in [16.1234, 16.0].into_iter().enumerate() {
            let now = format!("2026-10-07T00:00:{second:02}.000000000Z");
            let rks = super::PlayerRksResult { total_rks: score, b30_charts: vec![] };
            super::write_leaderboard_snapshot(
                storage.clone(), "u1".into(), Some("session_token".into()), &rks,
                Some("[]".into()), Some("[]".into()), Some("{}".into()),
                Some("Player".into()), None, None, &std::collections::HashMap::new(),
                None, now.clone(),
            ).await.unwrap();
            // No sleep or polling: a successful /save already committed this score.
            assert_eq!(storage.get_prev_rks("u1").await.unwrap().unwrap(), (score, now));
        }
        storage.pool.close().await;
    }

    #[tokio::test]
    async fn leaderboard_write_failure_is_reported_instead_of_returning_success() {
        let storage = leaderboard_storage().await;
        storage.pool.close().await;
        let rks = super::PlayerRksResult { total_rks: 16.0, b30_charts: vec![] };
        let result = super::write_leaderboard_snapshot(
            storage, "u1".into(), None, &rks, None, None, None, None, None, None,
            &std::collections::HashMap::new(), None,
            "2026-10-07T00:00:00.000000000Z".into(),
        ).await;
        assert!(result.is_err());
    }

    #[test]
    fn build_save_cache_key_requires_user_and_updated_at() {
        assert!(build_save_cache_key(None, Some("2026-02-10T00:00:00Z"), None).is_none());
        assert!(build_save_cache_key(Some("u1"), None, None).is_none());

        let key = build_save_cache_key(Some("u1"), Some("2026-02-10T00:00:00Z"), Some("global"))
            .expect("cache key");
        assert_eq!(key, "u1:2026-02-10T00:00:00Z:global");
    }

    #[test]
    fn avatar_name_accepts_official_user_value_and_rejects_broken_summary_value() {
        assert_eq!(
            official_avatar_name("Glaciaxion").as_deref(),
            Some("Glaciaxion")
        );
        assert!(official_avatar_name("...").is_none());
        assert!(official_avatar_name("\u{e}").is_none());
    }
}


#[cfg(test)]
mod image_save_reuse_tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};
    async fn parsed(count: &AtomicUsize) -> Result<provider::ParsedSave, AppError> {
        count.fetch_add(1,Ordering::SeqCst);
        tokio::time::sleep(Duration::from_millis(15)).await;
        Ok(provider::ParsedSave { game_record:HashMap::new(),game_progress:None,user:None,settings:None,game_key:None,summary_parsed:None,updated_at:Some("save1".into()) })
    }
    #[tokio::test]
    async fn image_and_save_requests_share_one_decode_and_separate_owners_versions_regions() {
        let _=crate::config::AppConfig::init_global();
        let owner=uuid::Uuid::new_v4().to_string();
        let key=build_save_cache_key(Some(&owner),Some("save1"),Some("cn")).unwrap();
        let calls=AtomicUsize::new(0);
        let (a,b)=tokio::join!(shared_save_entry(Some(key.clone()),parsed(&calls)),shared_save_entry(Some(key.clone()),parsed(&calls)));
        let a=a.unwrap();let b=b.unwrap();
        assert!(Arc::ptr_eq(&a.parsed,&b.parsed));assert_eq!(calls.load(Ordering::SeqCst),1);
        shared_save_entry(Some(key.clone()),parsed(&calls)).await.unwrap();
        assert_eq!(calls.load(Ordering::SeqCst),1);
        for (user,save,region) in [(format!("{owner}-other"),"save1","cn"),(owner.clone(),"save2","cn"),(owner.clone(),"save1","global")] {
            let other=build_save_cache_key(Some(&user),Some(save),Some(region));
            shared_save_entry(other.clone(),parsed(&calls)).await.unwrap();
            save_cache().invalidate(&other.unwrap()).await;
        }
        assert_eq!(calls.load(Ordering::SeqCst),4);
        for _ in 0..2 { shared_save_entry(None,parsed(&calls)).await.unwrap(); }
        assert_eq!(calls.load(Ordering::SeqCst),6);
        save_cache().invalidate(&key).await;
    }
    #[tokio::test]
    async fn failed_image_save_decode_is_never_cached() {
        let _=crate::config::AppConfig::init_global();
        let key=uuid::Uuid::new_v4().to_string();
        assert!(shared_save_entry(Some(key.clone()),async{Err(AppError::Internal("temporary".into()))}).await.is_err());
        let calls=AtomicUsize::new(0);
        assert!(shared_save_entry(Some(key.clone()),parsed(&calls)).await.is_ok());
        assert_eq!(calls.load(Ordering::SeqCst),1);
        save_cache().invalidate(&key).await;
    }
}
