# Horizon Android port

The Android client (`libmain.so`) and its preparer, built from the public
`https://github.com/horizon-rust/horizon` checkout plus the patch in this folder.
The compiled artefacts live in the launcher app:

```
app/src/main/jniLibs/arm64-v8a/libmain.so
app/src/main/jniLibs/arm64-v8a/libhorizon_prepare.so
app/src/main/assets/horizon-generated.zip
```

`app/src/main/assets/horizon-lock.json` (the version pins) is copied from
`horizon/research-lock.json` by the `lockPins` Gradle task. There is no preparer root
(`horizon-root.zip`): the exporters only run at build time, so Android needs only the pins.

## Rebuilding

```bash
# 1. Source — the patched checkout is vendored in ./horizon, winit already included.
cd horizon

# To rebuild from a fresh upstream clone instead:
#   git clone --depth 1 https://github.com/horizon-rust/horizon.git horizon
#   cd horizon
#   git apply ../horizon-android-port/port.patch
#   git apply ../horizon-android-port/live-graphics.patch
#   git apply ../horizon-android-port/perf-overlay.patch
#   cargo fetch
#   bash ../horizon-android-port/vendor-winit.sh third_party/winit

# 2. Toolchain (this checkout was built with rustc 1.100.1, NDK 27.3, API 26)
curl -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal --default-toolchain stable
rustup target add aarch64-linux-android
export NDK=$ANDROID_SDK_ROOT/ndk/27.3.13750724
export TOOLCHAIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$TOOLCHAIN/bin/aarch64-linux-android26-clang
export CC_aarch64_linux_android=$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER
export AR_aarch64_linux_android=$TOOLCHAIN/bin/llvm-ar
export ANDROID_NDK_HOME=$NDK

# 3. Client and preparer (API 26 for AAudio; 16 KB segments for Android 16).
#    `fast` = -O3 without LTO. Both profiles strip at link time, which saves
#    ~50 MiB per binary. (`small` = -Os also exists but compiling it needs more
#    than 16 GiB of free RAM on this workspace; see the note below.)
cargo rustc -p horizon-android --profile fast --target aarch64-linux-android -- \
  -C link-arg=-Wl,-z,max-page-size=16384
cargo rustc -p horizon-prepare --bin horizon-prepare --profile fast \
  --target aarch64-linux-android -- -C link-arg=-Wl,-z,max-page-size=16384

cp target/aarch64-linux-android/fast/libmain.so \
   /path/to/Domrei-Launcher/app/src/main/jniLibs/arm64-v8a/libmain.so
cp target/aarch64-linux-android/fast/horizon-prepare \
   /path/to/Domrei-Launcher/app/src/main/jniLibs/arm64-v8a/libhorizon_prepare.so
```

Then build the APK with the checkout pointed at:

```bash
./gradlew :app:assembleDebug -PhorizonDir=../horizon -PhorizonVariant=fast
```

## Resource preparation (Java-free on the device)

`horizon-prepare --prepare` runs the vanilla Java exporters, so it cannot run on the
phone in a Java-free build. Instead:

1. **Build time** (`.github/workflows/horizon-resources.yml`): a runner with JDK 25
   downloads the pinned Minecraft files and runs the host `horizon-prepare --prepare`,
   then zips everything except `assets/` (the textures, sounds and languages are large and
   are reproduced on the device from the pinned files). The result is the
   `horizon-generated` artefact.
2. **Packaging**: that zip is placed in `app/src/main/assets/horizon-generated.zip`.
3. **Runtime** (`HorizonResourceInstaller`, `HorizonPrepare`): the launcher downloads the
   pinned game files (client, server, libraries, asset objects) from the pins bundled as
   `assets/horizon-lock.json`, extracts `horizon-generated.zip` over
   `files/horizon/resources`, then runs the native preparer with no Java:

   ```
   horizon-prepare --assets-only --root … --minecraft-dir … --version-json … --server-jar … --output …
   horizon-prepare sounds       --root … --minecraft-dir … --version-json … --output …
   horizon-prepare --check      --root … --output …
   ```

   The game starts only if `--check` accepts the folder. No JRE is downloaded or run. There is
   no preparer root: `HorizonLauncher.ensureRoot` writes the bundled pins as `research-lock.json`
   in a scratch folder, which is all `--root` is used for.

`--assets-only` is a native-only mode added to `horizon-prepare`: it imports the pinned
files (like `--prepare`) and copies the client's assets/data and the worldgen bundles, but
runs no exporter. The generated data it needs comes from the APK bundle.

### Storage layout

- **Downloaded Minecraft files** (`versions/`, `libraries/`, `assets/`, the server jar):
  `data/data/<pkg>/files/minecraft` — the app's private storage (`HorizonLauncher.gameFilesDir`).
