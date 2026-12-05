use std::fs;
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};

use resvg::usvg::fontdb;

const FONTS_DIR: &str = "resources/fonts";
pub(super) const PHI_PLUGIN_FONT_NAME: &str = "PhiPluginPHI";

// 全局字体数据库单例
static GLOBAL_FONT_DB: OnceLock<Arc<fontdb::Database>> = OnceLock::new();

/// 初始化全局字体数据库
fn init_global_font_db() -> Arc<fontdb::Database> {
    let mut font_db = fontdb::Database::new();
    font_db.load_system_fonts();

    // 加载自定义字体
    let fonts_dir = PathBuf::from(FONTS_DIR);
    load_bundled_fonts(&mut font_db, &fonts_dir);
    Arc::new(font_db)
}

fn load_bundled_fonts(font_db: &mut fontdb::Database, fonts_dir: &std::path::Path) {
    let Ok(entries) = fs::read_dir(fonts_dir) else { return };
    let mut phi_face = None;
    for entry in entries.flatten() {
        let path = entry.path();
        if !matches!(path.extension().and_then(|s| s.to_str()), Some("ttf" | "otf")) {
            continue;
        }
        // usvg asks for font data for each glyph outline. Keeping bundled
        // fonts resident avoids opening and mapping the same file per glyph.
        match fs::read(&path) {
            Ok(bytes) => {
                let faces = font_db.load_font_source(fontdb::Source::Binary(Arc::new(bytes)));
                if phi_face.is_none() {
                    phi_face = faces.iter().filter_map(|id| font_db.face(*id)).find(|face| {
                        face.families.iter().any(|(name, _)| name == super::MAIN_FONT_NAME)
                    }).cloned();
                }
            }
            Err(error) => tracing::error!(?path, %error, "Failed to load bundled font"),
        }
    }
    if let Some(mut face) = phi_face {
        let language = face.families[0].1;
        face.families = vec![(PHI_PLUGIN_FONT_NAME.to_string(), language)];
        font_db.push_face_info(face);
    }
}

/// 获取全局字体数据库
pub(super) fn get_global_font_db() -> Arc<fontdb::Database> {
    GLOBAL_FONT_DB.get_or_init(init_global_font_db).clone()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn phi_alias_resolves_to_the_bundled_upstream_font() {
        let mut db = fontdb::Database::new();
        let fonts_dir = PathBuf::from(FONTS_DIR);
        load_bundled_fonts(&mut db, &fonts_dir);
        let id = db
            .query(&fontdb::Query {
                families: &[fontdb::Family::Name(PHI_PLUGIN_FONT_NAME)],
                ..Default::default()
            })
            .expect("upstream PHI font alias must be registered");
        let original = db.query(&fontdb::Query {
            families: &[fontdb::Family::Name(super::super::MAIN_FONT_NAME)],
            ..Default::default()
        }).unwrap();
        match (&db.face(id).unwrap().source, &db.face(original).unwrap().source) {
            (fontdb::Source::Binary(a), fontdb::Source::Binary(b)) => assert!(Arc::ptr_eq(a, b)),
            _ => panic!("Both names must share the resident bundled font"),
        }
    }
}
