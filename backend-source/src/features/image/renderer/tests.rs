use super::urls::{
    ExternalIllustrationDirMode, build_remote_illustration_url_with_options,
    remote_illustration_dir_for_category, to_public_url_for_base, to_somnia_public_url_for_base,
};
use super::{
    PlayerStats, RenderRecord, SongRenderData, Theme, generate_song_svg_string,
    generate_svg_string, render_svg_unified,
};
use chrono::Utc;
use sha2::{Digest as _, Sha256};
use std::fs;
use std::path::PathBuf;
use std::sync::OnceLock;

#[test]
fn custom_phi_plugin_p30_has_36_unique_numbered_cards() {
    ensure_config_inited();
    let all: Vec<RenderRecord> = (0..36).map(|i| RenderRecord {
        song_id: format!("custom-{i}"), song_name: format!("UniqueSong{i:02}"),
        difficulty: "IN".into(), score: Some(1_000_000.0), acc: 100.0,
        rks: 18.0 - i as f64 * 0.1, difficulty_value: 18.0 - i as f64 * 0.1, is_fc: true,
    }).collect();
    let stats = PlayerStats {
        image_title: "P30".into(), ap_top_3_avg: Some(17.9), best_27_avg: Some(16.4),
        real_rks: Some(16.55), player_name: Some("Custom P30".into()), player_avatar: None,
        update_time: Utc::now(), n: 36, ap_top_3_scores: all[..3].to_vec(),
        challenge_rank: None, data_string: None, grade_counts: Default::default(),
        custom_footer_text: Some("该B/P30内容由用户自定义".into()), is_user_generated: true,
    };
    let svg = generate_svg_string::<std::collections::hash_map::RandomState>(
        &all[3..], &stats, None, &Theme::Black, true, None, Some("phi-plugin"),
    ).unwrap();
    for i in 0..36 {
        assert_eq!(svg.matches(&format!("UniqueSong{i:02}")).count(), 1);
        assert_eq!(svg.matches(&format!(">P{}</text>", i + 1)).count(), 1);
    }
    let divider = svg.find(">OVER FLOW</text>").unwrap();
    assert!(svg.find(">P30</text>").unwrap() < divider);
    assert!(svg.find(">P31</text>").unwrap() > divider);
    assert_eq!(svg.matches("filter=\"url(#card-edge-halo-gold)\"").count(), 3);
    let (png, _) = render_svg_unified(&svg, false, Some("png"), Some(1200), None, None).unwrap();
    if let Ok(path) = std::env::var("CUSTOM_P30_PREVIEW") { fs::write(path, png).unwrap(); }
}

fn ensure_config_inited() {
    static INIT: OnceLock<()> = OnceLock::new();
    INIT.get_or_init(|| {
        // 注意：全局配置只允许初始化一次；为避免与其它测试（如管理员令牌测试）发生顺序依赖，
        // 在这里提前设置一个确定的默认管理员令牌集合。
        unsafe {
            std::env::set_var("APP_LEADERBOARD_ADMIN_TOKENS", "t1,t2");
        }
        let _ = crate::config::AppConfig::init_global();
    });
}

