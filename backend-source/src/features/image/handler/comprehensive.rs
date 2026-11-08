use axum::{Extension, extract::{Query, State}, response::{IntoResponse, Response}};
use serde::Deserialize;
use std::collections::HashMap;

use crate::{error::AppError, state::AppState, session_auth::BearerAuthState,
    features::{chart_tags, image::renderer::{self, PlayerStats, RenderRecord}}};
use super::{display::{format_data_string, parse_challenge_rank, parse_update_time_or_now},
    context::{image_footer_text, normalized_app_version}, output::{ImageQueryOpts, image_content_headers, render_svg_output_bytes, validate_image_query_opts},
    runtime::{acquire_render_permit, spawn_blocking_svg_generation}};

#[derive(Default, Deserialize)]
pub(crate) struct AnalysisImageQuery {
    format: Option<String>,
    width: Option<u32>,
    app_version: Option<String>,
    version: Option<i64>,
    data_version: Option<i64>,
    save_updated_at: Option<String>,
    algorithm_version: Option<String>,
    #[serde(default)]
    time_rewind: bool,
}

fn ensure_current(query: &AnalysisImageQuery, analysis: &chart_tags::Analysis) -> Result<(), AppError> {
    if query.version.is_some_and(|v| v != analysis.version)
        || query.data_version.is_some_and(|v| v != analysis.data_version)
        || query.save_updated_at.as_ref().is_some_and(|v| Some(v) != analysis.save_updated_at.as_ref())
        || query.algorithm_version.as_ref().is_some_and(|v| v != &analysis.algorithm_version) {
        return Err(AppError::Conflict("分析数据已更新，请刷新分析后重新生成".into()));
    }
    Ok(())
}

