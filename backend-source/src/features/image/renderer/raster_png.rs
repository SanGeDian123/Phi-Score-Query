use crate::config::AppConfig;
use crate::error::AppError;

use std::io::Write;
use super::raster_surface::{RasterScene, STRIP_HEIGHT};

/// 按目标宽度下采样后编码为 PNG（未提供则使用 SVG 原始宽度）
pub(super) fn render_svg_to_png_scaled(
    svg_data: &str,
    is_user_generated: bool,
    target_width: Option<u32>,
) -> Result<Vec<u8>, AppError> {
    let scene = RasterScene::parse(svg_data, target_width)?;
    // Encoded PNG is compressed. Never reserve a second full RGBA canvas.
    let mut out = Vec::new();
    {
        let mut encoder = png::Encoder::new(&mut out, scene.width, scene.height);
        encoder.set_color(png::ColorType::Rgba);
        encoder.set_depth(png::BitDepth::Eight);
        if AppConfig::global().image.optimize_speed {
            encoder.set_compression(png::Compression::Fast);
            // Cheap row differences greatly reduce smooth backgrounds and repeated card rows.
            // This changes compression only: every RGBA pixel and output dimension is retained.
            encoder.set_filter(png::FilterType::Up);
        } else {
            encoder.set_compression(png::Compression::Default);
            encoder.set_filter(png::FilterType::Paeth);
        }
        let mut writer = encoder
            .write_header()
            .map_err(|e| AppError::ImageRendererError(format!("PNG write_header error: {e}")))?;
        if !scene.uses_strips() {
            let mut pixmap = scene.render_full()?;
            if is_user_generated { pixmap.data_mut()[..4].copy_from_slice(&[0x01, 0x02, 0x03, 0xFF]); }
            writer.write_image_data(pixmap.data()).map_err(|e| AppError::ImageRendererError(format!("PNG write_image_data error: {e}")))?;
        } else {
            let stride = scene.width as usize * 4;
            let mut stream = writer.stream_writer().map_err(|e| AppError::ImageRendererError(format!("PNG stream error: {e}")))?;
            let mut strips = (0..scene.height).step_by(STRIP_HEIGHT as usize).map(|top| {
                let rows = STRIP_HEIGHT.min(scene.height - top);
                scene.render_strip(top, rows).map(|(strip, offset)| (top, rows, strip, offset))
            });
            let mut encode = |(top, rows, mut strip, offset): (u32, u32, resvg::tiny_skia::Pixmap, usize)| {
                if is_user_generated && top == 0 {
                    strip.data_mut()[offset..offset + 4].copy_from_slice(&[0x01, 0x02, 0x03, 0xFF]);
                }
                stream.write_all(&strip.data()[offset..offset + rows as usize * stride])
                    .map_err(|e| AppError::ImageRendererError(format!("PNG strip error: {e}")))
            };
            if scene.pipeline_png {
                // Rasterize the next strip while deflating the previous one. No queued pixmaps.
                std::thread::scope(|scope| {
                    let (tx, rx) = std::sync::mpsc::sync_channel(0);
                    let mut producer = strips.clone();
                    let worker = std::thread::Builder::new().spawn_scoped(scope, move || {
                        for strip in &mut producer {
                            if tx.send(strip).is_err() { break; }
                        }
                    });
                    // Fall back to serial encoding when no thread is available.
                    if worker.is_err() {
                        return strips.try_for_each(|strip| strip.and_then(&mut encode));
                    }
                    rx.into_iter().try_for_each(|strip| strip.and_then(&mut encode))
                })?;
            } else {
                strips.try_for_each(|strip| strip.and_then(&mut encode))?;
            }
            stream.finish().map_err(|e| AppError::ImageRendererError(format!("PNG stream finish error: {e}")))?;
        }
        writer
            .finish()
            .map_err(|e| AppError::ImageRendererError(format!("PNG finish error: {e}")))?;
    }
    Ok(out)
}


#[cfg(test)]
mod speed_tests {
    use super::*;
    #[test]
    fn pipelined_b30_has_identical_png_and_first_pixel_marker() {
        let _ = AppConfig::init_global();
        let svg = r##"<svg xmlns="http://www.w3.org/2000/svg" width="64" height="2103"><rect width="64" height="2103" fill="#3080f0"/><circle cx="32" cy="1024" r="26" fill="white"/></svg>"##;
        let expected = render_svg_to_png_scaled(svg, true, None).unwrap();
        for style in ["legacy", "noise"] {
            let tagged = svg.replacen("<svg ", &format!(r#"<svg data-psq-b30="{style}" "#), 1);
            assert_eq!(render_svg_to_png_scaled(&tagged, true, None).unwrap(), expected);
        }
    }

    #[test]
    fn fast_png_keeps_every_pixel_and_reduces_report_transfer_size() {
        let _=AppConfig::init_global();
        let svg=r##"<svg xmlns="http://www.w3.org/2000/svg" width="720" height="1200"><defs><linearGradient id="g" x2="1" y2="1"><stop stop-color="#172330"/><stop offset="1" stop-color="#6587a5"/></linearGradient></defs><rect width="720" height="1200" fill="url(#g)"/><rect x="45" y="100" width="630" height="125" fill="#334455"/><rect x="45" y="500" width="630" height="125" fill="#334455"/></svg>"##;
        let scene=RasterScene::parse(svg,None).unwrap();
        let expected=scene.render_full().unwrap();
        let output=render_svg_to_png_scaled(svg,false,None).unwrap();
        let decoded=image::load_from_memory(&output).unwrap().to_rgba8();
        assert_eq!(decoded.as_raw(),expected.data());
        let mut old=Vec::new();
        { let mut encoder=png::Encoder::new(&mut old,720,1200);encoder.set_color(png::ColorType::Rgba);encoder.set_compression(png::Compression::Fast);encoder.set_filter(png::FilterType::NoFilter);
          encoder.write_header().unwrap().write_image_data(expected.data()).unwrap(); }
        assert!(output.len()<old.len());
        eprintln!("lossless PNG row filter: previous={} bytes optimized={} bytes",old.len(),output.len());
    }
}
