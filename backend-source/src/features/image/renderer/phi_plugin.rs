use std::collections::{BTreeSet, HashMap};
use std::fmt::Write;
use std::fs;
use std::path::PathBuf;
use std::sync::OnceLock;

use base64::{Engine as _, engine::general_purpose::STANDARD as BASE64};
use chrono::Duration;
use sha2::{Digest as _, Sha256};

use crate::config::AppConfig;
use crate::error::AppError;
use crate::features::image::Theme;
use crate::rks_contract::engine;

use super::bn_background::phi_background;
use super::bn_card_acc::{pre_calculated_push_acc_for_score, resolve_push_acc_hint};
use super::bn_card_cover::resolve_card_cover_href;
use super::resources::get_scaled_image_data_uri;
use super::resource_fonts::PHI_PLUGIN_FONT_NAME;
use super::score::to_engine_record;
use super::svg_error::svg_fmt_error;
use super::template_shared::truncate_with_ellipsis;
use super::text::escape_xml;
use super::{MAIN_FONT_NAME, PlayerStats, RenderRecord};

pub(super) mod histogram;
pub(super) mod comprehensive;
mod suggest_font;

// The upstream Phi-Plugin HTML is authored on a 1200 px canvas. These values
// intentionally mirror b19.css instead of sharing the dimensions of the other
// score-image templates.
const WIDTH: u32 = 1200;
const CARD_GAP_X: f64 = 35.0;
const CARD_STEP_X: f64 = 395.0;
const CARD_HEIGHT: f64 = 100.0;
const BP30_ROW_GAP: f64 = 24.0; // .song and .over_flow margin-bottom: 2% of 1200 px
const DIVIDER_HEIGHT: f64 = 30.0;
const ANALYSIS_PANEL_MARGIN: f64 = 20.0; // .b30-analysis-row margin-top

#[derive(Clone, Copy)]
struct RankPalette {
    primary: &'static str,
}

#[derive(Clone, Copy)]
pub(crate) struct AvgAcc {
    pub(crate) acc: f64,
    pub(crate) stronger_band: bool,
}

