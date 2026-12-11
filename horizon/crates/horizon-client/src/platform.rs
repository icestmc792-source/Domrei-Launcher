//! Startup details that differ by platform.
#![cfg_attr(not(target_os = "android"), allow(unused))]

#[cfg(target_os = "android")]
use std::sync::OnceLock;
#[cfg(target_os = "android")]
use winit::platform::android::activity::AndroidApp;

#[cfg(target_os = "android")]
static ANDROID_APP: OnceLock<AndroidApp> = OnceLock::new();

#[cfg(target_os = "android")]
pub fn install_android_app(app: AndroidApp) {
    let _ = ANDROID_APP.set(app);
}

pub fn event_loop() -> Result<winit::event_loop::EventLoop<()>, winit::error::EventLoopError> {
    #[cfg(target_os = "android")]
    {
        use winit::platform::android::EventLoopBuilderExtAndroid;
        let mut builder = winit::event_loop::EventLoop::builder();
        builder.with_android_app(
            ANDROID_APP
                .get()
                .cloned()
                .expect("android_main must install the AndroidApp before the game starts"),
        );
        let event_loop = builder.build()?;
        crate::android_input::set_waker(event_loop.create_proxy());
        Ok(event_loop)
    }
    #[cfg(not(target_os = "android"))]
    {
        winit::event_loop::EventLoop::new()
    }
}

#[cfg(target_os = "android")]
pub fn android_launch_arguments()
-> crate::Result<horizon_mod_package::selection::LaunchArguments> {
    use std::path::{Path, PathBuf};

    let var = |name: &str| {
        std::env::var_os(name)
            .filter(|value| !value.is_empty())
            .map(PathBuf::from)
    };
    let home = var("HORIZON_HOME").ok_or_else(|| {
        std::io::Error::new(
            std::io::ErrorKind::NotFound,
            "HORIZON_HOME is not set; the launcher passes it before loading libmain.so",
        )
    })?;
    let game_dir = var("HORIZON_GAME_DIR").unwrap_or_else(|| home.join("game"));
    let resources = var("HORIZON_RESOURCES").unwrap_or_else(|| home.join("resources"));

    let mut args = Vec::new();
    for (flag, value) in [
        ("--resources", resources),
        ("--game-dir", game_dir),
        ("--home", home),
    ] {
        args.push(flag.to_owned());
        args.push(value.to_string_lossy().into_owned());
    }
    horizon_mod_package::selection::LaunchArguments::parse(
        args.into_iter(),
        Path::new("/"),
        Path::new("/"),
        None,
    )
    .map_err(|error| Box::new(error) as Box<dyn std::error::Error>)
}
