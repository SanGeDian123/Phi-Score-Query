use crate::{
    config::AppConfig,
    error::AppError,
    features::image::{
        renderer::{self, PlayerStats},
        signing,
        types::{RenderUserBnRequest, UserRanking},
    },
    state::AppState,
};
use axum::{
    extract::{Query, Request, State},
    http::StatusCode,
    response::IntoResponse,
};

use super::{
    context::image_footer_text,
    output::{
        ImageOutputCacheSpec, ImageQueryOpts, SvgRenderOptions, image_content_headers,
        render_svg_output_bytes, validate_image_query_opts,
    },
    runtime::{acquire_render_permit, blocking_join_error, spawn_blocking_svg_generation},
    score::u32_from_usize,
    user_bn_compute::{self, UserBnComputeOutput},
    usize_from_u32,
};

#[utoipa::path(
    post,
    path = "/image/bn/user",
    summary = "生成用户自报成绩的 BestN 图片",
    description = "无需存档，直接提交若干条用户自报成绩，计算 RKS 排序并生成 BestN 图片；支持水印解除口令。",
    request_body = RenderUserBnRequest,
    params(
        ("format" = Option<String>, Query, description = "输出格式：png|jpeg|webp|svg，默认 png"),
        ("template" = Option<String>, Query, description = "SVG 模板 ID：对应 resources/templates/image/bn/{id}.svg.jinja（不传则使用内置手写 SVG）"),
        ("width" = Option<u32>, Query, description = "目标宽度像素：按宽度同比例缩放"),
        ("webp_quality" = Option<u8>, Query, description = "WebP 质量：1-100（仅在 format=webp 时有效，默认 80）"),
        ("webp_lossless" = Option<bool>, Query, description = "WebP 无损模式（仅在 format=webp 时有效，默认 false）")
    ),
    responses(
        (
            status = 200,
            description = "图片（由 query format 决定）",
            content(
                (crate::features::image::types::BinaryImage = "image/png"),
                (crate::features::image::types::BinaryImage = "image/jpeg"),
                (crate::features::image::types::BinaryImage = "image/webp"),
                (String = "image/svg+xml")
            )
        ),
        (
            status = 400,
            description = "请求参数错误",
            body = crate::error::ProblemDetails,
            content_type = "application/problem+json"
        ),
        (
            status = 404,
            description = "歌曲未找到（unique search）",
            body = crate::error::ProblemDetails,
            content_type = "application/problem+json"
        ),
        (
            status = 409,
            description = "歌曲结果不唯一（unique search）",
            body = crate::error::ProblemDetails,
            content_type = "application/problem+json"
        ),
        (
            status = 422,
            description = "参数校验失败/渲染错误",
            body = crate::error::ProblemDetails,
            content_type = "application/problem+json"
        ),
        (
            status = 500,
            description = "服务器内部错误",
            body = crate::error::ProblemDetails,
            content_type = "application/problem+json"
        )
    ),
    tag = "Image"
)]
pub async fn render_bn_user(
    State(state): State<AppState>,
    Query(q): Query<ImageQueryOpts>,
    request: Request,
) -> Result<impl IntoResponse, AppError> {
    validate_image_query_opts(&q)?;

    let (mut req, bearer_state) =
        crate::session_auth::parse_json_with_bearer_state::<RenderUserBnRequest>(request).await?;
    if req.scores.len() > super::super::types::MAX_BEST_N as usize {
        return Err(AppError::Validation(format!("scores 条数超过上限: {} > 200", req.scores.len())));
    }
    crate::session_auth::merge_auth_from_bearer_if_missing(
        state.stats_storage.as_ref(),
        &bearer_state,
        &mut req.auth,
    )
    .await?;

    let RenderUserBnRequest {
        auth,
        theme,
        nickname,
        unlock_password,
        custom,
        ranking,
        scores,
        app_version,
    } = req;

    // 限制 user 自报成绩条数，避免大输入放大 CPU/内存（排序/推分求解均会随条数线性/超线性增长）。
    let cfg = AppConfig::global();
    let max_scores = usize_from_u32(cfg.image.max_user_scores);
    if max_scores > 0 && scores.len() > max_scores {
        return Err(AppError::Validation(format!(
            "scores 条数超过上限: {} > {}",
            scores.len(),
            max_scores
        )));
    }

    let records_len = scores.len();
    let n = records_len.max(1);

    let phi_plugin = q
        .template
        .as_deref()
        .is_some_and(|template| template.eq_ignore_ascii_case("phi-plugin"));

    // 解析成绩、排序、推分与统计属于 CPU 密集任务：移出 Tokio worker，避免影响吞吐与尾延迟。
    let UserBnComputeOutput {
        mut records,
        push_acc_map,
        exact_rks,
        ap_top_3_avg,
        best_27_avg,
        ap_top_3_scores,
        save_fc_candidates,
    } = {
        let song_catalog = state.song_catalog.snapshot();
        let join = tokio::task::spawn_blocking(move || {
            user_bn_compute::build_user_bn_compute_output(
                scores,
                song_catalog,
                custom,
                ranking,
                phi_plugin,
            )
        })
        .await;
        join.map_err(blocking_join_error)??
    };

    // 昵称
    let source = super::save_flow::to_save_source(&auth)?;
    let (meta, _) =
        super::save_flow::fetch_image_save_meta(source, auth.taptap_version.as_deref()).await?;
    let chart_constants = state.chart_constants.snapshot();
    let (owner, _) = super::context::derive_image_user_identity(&auth, &bearer_state)?;
    let parsed =
        super::save_flow::decrypt_image_save_from_meta(meta, chart_constants, owner.as_deref(), auth.taptap_version.as_deref()).await?;
    user_bn_compute::restore_custom_fc_from_save(&mut records, &save_fc_candidates, &parsed.game_record);
    let player_avatar = parsed
        .user
        .as_ref()
        .and_then(|user| crate::features::save::handler::official_avatar_name(&user.avatar))
        .or_else(|| {
            parsed.summary_parsed.as_ref().and_then(|summary| {
                crate::features::save::handler::official_avatar_name(&summary.avatar)
            })
        });
    let challenge_rank = parsed
        .summary_parsed
        .as_ref()
        .map(|summary| i64::from(summary.challenge_mode_rank))
        .or_else(|| {
            parsed
                .game_progress
                .as_ref()
                .and_then(|progress| progress.challenge_mode_rank)
                .map(i64::from)
        })
        .and_then(super::display::parse_challenge_rank);
    let data_string = parsed
        .game_progress
        .as_ref()
        .and_then(|progress| progress.money.as_ref())
        .and_then(super::display::format_data_string);
    let grade_counts = crate::features::save::handler::compute_grade_counts(&parsed.game_record);
    let update_time = super::display::parse_update_time_or_now(parsed.updated_at.as_deref());
    let fetched_name = super::nickname::resolve_display_name(
        None,
        auth.session_token.clone(),
        auth.taptap_version.as_deref(),
    )
    .await
    .0;
    let display_name = if fetched_name == "Phigros Player" {
        nickname.unwrap_or(fetched_name)
    } else {
        fetched_name
    };

    // 水印控制：默认启用配置中的显式/隐式；若提供了正确的解除口令，则同时关闭二者
    let unlocked = cfg.watermark.is_unlock_valid(unlock_password.as_deref());
    let explicit = if unlocked {
        false
    } else {
        cfg.watermark.explicit_badge
    };
    let implicit = if unlocked {
        false
    } else {
        cfg.watermark.implicit_pixel
    };

    let image_title = if custom && ranking == UserRanking::P30 {
        "P30"
    } else {
        "B30"
    };
    let footer_text = if custom {
        Some(format!(
            "{} · 该B/P30内容由用户自定义",
            image_footer_text(app_version.as_deref()).unwrap_or_else(|| "Phi Score Query".into())
        ))
    } else {
        image_footer_text(app_version.as_deref())
    };
    let stats = PlayerStats {
        image_title: image_title.to_string(),
        ap_top_3_avg,
        best_27_avg,
        real_rks: Some(exact_rks),
        player_name: Some(display_name),
        player_avatar,
        update_time,
        n: u32_from_usize(n),
        ap_top_3_scores,
        challenge_rank,
        data_string,
        grade_counts,
        custom_footer_text: footer_text,
        is_user_generated: explicit || custom,
    };
    let avg_acc = if custom && image_title == "B30" && q.template.as_deref() == Some("phi-plugin") {
        super::avg_acc::load_avg_acc(state.stats_storage.as_deref(), exact_rks, &records).await
    } else {
        Vec::new()
    };

    let output = ImageOutputCacheSpec::from_query(&q, false);
    let fmt_code = output.fmt_code;
    let public_illustration_base_url = output.public_illustration_base_url;
    // 等待许可与渲染分段计时
    let render_permit = acquire_render_permit(&state).await?;

    // SVG 生成会触发磁盘 IO/图片解码/目录索引等阻塞操作，必须移出 tokio worker。
    let svg_options = SvgRenderOptions::from_query(public_illustration_base_url, &q);
    let records_for_sig = records.clone();
    let svg = spawn_blocking_svg_generation(&render_permit, move || {
        renderer::generate_svg_string_with_avg_acc(
            &records,
            &stats,
            Some(&push_acc_map),
            &theme,
            false,
            svg_options.public_base_url(),
            svg_options.template_id(),
            &avg_acc,
            &[],
            false,
        )
    })
    .await?;

    // 签名注入：用户自报成绩无 user_hash，uid 标记为 anon
    let (signed_svg, sig_header) = {
        let signing_cfg = &AppConfig::global().image.signing;
        let mut maybe_sig: Option<signing::SvgSignature> = None;
        let signed = if signing_cfg.is_v4_usable() {
            let score_tuples: Vec<(&str, &str, f64, f64)> = records_for_sig
                .iter()
                .map(|r| {
                    (
                        r.song_id.as_str(),
                        r.difficulty.as_str(),
                        r.score.unwrap_or(0.0),
                        r.acc,
                    )
                })
                .collect();
            if let Some(sig) = signing::sign_svg_v4(&svg, signing_cfg, &score_tuples, None) {
                maybe_sig = Some(sig);
                signing::inject_sig_footer(&svg, maybe_sig.as_ref().unwrap())
            } else {
                svg
            }
        } else if signing_cfg.is_usable() {
            if let Some(sig) = signing::sign_svg(&svg, signing_cfg, None) {
                maybe_sig = Some(sig);
                signing::inject_sig_footer(&svg, maybe_sig.as_ref().unwrap())
            } else {
                svg
            }
        } else {
            svg
        };
        let line = maybe_sig.map(|s| signing::build_sig_line_any(&s));
        (signed, line)
    };

    let (bytes, content_type) = render_svg_output_bytes(signed_svg, fmt_code, implicit, &q, &render_permit).await?;

    // 统计：用户自报 BestN 图片生成
    if let Some(stats_handle) = state.stats.as_ref() {
        let extra = serde_json::json!({
            "scores_len": records_len,
            "unlocked": unlocked
        });
        stats_handle.track_feature("bestn_user", "generate_image", None, Some(extra));
    }

    let mut headers = image_content_headers(content_type);
    if let Some(ref line) = sig_header {
        headers.insert("X-Lilith-Sig", line.parse().unwrap());
    }
    Ok((StatusCode::OK, headers, bytes))
}
