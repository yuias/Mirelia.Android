use std::env;

fn main() {
    let manifest_dir = env::var("CARGO_MANIFEST_DIR").unwrap();
    let r8brain_dir = format!("{manifest_dir}/../../third_party/r8brain-free-src");
    let shim = "cpp/r8b_shim.cpp";

    // r8brain is a Git submodule; without it the C++ compiler only reports a missing header.
    if !std::path::Path::new(&r8brain_dir).join("CDSPResampler.h").exists() {
        panic!("{r8brain_dir} is empty: run `git submodule update --init`");
    }

    let mut build = cc::Build::new();
    build
        .cpp(true)
        .std("c++17")
        .file(shim)
        .include(&r8brain_dir);

    // cc links `c++_shared` on Android by default, which would need libc++_shared.so in
    // the APK. libmirelia_android.so is the app's only native library, so the C++
    // runtime can be linked statically instead.
    if env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        build.cpp_link_stdlib(Some("c++_static"));
    }

    build.compile("mirelia_r8b_shim");

    // Emitted after compile() so the link order is shim, c++_static, c++abi.
    // c++_static does not pull in libc++abi.a by itself. The library is named without a
    // `static=` kind: rustc checks a static library's file against its own search path, which
    // does not include the NDK sysroot, while the NDK linker resolves `-lc++abi` there and
    // finds only the archive.
    if env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        println!("cargo:rustc-link-lib=c++abi");
    }

    println!("cargo:rerun-if-changed={shim}");
    println!("cargo:rerun-if-changed={r8brain_dir}");
}
