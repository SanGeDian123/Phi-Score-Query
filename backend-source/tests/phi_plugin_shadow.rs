use base64::{Engine as _, engine::general_purpose::STANDARD};
use resvg::{tiny_skia::{Pixmap, Transform}, usvg};

fn pixels(svg: &str, scale: f32) -> Pixmap {
    let tree = usvg::Tree::from_data(svg.as_bytes(), &usvg::Options::default()).unwrap();
    let mut output = Pixmap::new((250.0 * scale) as u32, (110.0 * scale) as u32).unwrap();
    resvg::render(&tree, Transform::from_scale(scale, scale), &mut output.as_mut());
    output
}

#[test]
fn phi_plugin_grade_uses_and_shadow_match_direct_images() {
    let bytes = include_bytes!("../resources/templates/image/bn/phi_plugin_assets/grade_ap.png");
    let uri = STANDARD.encode(bytes);
    for (sigma, dx, dy) in [("10", 0, 0), ("10", 2, 4), ("0 12", 0, 1), ("1", 1, 0)] {
        let node = format!(r##"<image href="data:image/png;base64,{uri}" x="20" y="20" width="35.28" height="63" preserveAspectRatio="xMinYMin meet" filter="url(#glow)"/>"##);
        let make_svg = |shared: bool| {
            let result = if shared { r#"result="phi-shadow-alpha""# } else { "" };
            let def = if shared { node.replacen("<image ", "<image id=\"grade\" ", 1) } else { String::new() };
            let draw = if shared { r##"<use xlink:href="#grade"/>"## } else { node.as_str() };
            format!(r##"<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="250" height="110"><defs><filter id="glow" x="-100%" y="-100%" width="300%" height="300%" color-interpolation-filters="sRGB"><feDropShadow {result} dx="{dx}" dy="{dy}" stdDeviation="{sigma}" flood-color="#fff" flood-opacity=".733333"/></filter>{def}</defs>{draw}<g transform="translate(100.5 3)">{draw}</g></svg>"##)
        };
        for scale in [1.0, 1.2, 1.7] {
            let expected = pixels(&make_svg(false), scale);
            let actual = pixels(&make_svg(true), scale);
            assert!(expected.pixels().iter().any(|p| p.alpha() > 100));
            assert!(actual.data() == expected.data(), "sigma={sigma}, scale={scale}");
        }
    }
}