#[test]
fn long_png_strips_preserve_blur_shadow_seams_and_watermark() {
    ensure_config_inited();
    let svg = r##"<svg xmlns="http://www.w3.org/2000/svg" width="96" height="2400">
      <defs><linearGradient id="g" x2="0" y2="1"><stop stop-color="#124978"/><stop offset="1" stop-color="#a4bb42"/></linearGradient>
      <filter id="b" x="-20%" y="-10%" width="140%" height="120%"><feGaussianBlur stdDeviation="10"/></filter>
      <filter id="s" x="-50%" y="-50%" width="200%" height="200%"><feDropShadow dx="2" dy="4" stdDeviation="10"/></filter></defs>
      <rect width="96" height="2400" fill="#202030"/><rect x="10" width="70" height="2400" fill="url(#g)" filter="url(#b)"/>
      <g fill="#dcb247" filter="url(#s)"><rect x="22" y="490" width="45" height="45"/><rect x="22" y="1010" width="45" height="45"/><rect x="22" y="2020" width="45" height="45"/></g></svg>"##;
    let opts = super::raster_options::build_usvg_options().unwrap();
    let tree = resvg::usvg::Tree::from_str(svg, &opts).unwrap();
    let mut reference = resvg::tiny_skia::Pixmap::new(129, 3225).unwrap();
    let scale = 129.0 / 96.0;
    resvg::render(&tree, resvg::tiny_skia::Transform::from_scale(scale, scale), &mut reference.as_mut());
    let png = render_svg_unified(svg, false, Some("png"), Some(129), None, None).unwrap().0;
    let actual = image::load_from_memory(&png).unwrap().to_rgba8();
    assert_eq!(actual.dimensions(), (129, 3225));
    let delta: u64 = actual.as_raw().iter().zip(reference.data()).map(|(a,b)| a.abs_diff(*b) as u64).sum();
    assert!(delta as f64 / (actual.as_raw().len() as f64) < 0.3, "strip mean channel error: {delta}");
    for boundary in (512usize..3225).step_by(512) {
        let start = (boundary - 2) * 129 * 4;
        let end = (boundary + 2).min(3225) * 129 * 4;
        let seam_delta: u64 = actual.as_raw()[start..end].iter().zip(&reference.data()[start..end]).map(|(a,b)| a.abs_diff(*b) as u64).sum();
        assert!(seam_delta as f64 / ((end-start) as f64) < 0.5, "visible seam at {boundary}");
    }
    let marked = render_svg_unified(svg, true, Some("png"), Some(129), None, None).unwrap().0;
    assert_eq!(&image::load_from_memory(&marked).unwrap().to_rgba8().as_raw()[..4], &[1,2,3,255]);
}

