/// What the server's page may ask for; the start page only `open_server`.
const COMMANDS: &[&str] = &[
    "open_server", "viz_place", "viz_sound", "viz_song", "viz_show", "viz_list", "viz_cover", "viz_position", "viz_options",
    "viz_name", "viz_caption", "viz_report",
];

fn main() {
    println!("cargo:rerun-if-changed=projectm/CMakeLists.txt");
    let out = cmake::Config::new("projectm").profile("Release").build_target("projectM").build();
    // Visual Studio puts them in a folder of the build type.
    for folder in ["build/lib", "build/lib/Release"] {
        println!("cargo:rustc-link-search=native={}", out.join(folder).display());
    }
    println!("cargo:rustc-link-lib=static=projectM-4");
    println!("cargo:rustc-link-lib=static=projectM_eval");
    match std::env::var("CARGO_CFG_TARGET_OS").unwrap().as_str() {
        "macos" => {
            println!("cargo:rustc-link-lib=c++");
            println!("cargo:rustc-link-lib=framework=OpenGL");
        }
        "windows" => println!("cargo:rustc-link-lib=opengl32"),
        _ => {
            println!("cargo:rustc-link-lib=stdc++");
            println!("cargo:rustc-link-lib=GL");
        }
    }
    tauri_build::try_build(
        tauri_build::Attributes::new().app_manifest(tauri_build::AppManifest::new().commands(COMMANDS)),
    )
    .unwrap();
}
