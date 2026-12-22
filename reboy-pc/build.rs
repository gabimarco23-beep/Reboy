fn main() {
    println!("cargo:rerun-if-changed=assets/reboy.ico");
    #[cfg(windows)]
    winresource::WindowsResource::new()
        .set_icon("assets/reboy.ico")
        .set("ProductName", "ReBoy")
        .set("FileDescription", "ReBoy")
        .compile()
        .expect("icône");
}
