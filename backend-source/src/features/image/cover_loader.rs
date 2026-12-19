use std::path::PathBuf;

use once_cell::sync::OnceCell;

use crate::config::AppConfig;

/// 获取曲绘资源目录
pub fn covers_dir() -> PathBuf {
    static COVERS_DIR: OnceCell<PathBuf> = OnceCell::new();
    COVERS_DIR
        .get_or_init(|| AppConfig::global().illustration_path())
        .clone()
}

// Artwork arrives independently of the save, sometimes after the catalog update.
pub(super) fn cache_revision() -> String {
    let root = covers_dir();
    let stamp = |folder: &str| {
        root.join(folder).metadata().ok()
            .and_then(|m| m.modified().ok())
            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
            .map_or(0, |d| d.as_nanos())
    };
    format!("{}-{}", stamp("illLow"), stamp("ill"))
}
