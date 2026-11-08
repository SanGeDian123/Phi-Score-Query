//! Render all PSQ score-image styles with illustrative records and real local artwork.
//! Run from the backend runtime directory; the argument is an output directory.
use phi_backend::{config::AppConfig, features::image::{Theme, PlayerStats, RenderRecord,
    SongRenderData, SongDifficultyScore, generate_svg_string, generate_song_svg_string, render_svg_to_png}};
use std::{collections::{HashMap, hash_map::RandomState}, fs, path::{Path, PathBuf}};

fn write(out: &Path, name: &str, svg: String) -> Result<(), Box<dyn std::error::Error>> {
    assert_eq!(svg.matches("https://phiscorequery.top/").count(), 1, "{name}");
    fs::write(out.join(format!("{name}.svg")), &svg)?;
    fs::write(out.join(format!("{name}.png")), render_svg_to_png(&svg, false)?)?;
    println!("Rendered {name}");
    Ok(())
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    AppConfig::init_global()?;
    let out = PathBuf::from(std::env::args().nth(1).expect("output directory"));
    fs::create_dir_all(&out)?;
    let mut names = HashMap::new();
    for row in csv::Reader::from_path("info/info.csv")?.records() {
        let row = row?;
        names.insert(row[0].to_string(), row[1].to_string());
    }
    let mut records = Vec::new();
    for row in csv::Reader::from_path("info/difficulty.csv")?.records() {
        let row = row?;
        if !Path::new("resources/ill/illLow").join(format!("{}.png", &row[0])).is_file() { continue; }
        if let Ok(constant) = row[3].parse::<f64>() {
            if constant < 15.5 { continue; }
            let i = records.len();
            let acc = if i < 3 { 100.0 } else { 99.80 - (i % 30) as f64 * 0.013 };
            records.push(RenderRecord { song_id: row[0].to_string(), song_name: names.get(&row[0]).cloned().unwrap_or(row[0].to_string()),
                difficulty: "IN".into(), difficulty_value: constant,
                score: Some(if i < 3 { 1_000_000.0 } else { 998_765.0 - (i % 30) as f64 * 101.0 }),
                acc, rks: phi_backend::rks_contract::engine::calculate_chart_rks(acc, constant), is_fc: i % 3 == 0 });
        }
    }
    records.sort_by(|a,b| b.rks.total_cmp(&a.rks));
    assert!(records.len() >= 40);
    let phis: Vec<_> = records.iter().filter(|r| r.acc == 100.0).take(3).cloned().collect();
    let update_time = chrono::DateTime::parse_from_rfc3339("2026-10-28T04:00:00Z")?.with_timezone(&chrono::Utc);
    let base_footer = "Phi Score Query · Pre-0.9.8.0";
    for (number, title) in [(1,"B30"),(4,"P30"),(7,"Best 30"),(10,"B19")] {
        for (j, style) in ["classic", "minimal", "phi-plugin"].iter().enumerate() {
            let rewind = title == "B19";
            let bestn = title.starts_with("Best ");
            let n = if rewind { 21 } else { 30 };
            let mut scores = records[..n].to_vec();
            if title == "P30" { for r in &mut scores { r.acc = 100.0; r.score = Some(1_000_000.0); r.rks = r.difficulty_value; } }
            if rewind {
                let legacy_csv = include_str!("../resources/difficulty_20250214.csv");
                let constants: HashMap<String,f64> = csv::Reader::from_reader(legacy_csv.as_bytes()).records().flatten()
                    .filter_map(|r| Some((r[0].to_string(), r[3].parse().ok()?))).collect();
                for r in &mut scores { if let Some(c) = constants.get(&r.song_id) { r.difficulty_value = *c; r.rks = phi_backend::rks_contract::engine::calculate_chart_rks(r.acc,*c); } }
                scores.sort_by(|a,b| b.rks.total_cmp(&a.rks));
            }
            let stats = PlayerStats { image_title: title.into(), ap_top_3_avg: Some(16.4), best_27_avg: Some(16.2), real_rks: Some(16.2640),
                player_name: Some("PSQ Demo".into()), player_avatar: None, update_time, n: n as u32,
                ap_top_3_scores: if bestn || title == "P30" { vec![] } else if rewind { phis[..1].to_vec() } else { phis.clone() },
                challenge_rank: Some(("Gold".into(),"48".into())), data_string: Some("Data: 2 GiB 248 MiB".into()),
                grade_counts: Default::default(), custom_footer_text: Some(if rewind { format!("{base_footer} · 时间回溯模式，仅供娱乐") } else { base_footer.into() }), is_user_generated: false };
            let svg = generate_svg_string::<RandomState>(&scores, &stats, None, &Theme::White, true, None,
                (*style != "classic").then_some(*style))?;
            let wrapped = rewind || (*style == "phi-plugin" && !bestn);
            assert_eq!(svg.contains("dy=\"18\">https://phiscorequery.top/"), wrapped);
            write(&out, &format!("{:02}-{}-{}",number+j,title.replace(' ',""),style), svg)?;
        }
    }
    for (i,title) in [(13,"B30"),(14,"P30")] {
        let stats = PlayerStats { image_title: title.into(), ap_top_3_avg: Some(16.4), best_27_avg: Some(16.2), real_rks: Some(16.2640),
            player_name: Some("PSQ Demo".into()), player_avatar: None, update_time, n: 36, ap_top_3_scores: phis.clone(),
            challenge_rank: Some(("Gold".into(),"48".into())), data_string: Some("Data: 2 GiB 248 MiB".into()),
            grade_counts: Default::default(), custom_footer_text: Some(format!("{base_footer} · 该B/P30内容由用户自定义")), is_user_generated: true };
        write(&out, &format!("{i}-Custom-{title}"), generate_svg_string::<RandomState>(&records[..33],&stats,None,&Theme::White,true,None,Some("phi-plugin"))?)?;
    }
    let record = records.iter().find(|r| r.song_id.starts_with("Stasis.")).unwrap_or(&records[0]);
    let data = SongRenderData { song_name: record.song_name.clone(), song_id: record.song_id.clone(), player_name: Some("PSQ Demo".into()), update_time,
        illustration_path: Some(PathBuf::from(format!("resources/ill/ill/{}.png",record.song_id))), custom_footer_text: Some(base_footer.into()),
        difficulty_scores: ["EZ","HD","IN","AT"].into_iter().enumerate().map(|(i,d)| (d.into(),Some(SongDifficultyScore {
            score:Some(998_765.0-i as f64*1000.0),acc:Some(99.8-i as f64*0.2),rks:Some(16.2-i as f64),difficulty_value:Some(16.5-i as f64),is_fc:Some(true),is_phi:Some(false),player_push_acc:None }))).collect() };
    write(&out,"15-Server-Song-classic",generate_song_svg_string(&data,true,None,None)?)?;
    write(&out,"16-Server-Song-template",generate_song_svg_string(&data,true,None,Some("default"))?)?;
    Ok(())
}