pub(super) fn generate_phi_plugin_svg<S>(
    scores: &[RenderRecord],
    stats: &PlayerStats,
    push_acc_map: Option<&HashMap<String, engine::PushAccHint, S>>,
    _theme: Theme,
    embed_images: bool,
    public_illustration_base_url: Option<&str>,
    avg_acc: &[Option<AvgAcc>],
    header_status: &[String],
    noise: bool,
) -> Result<String, AppError>
where
    S: std::hash::BuildHasher,
{
    let is_p30 = stats.image_title.eq_ignore_ascii_case("P30");
    let is_best_n = stats.image_title.starts_with("Best ");
    let custom_p30 = is_p30 && stats.is_user_generated && !stats.ap_top_3_scores.is_empty();
    let has_ap_section = if is_best_n {
        false
    } else if is_p30 && !custom_p30 {
        !scores.is_empty()
    } else {
        !stats.ap_top_3_scores.is_empty()
    };
    let bp30_layout = !is_best_n;
    let (first_y, card_step_y) = if bp30_layout {
        (176.0, CARD_HEIGHT + BP30_ROW_GAP)
    } else {
        (175.0, 125.0)
    };
    let main_y = if has_ap_section { first_y + card_step_y } else { first_y };
    let core_count = if is_best_n { scores.len() } else { scores.len().min(27) };
    let overflow_count = scores.len().saturating_sub(core_count);
    let core_rows = core_count.div_ceil(3);
    let overflow_rows = overflow_count.div_ceil(3);
    let divider_y = main_y + core_rows as f64 * card_step_y;
    let overflow_y = divider_y + DIVIDER_HEIGHT + BP30_ROW_GAP;
    let content_bottom = if overflow_count > 0 {
        overflow_y + overflow_rows as f64 * card_step_y
    } else {
        divider_y
    };
    let histogram = (!is_p30 && !is_best_n)
        .then(|| histogram::RksHistogram::new(&stats.ap_top_3_scores, scores))
        .flatten();
    let analysis_panel_y = content_bottom + DIVIDER_HEIGHT + BP30_ROW_GAP + ANALYSIS_PANEL_MARGIN;
    let image_content_end = if histogram.is_some() {
        analysis_panel_y + histogram::HEIGHT
    } else {
        content_bottom
    };
    let total_height = (image_content_end + 45.0).ceil().max(520.0) as u32;
    let palette = rank_palette(
        stats
            .challenge_rank
            .as_ref()
            .map(|(color, _)| color.as_str()),
    );
    let engine_records: Vec<engine::RksRecord> =
        scores.iter().filter_map(to_engine_record).collect();
    let (background, already_blurred) = phi_background(
        embed_images, public_illustration_base_url, WIDTH, total_height, true,
    );

    let marker = if noise { r#" data-psq-b30="noise""# } else { "" };
    let mut svg = String::with_capacity(if noise { 450_000 } else { 260_000 });
    writeln!(
        svg,
        r##"<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"{marker} width="{WIDTH}" height="{total_height}" viewBox="0 0 {WIDTH} {total_height}">"##,
    )
    .map_err(svg_fmt_error)?;
    write_defs(&mut svg)?;
    if noise {
        svg.push_str(include_str!("phi_plugin/noise_defs.svg"));
    }
    if bp30_layout && let Some(font) = suggest_font::SuggestFont::bundled() {
        font.write_defs(&mut svg)?;
    }
    let perfect_top = if is_p30 && !custom_p30 {
        scores
    } else {
        stats.ap_top_3_scores.as_slice()
    };
    let perfect_top = if has_ap_section {
        &perfect_top[..perfect_top.len().min(3)]
    } else {
        &[]
    };
    let grades: BTreeSet<_> = scores.iter().chain(perfect_top).map(grade_for).collect();
    svg.push_str("<defs>");
    for grade in grades {
        if let Some(icon) = grade_icon_data_uri(grade) {
            // icon is a locally encoded PNG data URI, safe inside an XML attribute.
            writeln!(svg, r##"<image id="phi-grade-{grade}" href="{icon}" x="166.2" y="36.94" width="35.28" height="63" preserveAspectRatio="xMinYMin meet" filter="url(#icon-glow)"/>"##)
                .map_err(svg_fmt_error)?;
        }
    }
    svg.push_str("</defs>");
    write_background(&mut svg, background.as_deref(), total_height, already_blurred)?;
    if noise {
        svg.push_str(r##"<use xlink:href="#player-noise-fringe"/><use xlink:href="#stats-noise-fringe"/>"##);
        for (i, (x,y)) in [(22,34),(56,48),(697,102),(720,137),(1100,75),(1156,109),(1091,153)].iter().enumerate() {
            writeln!(svg, r##"<use xlink:href="#noise-fragment-{}" transform="translate({x} {y}) rotate({})"/>"##, i % 4, i * 60).map_err(svg_fmt_error)?;
        }
    }
    let data_right = write_header(&mut svg, stats, palette, noise)?;
    if is_p30 {
        write_header_status(&mut svg, &["All Perfect Mode"], data_right)?;
    } else if !header_status.is_empty() {
        write_header_status(&mut svg, header_status, data_right)?;
    }
    if is_best_n {
        writeln!(svg, r##"<text x="1120" y="167" text-anchor="end" class="data-text">{}</text>"##,
            escape_xml(&stats.image_title)).map_err(svg_fmt_error)?;
    }

    if has_ap_section {
        for (index, score) in perfect_top.iter().enumerate() {
            write_card(
                &mut svg,
                score,
                index,
                CARD_GAP_X + index as f64 * CARD_STEP_X,
                first_y,
                true,
                false,
                bp30_layout,
                None,
                push_acc_map,
                &engine_records,
                noise,
                embed_images,
                public_illustration_base_url,
            )?;
        }
    }

    for (index, score) in scores.iter().take(core_count).enumerate() {
        let col = index % 3;
        let row = index / 3;
        write_card(
            &mut svg,
            score,
            index,
            CARD_GAP_X + col as f64 * CARD_STEP_X,
            main_y + row as f64 * card_step_y,
            false,
            custom_p30,
            bp30_layout,
            avg_acc.get(index).copied().flatten(),
            push_acc_map,
            &engine_records,
            noise,
            embed_images,
            public_illustration_base_url,
        )?;
    }

    if overflow_count > 0 {
        write_section_divider(&mut svg, divider_y, "OVER FLOW")?;
        for (offset, score) in scores.iter().skip(core_count).enumerate() {
            let col = offset % 3;
            let row = offset / 3;
            write_card(
                &mut svg,
                score,
                core_count + offset,
                CARD_GAP_X + col as f64 * CARD_STEP_X,
                overflow_y + row as f64 * card_step_y,
                false,
                custom_p30,
                bp30_layout,
                avg_acc.get(core_count + offset).copied().flatten(),
                push_acc_map,
                &engine_records,
                noise,
                embed_images,
                public_illustration_base_url,
            )?;
        }
    }

    if let Some(histogram) = histogram {
        write_section_divider(&mut svg, content_bottom, "B30 数据分析")?;
        if noise {
            writeln!(svg, r##"<use xlink:href="#histogram-noise-fringe" y="{analysis_panel_y}"/>"##).map_err(svg_fmt_error)?;
        }
        histogram.write_svg(&mut svg, analysis_panel_y, noise)?;
    }

    let footer = stats
        .custom_footer_text
        .as_deref()
        .unwrap_or("Phi Score Query");
    writeln!(
        svg,
        r##"<text x="{x}" y="{y}" class="footer">{}</text></svg>"##,
        super::text::psq_footer_xml(footer, &(WIDTH - 26).to_string(), !is_best_n),
        x = WIDTH - 26,
        y = total_height - if is_best_n { 15 } else { 33 },
    )
    .map_err(svg_fmt_error)?;
    Ok(svg)
}

fn write_defs(svg: &mut String) -> Result<(), AppError> {
    writeln!(
        svg,
        r##"<defs>
<linearGradient id="phi-bg" x1="0" y1="0" x2="1" y2="1"><stop stop-color="#111822"/><stop offset=".52" stop-color="#202a34"/><stop offset="1" stop-color="#0a1118"/></linearGradient>
<linearGradient id="cover-placeholder" x1="0" y1="0" x2="1" y2="1"><stop stop-color="#39464d"/><stop offset=".5" stop-color="#12191d"/><stop offset="1" stop-color="#050708"/></linearGradient>
<filter id="background-blur" x="-15%" y="-10%" width="130%" height="120%"><feGaussianBlur stdDeviation="20"/></filter>
<filter id="card-shadow" x="-35%" y="-50%" width="170%" height="200%" color-interpolation-filters="sRGB"><feDropShadow result="phi-shadow-alpha" dx="2" dy="4" stdDeviation="10" flood-color="#000" flood-opacity=".333333"/></filter>
<filter id="card-edge-halo" filterUnits="userSpaceOnUse" x="101" y="-35" width="285" height="170" color-interpolation-filters="sRGB"><feDropShadow result="phi-shadow-alpha" dx="0" dy="0" stdDeviation="10" flood-color="#fff" flood-opacity=".666667"/></filter>
<filter id="card-edge-halo-gold" filterUnits="userSpaceOnUse" x="101" y="-35" width="285" height="170" color-interpolation-filters="sRGB"><feDropShadow result="phi-shadow-alpha" dx="0" dy="0" stdDeviation="10" flood-color="#ffd700" flood-opacity=".666667"/></filter>
<filter id="section-glow" filterUnits="userSpaceOnUse" x="-35" y="-30" width="1270" height="110" color-interpolation-filters="sRGB"><feDropShadow result="phi-shadow-alpha" dx="0" dy="0" stdDeviation="10" flood-color="#fff" flood-opacity=".666667"/></filter>
<filter id="icon-glow" x="-100%" y="-100%" width="300%" height="300%" color-interpolation-filters="sRGB"><feDropShadow result="phi-shadow-alpha" dx="0" dy="0" stdDeviation="10" flood-color="#fff" flood-opacity=".733333"/></filter>
<style>
text{{font-family:'{}','Microsoft YaHei',sans-serif;fill:#fff}} .player-name{{font-size:30px}} .meta{{font-size:14px}} .table{{font-size:15px;text-anchor:middle}} .challenge-level{{font-size:27px;text-anchor:middle}} .header-rks{{font-size:20px;fill:#111;text-anchor:middle}} .data-text{{font-size:13px}} .card-title{{font-size:15px;text-anchor:middle}} .score{{font-size:24px;text-anchor:middle}} .acc{{font-size:16px;text-anchor:middle}} .suggest{{font-family:'{}','Microsoft YaHei',sans-serif;font-size:12.5px;font-weight:400;text-anchor:middle}} .rank-tag{{font-size:12px;fill:#111;text-anchor:middle}} .diff-org{{font-size:12px;text-anchor:middle}} .diff-rks{{font-size:13px;text-anchor:middle}} .footer{{font-size:12px;fill:#c8ced1;text-anchor:end}} .overflow{{font-family:'Aldrich','{}',sans-serif;font-size:25px;font-style:italic;letter-spacing:2px;text-anchor:middle}}
</style></defs>"##,
        MAIN_FONT_NAME,
        MAIN_FONT_NAME,
        MAIN_FONT_NAME,
    )
    .map_err(svg_fmt_error)
}

fn write_background(
    svg: &mut String,
    image_href: Option<&str>,
    total_height: u32,
    already_blurred: bool,
) -> Result<(), AppError> {
    writeln!(
        svg,
        r##"<rect width="100%" height="100%" fill="url(#phi-bg)"/>"##,
    )
    .map_err(svg_fmt_error)?;
    if let Some(href) = image_href {
        let filter = if already_blurred { "" } else { " filter=\"url(#background-blur)\"" };
        writeln!(
            svg,
            r##"<image href="{}" x="-120" y="{:.1}" width="1440" height="{:.1}" preserveAspectRatio="xMidYMid slice"{filter}/>"##,
            escape_xml(href),
            -f64::from(total_height) * 0.1,
            f64::from(total_height) * 1.2,
        )
        .map_err(svg_fmt_error)?;
    }
    writeln!(
        svg,
        r##"<rect width="100%" height="100%" fill="#000" opacity=".5"/>"##,
    )
    .map_err(svg_fmt_error)
}

fn write_header(
    svg: &mut String,
    stats: &PlayerStats,
    palette: RankPalette,
    noise: bool,
) -> Result<f64, AppError> {
    let player_name =
        truncate_with_ellipsis(stats.player_name.as_deref().unwrap_or("Phigros Player"), 24);
    let update_text = (stats.update_time + Duration::hours(8))
        .format("%Y %b.%d %H:%M:%S")
        .to_string();
    let level = stats
        .challenge_rank
        .as_ref()
        .map_or("--", |(_, level)| {
            let level = level.trim_start_matches('0');
            if level.is_empty() { "0" } else { level }
        });
    let data = stats
        .data_string
        .as_deref()
        .unwrap_or("Data --")
        .trim_start_matches("Data:")
        .trim()
        .replace("GiB", "GB")
        .replace("MiB", "MB")
        .replace("KiB", "KB");
    let data = truncate_with_ellipsis(&data, 28);
    let data_width = (44.0 + data.chars().count() as f64 * 7.2).clamp(112.0, 270.0);
    let counts = stats.grade_counts;
    let rank_color = stats
        .challenge_rank
        .as_ref()
        .map(|(color, _)| color.as_str());

    // Header geometry follows b19.css: 7% player block, 22% record block,
    // 12% right margin, and the shared height*0.3 double-slant clipping rule.
    writeln!(
        svg,
        r##"<path d="M117.84 51.6 H684 L662.16 124.4 H96 Z" fill="#050708" fill-opacity=".68"/><path d="M789.6 32 H1056 L1022.4 144 H756 Z" fill="#050708" fill-opacity=".68"/><path d="M789.6 32 L756 144 L760 144 L793.6 32 Z" fill="#fff"/>"##,
    )
    .map_err(svg_fmt_error)?;

    if noise {
        svg.push_str(r##"<path d="M117.84 51.6 H684 L662.16 124.4 H96 Z M789.6 32 H1056 L1022.4 144 H756 Z" fill="url(#noise-surface)" fill-opacity=".94"/>"##);
    }
    if let Some(avatar_href) = player_avatar_data_uri(stats.player_avatar.as_deref()) {
        writeln!(
            svg,
            r##"<clipPath id="phi-avatar-cut"><path d="M108 48 H244 L220 128 H84 Z"/></clipPath><image href="{}" x="84" y="48" width="160" height="80" preserveAspectRatio="xMidYMid slice" clip-path="url(#phi-avatar-cut)"/>"##,
            escape_xml(&avatar_href),
        )
        .map_err(svg_fmt_error)?;
    }

    if let Some(plate_href) = challenge_plate_data_uri(rank_color) {
        writeln!(
            svg,
            r##"<image href="{}" x="246" y="61" width="64" height="31.5" preserveAspectRatio="none"/><text x="278" y="80" class="challenge-level">{}</text>"##,
            escape_xml(plate_href),
            escape_xml(level),
        )
        .map_err(svg_fmt_error)?;
    } else {
        writeln!(
            svg,
            r##"<path d="M255.45 61 H310 L300.55 92.5 H246 Z" fill="{}"/><text x="278" y="80" class="challenge-level">{}</text>"##,
            palette.primary,
            escape_xml(level),
        )
        .map_err(svg_fmt_error)?;
    }

    writeln!(
        svg,
        r##"<path d="M230.2 94 H331 L323.8 118 H223 Z" fill="#fff"/><text x="277" y="113" class="header-rks">{:.4}</text><text x="684" y="45" class="meta" text-anchor="end">{}</text><text x="505" y="98" class="player-name" text-anchor="middle">{}</text>"##,
        stats.real_rks.unwrap_or(0.0),
        escape_xml(&update_text),
        escape_xml(&player_name),
    )
    .map_err(svg_fmt_error)?;

    let data_right = 77.0 + data_width;
    if noise && (data_right - 265.0).abs() < 0.05 {
        svg.push_str(r##"<use xlink:href="#storage-noise-fringe"/>"##);
    }
    writeln!(
        svg,
        r##"<path d="M83 133 H{data_right:.1} L{data_end:.1} 153 H77 Z" fill="#050708" fill-opacity=".7"/>"##,
        data_end = data_right - 6.0,
    )
    .map_err(svg_fmt_error)?;
    if let Some(icon) = phi_plugin_asset_data_uri("data.png") {
        writeln!(
            svg,
            r##"<image href="{}" x="86" y="136" width="25" height="15" preserveAspectRatio="xMidYMid meet"/>"##,
            escape_xml(icon),
        )
        .map_err(svg_fmt_error)?;
    }
    writeln!(
        svg,
        r##"<text x="115" y="148" class="data-text">{}</text>"##,
        escape_xml(&data),
    )
    .map_err(svg_fmt_error)?;

    write_record_row(svg, 53.0, &["\\", "AT", "IN", "HD", "EZ"], 802.5)?;
    write_record_row(
        svg,
        81.0,
        &[
            "C".to_string(),
            counts.at.c.to_string(),
            counts.in_.c.to_string(),
            counts.hd.c.to_string(),
            counts.ez.c.to_string(),
        ],
        799.0,
    )?;
    write_record_row(
        svg,
        109.0,
        &[
            "FC".to_string(),
            counts.at.fc.to_string(),
            counts.in_.fc.to_string(),
            counts.hd.fc.to_string(),
            counts.ez.fc.to_string(),
        ],
        795.5,
    )?;
    write_record_row(
        svg,
        137.0,
        &[
            "Phi".to_string(),
            counts.at.p.to_string(),
            counts.in_.p.to_string(),
            counts.hd.p.to_string(),
            counts.ez.p.to_string(),
        ],
        792.0,
    )?;
    Ok(data_right)
}

fn write_header_status(
    svg: &mut String,
    labels: &[impl AsRef<str>],
    data_right: f64,
) -> Result<(), AppError> {
    use resvg::usvg::fontdb::{Family, Query};

    // Phi-Plugin's spInfoBox lines up with the data box and uses the same 20px
    // height and 6px slant, inset 4% from the player block's right edge.
    const RIGHT: f64 = 660.0;
    const PADDING: f64 = 20.8;
    let fonts = super::resources::get_global_font_db();
    let font = fonts.query(&Query { families: &[Family::Name(MAIN_FONT_NAME)], ..Default::default() });
    let widths: Vec<f64> = font
        .and_then(|id| fonts.with_face_data(id, |bytes, index| {
            let face = ttf_parser::Face::parse(bytes, index).ok()?;
            let units = f64::from(face.units_per_em());
            Some(labels.iter().map(|label| {
                label.as_ref().chars().map(|ch| {
                    face.glyph_index(ch)
                        .and_then(|glyph| face.glyph_hor_advance(glyph))
                        .map_or(0.6, |advance| f64::from(advance) / units)
                }).sum()
            }).collect())
        }).flatten())
        .unwrap_or_else(|| labels.iter().map(|label| title_visual_width(label.as_ref())).collect());
    let width_sum = widths.iter().sum::<f64>();
    let padding_sum = PADDING * widths.len() as f64;
    let font_size = ((RIGHT - data_right - 6.0 - padding_sum) / width_sum).min(16.0);
    let mut left = RIGHT - (width_sum * font_size + padding_sum);

    svg.push_str(
        r##"<defs>
<linearGradient id="phi-status-gradient" x1="0" y1="0" x2="1" y2="0"><stop stop-color="#ff8080"/><stop offset=".5" stop-color="#ffd380"/><stop offset="1" stop-color="#ffff80"/></linearGradient>
<filter id="phi-status-text-shadow"><feDropShadow dx="1" dy="1" stdDeviation="0" flood-color="#fff"/></filter>
</defs>
<g id="phi-player-status">
"##,
    );
    for (label, width) in labels.iter().zip(widths) {
        let right = left + width * font_size + PADDING;
        let text_x = (left + right) / 2.0 - 0.8;
        writeln!(
            svg,
            r##"<path d="M{top_left:.2} 133 H{right:.2} L{bottom_right:.2} 153 H{left:.2} Z" fill="url(#phi-status-gradient)"/><text x="{text_x:.2}" y="148" text-anchor="middle" style="font-size:{font_size:.2}px;fill:#000" filter="url(#phi-status-text-shadow)">{}</text>"##,
            escape_xml(label.as_ref()),
            top_left = left + 6.0,
            bottom_right = right - 6.0,
        )
        .map_err(svg_fmt_error)?;
        left = right;
    }
    svg.push_str("</g>\n");
    Ok(())
}

fn write_record_row<T: AsRef<str>>(
    svg: &mut String,
    y: f64,
    values: &[T; 5],
    start_x: f64,
) -> Result<(), AppError> {
    for (index, value) in values.iter().enumerate() {
        writeln!(
            svg,
            r##"<text x="{:.1}" y="{y:.1}" class="table">{}</text>"##,
            start_x + index as f64 * 48.0,
            escape_xml(value.as_ref()),
        )
        .map_err(svg_fmt_error)?;
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn write_card<S>(
    svg: &mut String,
    score: &RenderRecord,
    index: usize,
    x: f64,
    y: f64,
    is_ap_card: bool,
    p30_main: bool,
    bp30_layout: bool,
    avg_acc: Option<AvgAcc>,
    push_acc_map: Option<&HashMap<String, engine::PushAccHint, S>>,
    engine_records: &[engine::RksRecord],
    noise: bool,
    embed_images: bool,
    public_illustration_base_url: Option<&str>,
) -> Result<(), AppError>
where
    S: std::hash::BuildHasher,
{
    let difficulty = score.difficulty.to_ascii_uppercase();
    let difficulty_fill = match difficulty.as_str() {
        "AT" => "#6e6e6e",
        "HD" => "#00b0f0",
        "EZ" => "#92d050",
        _ => "#ff0000",
    };
    let (info_fill, info_border) = if difficulty == "AT" {
        ("#f00000", "#ff0000")
    } else {
        ("#00b7f0", "#00b7f0")
    };
    let rank_label = if is_ap_card {
        format!("P{}", index + 1)
    } else if p30_main {
        format!("P{}", index + 4)
    } else {
        format!("#{}", index + 1)
    };
    let (title_lines, title_font_size) = layout_song_title(&score.song_name);
    let score_text = score
        .score
        .map_or_else(|| "N/A".to_string(), |value| format!("{:.0}", value));
    let grade = grade_for(score);
    let push_hint = if score.acc >= 100.0 {
        Some(engine::PushAccHint::AlreadyPhi)
    } else {
        resolve_push_acc_hint(
            score,
            pre_calculated_push_acc_for_score(score, push_acc_map),
            engine_records,
        )
    };
    let push_text = push_acc_text(push_hint);
    let push_fill = push_acc_fill(push_hint);
    let cover_href = resolve_card_cover_href(
        &score.song_id,
        embed_images,
        public_illustration_base_url,
        180.0,
        95.0,
    );
    let clip_id = format!("phi-cover-{}-{}", if is_ap_card { "p" } else { "b" }, index);
    let card_halo_filter = if is_ap_card {
        "card-edge-halo-gold"
    } else if index < 27 {
        "card-edge-halo"
    } else {
        "card-shadow"
    };

    writeln!(svg, r##"<g transform="translate({x:.1} {y:.1})">"##).map_err(svg_fmt_error)?;

    // The score panel is the translucent rectangular layer from b19.css. It
    // deliberately overlaps the illustration and has only a right accent line.
    if noise {
        let tile = (index * 5 + index / 6 + if is_ap_card { 3 } else { 0 }) % 6;
        writeln!(svg, r##"<use xlink:href="#noise-frame-{tile}" x="126" y="-6"/><use xlink:href="#noise-fragment-{}" transform="translate(359 {}) scale(.7)"/><use xlink:href="#noise-fragment-{}" transform="translate({} 105) scale(.63)"/><g class="phi-info-panel">"##,
            tile % 4, 12 + index * 19 % 70, (tile + 1) % 4, 44 + index * 47 % 260).map_err(svg_fmt_error)?;
    } else {
        writeln!(
            svg,
            r##"<g class="phi-info-panel" filter="url(#{card_halo_filter})"><rect x="141" y="5" width="204.6" height="90" fill="{info_fill}" fill-opacity=".30"/><path d="M345.6 5 V95" stroke="{info_border}" stroke-width="3"/>"##,
        )
        .map_err(svg_fmt_error)?;
    }
    let title_line_gap = title_font_size + 1.0;
    let title_start_y = if title_lines.len() > 1 {
        25.0 - title_line_gap / 2.0
    } else {
        25.0
    };
    for (line_index, line) in title_lines.iter().enumerate() {
        writeln!(
            svg,
            r##"<text x="259" y="{:.1}" class="card-title" style="font-size:{title_font_size:.1}px">{}</text>"##,
            title_start_y + line_index as f64 * title_line_gap,
            escape_xml(line),
        )
        .map_err(svg_fmt_error)?;
    }
    if grade_icon_data_uri(grade).is_some() {
        writeln!(svg, r##"<use xlink:href="#phi-grade-{grade}"/>"##)
        .map_err(svg_fmt_error)?;
    } else {
        writeln!(
            svg,
            r##"<text x="186" y="68" font-size="30" text-anchor="middle">{}</text>"##,
            escape_xml(grade),
        )
        .map_err(svg_fmt_error)?;
    }
    if bp30_layout {
        write_bp30_score_details(svg, &score_text, score.acc, &push_text, push_fill)?;
    } else {
        writeln!(
            svg,
            r##"<text x="268.5" y="58" class="score">{}</text><path d="M206 65 H339" stroke="#fff" stroke-width="2"/><text x="233.2" y="84" class="acc">{:.2}%</text><rect x="268.5" y="71" width="70.5" height="16" rx="8" fill="{push_fill}" fill-opacity=".94"/><circle cx="279" cy="79" r="2.8" fill="none" stroke="#fff" stroke-width="1.6"/><text x="308" y="82.6" class="suggest">{}</text></g>"##,
            escape_xml(&score_text),
            score.acc,
            escape_xml(&push_text),
        )
        .map_err(svg_fmt_error)?;
    }

    // The illustration uses the same full parallelogram clipping formula as
    // .clip-box: both the left and right edges slope by height*0.3.
    writeln!(
        svg,
        r##"<g class="phi-illustration" filter="url(#card-shadow)"><path d="M28.476 2.54 H180 L151.524 97.46 H0 Z" fill="url(#cover-placeholder)"/><clipPath id="{clip_id}"><path d="M28.476 2.54 H180 L151.524 97.46 H0 Z"/></clipPath>"##,
    )
    .map_err(svg_fmt_error)?;
    if let Some(href) = cover_href {
        writeln!(
            svg,
            r##"<image href="{}" x="0" y="2.54" width="180" height="94.92" preserveAspectRatio="xMidYMid slice" clip-path="url(#{clip_id})"/>"##,
            escape_xml(&href),
        )
        .map_err(svg_fmt_error)?;
    }

    // Number and difficulty badges are complete double-slanted
    // parallelograms; their negative margin mirrors the HTML positioning.
    writeln!(
        svg,
        r##"<path d="M1.08 0 H28.8 L24.12 15.6 H-3.6 Z" fill="#fff"/><text x="12.6" y="12" class="rank-tag">{}</text><path d="M-14.004 68.68 H36 L26.604 100 H-23.4 Z" fill="{difficulty_fill}"/><text x="6.3" y="82.5" class="diff-org">{} {:.1}</text><text x="6.3" y="97" class="diff-rks">{:.2}</text></g>"##,
        escape_xml(&rank_label),
        escape_xml(&difficulty),
        score.difficulty_value,
        score.rks,
    )
    .map_err(svg_fmt_error)?;
    if let Some(avg_acc) = avg_acc {
        write_avg_acc(svg, score.acc, avg_acc)?;
    }
    writeln!(svg, "</g>").map_err(svg_fmt_error)
}

fn write_bp30_score_details(
    svg: &mut String,
    score: &str,
    acc: f64,
    push_text: &str,
    push_fill: &str,
) -> Result<(), AppError> {
    use resvg::usvg::fontdb::{Family, Query};
    use suggest_font::{FONT_SIZE, SuggestFont};

    const PILL_X: f64 = 268.515625;
    const PILL_WIDTH: f64 = 70.546875;
    const TIP_SIZE: f64 = 9.0;
    const TIP_MARGIN: f64 = 3.0;
    let font_and_width = SuggestFont::bundled()
        .and_then(|font| font.measure(push_text).map(|width| (font, width)));
    let text_width = font_and_width.map_or_else(
        || {
            // Keep text renderable if the runtime is missing the bundled face.
            let fonts = super::resources::get_global_font_db();
            let width = fonts
                .query(&Query {
                    families: &[
                        Family::Name(MAIN_FONT_NAME),
                        Family::Name("Microsoft YaHei"),
                        Family::SansSerif,
                    ],
                    weight: resvg::usvg::fontdb::Weight::BOLD,
                    ..Default::default()
                })
                .and_then(|id| {
                    fonts
                        .with_face_data(id, |bytes, index| {
                            let face = ttf_parser::Face::parse(bytes, index).ok()?;
                            let units = f64::from(face.units_per_em());
                            Some(push_text.chars().map(|ch| {
                                face.glyph_index(ch)
                                    .and_then(|glyph| face.glyph_hor_advance(glyph))
                                    .map_or(0.6, |advance| f64::from(advance) / units)
                            }).sum::<f64>())
                        })
                        .flatten()
                })
                .unwrap_or_else(|| title_visual_width(push_text));
            width * FONT_SIZE
        },
        |(_, width)| width,
    );
    // .suggest has no padding. Its two children have three space-evenly gaps.
    let tip_width = TIP_SIZE + 2.0 * TIP_MARGIN;
    let gap = ((PILL_WIDTH - tip_width - text_width) / 3.0).max(0.0);
    let tip_x = PILL_X + gap + TIP_MARGIN + TIP_SIZE / 2.0;
    let text_x = PILL_X + 2.0 * gap + tip_width;

    write!(
        svg,
        r##"<text x="268.52" y="54.5" class="score">{}</text><path d="M201.5 64.5 H335.55" stroke="#fff" stroke-width="2"/><text x="233.24" y="84" class="acc">{acc:.2}%</text><rect x="{PILL_X:.2}" y="70.5" width="{PILL_WIDTH:.2}" height="15" rx="7.5" fill="{push_fill}" fill-opacity=".94"/><circle cx="{tip_x:.2}" cy="78" r="3.5" fill="none" stroke="#fff" stroke-width="2"/>"##,
        escape_xml(score),
    )
    .map_err(svg_fmt_error)?;
    if let Some((font, _)) = font_and_width {
        font.write_label(svg, text_x, push_text)?;
    } else {
        write!(
            svg,
            r##"<text x="{text_x:.2}" y="83" class="suggest" style="font-size:{FONT_SIZE}px;font-weight:700;font-synthesis:none;text-anchor:start" stroke="#fff" stroke-width=".5" stroke-linejoin="round" paint-order="stroke">{}</text>"##,
            escape_xml(push_text),
        )
        .map_err(svg_fmt_error)?;
    }
    svg.push_str("</g>\n");
    Ok(())
}

fn write_avg_acc(svg: &mut String, player_acc: f64, avg: AvgAcc) -> Result<(), AppError> {
    // The type, color and 17 px slanted strip follow Phi-Plugin's b19.css.
    let (kind, background, opacity, accent, rotation) = match (avg.stronger_band, player_acc < avg.acc) {
        (false, true) => ("lower", "#6e002e", 0.675, "#ff667d", 180),
        (false, false) => ("higher", "#9b8400", 0.478, "#ffff66", 0),
        (true, true) => ("hyper", "#00b0f0", 0.302, "#00b0f0", 90),
        (true, false) => ("finished", "#00f044", 0.302, "#00f044", 0),
    };
    let text = format!("Avg: {:.4}%", avg.acc);
    let width = 29.0 + text.len() as f64 * 7.1;
    writeln!(
        svg,
        r##"<g class="phi-avg-acc {kind}" transform="translate(28.5 -14)">
<path d="M5.1 0 H{width:.1} L{right:.1} 17 H0 Z" fill="{background}" fill-opacity="{opacity}"/>
<path d="M5.1 0 H8 L2.9 17 H0 Z" fill="{accent}"/>
<text x="21" y="12.5" font-size="12" style="font-family:'{PHI_PLUGIN_FONT_NAME}','{MAIN_FONT_NAME}',sans-serif">{text}</text>"##,
        right = width - 5.1,
    )
    .map_err(svg_fmt_error)?;
    let icon = if kind == "finished" {
        "M10.8 8.8 L13.6 11.2 L18.5 6"
    } else {
        "M11.2 8 L14.5 4.7 L17.8 8 M11.2 11.2 L14.5 7.9 L17.8 11.2"
    };
    writeln!(
        svg,
        r##"<path d="{icon}" transform="rotate({rotation} 14.5 8.5)" fill="none" stroke="{accent}" stroke-width="1.25" stroke-linejoin="round" stroke-linecap="round"/></g>"##,
    )
    .map_err(svg_fmt_error)
}

fn write_section_divider(svg: &mut String, y: f64, title: &str) -> Result<(), AppError> {
    // Browser measurements of the original 1200 px flex row: 456 px side boxes,
    // space-evenly gaps, 15 px stripes centered in a 30 px row and 5.5 px bevels.
    let analysis = title == "B30 数据分析";
    let title_width = if analysis { 159.78125 } else { 154.0 };
    let gap = (f64::from(WIDTH) - 912.0 - title_width) / 4.0;
    let inset = (456.0 - 448.875) / 2.0;
    writeln!(svg, r##"<g class="phi-section-divider" transform="translate(0 {y:.1})" filter="url(#section-glow)">"##).map_err(svg_fmt_error)?;
    let widths = [228.0, 114.0, 57.0, 28.5, 14.25, 7.125];
    for (start, reverse) in [(gap + inset, false), (3.0 * gap + 456.0 + title_width + inset, true)] {
        let mut x = start;
        for index in 0..6 {
            let width = widths[if reverse { 5 - index } else { index }];
            writeln!(svg, r##"<path d="M{:.3} 7.5 H{:.3} L{:.3} 22.5 H{:.3} Z" fill="#fff"/>"##,
                x + 5.5, x + width, x + width - 5.5, x).map_err(svg_fmt_error)?;
            x += width;
        }
    }
    // Original baselines are 23/24 px below the row top.
    // Synthesize the browser's italic shear explicitly; resvg does not do it.
    if analysis {
        writeln!(svg, r##"<g class="phi-analysis-heading" transform="matrix(1 0 -.25 1 600 24)">
<text x="-79.889" y="0" font-size="25" style="font-family:Aldrich;font-style:normal;text-anchor:start;letter-spacing:0">B30</text>
<text x="-20.111" y="0" font-size="25" style="font-family:{PHI_PLUGIN_FONT_NAME};font-style:normal;text-anchor:start;letter-spacing:0">数据分析</text></g></g>"##).map_err(svg_fmt_error)
    } else {
        writeln!(svg, r##"<text x="-77" y="0" class="overflow" transform="matrix(1 0 -.25 1 600 23)" style="font-family:Aldrich;font-style:normal;text-anchor:start;letter-spacing:0">{}</text></g>"##,
            escape_xml(title)).map_err(svg_fmt_error)
    }
}

fn push_acc_text(hint: Option<engine::PushAccHint>) -> String {
    match hint {
        Some(engine::PushAccHint::TargetAcc { acc }) => format!("{acc:.2}%"),
        Some(engine::PushAccHint::PhiOnly) => "100.00%".to_string(),
        Some(engine::PushAccHint::AlreadyPhi | engine::PushAccHint::Unreachable) => {
            "无法推分".to_string()
        }
        None => "--".to_string(),
    }
}

fn layout_song_title(title: &str) -> (Vec<String>, f64) {
    const TITLE_WIDTH: f64 = 180.0;
    const NORMAL_FONT_SIZE: f64 = 15.0;
    const WRAPPED_MAX_FONT_SIZE: f64 = 12.0;
    const MIN_FONT_SIZE: f64 = 8.5;

    let title = title.trim();
    if title_visual_width(title) * NORMAL_FONT_SIZE <= TITLE_WIDTH {
        return (vec![title.to_string()], NORMAL_FONT_SIZE);
    }

    let chars: Vec<char> = title.chars().collect();
    let mut best: Option<(f64, String, String)> = None;
    for split in 1..chars.len() {
        let left: String = chars[..split]
            .iter()
            .collect::<String>()
            .trim_end()
            .to_string();
        let right: String = chars[split..]
            .iter()
            .collect::<String>()
            .trim_start()
            .to_string();
        if left.is_empty() || right.is_empty() {
            continue;
        }
        let left_width = title_visual_width(&left);
        let right_width = title_visual_width(&right);
        let boundary_penalty = if chars[split - 1].is_whitespace()
            || chars[split].is_whitespace()
            || matches!(chars[split - 1], '-' | '/' | ':' | '：' | '·')
        {
            0.0
        } else {
            100.0
        };
        let score = (left_width - right_width).abs() + boundary_penalty;
        if best
            .as_ref()
            .is_none_or(|(best_score, _, _)| score < *best_score)
        {
            best = Some((score, left, right));
        }
    }

    let (_, left, right) = best.unwrap_or_else(|| (0.0, title.to_string(), String::new()));
    let max_width = title_visual_width(&left).max(title_visual_width(&right));
    let font_size = (TITLE_WIDTH / max_width).clamp(MIN_FONT_SIZE, WRAPPED_MAX_FONT_SIZE);
    let lines = if right.is_empty() {
        vec![left]
    } else {
        vec![left, right]
    };
    let lines=lines.into_iter().map(|mut line| {
        if title_visual_width(&line)*font_size > TITLE_WIDTH {
            while !line.is_empty() && title_visual_width(&format!("{line}…"))*font_size > TITLE_WIDTH {line.pop();}
            line.push('…');
        }
        line
    }).collect();
    (lines, font_size)
}

fn title_visual_width(text: &str) -> f64 {
    text.chars()
        .map(|ch| {
            if ch.is_whitespace() {
                0.35
            } else if ch.is_ascii_punctuation() {
                0.45
            } else if ch.is_ascii() {
                0.60
            } else {
                1.0
            }
        })
        .sum()
}

fn push_acc_fill(hint: Option<engine::PushAccHint>) -> &'static str {
    let target_acc = match hint {
        Some(engine::PushAccHint::TargetAcc { acc }) => Some(acc),
        Some(engine::PushAccHint::PhiOnly) => Some(100.0),
        Some(engine::PushAccHint::AlreadyPhi | engine::PushAccHint::Unreachable) | None => None,
    };
    match target_acc {
        None => "#384349",
        Some(acc) if acc >= 99.7 => "#8D5ABF",
        Some(acc) if acc >= 99.5 => "#4FC5C5",
        Some(acc) if acc >= 99.0 => "#56C67A",
        Some(acc) if acc >= 98.5 => "#C99C65",
        Some(_) => "#CD5257",
    }
}

pub(super) fn grade_for(score: &RenderRecord) -> &'static str {
    let value = score.score.unwrap_or_default();
    if value >= 1_000_000.0 || score.acc >= 100.0 {
        "AP"
    } else if score.is_fc {
        "FC"
    } else if value >= 960_000.0 {
        "V"
    } else if value >= 920_000.0 {
        "S"
    } else if value >= 880_000.0 {
        "A"
    } else if value >= 820_000.0 {
        "B"
    } else if value >= 700_000.0 {
        "C"
    } else {
        "F"
    }
}

fn rank_palette(rank_color: Option<&str>) -> RankPalette {
    match rank_color {
        Some("Green") => RankPalette { primary: "#17b85c" },
        Some("Blue") => RankPalette { primary: "#168ee4" },
        Some("Gold") => RankPalette { primary: "#d29a20" },
        Some("Rainbow") => RankPalette { primary: "#a75cff" },
        _ => RankPalette { primary: "#d22436" },
    }
}

fn player_avatar_data_uri(avatar_name: Option<&str>) -> Option<String> {
    let avatar_name = avatar_name?.trim();
    if avatar_name.is_empty() {
        return None;
    }
    let avatar_dir = std::env::var_os("APP_AVATAR_DIR")
        .map(PathBuf::from)
        .or_else(|| {
            std::env::current_exe()
                .ok()?
                .parent()?
                .parent()?
                .parent()
                .map(|root| root.join("avatar"))
        })?;
    let hash = hex::encode(Sha256::digest(avatar_name.as_bytes()));
    get_scaled_image_data_uri(&avatar_dir.join(format!("{hash}.png")), 320, 160)
}

fn phi_plugin_asset_data_uri(file: &str) -> Option<&'static str> {
    static ASSETS: OnceLock<HashMap<&'static str, String>> = OnceLock::new();
    ASSETS
        .get_or_init(|| {
            let base = AppConfig::global()
                .resources_path()
                .join("templates")
                .join("image")
                .join("bn")
                .join("phi_plugin_assets");
            [
                "grade_ap.png",
                "grade_v.png",
                "grade_s.png",
                "grade_a.png",
                "grade_b.png",
                "grade_c.png",
                "grade_f.png",
                "grade_fc.png",
                "challenge_green.png",
                "challenge_blue.png",
                "challenge_red.png",
                "challenge_gold.png",
                "challenge_rainbow.png",
                "data.png",
            ]
            .into_iter()
            .filter_map(|file| {
                fs::read(base.join(file)).ok().map(|bytes| {
                    (
                        file,
                        format!("data:image/png;base64,{}", BASE64.encode(bytes)),
                    )
                })
            })
            .collect()
        })
        .get(file)
        .map(String::as_str)
}

pub(super) fn grade_icon_data_uri(grade: &str) -> Option<&'static str> {
    let file = match grade {
        "AP" => "grade_ap.png",
        "FC" => "grade_fc.png",
        "V" => "grade_v.png",
        "S" => "grade_s.png",
        "A" => "grade_a.png",
        "B" => "grade_b.png",
        "C" => "grade_c.png",
        "F" => "grade_f.png",
        _ => return None,
    };
    phi_plugin_asset_data_uri(file)
}

pub(super) fn challenge_plate_data_uri(rank_color: Option<&str>) -> Option<&'static str> {
    let file = match rank_color? {
        "Green" => "challenge_green.png",
        "Blue" => "challenge_blue.png",
        "Red" => "challenge_red.png",
        "Gold" => "challenge_gold.png",
        "Rainbow" => "challenge_rainbow.png",
        _ => return None,
    };
    phi_plugin_asset_data_uri(file)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn record(score: f64, acc: f64) -> RenderRecord {
        RenderRecord {
            song_id: "test".to_string(),
            song_name: "Test".to_string(),
            difficulty: "IN".to_string(),
            score: Some(score),
            acc,
            rks: 15.0,
            difficulty_value: 15.0,
            is_fc: false,
        }
    }

    #[test]
    fn grade_thresholds_follow_phi_plugin_cards() {
        assert_eq!(grade_for(&record(1_000_000.0, 100.0)), "AP");
        assert_eq!(grade_for(&record(960_000.0, 96.0)), "V");
        assert_eq!(grade_for(&record(920_000.0, 92.0)), "S");
        assert_eq!(grade_for(&record(880_000.0, 88.0)), "A");
    }

    #[test]
    fn full_combo_uses_the_blue_fc_icon_grade() {
        let mut score = record(975_000.0, 98.0);
        score.is_fc = true;
        assert_eq!(grade_for(&score), "FC");
    }

    #[test]
    fn push_acc_colors_follow_requested_thresholds() {
        use engine::PushAccHint::{AlreadyPhi, TargetAcc, Unreachable};

        assert_eq!(push_acc_fill(Some(AlreadyPhi)), "#384349");
        assert_eq!(push_acc_fill(Some(Unreachable)), "#384349");
        assert_eq!(push_acc_fill(Some(TargetAcc { acc: 99.7 })), "#8D5ABF");
        assert_eq!(push_acc_fill(Some(TargetAcc { acc: 99.5 })), "#4FC5C5");
        assert_eq!(push_acc_fill(Some(TargetAcc { acc: 99.0 })), "#56C67A");
        assert_eq!(push_acc_fill(Some(TargetAcc { acc: 98.5 })), "#C99C65");
        assert_eq!(push_acc_fill(Some(TargetAcc { acc: 98.499 })), "#CD5257");
    }

    #[test]
    fn long_song_titles_wrap_without_ellipsis_and_preserve_all_text() {
        let title = "Labyrinth in Kowloon: Walled World";
        let (lines, font_size) = layout_song_title(title);

        assert_eq!(lines.len(), 2);
        assert_eq!(lines.join(" "), title);
        assert!(lines.iter().all(|line| !line.contains("...")));
        assert!(font_size < 15.0);
    }

    #[test]
    fn challenge_rank_changes_background_palette() {
        assert_eq!(rank_palette(Some("Green")).primary, "#17b85c");
        assert_eq!(rank_palette(Some("Rainbow")).primary, "#a75cff");
        assert_eq!(rank_palette(Some("Red")).primary, "#d22436");
    }
}
