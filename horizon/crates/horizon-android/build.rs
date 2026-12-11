//! Android links bionic's `pthread_key_create`; see `src/tls_keys.c` for why the client's TLS keys
//! are kept in native thread storage and only one real bionic key is used.

fn main() {
    println!("cargo:rerun-if-changed=src/tls_keys.c");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("android") {
        return;
    }

    cc::Build::new()
        .file("src/tls_keys.c")
        .warnings(true)
        .compile("horizon_tls_keys");

    for name in [
        "pthread_key_create",
        "pthread_key_delete",
        "pthread_getspecific",
        "pthread_setspecific",
    ] {
        println!("cargo:rustc-link-arg=-Wl,--wrap={name}");
    }
}
