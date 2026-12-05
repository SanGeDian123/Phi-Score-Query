fn main() {
    println!("cargo:rerun-if-changed=src/kernel.c");
    let mut build = cc::Build::new();
    if !build.get_compiler().is_like_msvc() {
        build.flag_if_supported("-ffp-contract=off");
    }
    build.file("src/kernel.c").compile("psq_shadow_alpha");
}
