use std::collections::HashMap;
use std::fmt::Write;

use crate::error::AppError;
use crate::features::image::Theme;
use crate::rks_contract::engine;

use super::bn_analysis::{CLASSIC_ANALYSIS_HEIGHT, write_rks_histogram};
use super::bn_background::select_random_background;
use super::bn_card_list::{BnCardSectionsRenderContext, write_score_sections};
use super::bn_defs::{
    BnBackgroundLayerRenderContext, BnDefsRenderContext, write_background_layer, write_defs,
    write_svg_open,
};
use super::bn_layout::BnLayout;
use super::bn_sections::{
    BnFooterRenderContext, BnHeaderRenderContext, write_footer, write_header,
};
use super::bn_theme::BnThemePalette;
use super::svg_error::svg_fmt_error;
use super::phi_plugin::histogram::RksHistogram;
use super::{AvgAcc, PlayerStats, RenderRecord, phi_plugin, template_bn};

// --- SVG 生成函数 ---

#[allow(clippy::trivially_copy_pass_by_ref, clippy::too_many_arguments)]
pub(crate) fn generate_svg_string_with_avg_acc<S>(
    scores: &[RenderRecord],
    stats: &PlayerStats,
    push_acc_map: Option<&HashMap<String, engine::PushAccHint, S>>, // 预先计算的推分提示映射，键为"曲目ID-难度"
    theme: &Theme,                                                  // 渲染主题
    embed_images: bool,
    // 若提供，则将曲绘引用改为可被浏览器访问的 URL（例如 `/_ill`）
    public_illustration_base_url: Option<&str>,
    // 外部模板 ID：对应 `resources/templates/image/bn/{id}.svg.jinja`（为空则使用内置手写 SVG 实现）。
    template_id: Option<&str>,
    avg_acc: &[Option<AvgAcc>],
    header_status: &[String],
    show_classic_minimal_analysis: bool,
) -> Result<String, AppError>
where
    S: std::hash::BuildHasher,
{
    if template_id == Some("phi-plugin") && stats.custom_footer_text.as_deref().is_some_and(|f| f.ends_with("时间回溯模式，仅供娱乐")) {
        return super::phi_plugin_legacy::generate(scores, stats, push_acc_map, *theme, embed_images, public_illustration_base_url);
    }
    if template_id == Some("legacy-b30") && stats.image_title == "B30" {
        return super::phi_plugin_legacy::generate(scores, stats, push_acc_map, *theme, embed_images, public_illustration_base_url);
    }
    if matches!(template_id, Some("phi-plugin" | "noise-domain")) {
        return phi_plugin::generate_phi_plugin_svg(
            scores,
            stats,
            push_acc_map,
            *theme,
            embed_images,
            public_illustration_base_url,
            avg_acc,
            header_status,
            template_id == Some("noise-domain") && stats.image_title == "B30",
        );
    }
    let analysis = show_classic_minimal_analysis
        .then(|| RksHistogram::new(&stats.ap_top_3_scores, scores))
        .flatten();
    if template_id.is_some() {
        return template_bn::generate_bn_svg_with_template(
            scores,
            stats,
            push_acc_map,
            *theme,
            embed_images,
            public_illustration_base_url,
            template_id,
            analysis.as_ref(),
            if show_classic_minimal_analysis { avg_acc } else { &[] },
        );
    }
    let _start_time = std::time::Instant::now();
    let layout = BnLayout::new(scores.len(), stats.ap_top_3_scores.is_empty());
    let width = layout.width;
    let header_height = layout.header_height;
    let footer_height = layout.footer_height;
    let total_height = layout.total_height + if stats.image_title == "B19" { 18 } else { 0 };

    let palette = BnThemePalette::from_theme(theme);
    // 预分配 SVG 字符串容量，减少多次分配与拷贝
    let mut svg = String::with_capacity(200_000);
    let t0 = std::time::Instant::now();

    let background = select_random_background(
        theme,
        embed_images,
        public_illustration_base_url,
        width,
        total_height,
        palette.normal_card_stroke_color.clone(),
    );
    let prepared_background = if total_height > 2048 {
        background.source_path.as_deref().and_then(|path|
            super::resource_scaled::get_blurred_background_data_uri(path, width, total_height, 10.0))
    } else { None };
    let background_is_blurred = prepared_background.is_some();
    let background_image_href = prepared_background.or(background.image_href);
    let normal_card_stroke_color = background.normal_card_stroke_color;

    let analysis_height = if analysis.is_some() { CLASSIC_ANALYSIS_HEIGHT } else { 0 };
    write_svg_open(&mut svg, width, total_height, analysis_height)?;
    let defs_timing = write_defs(BnDefsRenderContext {
        svg: &mut svg,
        theme,
        palette: &palette,
        normal_card_stroke_color: &normal_card_stroke_color,
        started_at: &t0,
    })?;
    let t_defs = defs_timing.style_elapsed;
    let t_after_defs = defs_timing.defs_elapsed;
    let backdrop_join = total_height - 8;
    if analysis.is_some() {
        // Fold within the original backdrop so both halves have texture across
        // the join, even when the old viewport edge lands on a fractional pixel.
        // The cuts use the same coordinate and do not blend partially clipped pixels.
        // Leave the inner viewport unclipped: the two outer clips own the cut.
        let continuation_height = total_height + analysis_height - backdrop_join;
        writeln!(
            svg,
            r#"<defs>
<clipPath id="classic-b30-backdrop-top"><rect width="{width}" height="{backdrop_join}" shape-rendering="crispEdges"/></clipPath>
<clipPath id="classic-b30-backdrop-bottom"><rect y="{backdrop_join}" width="{width}" height="{continuation_height}" shape-rendering="crispEdges"/></clipPath>
<g id="classic-b30-backdrop">
<svg width="{width}" height="{total_height}" viewBox="0 0 {width} {total_height}" overflow="visible">"#,
        )
        .map_err(svg_fmt_error)?;
    }
    write_background_layer(BnBackgroundLayerRenderContext {
        svg: &mut svg,
        theme,
        background_image_href,
        background_is_blurred,
    })?;
    if analysis.is_some() {
        writeln!(
            svg,
            r##"</svg></g></defs>
<use href="#classic-b30-backdrop" clip-path="url(#classic-b30-backdrop-top)"/>
<g clip-path="url(#classic-b30-backdrop-bottom)">
<use href="#classic-b30-backdrop" transform="translate(0 {}) scale(1 -1)"/>
</g>"##,
            2 * backdrop_join,
        )
        .map_err(svg_fmt_error)?;
    }

    write_header(BnHeaderRenderContext {
        svg: &mut svg,
        stats,
        width,
        header_height,
        card_stroke_color: palette.card_stroke_color,
        text_secondary_color: palette.text_secondary_color,
    })?;

    let card_timings = write_score_sections(BnCardSectionsRenderContext {
        svg: &mut svg,
        scores,
        stats,
        push_acc_map,
        avg_acc: if show_classic_minimal_analysis { avg_acc } else { &[] },
        layout: &layout,
        theme,
        embed_images,
        public_illustration_base_url,
        started_at: &t0,
    })?;
    let t_after_ap = card_timings.after_ap_elapsed;
    let t_after_main = card_timings.after_main_elapsed;

    if let Some(analysis) = &analysis {
        write_rks_histogram(&mut svg, analysis, &palette, width, layout.main_card_padding_outer,
            total_height - footer_height + 17, true)?;
    }
    write_footer(BnFooterRenderContext {
        svg: &mut svg,
        stats,
        width,
        total_height: total_height + analysis_height,
        footer_height,
    })?;

    writeln!(svg, "</svg>").map_err(svg_fmt_error)?;

    // 分段计时日志：defs/ap/main/total
    tracing::info!(
        "SVG生成分段: defs={:?}, ap={:?}, main={:?}, 总计={:?}",
        t_defs,
        t_after_ap.saturating_sub(t_after_defs),
        t_after_main.saturating_sub(t_after_ap),
        t0.elapsed(),
    );

    Ok(svg)
}
