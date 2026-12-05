use std::{fmt::Write, sync::OnceLock};

use resvg::usvg::fontdb::{Family, Query};

use crate::error::AppError;

use super::{PHI_PLUGIN_FONT_NAME, escape_xml, svg_fmt_error};

const CHARACTERS: &str = "0123456789.%-无法推分";
pub(super) const FONT_SIZE: f64 = 12.0;

struct Glyph {
    advance: f64,
    outline: String,
}

pub(super) struct SuggestFont {
    scale: f64,
    glyphs: Vec<(char, Glyph)>,
}

impl SuggestFont {
    pub(super) fn bundled() -> Option<&'static Self> {
        static FONT: OnceLock<Option<SuggestFont>> = OnceLock::new();
        FONT.get_or_init(Self::load).as_ref()
    }

    fn load() -> Option<Self> {
        let fonts = super::super::resources::get_global_font_db();
        let id = fonts.query(&Query {
            families: &[Family::Name(PHI_PLUGIN_FONT_NAME)],
            ..Default::default()
        })?;
        fonts
            .with_face_data(id, |bytes, index| {
                let face = ttf_parser::Face::parse(bytes, index).ok()?;
                let scale = FONT_SIZE / f64::from(face.units_per_em());
                let glyphs = CHARACTERS
                    .chars()
                    .map(|ch| {
                        let id = face.glyph_index(ch)?;
                        let advance = f64::from(face.glyph_hor_advance(id)?);
                        let mut path = Outline(String::new());
                        face.outline_glyph(id, &mut path)?;
                        Some((
                            ch,
                            Glyph {
                                advance,
                                outline: path.0,
                            },
                        ))
                    })
                    .collect::<Option<_>>()?;
                Some(Self { scale, glyphs })
            })
            .flatten()
    }

    pub(super) fn write_defs(&self, svg: &mut String) -> Result<(), AppError> {
        svg.push_str("<defs>\n");
        for (ch, glyph) in &self.glyphs {
            writeln!(
                svg,
                r#"<path id="phi-suggest-{:x}" d="{}"/>"#,
                *ch as u32, glyph.outline,
            )
            .map_err(svg_fmt_error)?;
        }
        svg.push_str("</defs>\n");
        Ok(())
    }

    pub(super) fn measure(&self, label: &str) -> Option<f64> {
        label.chars().try_fold(0.0, |sum, ch| {
            Some(sum + self.glyph(ch)?.advance * self.scale)
        })
    }

    pub(super) fn write_label(
        &self,
        svg: &mut String,
        x: f64,
        label: &str,
    ) -> Result<(), AppError> {
        // Use the same outlines in the SVG and in resvg, regardless of installed
        // system fonts. The stroke synthesizes bold from the upstream regular face.
        writeln!(
            svg,
            r##"<g class="suggest" role="img" aria-label="{label}" transform="translate({x:.2} 83) scale({scale} -{scale})" fill="#fff" stroke="#fff" stroke-width="{stroke}" stroke-linejoin="round" paint-order="stroke"><title>{label}</title>"##,
            label = escape_xml(label),
            scale = self.scale,
            stroke = 0.5 / self.scale,
        )
        .map_err(svg_fmt_error)?;
        let mut offset = 0.0;
        for ch in label.chars() {
            let glyph = self
                .glyph(ch)
                .expect("the label was measured with this font");
            writeln!(
                svg,
                r##"<use xlink:href="#phi-suggest-{:x}" x="{offset}"/>"##,
                ch as u32
            )
            .map_err(svg_fmt_error)?;
            offset += glyph.advance;
        }
        svg.push_str("</g>");
        Ok(())
    }

    fn glyph(&self, ch: char) -> Option<&Glyph> {
        self.glyphs
            .iter()
            .find_map(|(key, glyph)| (*key == ch).then_some(glyph))
    }
}

struct Outline(String);

impl ttf_parser::OutlineBuilder for Outline {
    fn move_to(&mut self, x: f32, y: f32) {
        write!(self.0, "M{x} {y}").unwrap();
    }

    fn line_to(&mut self, x: f32, y: f32) {
        write!(self.0, "L{x} {y}").unwrap();
    }

    fn quad_to(&mut self, x1: f32, y1: f32, x: f32, y: f32) {
        write!(self.0, "Q{x1} {y1} {x} {y}").unwrap();
    }

    fn curve_to(&mut self, x1: f32, y1: f32, x2: f32, y2: f32, x: f32, y: f32) {
        write!(self.0, "C{x1} {y1} {x2} {y2} {x} {y}").unwrap();
    }

    fn close(&mut self) {
        self.0.push('Z');
    }
}
