use super::*;
use crate::features::chart_tags::{Analysis, Axis};

const RADAR_BOTTOM: f64 = 936.0;
const ROW_HEIGHT: f64 = 125.0;

/// Uses the BP30 header and assets without changing any ranking-image layout.
pub(crate) fn generate_comprehensive_svg(
    analysis: &Analysis,
    stats: &PlayerStats,
    records: &HashMap<(String, String), RenderRecord>,
) -> Result<String, AppError> {
    if !(3..=8).contains(&analysis.axes.len()) {
        return Err(AppError::Validation("需要 3–8 个能力维度".into()));
    }
    let content_height: f64 = analysis.axes.iter().map(|_| {
        55.0 + ROW_HEIGHT
    }).sum();
    let height = (RADAR_BOTTOM + content_height + 75.0).ceil() as u32;
    let background = select_random_background(&Theme::Black, false, None, WIDTH, height, "#fff".into());
    // Long exports use the same preblur path as BP30, avoiding a full-height SVG blur buffer.
    let prepared = if height > 2048 {
        background.source_path.as_deref().and_then(|path| {
            super::super::resource_scaled::get_blurred_background_data_uri(path, 1440,
                (f64::from(height) * 1.2).round() as u32, 20.0)
        })
    } else { None };
    let mut svg = String::with_capacity(180_000);
    writeln!(svg, r##"<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="{height}" viewBox="0 0 1200 {height}" role="img"><title>Phigros 综合实力分析</title>"##).map_err(svg_fmt_error)?;
    write_defs(&mut svg)?;
    writeln!(svg, r##"<defs><linearGradient id="analysis-panel"><stop stop-color="#07101b" stop-opacity=".82"/><stop offset="1" stop-color="#07101b" stop-opacity=".48"/></linearGradient><linearGradient id="radar-area" x2="1" y2="1"><stop stop-color="#b8ebff" stop-opacity=".25"/><stop offset="1" stop-color="#00b7f0" stop-opacity=".32"/></linearGradient><filter id="radar-glow" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0" dy="0" stdDeviation="4" flood-color="#a5e7ff" flood-opacity=".48"/></filter></defs>"##).map_err(svg_fmt_error)?;
    write_background(&mut svg, prepared.as_deref().or(background.image_href.as_deref()), height, prepared.is_some())?;
    writeln!(svg, r##"<path d="M76 38 H1160 L1135 122 H51 Z" fill="#050708" fill-opacity=".72"/><path d="M70 38 L45 122 H51 L76 38 Z" fill="#fff"/><text x="93" y="94" font-size="40" font-weight="600">Phigros 综合实力分析</text><g id="bp30-player-header" transform="translate(0 130)">"##).map_err(svg_fmt_error)?;
    write_header(&mut svg, stats, rank_palette(stats.challenge_rank.as_ref().map(|(c, _)| c.as_str())))?;
    writeln!(svg, "</g>").map_err(svg_fmt_error)?;
    write_radar(&mut svg, analysis)?;
    let mut y = RADAR_BOTTOM;
    for (index, axis) in analysis.axes.iter().enumerate() {
        write_axis_header(&mut svg, axis, y)?;
        if axis.contributors.is_empty() {
            writeln!(svg, r##"<text x="65" y="{}" font-size="21" fill-opacity=".65">暂无有效谱面标签</text>"##, y + 100.0).map_err(svg_fmt_error)?;
        }
        for (i, contribution) in axis.contributors.iter().take(3).enumerate() {
            let chart = &contribution.chart;
            let record = records.get(&(chart.song_id.clone(), chart.difficulty.clone()))
                .ok_or_else(|| AppError::Internal("贡献谱面与存档不一致".into()))?;
            write_contribution_card(&mut svg, record, index, i,
                35.0 + (i % 3) as f64 * 395.0, y + 55.0 + (i / 3) as f64 * ROW_HEIGHT)?;
        }
        y += 55.0 + ROW_HEIGHT;
    }
    let footer = stats.custom_footer_text.as_deref().unwrap_or("Phi Score Query");
    writeln!(svg, r##"<text x="1174" y="{}" class="footer">{} · 谱面标签数据较少，结果仅供参考</text></svg>"##,
        height - 30, escape_xml(footer)).map_err(svg_fmt_error)?;
    Ok(svg)
}

fn trend(axes: &[Axis]) -> Option<(f64, f64)> {
    let values: Vec<_> = axes.iter().filter_map(|a| a.score.filter(|v| v.is_finite())).collect();
    if values.len() < 2 { return None; }
    let mean = values.iter().sum::<f64>() / values.len() as f64;
    let deviation = values.iter().map(|v| (v - mean).abs()).fold(0.0, f64::max);
    Some((mean, (0.25 * (deviation * 1.15 / 0.25).ceil()).max(0.5)))
}

fn point(index: usize, count: usize, ratio: f64) -> (f64, f64) {
    let angle = -std::f64::consts::FRAC_PI_2 + index as f64 * std::f64::consts::TAU / count as f64;
    (600.0 + angle.cos() * 185.0 * ratio, 505.0 + angle.sin() * 185.0 * ratio)
}
fn points(values: &[(f64, f64)]) -> String {
    values.iter().map(|(x,y)| format!("{x:.2},{y:.2}")).collect::<Vec<_>>().join(" ")
}
fn write_radar(svg: &mut String, analysis: &Analysis) -> Result<(), AppError> {
    let axes = &analysis.axes;
    let count = axes.len();
    let scale = trend(axes);
    writeln!(svg, r##"<g transform="translate(0 120)"><path d="M78 202 H1160 L1118 796 H36 Z" fill="url(#analysis-panel)"/><path d="M78 202 L36 796" stroke="#fff" stroke-opacity=".7" stroke-width="2"/><text x="104" y="239" font-size="21">{}</text><g id="radar-scaled" transform="translate(600 505) scale(.84) translate(-600 -505)">"##, if scale.is_some() { "能力倾向" } else { "能力分布" }).map_err(svg_fmt_error)?;
    for ring in 1..=4 {
        let reference = scale.is_some() && ring == 2;
        let p: Vec<_> = (0..count).map(|i| point(i, count, ring as f64 / 4.0)).collect();
        writeln!(svg, r##"<polygon points="{}" fill="none" stroke="#cbd9e2" stroke-opacity="{}" stroke-width="{}" {}/>"##,
            points(&p), if reference { ".65" } else { ".19" }, if reference { "2" } else { "1" }, if reference { "stroke-dasharray=\"7 7\"" } else { "" }).map_err(svg_fmt_error)?;
    }
    let data: Vec<_> = axes.iter().enumerate().map(|(i,a)| a.score.filter(|v| v.is_finite()).map(|v| {
        let ratio = scale.map_or_else(|| v / analysis.axis_max.max(1.0), |(mean,range)| 0.5 + (v-mean)/(2.0*range));
        point(i, count, ratio.clamp(0.0,1.0))
    })).collect();
    for i in 0..count {
        let (x,y) = point(i,count,1.0);
        writeln!(svg, r##"<path d="M600 505 L{x:.2} {y:.2}" stroke="#c0d4e2" stroke-opacity=".16"/>"##).map_err(svg_fmt_error)?;
    }
    if data.iter().all(Option::is_some) {
        writeln!(svg, r##"<polygon class="radar-fill" points="{}" fill="url(#radar-area)" stroke="#b7eaff" stroke-width="4" stroke-linejoin="round" filter="url(#radar-glow)"/>"##, points(&data.iter().flatten().copied().collect::<Vec<_>>())).map_err(svg_fmt_error)?;
    } else {
        for i in 0..count {
            if let (Some((x,y)),Some((nx,ny))) = (data[i],data[(i+1)%count]) {
                writeln!(svg, r##"<path d="M{x:.2} {y:.2} L{nx:.2} {ny:.2}" fill="none" stroke="#b7eaff" stroke-width="4"/>"##).map_err(svg_fmt_error)?;
            }
        }
    }
    for (i,axis) in axes.iter().enumerate() {
        if let Some((x,y)) = data[i] {
            writeln!(svg, r##"<circle cx="{x:.2}" cy="{y:.2}" r="6" fill="{}" stroke="#fff" stroke-width="2"/>"##, if axis.preliminary { "#0c1924" } else { "#fff" }).map_err(svg_fmt_error)?;
        }
        let (x,y) = point(i,count,1.43);
        // Top labels sit above the point; lower labels sit beneath it, matching the approved preview.
        let offset = -18.0;
        let name = truncate_with_ellipsis(&axis.name, if count >= 7 { 7 } else { 10 });
        writeln!(svg, r##"<g><title>{}</title><text x="{x:.2}" y="{:.2}" text-anchor="middle" font-size="{}">{}</text><text x="{x:.2}" y="{:.2}" text-anchor="middle" font-size="36" font-weight="500">{}</text>"##,
            escape_xml(&axis.name), y+offset, if count>=7 {20} else {23}, escape_xml(&name), y+offset+37.0,
            axis.score.filter(|v| v.is_finite()).map_or_else(|| "—".into(), |v| format!("{v:.2}"))).map_err(svg_fmt_error)?;
        if let Some((mean,_)) = scale && let Some(value) = axis.score.filter(|v| v.is_finite()) {
            let delta = value - mean;
            writeln!(svg, r##"<text x="{x:.2}" y="{:.2}" text-anchor="middle" font-size="19" fill-opacity=".75">{delta:+.2}</text>"##, y+offset+64.0).map_err(svg_fmt_error)?;
        }
        writeln!(svg,"</g>").map_err(svg_fmt_error)?;
    }
    writeln!(svg,"</g>").map_err(svg_fmt_error)?;
    write_tag_panel(svg, analysis, true, 112.0, 338.0)?;
    write_tag_panel(svg, analysis, false, 886.0, 338.0)?;
    if let Some((mean,_)) = scale {
        writeln!(svg, r##"<path d="M904 757 H936" stroke="#cbd9e2" stroke-dasharray="6 6" stroke-width="2"/><text x="947" y="764" font-size="18" fill-opacity=".75">均值 {mean:.2}</text>"##).map_err(svg_fmt_error)?;
    }
    writeln!(svg,"</g>").map_err(svg_fmt_error)
}

fn write_tag_panel(svg: &mut String, analysis: &Analysis, strong: bool, x: f64, y: f64) -> Result<(), AppError> {
    let ids = if strong { &analysis.strongest_tags } else { &analysis.weakest_tags };
    let identified = strong && matches!(analysis.tag_status.as_str(), "single" | "tied");
    let title = if identified { "已识别词条" } else if strong { "擅长词条" } else { "薄弱词条" };
    let color = if strong { "#b7eaff" } else { "#d9dce9" };
    let edge = if strong { x } else { x + 202.0 };
    let label = if strong { x + 28.0 } else { x + 174.0 };
    let anchor = if strong { "start" } else { "end" };
    writeln!(svg, r##"<g class="analysis-tag-panel"><text x="{edge}" y="{y}" text-anchor="{anchor}" font-size="21" fill="{color}">{title}</text><path d="M{x} {} h202" stroke="#fff" stroke-opacity=".3"/>"##,y+15.0).map_err(svg_fmt_error)?;
    let tags: Vec<_> = if identified { analysis.tag_stats.iter().filter(|t| t.score.is_some()).take(3).collect() }
        else { ids.iter().take(3).filter_map(|id| analysis.tag_stats.iter().find(|t| &t.id == id && t.score.is_some())).collect() };
    if tags.is_empty() {
        let message = match analysis.tag_status.as_str() {
            "single" => "暂无其他词条可比较", "tied" | "close" => "表现接近",
            "no_scores" => "暂无可分析的成绩", "no_tags" => "相关谱面尚无标签", _ => "暂无可比较的词条",
        };
        writeln!(svg,r##"<text x="{edge}" y="{}" text-anchor="{anchor}" font-size="16" fill-opacity=".7">{message}</text>"##,y+65.0).map_err(svg_fmt_error)?;
    }
    for (i,tag) in tags.iter().enumerate() {
        let baseline=y+64.0+i as f64*75.0;
        writeln!(svg,r##"<g><title>{}</title><text x="{edge}" y="{baseline}" text-anchor="{anchor}" font-size="13" fill-opacity=".7">0{}</text><text x="{label}" y="{baseline}" text-anchor="{anchor}" font-size="20">{}</text><text x="{label}" y="{}" text-anchor="{anchor}" font-size="18" fill="{color}">{:.2}</text></g>"##,
            escape_xml(&tag.name),i+1,escape_xml(&truncate_with_ellipsis(&tag.name,8)),baseline+25.0,tag.score.unwrap()).map_err(svg_fmt_error)?;
        if tag.preliminary { writeln!(svg,r##"<text x="{label}" y="{}" text-anchor="{anchor}" font-size="12" fill-opacity=".7">{}</text>"##,baseline+44.0,if strong {"初步"} else {"待验证"}).map_err(svg_fmt_error)?; }
    }
    if analysis.tag_status == "close" { writeln!(svg,r##"<text x="{edge}" y="{}" text-anchor="{anchor}" font-size="14" fill-opacity=".7">表现接近</text>"##,y+302.0).map_err(svg_fmt_error)?; }
    writeln!(svg,"</g>").map_err(svg_fmt_error)
}

fn write_axis_header(svg: &mut String, axis: &Axis, y: f64) -> Result<(), AppError> {
    let score = axis.score.map_or_else(|| "—".into(), |v| format!("{v:.2}"));
    let name_width = (axis.name.chars().count() as f64 * 24.0 + 54.0).max(107.0);
    let end = 49.0 + name_width + 94.0;
    writeln!(svg, r##"<g transform="translate(0 {y:.1})"><path d="M49 0 H{end:.1} L{:.1} 34 H39 Z" fill="#050708" fill-opacity=".75"/><text x="65" y="26" font-size="24">{}</text><path d="M{:.1} 0 H{end:.1} L{:.1} 34 H{:.1} Z" fill="#fff"/><text x="{:.1}" y="25" font-size="24" text-anchor="middle" style="fill:#0c151d">{score}</text><path d="M{:.1} 17 H1154" stroke="#fff" stroke-opacity=".35"/>"##,
        end-10.0, escape_xml(&axis.name), end-94.0, end-10.0, end-104.0, end-51.0, end+22.0).map_err(svg_fmt_error)?;
    if axis.preliminary && axis.score.is_some() {
        writeln!(svg,r##"<text x="1145" y="5" text-anchor="end" font-size="15" fill-opacity=".7">初步结果</text>"##).map_err(svg_fmt_error)?;
    }
    writeln!(svg,"</g>").map_err(svg_fmt_error)
}

fn write_contribution_card(svg: &mut String, record: &RenderRecord, axis: usize, index: usize, x: f64, y: f64) -> Result<(), AppError> {
    let (lines,font_size) = layout_song_title(&record.song_name);
    let info = if record.difficulty == "AT" { "#f00000" } else { "#00b7f0" };
    let diff = match record.difficulty.as_str() { "EZ"=>"#92d050", "HD"=>"#00b0f0", "AT"=>"#6e6e6e", _=>"#ff0000" };
    let clip = format!("analysis-cover-{axis}-{index}");
    writeln!(svg, r##"<g class="analysis-contribution" transform="translate({x:.1} {y:.1})"><g filter="url(#card-edge-halo)"><rect x="141" y="5" width="204.6" height="90" fill="{info}" fill-opacity=".30"/><path d="M345.6 5 V95" stroke="{info}" stroke-width="3"/></g>"##).map_err(svg_fmt_error)?;
    let first_y = if lines.len()>1 {25.0-(font_size+1.0)/2.0} else {25.0};
    for (i,line) in lines.iter().enumerate() {
        writeln!(svg,r##"<text x="268" y="{:.1}" class="card-title" style="font-size:{font_size:.1}px">{}</text>"##,first_y+i as f64*(font_size+1.0),escape_xml(line)).map_err(svg_fmt_error)?;
    }
    writeln!(svg, r##"<text x="213" y="54" font-size="11">RKS</text><text x="278" y="60" text-anchor="middle" font-size="28">{:.2}</text><path d="M206 66 H339" stroke="#fff" stroke-width="2"/><text x="268" y="85" text-anchor="middle" font-size="16">{:.2}%</text><g filter="url(#card-shadow)"><path d="M28.476 2.54 H180 L151.524 97.46 H0 Z" fill="url(#cover-placeholder)"/><clipPath id="{clip}"><path d="M28.476 2.54 H180 L151.524 97.46 H0 Z"/></clipPath>"##,record.rks,record.acc).map_err(svg_fmt_error)?;
    if let Some(href) = resolve_card_cover_href(&record.song_id,false,None,180.0,95.0) {
        writeln!(svg,r##"<image href="{}" x="0" y="2.54" width="180" height="94.92" preserveAspectRatio="xMidYMid slice" clip-path="url(#{clip})"/>"##,escape_xml(&href)).map_err(svg_fmt_error)?;
    }
    writeln!(svg,r##"</g><path d="M1.08 0 H28.8 L24.12 15.6 H-3.6 Z" fill="#fff"/><text x="12.6" y="12" class="rank-tag">#{}</text><path d="M-14.004 68.68 H44 L34.6 100 H-23.4 Z" fill="{diff}"/><text x="10" y="89" text-anchor="middle" font-size="13">{} {:.1}</text></g>"##,index+1,escape_xml(&record.difficulty),record.difficulty_value).map_err(svg_fmt_error)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::features::chart_tags::{Contribution, Representative};

    fn fixture(count: usize, charts: usize) -> (Analysis, PlayerStats, HashMap<(String,String),RenderRecord>) {
        let _ = AppConfig::init_global();
        let names = ["读谱","底力","协调","多指","定位","节奏","长名称能力维度测试","新增维度"];
        let values = [16.50,16.30,16.60,16.10,16.20,16.45,16.25,16.35];
        let songs = [("ExoplanetaryMirage.GameTime", "Exoplanetary Mirage"), ("EntrancetotheChaos.Risukor", "Entrance to the Chaos"), ("Evanescent.Juggernaut", "Evanescent")];
        let mut records = HashMap::new();
        let axes = (0..count).map(|i| {
            let contributors: Vec<_> = (0..charts).map(|j| {
                let (id,name) = songs[j % songs.len()];
                let id = format!("{id}-{j}-{i}");
                let rks = values[i] + 0.05 - j as f64 * 0.05;
                let difficulty = if j%4==3 {"AT"} else {"IN"};
                records.insert((id.clone(),difficulty.into()),RenderRecord {song_id:id.clone(),song_name:name.into(),difficulty:difficulty.into(),score:Some(998765.0),acc:99.78,rks,difficulty_value:16.9,is_fc:false});
                Contribution { chart: Representative{song_id:id,song_name:name.into(),difficulty:difficulty.into(),rks},weight:1.0 }
            }).collect();
            Axis{id:format!("d{i}"),name:names[i].into(),score:Some(values[i]),sample_count:charts,supporter_count:4,preliminary:charts<3,
                representatives:contributors.iter().take(3).map(|c| c.chart.clone()).collect(),contributors}
        }).collect();
        let analysis = Analysis {algorithm_version:"best30-tags-v2".into(),version:1,data_version:1,save_updated_at:None,sample_count:charts,covered_count:charts,axis_max:19.0,axes,strengths:vec![],weaknesses:vec![],tag_stats:vec![],strongest_tags:vec![],weakest_tags:vec![],tag_status:"no_tags".into(),tag_sample_count:0,tag_suggestions:vec![]};
        let stats = PlayerStats{image_title:"Phigros 综合实力分析".into(),ap_top_3_avg:None,best_27_avg:None,real_rks:Some(16.5724),player_name:Some("PSQ Demo".into()),player_avatar:None,
            update_time:chrono::DateTime::parse_from_rfc3339("2026-11-07T06:30:00Z").unwrap().with_timezone(&chrono::Utc),n:30,ap_top_3_scores:vec![],challenge_rank:Some(("Gold".into(),"48".into())),data_string:Some("Data: 2 GB 248 MB".into()),
            grade_counts:Default::default(),custom_footer_text:Some("Phi Score Query".into()),is_user_generated:false};
        (analysis,stats,records)
    }
    #[test]
    fn comprehensive_scale_matches_app_tendency() {
        let (analysis,_,_) = fixture(5,3);
        let (mean,range) = trend(&analysis.axes).unwrap();
        assert!((mean-16.34).abs()<1e-10);
        assert_eq!(range,0.5);
        let (_,range) = trend(&[Axis{score:Some(10.0),..analysis.axes[0].clone()},Axis{score:Some(18.0),..analysis.axes[1].clone()}]).unwrap();
        assert_eq!(range,4.75);
    }
    #[test]
    fn comprehensive_missing_axes_have_no_fill_and_all_contributions_remain() {
        let (mut analysis,stats,records) = fixture(8,7);
        analysis.axes[2].score = None;
        analysis.axes[2].contributors.clear();
        analysis.axes[2].sample_count=0;
        let svg = generate_comprehensive_svg(&analysis,&stats,&records).unwrap();
        assert!(!svg.contains("class=\"radar-fill\""));
        assert!(svg.contains("暂无有效谱面标签"));
        assert_eq!(svg.matches("class=\"analysis-contribution\"").count(),21);
        assert!(svg.contains("长名称能力维度测试"));
        assert!(!svg.contains("±0.50"));
        assert!(!svg.contains("0–19"));
        // Parse the whole SVG, including eight axes and unique clip IDs.
        super::super::super::raster_surface::RasterScene::parse(&svg,Some(1200)).unwrap();
    }
    #[test]
    fn comprehensive_preview_renders_bp30_header_and_complete_rows() {
        let (analysis,stats,records) = fixture(5,3);
        let svg = generate_comprehensive_svg(&analysis,&stats,&records).unwrap();
        assert!(svg.contains("id=\"bp30-player-header\""));
        assert!(svg.contains("scale(.84)"));
        assert_eq!(svg.matches("class=\"analysis-contribution\"").count(),15);
        let (png,kind)=super::super::super::render_svg_unified(&svg,false,Some("png"),Some(1200),None,None).unwrap();
        assert_eq!(kind,"image/png");
        assert!(png.starts_with(b"\x89PNG\r\n\x1a\n"));
        if let Ok(dir)=std::env::var("PSQ_ANALYSIS_PREVIEW_DIR") {
            fs::create_dir_all(&dir).unwrap();
            fs::write(std::path::Path::new(&dir).join("analysis-export-implemented.svg"),svg).unwrap();
            fs::write(std::path::Path::new(&dir).join("analysis-export-implemented.png"),png).unwrap();
        }
    }
    #[test]
    fn comprehensive_eight_full_dimensions_fit_the_raster_limits() {
        let (analysis,stats,records)=fixture(8,30);
        let svg=generate_comprehensive_svg(&analysis,&stats,&records).unwrap();
        assert_eq!(svg.matches("class=\"analysis-contribution\"").count(),24);
        let scene=super::super::super::raster_surface::RasterScene::parse(&svg,Some(1200)).unwrap();
        assert!(scene.height<=16383);
    }
}
