//! Android's entry point for Horizon: `android_main`, the launcher's log, and preparation.
#![cfg(target_os = "android")]

use std::path::PathBuf;

use winit::platform::android::activity::AndroidApp;

#[unsafe(no_mangle)]
pub fn android_main(app: AndroidApp) {
    redirect_output();
    println!(
        "horizon: android_main, data={:?}",
        std::env::var_os("HORIZON_HOME")
    );
    prepare_if_needed();
    // The launcher's HUD may already exist; the entry path installs this too. `install` is
    // idempotent, and doing it here means input works even if a future entry skips `prepare()`.
    horizon_client::android_input::install();
    horizon_client::platform::install_android_app(app);
    horizon_game::main();
    println!("horizon: client main returned");
}

fn redirect_output() {
    use std::os::unix::io::AsRawFd;

    let Some(path) = std::env::var_os("HORIZON_LOG_FILE").filter(|value| !value.is_empty()) else {
        return;
    };
    let Ok(file) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(PathBuf::from(path))
    else {
        return;
    };
    // SAFETY: `file` owns a valid fd for the rest of the block, and both targets are standard fds.
    unsafe {
        libc::dup2(file.as_raw_fd(), libc::STDOUT_FILENO);
        libc::dup2(file.as_raw_fd(), libc::STDERR_FILENO);
    }
    std::mem::forget(file);
}

fn prepare_if_needed() {
    let Some(resources) = env_path("HORIZON_RESOURCES") else {
        return;
    };
    if resources.join("horizon-resources.json").is_file() {
        return;
    }
    let Some(root) = env_path("HORIZON_PREPARE_ROOT").filter(|root| root.is_dir()) else {
        println!("horizon: no prepared resources and no HORIZON_PREPARE_ROOT to build them");
        return;
    };
    // Java-free fallback: the launcher normally prepares (it extracts the generated data bundled
    // in the APK and runs this same native copy), so this only runs when it did not. It copies
    // whatever assets the local pinned files hold; it never runs the Java exporters.
    let options = horizon_prepare::Options {
        root: root.clone(),
        import: true,
        minecraft_dir: env_path("HORIZON_MINECRAFT_DIR"),
        server_jar: env_path("HORIZON_SERVER_JAR"),
        java_home: None,
        inputs: horizon_prepare::artifacts::Inputs {
            version_json: pinned_manifest(&root),
            ..Default::default()
        },
        output: Some(resources),
        assets_only: true,
    };
    let log = |line: &str| println!("horizon-prepare: {line}");
    match horizon_prepare::assets_only(&options, &log, &|_| {}) {
        Ok(_) => log("assets copied"),
        Err(error) => println!("preparation failed: {error}"),
    }
}

fn pinned_manifest(root: &std::path::Path) -> Option<PathBuf> {
    use std::io::Read;

    let lock: serde_json::Value =
        serde_json::from_slice(&std::fs::read(root.join("research-lock.json")).ok()?).ok()?;
    let minecraft = lock.get("minecraft")?;
    let version = minecraft.get("version")?.as_str()?;
    let sha1 = minecraft.get("manifest_sha1")?.as_str()?;
    let path = root
        .join(".local/minecraft")
        .join(version)
        .join("manifest.json");
    if path.is_file() {
        return Some(path);
    }
    let url = format!("https://piston-meta.mojang.com/v1/packages/{sha1}/{version}.json");
    let response = ureq::get(&url).call().ok()?;
    let mut bytes = Vec::new();
    response.into_reader().read_to_end(&mut bytes).ok()?;
    std::fs::create_dir_all(path.parent()?).ok()?;
    std::fs::write(&path, bytes).ok()?;
    println!("horizon: fetched the pinned {version} version file");
    Some(path)
}

fn env_path(name: &str) -> Option<PathBuf> {
    std::env::var_os(name)
        .filter(|value| !value.is_empty())
        .map(PathBuf::from)
}