- **Prepared resources** (the folder the client reads as `HORIZON_RESOURCES`):
  `Android/data/<pkg>/files/horizon/resources` — beside the instances, so the player can see
  and manage it (`HorizonLauncher.resourcesDir`).
- **Logs, the extracted preparer and its small root** (`research-lock.json` only):
  `data/data/<pkg>/files/horizon`.
- **Instances, worlds and crash reports:** `Android/data/<pkg>/files/instances`.

## APK size

The launcher package is dominated by the native client, so it is packaged for size:

- **arm64 only** (`ndk.abiFilters`): the x86/x86_64/armeabi copies of libc++,
  JNA and unpack200 are not shipped.
- **Compressed jniLibs** (`useLegacyPackaging = true`): the stripped ~130 MiB
  client deflates to ~50 MiB. `targetSdk` 28 extracts it at install; the ELF is
  still linked with 16 KiB segments, so 16 KiB-page devices load it correctly.
- **Stripped Rust profiles** (`strip = "symbols"`): no symbol tables in the APK.
- **`small` profile** (`opt-level = "s"`, stripped): an optional smaller build; the
  compiler peaks near 15 GiB on this workspace, so raise the build box memory first.
- **R8 release** (`:app:assembleRelease`, signed with the debug key so it
  installs over the debug build): removes unused Compose/runtime classes from
  the ~29 MiB of debug dex.
- Compose's `ui-tooling` and `ui-test-manifest` are no longer `debugImplementation`
  dependencies, so their classes never enter the packaged dex.

Measured on this workspace: debug **72.1 MB**, R8 release **57.6 MB** (the
original uncompressed/unsplit package was 199 MB).

## What the patch changes

- **New crate `crates/horizon-android`**: `android_main`, stdout/stderr to the
  launcher log, in-process `horizon-prepare` fallback, `AndroidApp` hand-off.
- **`horizon-client::platform`**: winit event loop built with the `AndroidApp`;
  launch arguments parsed from `HORIZON_*`.
- **`horizon-client::android_input`**: reads the launcher HUD's mmap ring
  (pointer, look, buttons, keys, text, IME flag) and wakes the event loop. The
  client also writes a GUI flag: the HUD shows its drawn pointer in menus and
  hides it over the world.
- **Keys as real events**: the HUD's GLFW key codes become a `KeyEvent` and go
  through the normal `WindowEvent::KeyboardInput` path (shortcuts, screens,
  chat, debug keys, mod hooks), exactly like a physical keyboard. This needs
  the vendored winit (see above).
- **Input rings**: read-write open (the read index is the writer's
  acknowledgement); HUD touches drained in `Game` and the loading menu.
- **GUI**: HUD look drags, tap-to-click, pointer capture treated as held on
  Android (there is no cursor to grab).
- **TLS on bionic** (`crates/horizon-android/src/tls_keys.c`, linked with
  `--wrap=pthread_key_create` etc.): Rust's TLS keys are kept in a per-thread
  heap table and only one real bionic key is used, to find the table and run
  its destructors at thread exit. Android's Rust target has
  `target_thread_local = 0`, so every `thread_local!` (even `const` ones)
  otherwise consumes one of bionic's 128 process-wide keys; Horizon crossed
  that at world join with `fatal runtime error: out of TLS keys`.
  (`_Thread_local` in the shim is avoided: the NDK compiles it as emulated TLS,
  which calls the same pthread key functions and would recurse. If an
  interrupted build leaves the build script unrun, `touch
  crates/horizon-android/build.rs` before linking, or `--wrap` will be absent.)
- **Live graphics settings**: the client checks `horizon-graphics.txt` (in the instance's
  game folder) twice a second and reloads it when it changes, so the launcher's Display
  settings and the HUD sidebar's Resolution Scale and FPS Display switches apply to the
  running game. Writes are applied only after the timestamp is stable across two checks, and
  the launcher replaces the file by rename, so a half-written file is never parsed.
- **Minimal performance overlay**: the FPS overlay shows only `N fps`; the graph mode adds
  the frame-time graph. Frame, max, CPU, GPU and wait times are no longer drawn.
- **Stability on bionic**:
  - tick/frame lanes = 1 (no rayon helper pool);
  - `horizon-guest-stack` supports Android (160 MiB `RUST_MIN_STACK` thread);
  - logging mirrors every message to stderr (the launcher reads it).
- **16 KB pages**: `libmain`/`horizon-prepare` linked with
  `-Wl,-z,max-page-size=16384`.

The `horizon-game` dependency is built with `["audio"]` only: the TLS-heavy
`horizon-extras` (friends/cosmetics/telemetry) set was dropped to leave TLS-key
headroom on Android.
