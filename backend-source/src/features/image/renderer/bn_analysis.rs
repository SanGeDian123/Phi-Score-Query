use std::fmt::Write;

use resvg::usvg::fontdb::{Family, Query, Weight};

use crate::error::AppError;

use super::bn_theme::BnThemePalette;
use super::phi_plugin::histogram::RksHistogram;
use super::resources::get_global_font_db;
use super::svg_error::svg_fmt_error;
use super::{AvgAcc, MAIN_FONT_NAME};

pub(super) const CLASSIC_ANALYSIS_HEIGHT: u32 = 304;
pub(super) const MINIMAL_ANALYSIS_HEIGHT: u32 = 324;

pub(super) fn avg_acc_value(avg: Option<AvgAcc>) -> Option<String> {
    avg.filter(|value| (0.0..=100.0).contains(&value.acc))
        .map(|value| format!("{:.2}%", value.acc))
}

pub(super) fn fits_next_to(
    existing: &str,
    existing_size: f64,
    existing_weight: u16,
    added: &str,
    added_size: f64,
    available_width: f64,
) -> bool {
    let existing = font_width(existing, existing_size, existing_weight);
    let added = font_width(added, added_size, 400);
    matches!((existing, added), (Some(a), Some(b)) if a + b + 6.0 <= available_width)
}

fn font_width(text: &str, size: f64, weight: u16) -> Option<f64> {
    let fonts = get_global_font_db();
    let id = fonts.query(&Query {
        families: &[Family::Name(MAIN_FONT_NAME)],
        weight: Weight(weight),
        ..Query::default()
    })?;
    fonts.with_face_data(id, |bytes, index| {
        let face = ttf_parser::Face::parse(bytes, index).ok()?;
        let mut advance = 0.0_f64;
        let mut right = 0.0_f64;
        for ch in text.chars() {
            let glyph = face.glyph_index(ch)?;
            if let Some(bounds) = face.glyph_bounding_box(glyph) {
                right = right.max(advance + f64::from(bounds.x_max));
            }
            advance += f64::from(face.glyph_hor_advance(glyph)?);
        }
        Some(advance.max(right) / f64::from(face.units_per_em()) * size)
    })?
}

pub(super) fn write_rks_histogram(
    svg: &mut String,
    histogram: &RksHistogram,
    palette: &BnThemePalette,
    width: u32,
    margin: u32,
    y: u32,
    classic: bool,
) -> Result<(), AppError> {
    let panel_width = f64::from(width - 2 * margin);
    let title_x = if classic { 22.0 } else { 0.0 };
    let title_right = panel_width - title_x;
    let plot_left = 62.0;
    let plot_right = panel_width - if classic { 28.0 } else { 22.0 };
    let top = if classic { 73.0 } else { 83.0 };
    let bottom = if classic { 224.0 } else { 251.0 };
    let plot_height = bottom - top;
    let title_y = if classic { 35.0 } else { 34.0 };
    let legend_y = if classic { 269.0 } else { 300.0 };
    let secondary = palette.text_secondary_color;
    let accent = palette.fc_stroke_color;
    let grid = palette.card_stroke_color;
    let average = histogram.average;
    let count = histogram.slots.len();
    writeln!(
        svg,
        r#"<g id="b30-rks-histogram" transform="translate({margin} {y})" fill="{secondary}" style="font-family:'{MAIN_FONT_NAME}',sans-serif">"#
    )
    .map_err(svg_fmt_error)?;
    if classic {
        writeln!(
            svg,
            r#"<rect width="{panel_width}" height="282" rx="9" fill="{}" stroke="{grid}"/>"#,
            palette.card_bg_color
        )
        .map_err(svg_fmt_error)?;
    }
    writeln!(
        svg,
        r#"<text x="{title_x}" y="{title_y}" font-size="21" fill="{text}">等效 RKS 直方图</text>
<text x="{average_label_x}" y="{title_y}" font-size="13" text-anchor="end">平均 RKS</text>
<text x="{title_right}" y="{title_y}" font-size="26" fill="{text}" text-anchor="end">{average:.4}</text>
<path d="M{title_x} {rule_y} H{title_right}" stroke="{grid}"/>
<path d="M{plot_left} {top} V{bottom} H{plot_right}" fill="none" stroke="{secondary}" opacity=".55"/>"#,
        text = palette.text_color,
        average_label_x = title_right - 128.0,
        rule_y = title_y + 16.0,
    )
    .map_err(svg_fmt_error)?;

    for (value, position) in histogram.ticks() {
        let y = bottom - plot_height * position;
        writeln!(
            svg,
            r#"<path d="M{plot_left} {y:.2} H{plot_right}" stroke="{grid}" stroke-dasharray="4 4"/>
<text x="{:.1}" y="{:.2}" font-size="12" text-anchor="end">{value:.2}</text>"#,
            plot_left - 8.0,
            y + 4.0,
        )
        .map_err(svg_fmt_error)?;
    }

    let slot_width = (plot_right - plot_left - 10.0) / count as f64;
    let bar_width = slot_width * 0.72;
    for (index, slot) in histogram.slots.iter().enumerate() {
        let x = plot_left + 9.0 + slot_width * (index as f64 + 0.5);
        let height = (histogram.position(slot.rks) * plot_height).max(2.0);
        let (fill, opacity) = if slot.is_phi { (secondary, ".5") } else { (accent, "1") };
        writeln!(
            svg,
            r#"<g class="histogram-slot" data-slot="{label}" data-rks="{rks:.8}">
<rect x="{bar_x:.2}" y="{bar_y:.2}" width="{bar_width:.2}" height="{height:.2}" fill="{fill}" opacity="{opacity}"/>
<text transform="translate({x:.2} {label_y}) rotate(45)" font-size="11">{label}</text></g>"#,
            label = slot.label,
            rks = slot.rks,
            bar_x = x - bar_width / 2.0,
            bar_y = bottom - height,
            label_y = bottom + 7.0,
        )
        .map_err(svg_fmt_error)?;
    }

    let average_y = bottom - histogram.position(average) * plot_height;
    let legend_x = title_right - 238.0;
    writeln!(
        svg,
        r#"<path class="histogram-average" d="M{plot_left} {average_y:.2} H{plot_right}" stroke="{text}" stroke-width="1"/>
<text x="{plot_right}" y="{:.2}" text-anchor="end" font-size="11" fill="{text}">AVG {average:.4}</text>
<g transform="translate({legend_x} {legend_y})" font-size="11">
<rect y="-9" width="9" height="9" fill="{secondary}" opacity=".5"/><text x="13">P1-P3</text>
<rect x="63" y="-9" width="9" height="9" fill="{accent}"/><text x="76">B1-B27</text>
<text x="238" text-anchor="end">{count} 个有效槽位</text>
</g></g>"#,
        average_y - 5.0,
        text = palette.text_color,
    )
    .map_err(svg_fmt_error)
}