#[test]
fn oversized_raster_is_rejected_before_canvas_allocation() {
    ensure_config_inited();
    for (svg, width) in [
        (r#"<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="9000"/>"#, Some(100000)),
        (r#"<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="9999999"/>"#, None),
    ] {
        assert!(matches!(render_svg_unified(svg, false, Some("png"), width, None, None), Err(crate::error::AppError::Validation(_))));
    }
}

#[test]
fn bestn_three_styles_render_exact_count_without_b30_sections() {
    ensure_config_inited();
    let records: Vec<RenderRecord> = (0..200).map(|i| RenderRecord {
        song_id: format!("bestn-fixture-{i}"),
        song_name: format!("BestFixture{i:03}"),
        difficulty: if i % 4 == 0 { "AT".into() } else { "IN".into() },
        score: Some(if i < 3 { 1_000_000.0 } else { 998_765.0 - i as f64 * 101.0 }),
        acc: if i < 3 { 100.0 } else { 99.8 - i as f64 * 0.005 },
        rks: 16.4 - i as f64 * 0.01,
        difficulty_value: 16.4 - i as f64 * 0.005,
        is_fc: i % 3 == 0,
    }).collect();
    for n in [1usize, 30, 200] {
        let stats = PlayerStats {
            image_title: format!("Best {n}"), ap_top_3_avg: Some(16.39), best_27_avg: Some(16.25),
            real_rks: Some(16.2640), player_name: Some("Phi Score Query".into()), player_avatar: None,
            update_time: chrono::DateTime::parse_from_rfc3339("2026-10-18T04:00:00Z").unwrap().with_timezone(&Utc),
            n: n as u32, ap_top_3_scores: vec![], challenge_rank: Some(("Gold".into(), "48".into())),
            data_string: Some("Data: 2 GiB 248 MiB".into()), grade_counts: Default::default(),
            custom_footer_text: Some("Phi Score Query · Pre-0.9.7.13".into()), is_user_generated: false,
        };
        for (style, template) in [("classic", None), ("minimal", Some("minimal")), ("phi-plugin", Some("phi-plugin"))] {
            let svg = generate_svg_string::<std::collections::hash_map::RandomState>(
                &records[..n], &stats, None, &Theme::White, false, None, template,
            ).unwrap();
            assert!(svg.contains(&format!("Best {n}")), "{style}");
            for score in &records[..n] {
                assert_eq!(svg.matches(&score.song_name).count(), 1, "{style}: {}", score.song_name);
            }
            assert!(!svg.contains(">P1</text>"), "{style}");
            assert!(!svg.contains("OVER FLOW"), "{style}");
            assert!(!svg.contains("phi-rks-histogram"), "{style}");
            assert!(!svg.contains("class=\"text section-title\">B27</text>"), "{style}");
            if n == 30 {
                if let Ok(output_dir) = std::env::var("BEST_N_PREVIEW_DIR") {
                    let mut preview_records = records[..n].to_vec();
                    let mut covers: Vec<PathBuf> = fs::read_dir("resources/ill/illLow").unwrap().flatten()
                        .map(|entry| entry.path()).filter(|path| path.extension().is_some_and(|ext| ext == "png" || ext == "jpg")).collect();
                    covers.sort();
                    for (i, record) in preview_records.iter_mut().enumerate() {
                        if let Some(cover) = covers.get(i % covers.len().max(1)) {
                            record.song_id = cover.file_stem().unwrap().to_string_lossy().into_owned();
                            record.song_name = record.song_id.split('.').next().unwrap().to_string();
                        }
                    }
                    let preview = generate_svg_string::<std::collections::hash_map::RandomState>(
                        &preview_records, &stats, None, &Theme::White, true, None, template,
                    ).unwrap();
                    fs::create_dir_all(&output_dir).unwrap();
                    fs::write(PathBuf::from(&output_dir).join(format!("best30-{style}.svg")), &preview).unwrap();
                    let (png, _) = render_svg_unified(&preview, false, Some("png"), Some(1200), None, None).unwrap();
                    fs::write(PathBuf::from(output_dir).join(format!("best30-{style}.png")), png).unwrap();
                }
            }
        }
    }
}

#[test]
fn maps_local_path_to_public_url() {
    let base_dir = std::env::temp_dir().join(format!("phi-backend-test-{}", uuid::Uuid::new_v4()));
    let ill_dir = base_dir.join("ill");
    fs::create_dir_all(&ill_dir).unwrap();
    let file_path = ill_dir.join("123.png");
    fs::write(&file_path, b"test").unwrap();

    let url = to_public_url_for_base(&file_path, &base_dir, "/_ill").unwrap();
    assert_eq!(url, "/_ill/ill/123.png");

    let _ = fs::remove_dir_all(&base_dir);
}

#[test]
fn returns_none_when_not_under_base_dir() {
    let base_dir = std::env::temp_dir().join(format!("phi-backend-test-{}", uuid::Uuid::new_v4()));
    fs::create_dir_all(&base_dir).unwrap();
    let other_dir =
        std::env::temp_dir().join(format!("phi-backend-test-other-{}", uuid::Uuid::new_v4()));
    fs::create_dir_all(&other_dir).unwrap();
    let file_path = other_dir.join("ill").join("123.png");
    fs::create_dir_all(file_path.parent().unwrap()).unwrap();
    fs::write(&file_path, b"test").unwrap();

    let url = to_public_url_for_base(&file_path, &base_dir, "/_ill");
    assert!(url.is_none());

    let _ = fs::remove_dir_all(&base_dir);
    let _ = fs::remove_dir_all(&other_dir);
}

#[test]
fn maps_local_path_to_somnia_url_for_external_base() {
    ensure_config_inited();
    let base_dir = std::env::temp_dir().join(format!("phi-backend-test-{}", uuid::Uuid::new_v4()));
    let ill_low_dir = base_dir.join("illLow");
    fs::create_dir_all(&ill_low_dir).unwrap();
    let file_path = ill_low_dir.join("A B.png");
    fs::write(&file_path, b"test").unwrap();

    let url = to_somnia_public_url_for_base(&file_path, &base_dir, "https://example.com").unwrap();
    assert_eq!(url, "https://example.com/illustrationLowRes/A%20B.png");

    let _ = fs::remove_dir_all(&base_dir);
}

#[test]
fn maps_category_to_lilith_remote_dir() {
    assert_eq!(
        remote_illustration_dir_for_category("ill", ExternalIllustrationDirMode::Lilith),
        Some("ill")
    );
    assert_eq!(
        remote_illustration_dir_for_category("illLow", ExternalIllustrationDirMode::Lilith),
        Some("illLow")
    );
    assert_eq!(
        remote_illustration_dir_for_category("illBlur", ExternalIllustrationDirMode::Lilith),
        Some("illBlur")
    );
}

#[test]
fn builds_remote_url_with_lilith_webp() {
    ensure_config_inited();
    let url = build_remote_illustration_url_with_options(
        "https://example.com/lilith",
        "A B",
        ExternalIllustrationDirMode::Lilith,
        "webp",
        false,
    );
    assert_eq!(url, "https://example.com/lilith/ill/A%20B.webp");

    let low_url = build_remote_illustration_url_with_options(
        "https://example.com/lilith",
        "A B",
        ExternalIllustrationDirMode::Lilith,
        "avif",
        true,
    );
    assert_eq!(low_url, "https://example.com/lilith/illLow/A%20B.avif");
}

#[test]
fn generate_svg_uses_remote_cover_url_when_base_provided() {
    ensure_config_inited();
    let record = RenderRecord {
        song_id: "TEST REMOTE 123".to_string(),
        song_name: "Remote".to_string(),
        difficulty: "IN".to_string(),
        score: Some(1_000_000.0),
        acc: 99.0,
        rks: 0.0,
        difficulty_value: 10.0,
        is_fc: false,
    };
    let stats = PlayerStats {
        image_title: "B30".to_string(),
        ap_top_3_avg: None,
        best_27_avg: None,
        real_rks: None,
        player_name: Some("Tester".to_string()),
        player_avatar: None,
        update_time: Utc::now(),
        n: 1,
        ap_top_3_scores: vec![],
        challenge_rank: None,
        data_string: None,
        grade_counts: Default::default(),
        custom_footer_text: Some("Phi Score Query · Pre-0.9.6.9-Fix".to_string()),
        is_user_generated: false,
    };

    for theme in [Theme::White, Theme::Black] {
        let svg = generate_svg_string::<std::collections::hash_map::RandomState>(
            std::slice::from_ref(&record),
            &stats,
            None,
            &theme,
            false,
            Some("https://example.com"),
            None,
        )
        .unwrap();

        assert!(svg.contains("https://example.com/illustrationLowRes/TEST%20REMOTE%20123.png"));
        assert!(svg.contains("Phi Score Query · Pre-0.9.6.9-Fix"));
        assert!(!svg.contains("data:image/"));
    }
}

#[test]
fn generate_song_svg_uses_remote_illust_when_missing_path() {
    ensure_config_inited();
    let data = SongRenderData {
        song_name: "RemoteSong".to_string(),
        song_id: "SONG REMOTE 456".to_string(),
        player_name: Some("Tester".to_string()),
        update_time: Utc::now(),
        difficulty_scores: std::collections::HashMap::default(),
        illustration_path: None,
        custom_footer_text: None,
    };

    let svg = generate_song_svg_string(&data, false, Some("https://example.com"), None).unwrap();
    assert!(svg.contains("https://example.com/illustration/SONG%20REMOTE%20456.png"));
    assert!(!svg.contains("data:image/"));
}

#[test]
fn generate_bn_svg_renders_with_external_template() {
    ensure_config_inited();
    let record = RenderRecord {
        song_id: "TEMPLATE_TEST".to_string(),
        song_name: "TemplateSong".to_string(),
        difficulty: "IN".to_string(),
        score: Some(1_000_000.0),
        acc: 99.5,
        rks: 12.34,
        difficulty_value: 15.8,
        is_fc: true,
    };
    let stats = PlayerStats {
        image_title: "B30".to_string(),
        ap_top_3_avg: None,
        best_27_avg: Some(12.3456),
        real_rks: Some(12.345_678),
        player_name: Some("Tester".to_string()),
        player_avatar: None,
        update_time: Utc::now(),
        n: 1,
        ap_top_3_scores: vec![],
        challenge_rank: None,
        data_string: None,
        grade_counts: Default::default(),
        custom_footer_text: None,
        is_user_generated: false,
    };
    let svg = generate_svg_string::<std::collections::hash_map::RandomState>(
        &[record],
        &stats,
        None,
        &Theme::default(),
        false,
        None,
        Some("default"),
    )
    .unwrap();
    assert!(svg.contains("<svg"));
    assert!(svg.contains("id=\"main-cards\""));
}

#[test]
fn generate_bn_svg_renders_with_minimal_template_and_full_song_name() {
    ensure_config_inited();
    let full_song_name = "A Very Long Template Song Name That Must Stay Complete";
    let scores: Vec<RenderRecord> = (0..27)
        .map(|index| RenderRecord {
            song_id: format!("TEMPLATE_MINIMAL_{index}"),
            song_name: if index == 0 {
                full_song_name.to_string()
            } else {
                format!("Minimal Preview Song {}", index + 1)
            },
            difficulty: ["EZ", "HD", "IN", "AT"][index % 4].to_string(),
            score: Some(987_654.0 - index as f64 * 123.0),
            acc: 98.7654 - index as f64 * 0.01,
            rks: 12.34 - index as f64 * 0.01,
            difficulty_value: 15.8 - index as f64 * 0.02,
            is_fc: index % 3 == 0,
        })
        .collect();
    let stats = PlayerStats {
        image_title: "B30".to_string(),
        ap_top_3_avg: Some(13.1234),
        best_27_avg: Some(12.3456),
        real_rks: Some(12.345_678),
        player_name: Some("Tester".to_string()),
        player_avatar: None,
        update_time: Utc::now(),
        n: 27,
        ap_top_3_scores: scores.iter().take(3).cloned().collect(),
        challenge_rank: Some(("Rainbow".to_string(), "51".to_string())),
        data_string: Some("Data: 12 GB".to_string()),
        grade_counts: Default::default(),
        custom_footer_text: Some("Phi Score Query · Pre-0.9.6.9-Fix".to_string()),
        is_user_generated: false,
    };
    let theme = if std::env::var("PHI_MINIMAL_PREVIEW_THEME").as_deref() == Ok("black") {
        Theme::Black
    } else {
        Theme::White
    };
    let svg = generate_svg_string::<std::collections::hash_map::RandomState>(
        &scores,
        &stats,
        None,
        &theme,
        false,
        None,
        Some("minimal"),
    )
    .unwrap();
    assert!(svg.contains("id=\"p3-section\""));
    assert!(svg.contains("id=\"b27-section\""));
    assert!(svg.contains("Challenge Mode 彩51"));
    assert!(svg.contains("Phi Score Query · Pre-0.9.6.9-Fix"));
    for word in full_song_name.split_whitespace() {
        assert!(svg.contains(word));
    }
    let (png, content_type) =
        render_svg_unified(&svg, false, Some("png"), Some(900), None, None).unwrap();
    assert_eq!(content_type, "image/png");
    assert!(png.starts_with(b"\x89PNG\r\n\x1a\n"));
    if let Ok(preview_path) = std::env::var("PHI_MINIMAL_PREVIEW_PATH") {
        fs::write(preview_path, png).unwrap();
    }
}

#[test]
fn generate_bn_svg_renders_phi_plugin_b30_with_overflow() {
    ensure_config_inited();
    let scores: Vec<RenderRecord> = (0..33)
        .map(|index| RenderRecord {
            song_id: format!("PHI_PLUGIN_{index}"),
            song_name: match index {
                10 => "Labyrinth in Kowloon: Walled World".to_string(),
                11 => "Poison AND÷OR Affection".to_string(),
                17 => "インフェルノシティ".to_string(),
                _ => format!("Phi Plugin Song {}", index + 1),
            },
            difficulty: ["EZ", "HD", "IN", "AT"][index % 4].to_string(),
            score: Some(if index % 6 == 0 {
                1_000_000.0
            } else {
                998_765.0 - index as f64 * 1_337.0
            }),
            acc: if index % 6 == 0 {
                100.0
            } else {
                99.75 - index as f64 * 0.025
            },
            rks: 16.25 - index as f64 * 0.03,
            difficulty_value: 16.6 - index as f64 * 0.02,
            is_fc: index % 3 == 0,
        })
        .collect();
    let mut preview_cover_files = Vec::new();
    if let Ok(source_dir) = std::env::var("PHI_PLUGIN_PREVIEW_COVER_DIR") {
        let mut sources: Vec<PathBuf> = fs::read_dir(source_dir)
            .unwrap()
            .flatten()
            .map(|entry| entry.path())
            .filter(|path| {
                path.extension().is_some_and(|ext| {
                    ext.eq_ignore_ascii_case("png") || ext.eq_ignore_ascii_case("jpg")
                })
            })
            .collect();
        sources.sort();
        assert!(!sources.is_empty());
        let target_dir = PathBuf::from("resources/ill/illLow");
        let background_dir = PathBuf::from("resources/ill/illBlur");
        fs::create_dir_all(&target_dir).unwrap();
        fs::create_dir_all(&background_dir).unwrap();
        let background_extension = sources[0].extension().unwrap().to_string_lossy();
        let background_target = background_dir.join(format!(
            "PHI_PLUGIN_PREVIEW_{}.{}",
            uuid::Uuid::new_v4(),
            background_extension
        ));
        fs::copy(&sources[0], &background_target).unwrap();
        preview_cover_files.push(background_target);
        for (index, score) in scores.iter().enumerate() {
            let source = &sources[index % sources.len()];
            let extension = source.extension().unwrap().to_string_lossy();
            let target = target_dir.join(format!("{}.{}", score.song_id, extension));
            fs::copy(source, &target).unwrap();
            preview_cover_files.push(target);
        }
    }
    let mut preview_avatar_dir = None;
    let preview_avatar_name = if let Ok(source) = std::env::var("PHI_PLUGIN_PREVIEW_AVATAR_PATH") {
        let name = "phi-plugin-preview-avatar";
        let dir = std::env::temp_dir().join(format!("phi-plugin-preview-{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        let hash = hex::encode(Sha256::digest(name.as_bytes()));
        fs::copy(source, dir.join(format!("{hash}.png"))).unwrap();
        unsafe {
            std::env::set_var("APP_AVATAR_DIR", &dir);
        }
        preview_avatar_dir = Some(dir);
        Some(name.to_string())
    } else {
        None
    };
    use crate::features::save::models::{CfcPCounts, CfcPCountsByDifficulty};
    let stats = PlayerStats {
        image_title: "B30".to_string(),
        ap_top_3_avg: Some(16.22),
        best_27_avg: Some(15.86),
        real_rks: Some(15.8960),
        player_name: Some("Phi-Plugin Preview".to_string()),
        player_avatar: preview_avatar_name.clone(),
        update_time: Utc::now(),
        n: 33,
        ap_top_3_scores: scores.iter().take(3).cloned().collect(),
        challenge_rank: Some(("Red".to_string(), "48".to_string())),
        data_string: Some("Data: 2 GiB 248 MiB 567 KiB".to_string()),
        grade_counts: CfcPCountsByDifficulty {
            ez: CfcPCounts {
                c: 60,
                fc: 37,
                p: 25,
            },
            hd: CfcPCounts {
                c: 148,
                fc: 37,
                p: 6,
            },
            in_: CfcPCounts {
                c: 310,
                fc: 91,
                p: 18,
            },
            at: CfcPCounts { c: 45, fc: 5, p: 1 },
        },
        custom_footer_text: Some("Phi Score Query · Pre-0.9.7.7".to_string()),
        is_user_generated: false,
    };
    let mut badges = vec![None; scores.len()];
    for (index, acc, stronger_band) in [
        (0, 99.5, false),
        (1, 99.875, false),
        (2, 99.875, true),
        (3, 99.5, true),
        (27, 100.0, false),
    ] {
        badges[index] = Some(super::AvgAcc { acc, stronger_band });
    }
    let svg = super::generate_svg_string_with_avg_acc::<std::collections::hash_map::RandomState>(
        &scores,
        &stats,
        None,
        &Theme::Black,
        true,
        None,
        Some("phi-plugin"),
        &badges,
        &[],
        false,
    )
    .unwrap();

    assert!(svg.contains("OVER FLOW"));
    assert!(svg.contains(">P1</text>"));
    assert_eq!(
        svg.matches("filter=\"url(#card-edge-halo-gold)\"").count(),
        3
    );
    assert_eq!(svg.matches("filter=\"url(#card-edge-halo)\"").count(), 27);
    assert!(svg.contains(">#33</text>"));
    assert!(svg.contains(">48</text>"));
    assert!(svg.contains("Phi Score Query · Pre-0.9.7.7"));
    assert!(svg.contains("id=\"phi-rks-histogram\""));
    assert_eq!(svg.matches("class=\"histogram-slot\"").count(), 30);
    assert!(svg.contains("data-slot=\"P3\""));
    assert!(svg.contains("data-slot=\"B27\""));
    assert!(!svg.contains("data-slot=\"B28\""));
    assert!(svg.contains("AVG 15.8960"));
    assert_eq!(svg.matches("class=\"phi-avg-acc ").count(), 5);
    for kind in ["higher", "lower", "hyper", "finished"] {
        assert!(svg.contains(&format!("class=\"phi-avg-acc {kind}\"")));
    }
    assert!(svg.contains(">Avg: 99.8750%</text>"));
    assert!(svg.contains(">Avg: 100.0000%</text>"));
    if let Ok(preview_svg_path) = std::env::var("PHI_PLUGIN_PREVIEW_SVG_PATH") {
        fs::write(preview_svg_path, &svg).unwrap();
    }
    let (png, content_type) =
        render_svg_unified(&svg, false, Some("png"), Some(1200), None, None).unwrap();
    assert_eq!(content_type, "image/png");
    assert!(png.starts_with(b"\x89PNG\r\n\x1a\n"));
    if let Ok(preview_path) = std::env::var("PHI_PLUGIN_PREVIEW_PATH") {
        fs::write(preview_path, png).unwrap();
    }

    let p30_scores: Vec<RenderRecord> = scores
        .iter()
        .take(30)
        .cloned()
        .map(|mut score| {
            score.score = Some(1_000_000.0);
            score.acc = 100.0;
            score.is_fc = true;
            score
        })
        .collect();
    let p30_stats = PlayerStats {
        image_title: "P30".to_string(),
        ap_top_3_avg: Some(16.22),
        best_27_avg: Some(15.63),
        real_rks: Some(15.7500),
        player_name: Some("Phi-Plugin P30 Preview".to_string()),
        player_avatar: preview_avatar_name,
        update_time: Utc::now(),
        n: 30,
        ap_top_3_scores: Vec::new(),
        challenge_rank: Some(("Red".to_string(), "48".to_string())),
        data_string: Some("Data: 2 GiB 248 MiB 567 KiB".to_string()),
        grade_counts: stats.grade_counts,
        custom_footer_text: Some("Phi Score Query · Pre-0.9.7.7".to_string()),
        is_user_generated: false,
    };
    let p30_svg = generate_svg_string::<std::collections::hash_map::RandomState>(
        &p30_scores,
        &p30_stats,
        None,
        &Theme::Black,
        true,
        None,
        Some("phi-plugin"),
    )
    .unwrap();
    assert!(p30_svg.contains(">P1</text>"));
    assert!(p30_svg.contains(">P3</text>"));
    assert_eq!(
        p30_svg
            .matches("filter=\"url(#card-edge-halo-gold)\"")
            .count(),
        3
    );
    assert_eq!(
        p30_svg.matches("filter=\"url(#card-edge-halo)\"").count(),
        27
    );
    assert!(p30_svg.contains(">#30</text>"));
    assert!(p30_svg.contains(">15.7500</text>"));
    assert!(!p30_svg.contains("id=\"phi-rks-histogram\""));
    if let Ok(preview_svg_path) = std::env::var("PHI_PLUGIN_P30_PREVIEW_SVG_PATH") {
        fs::write(preview_svg_path, &p30_svg).unwrap();
    }
    let (p30_png, p30_content_type) =
        render_svg_unified(&p30_svg, false, Some("png"), Some(1200), None, None).unwrap();
    assert_eq!(p30_content_type, "image/png");
    assert!(p30_png.starts_with(b"\x89PNG\r\n\x1a\n"));
    if let Ok(preview_path) = std::env::var("PHI_PLUGIN_P30_PREVIEW_PATH") {
        fs::write(preview_path, p30_png).unwrap();
    }
    for file in preview_cover_files {
        let _ = fs::remove_file(file);
    }
    if let Some(dir) = preview_avatar_dir {
        unsafe {
            std::env::remove_var("APP_AVATAR_DIR");
        }
        let _ = fs::remove_dir_all(dir);
    }
}

#[test]
fn generate_bn_svg_renders_with_neo_template() {
    ensure_config_inited();
    let record = RenderRecord {
        song_id: "TEMPLATE_TEST".to_string(),
        song_name: "TemplateSong".to_string(),
        difficulty: "IN".to_string(),
        score: Some(1_000_000.0),
        acc: 99.5,
        rks: 12.34,
        difficulty_value: 15.8,
        is_fc: true,
    };
    let stats = PlayerStats {
        image_title: "B30".to_string(),
        ap_top_3_avg: None,
        best_27_avg: Some(12.3456),
        real_rks: Some(12.345_678),
        player_name: Some("Tester".to_string()),
        player_avatar: None,
        update_time: Utc::now(),
        n: 1,
        ap_top_3_scores: vec![],
        challenge_rank: None,
        data_string: None,
        grade_counts: Default::default(),
        custom_footer_text: None,
        is_user_generated: false,
    };
    let svg = generate_svg_string::<std::collections::hash_map::RandomState>(
        &[record],
        &stats,
        None,
        &Theme::default(),
        false,
        None,
        Some("neo"),
    )
    .unwrap();
    assert!(svg.contains("<svg"));
    assert!(svg.contains("id=\"main-cards\""));
}

#[test]
fn generate_bn_svg_renders_with_firstlook_template() {
    ensure_config_inited();
    let record = RenderRecord {
        song_id: "TEMPLATE_TEST".to_string(),
        song_name: "TemplateSong".to_string(),
        difficulty: "IN".to_string(),
        score: Some(1_000_000.0),
        acc: 99.5,
        rks: 12.34,
        difficulty_value: 15.8,
        is_fc: true,
    };
    let stats = PlayerStats {
        image_title: "B30".to_string(),
        ap_top_3_avg: None,
        best_27_avg: Some(12.3456),
        real_rks: Some(12.345_678),
        player_name: Some("Tester".to_string()),
        player_avatar: None,
        update_time: Utc::now(),
        n: 1,
        ap_top_3_scores: vec![record.clone()],
        challenge_rank: None,
        data_string: None,
        grade_counts: Default::default(),
        custom_footer_text: None,
        is_user_generated: false,
    };
    let svg = generate_svg_string::<std::collections::hash_map::RandomState>(
        &[record],
        &stats,
        None,
        &Theme::default(),
        false,
        None,
        Some("firstlook"),
    )
    .unwrap();
    assert!(svg.contains("<svg"));
    assert!(svg.contains("id=\"dashboard-header\""));
    assert!(svg.contains("id=\"champion-wall\""));
    assert!(svg.contains("id=\"main-cards\""));
}

#[test]
fn generate_song_svg_renders_with_external_template() {
    ensure_config_inited();
    let data = SongRenderData {
        song_name: "TemplateSong".to_string(),
        song_id: "TEMPLATE_SONG_ID".to_string(),
        player_name: Some("Tester".to_string()),
        update_time: Utc::now(),
        difficulty_scores: std::collections::HashMap::default(),
        illustration_path: None,
        custom_footer_text: Some("Footer".to_string()),
    };
    let svg = generate_song_svg_string(&data, false, None, Some("default")).unwrap();
    assert!(svg.contains("<svg"));
    assert!(svg.contains("difficulty-card"));
}

#[test]
fn webp_encoding_respects_quality_and_lossless() {
    ensure_config_inited();

    let svg =
        r##"<svg width="128" height="128" viewBox="0 0 128 128" xmlns="http://www.w3.org/2000/svg">
  <defs>
    <linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0%" stop-color="#ff0000"/>
      <stop offset="50%" stop-color="#00ff00"/>
      <stop offset="100%" stop-color="#0000ff"/>
    </linearGradient>
  </defs>
  <rect x="0" y="0" width="128" height="128" fill="url(#g)"/>
  <circle cx="64" cy="64" r="42" fill="rgba(255,255,255,0.35)"/>
</svg>"##
            .to_string();

    let (q20, ct20) =
        render_svg_unified(&svg, false, Some("webp"), Some(64), Some(20), Some(false)).unwrap();
    assert_eq!(ct20, "image/webp");

    let (q90, _ct90) =
        render_svg_unified(&svg, false, Some("webp"), Some(64), Some(90), Some(false)).unwrap();
    assert_ne!(q20, q90);

    let img20 = image::load_from_memory(&q20).unwrap();
    let img90 = image::load_from_memory(&q90).unwrap();
    assert_eq!((img20.width(), img20.height()), (64, 64));
    assert_eq!((img90.width(), img90.height()), (64, 64));

    let (lossless_q20, _ct1) =
        render_svg_unified(&svg, false, Some("webp"), Some(64), Some(20), Some(true)).unwrap();
    let (lossless_q90, _ct2) =
        render_svg_unified(&svg, false, Some("webp"), Some(64), Some(90), Some(true)).unwrap();

    let img_l1 = image::load_from_memory(&lossless_q20).unwrap().to_rgba8();
    let img_l2 = image::load_from_memory(&lossless_q90).unwrap().to_rgba8();
    assert_eq!(img_l1.dimensions(), (64, 64));
    assert_eq!(img_l2.dimensions(), (64, 64));
    assert_eq!(img_l1.as_raw(), img_l2.as_raw());
}
