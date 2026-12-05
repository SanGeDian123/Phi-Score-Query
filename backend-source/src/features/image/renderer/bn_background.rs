use rand::prelude::*;

use crate::features::image::Theme;

use super::resources::{
    get_blur_background_files, get_inverse_color_from_path_cached, get_scaled_image_data_uri,
};
use super::urls::get_image_href;

pub(super) struct BnBackgroundSelection {
    pub(super) source_path: Option<std::path::PathBuf>,
    pub(super) image_href: Option<String>,
    pub(super) normal_card_stroke_color: String,
}

#[allow(clippy::trivially_copy_pass_by_ref)]
pub(super) fn select_random_background(
    theme: &Theme,
    embed_images: bool,
    public_illustration_base_url: Option<&str>,
    width: u32,
    total_height: u32,
    normal_card_stroke_color: String,
) -> BnBackgroundSelection {
    let mut selection = BnBackgroundSelection {
        source_path: None,
        image_href: None,
        normal_card_stroke_color,
    };

    let Some(random_path) = random_background_path() else { return selection };

    if let Theme::White = theme
        && let Some(inverse_color) = get_inverse_color_from_path_cached(random_path)
    {
        selection.normal_card_stroke_color = inverse_color;
        tracing::info!(
            "使用背景反色作为卡片边框: {}",
            selection.normal_card_stroke_color
        );
    }

    selection.source_path = Some(random_path.to_owned());
    selection.image_href = background_href(random_path, embed_images, public_illustration_base_url, width, total_height);
    tracing::info!("使用随机背景图: {}", random_path.display());

    selection
}

fn random_background_path() -> Option<&'static std::path::Path> {
    get_blur_background_files().choose(&mut rand::thread_rng()).map(|p| p.as_path())
}

fn background_href(path: &std::path::Path, embed: bool, base: Option<&str>, width: u32, height: u32) -> Option<String> {
    let href = get_image_href(path, embed, base)?;
    if embed && !href.starts_with("data:") {
        return get_scaled_image_data_uri(path, width, height).or(Some(href));
    }
    Some(href)
}

/// These templates do not use the cover's inverse colour. Prepare only the
/// selected representation, retaining the original href as a failure fallback.
pub(super) fn phi_background(embed: bool, base: Option<&str>, width: u32, height: u32, preblur: bool) -> (Option<String>, bool) {
    let Some(path) = random_background_path() else { return (None, false) };
    if preblur && height > 2048 {
        let h = (f64::from(height) * 1.2).round() as u32;
        if let Some(uri) = super::resource_scaled::get_blurred_background_data_uri(path, 1440, h, 20.0) {
            return (Some(uri), true);
        }
    }
    (background_href(path, embed, base, width, height), false)
}