pub(crate) async fn render(
    State(state): State<AppState>,
    Extension(bearer): Extension<BearerAuthState>,
    Query(query): Query<AnalysisImageQuery>,
) -> Result<Response, AppError> {
    let q = ImageQueryOpts { format: query.format.clone(), width: query.width, ..Default::default() };
    validate_image_query_opts(&q)?;
    if query.time_rewind {
        return Err(AppError::Validation("时间回溯模式不支持综合分析".into()));
    }
    let (analysis, parsed) = chart_tags::load_analysis(&state, &bearer).await?;
    ensure_current(&query, &analysis)?;
    let mut auth = crate::auth_contract::UnifiedSaveRequest {
        session_token: None, external_credentials: None, taptap_version: Some("cn".into()),
    };
    crate::session_auth::merge_auth_from_bearer_if_missing(state.stats_storage.as_ref(), &bearer, &mut auth).await?;
    let (nickname, _) = super::nickname::resolve_display_name(None, auth.session_token, Some("cn")).await;
    let constants = state.chart_constants.snapshot();
    let catalog = state.song_catalog.snapshot();
    let known_records: HashMap<_,_> = parsed.game_record.iter()
        .filter(|(id,_)| catalog.by_id.contains_key(*id)).map(|(id,r)| (id.clone(),r.clone())).collect();
    let rank = parsed.summary_parsed.as_ref().map(|v| i64::from(v.challenge_mode_rank))
        .or_else(|| parsed.game_progress.as_ref().and_then(|p| p.challenge_mode_rank).map(i64::from))
        .and_then(parse_challenge_rank);
    let stats = PlayerStats {
        image_title: "Phigros 综合实力分析".into(), ap_top_3_avg: None, best_27_avg: None,
        real_rks: Some(crate::features::rks::engine::calculate_player_rks(&parsed.game_record, &constants).total_rks),
        player_name: Some(nickname),
        player_avatar: parsed.user.as_ref().and_then(|u| crate::features::save::handler::official_avatar_name(&u.avatar))
            .or_else(|| parsed.summary_parsed.as_ref().and_then(|v| crate::features::save::handler::official_avatar_name(&v.avatar))),
        update_time: parse_update_time_or_now(parsed.updated_at.as_deref()), n: 30, ap_top_3_scores: vec![],
        challenge_rank: rank,
        data_string: parsed.game_progress.as_ref().and_then(|p| p.money.as_ref()).and_then(format_data_string),
        grade_counts: crate::features::save::handler::compute_grade_counts(&known_records),
        custom_footer_text: image_footer_text(normalized_app_version(query.app_version.as_deref()).as_deref()),
        is_user_generated: false,
    };
    let mut records = HashMap::new();
    for (id, scores) in &parsed.game_record {
        for score in scores {
            if let Some(constant) = super::score::chart_constant_for_difficulty(constants.get(id), score.difficulty) {
                let difficulty = super::score::difficulty_label(score.difficulty).to_string();
                let acc = f64::from(score.accuracy);
                records.insert((id.clone(),difficulty.clone()),RenderRecord {
                    song_id: id.clone(), song_name: catalog.by_id.get(id).map_or_else(|| id.clone(), |s| s.name.clone()),
                    difficulty, score: Some(f64::from(score.score)), acc,
                    rks: crate::rks_contract::engine::calculate_chart_rks(acc, constant),
                    difficulty_value: constant, is_fc: score.is_full_combo,
                });
            }
        }
    }
    // Shares the normal image semaphore and bounded strip renderer. No stale image cache is reused.
    let permit = acquire_render_permit(&state).await?;
    let version = analysis.version;
    let data_version = analysis.data_version;
    let svg = spawn_blocking_svg_generation(&permit, move || renderer::generate_comprehensive_svg(&analysis, &stats, &records)).await?;
    let format = super::output::format_code(&q);
    let (bytes, content_type) = render_svg_output_bytes(svg,format,false,&q,&permit).await?;
    let mut headers = image_content_headers(content_type);
    headers.insert("X-PSQ-Analysis-Version", version.to_string().parse().unwrap());
    headers.insert("X-PSQ-Analysis-Data-Version", data_version.to_string().parse().unwrap());
    Ok((headers,bytes).into_response())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn comprehensive_export_rejects_changed_save_taxonomy_votes_and_algorithm() {
        let analysis=chart_tags::Analysis {algorithm_version:"v2".into(),version:7,data_version:12,save_updated_at:Some("save1".into()),sample_count:0,covered_count:0,axis_max:19.0,axes:vec![],strengths:vec![],weaknesses:vec![],tag_stats:vec![],strongest_tags:vec![],weakest_tags:vec![],tag_status:"no_tags".into(),tag_sample_count:0,tag_suggestions:vec![]};
        let query=AnalysisImageQuery{version:Some(7),data_version:Some(12),save_updated_at:Some("save1".into()),algorithm_version:Some("v2".into()),..Default::default()};
        assert!(ensure_current(&query,&analysis).is_ok());
        for changed in [chart_tags::Analysis{version:8,..analysis.clone()},chart_tags::Analysis{data_version:13,..analysis.clone()},chart_tags::Analysis{save_updated_at:None,..analysis.clone()},chart_tags::Analysis{algorithm_version:"v3".into(),..analysis.clone()}] {
            assert!(matches!(ensure_current(&query,&changed),Err(AppError::Conflict(_))));
        }
    }
    #[test]
    fn comprehensive_export_query_preserves_width_and_rejects_rewind() {
        let uri="/?format=png&width=1200&time_rewind=true&version=7&data_version=12&save_updated_at=2026-11-07T06%3A30%3A00%2B00%3A00".parse().unwrap();
        let Query(query)=Query::<AnalysisImageQuery>::try_from_uri(&uri).unwrap();
        assert_eq!(query.width,Some(1200));
        assert!(query.time_rewind);
        assert_eq!(query.version,Some(7));
        assert_eq!(query.save_updated_at.as_deref(),Some("2026-11-07T06:30:00+00:00"));
    }
}
