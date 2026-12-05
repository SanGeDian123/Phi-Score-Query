use crate::config::AppConfig;
use crate::error::AppError;
use resvg::usvg::{self, Options as UsvgOptions};

use super::MAIN_FONT_NAME;
use super::resources::get_global_font_db;

/// Keep encoded local artwork shared between parsed SVG trees. The renderer
/// also reuses decoded pixels, keyed by their actual content.
fn local_image_resolver() -> usvg::ImageHrefResolver<'static> {
    use std::{path::{Path, PathBuf}, sync::OnceLock, time::SystemTime};

    type Key = (PathBuf, u64, SystemTime);
    static FILES: OnceLock<moka::sync::Cache<Key, usvg::ImageKind>> = OnceLock::new();
    let default = usvg::ImageHrefResolver::default_string_resolver();
    usvg::ImageHrefResolver {
        resolve_string: Box::new(move |href, opts| {
            let path = opts.get_abs_path(Path::new(href));
            if !matches!(path.extension().and_then(|ext| ext.to_str()),
                Some("png" | "jpg" | "jpeg" | "webp" | "gif")) {
                return default(href, opts);
            }
            let meta = std::fs::metadata(&path).ok()?;
            let Ok(stamp) = meta.modified() else { return default(href, opts) };
            let cache = FILES.get_or_init(|| moka::sync::Cache::builder()
                .max_capacity(12 * 1024 * 1024)
                .weigher(|_: &Key, image: &usvg::ImageKind| match image {
                    usvg::ImageKind::PNG(v) | usvg::ImageKind::JPEG(v)
                    | usvg::ImageKind::GIF(v) | usvg::ImageKind::WEBP(v) =>
                        v.len().min(u32::MAX as usize) as u32,
                    usvg::ImageKind::SVG(_) => u32::MAX,
                }).build());
            cache.optionally_get_with((path, meta.len(), stamp), || default(href, opts))
        }),
        ..Default::default()
    }
}

/// 构造 SVG 解析选项，统一字体、语言与性能偏好。
pub(super) fn build_usvg_options() -> Result<UsvgOptions<'static>, AppError> {
    let font_db = get_global_font_db();
    let speed = AppConfig::global().image.optimize_speed;

    Ok(UsvgOptions {
        resources_dir: Some(std::env::current_dir().map_err(|e| {
            AppError::ImageRendererError(format!("Failed to get current dir: {e}"))
        })?),
        fontdb: font_db,
        image_href_resolver: local_image_resolver(),
        font_family: MAIN_FONT_NAME.to_string(),
        font_size: 16.0,
        languages: vec!["zh-CN".to_string(), "en".to_string()],
        shape_rendering: if speed {
            usvg::ShapeRendering::OptimizeSpeed
        } else {
            usvg::ShapeRendering::GeometricPrecision
        },
        text_rendering: if speed {
            usvg::TextRendering::OptimizeSpeed
        } else {
            usvg::TextRendering::OptimizeLegibility
        },
        image_rendering: if speed {
            usvg::ImageRendering::OptimizeSpeed
        } else {
            usvg::ImageRendering::OptimizeQuality
        },
        ..Default::default()
    })
}
