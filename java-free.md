# Java-free preparation: embedded table bundle

Status: implementation plan. No code has been changed yet.

## Goal

Remove Java from Horizon's Android preparation path by compiling a pre-generated
`horizon-tables.zip` directly into `libhorizon_prepare.so`.

The phone must not:

- download a JRE;
- set `JAVA_HOME`;
- run `java`, `javac`, or an exporter JVM;
- need network access to fetch tables.

Java remains a build-time tool only: a CI machine with JDK 25 generates the table
bundle once. The Android APK build still needs a JDK for Gradle/AGP, but the
preparer itself runs without one.

## What is embedded

`libhorizon_prepare.so` contains the compressed bundle as read-only bytes:

```text
libhorizon_prepare.so
  ├─ Rust preparer
  └─ horizon-tables.zip
       ├─ tables-manifest.json
       ├─ facts.json
       ├─ gameplay-facts.json
       ├─ block-behaviours.json
       ├─ cached-collision.nbt
       ├─ render-definitions.json
       ├─ occlusion.nbt
       ├─ model-states.json
       ├─ entity-types.json
       ├─ entity-models.json
       ├─ mob-data.json
       ├─ movement-properties.nbt
       ├─ attributes.json
       ├─ landing-definitions.json
       ├─ damage-*.json
       ├─ command-registries.json
       ├─ creative-inventory.json
       ├─ datafix-tables.json
       ├─ items.json
       ├─ registries.json
       ├─ commands.json
       ├─ biome-parameters/
       └─ worldgen/blocks/*.nbt
```

Do **not** include:

- the client or server jar;
- assets, textures, sounds, languages, panorama, or built-in packs;
- `horizon-resources.json`;
- `horizon-prepare.json`;
- `.local/` content;
- any file that only exists to debug preparation.

The bundle is generated data derived from Mojang's files. It must not be
committed to the public repository. Build it in CI, distribute it inside the
signed APK, and review its distribution under the project's licensing rules.

## Current flow

```text
PreLaunchHelper.kt
  ├─ jdkManager.ensureRuntimeInstalled(JRE_25)
  └─ HorizonPrepare.run(javaHome = ...)

horizon-prepare
  └─ prepare_impl
       ├─ java::find_runtime(...)
       ├─ exporters::classes(...)     // javac
       ├─ exporter JVMs
       └─ datagen JVM
```

Relevant files:

- `horizon/crates/horizon-prepare/src/lib.rs` — `prepare_impl`, `Run::export`, `steps`
- `horizon/crates/horizon-prepare/src/exporters.rs` — exporter compilation
- `horizon/crates/horizon-prepare/src/java.rs` — JDK discovery and execution
- `app/src/main/java/com/domrei/launcher/launch/PreLaunchHelper.kt` — JRE 25 download
- `app/src/main/java/com/domrei/launcher/HorizonPrepare.kt` — Java environment and `--java-home`
- `app/src/main/java/com/domrei/launcher/HorizonLauncher.kt` — `HORIZON_JAVA_HOME` and JRE `LD_LIBRARY_PATH`
- `horizon/crates/horizon-android/src/lib.rs` — in-process `prepare_if_needed`

## Target flow

```text
CI (JDK 25)                         Android device
────────────                        ──────────────
horizon-prepare --prepare           libhorizon_prepare.so
  └─ horizon-tables.zip               ├─ import/verify player's pinned files
       │                              ├─ extract assets and data from the jars
       └─ cargo build with            ├─ overlay embedded tables
          bundled-tables feature      ├─ run Java-free assembly
             │                        └─ write horizon-resources.json
             └─ libhorizon_prepare.so
                  └─ APK
```

No JRE is downloaded. No Java process is started. The embedded bundle is covered
by the APK signature and cannot drift from the preparer that reads it.

## Build integration

Add an opt-in feature to `horizon-prepare`:

```toml
[features]
bundled-tables = []
```

The existing `build.rs` already computes `HORIZON_PREPARE_SOURCES_SHA256`. Extend
it to copy the CI bundle into `OUT_DIR` and hash it:

```rust
let zip = std::env::var_os("HORIZON_TABLES_ZIP")
    .map(std::path::PathBuf::from)
    .expect("bundled-tables requires HORIZON_TABLES_ZIP");
let bytes = std::fs::read(&zip)?;
let hash = sha2::Sha256::digest(&bytes);
std::fs::write(out_dir.join("horizon-tables.zip"), &bytes)?;
println!("cargo:rustc-env=HORIZON_TABLES_SHA256={hash:x}");
println!("cargo:rerun-if-changed={}", zip.display());
```

The preparer embeds it:

```rust
#[cfg(feature = "bundled-tables")]
static BUNDLED_TABLES: &[u8] =
    include_bytes!(concat!(env!("OUT_DIR"), "/horizon-tables.zip"));

#[cfg(feature = "bundled-tables")]
pub(crate) fn embedded_tables() -> Option<&'static [u8]> {
    Some(BUNDLED_TABLES)
}

#[cfg(not(feature = "bundled-tables"))]
pub(crate) fn embedded_tables() -> Option<&'static [u8]> {
    None
}
```

Build the Android preparer with:

```bash
HORIZON_TABLES_ZIP=/path/to/horizon-tables.zip \
cargo rustc -p horizon-prepare --bin horizon-prepare \
  --features bundled-tables --profile fast \
  --target aarch64-linux-android -- \
  -C link-arg=-Wl,-z,max-page-size=16384
```

Build `horizon-android` separately without the feature. `horizon-android` depends
on `horizon-prepare`; enabling the feature there would embed the bundle twice
and grow `libmain.so` as well.

The normal desktop build stays unchanged: without the feature, the Java backend
remains available for development and parity work.

## Runtime flow

`prepare_impl` selects the embedded backend before touching Java discovery:

```rust
fn prepare_impl(options: &Options, log: Log, progress: Progress) -> Result<PathBuf, String> {
    if let Some(bundle) = tables::embedded_tables() {
        return prepare_bundled(options, log, progress, bundle);
    }
    // existing Java path
    let jdk = java::find_runtime(...)?;
    // ...
}
```

`prepare_bundled` performs only Java-free work:

1. Read `research-lock.json` and hold the same locks as today.
2. Import and verify the player's pinned client/server files.
3. Extract client assets and data-pack resources.
4. Overlay the embedded tables into the output directory.
5. Verify every extracted table against `tables-manifest.json`.
6. Run the Java-free assembly:
   - `worldgen_bundles` for structure templates and worldgen JSON from the jars;
   - `worldgen_tables` for `block_flags.json` and biome parameter copies;
   - optional sounds, panorama, fonts, packs, and languages.
7. Write `horizon-resources.json` and the `horizon-prepare.json` stamp.

It never calls:

- `java::find_runtime`;
- `exporters::classes` or `Run::export`;
- the exporter worker JVMs;
- `net.minecraft.data.Main`.

Do not try to reuse `steps()` for this. It is organized around JVM lanes and
Java exporter steps. Split the shared pieces — import, extraction, manifest
writing, check stamp — into functions both paths can call, then keep
`prepare_bundled` intentionally separate.

## Bundle manifest and verification

`tables-manifest.json` inside the zip:

```json
{
  "schema": 1,
  "minecraft": "26.3",
  "preparer_output_version": 6,
  "files": {
    "facts.json": "sha256…",
    "gameplay-facts.json": "sha256…"
  }
}
```

At runtime:

- reject a manifest whose `minecraft` is not the pinned version;
- reject an unknown schema;
- resolve every path with `enclosed_name()` or an equivalent check; never join a
  zip path that contains `..` or an absolute prefix;
- hash every extracted file and compare with the manifest;
- fail the preparation rather than leaving a partially overlaid folder;
- write the resources only after all files verify.

`horizon-resources.json` gains:

```json
{
  "tables_backend": "embedded",
  "tables_key": "<sha256 of the embedded zip>",
  "tables_schema": 1
}
```

Bump `OUTPUT_VERSION` so folders prepared by the Java backend are prepared again.

`--check` continues to check schema, Minecraft version, output stamp, and extras.
It can optionally verify the table hashes when the resources are present.

## Android changes

### `HorizonPrepare.kt`

- Remove the `javaHome` parameter.
- Remove `JAVA_HOME`.
- Remove the JRE `lib` entry from `LD_LIBRARY_PATH`; keep
  `applicationInfo.nativeLibraryDir` if the preparer needs `libc++_shared.so`.
- Keep `--prepare`, `--root`, `--minecraft-dir`, `--version-json`, `--output`,
  `--server-jar`, and `--progress json`.
- Keep the sounds pass as it is; it is already Java-free.

### `PreLaunchHelper.kt`

- Remove the `jdkManager.ensureRuntimeInstalled(JRE_25)` block for Horizon.
- Stop passing `javaHome` to `HorizonPrepare.run`.
- Leave the JDK manager in place for Java Edition instances.

### `HorizonLauncher.kt`

- Remove `PINNED_JAVA_MAJOR`.
- Remove `HORIZON_JAVA_HOME`.
- Remove the JRE directory from `LD_LIBRARY_PATH`.
- Keep `HORIZON_PREPARE_ROOT`, `HORIZON_MINECRAFT_DIR`, and `HORIZON_SERVER_JAR`.
- Remove the “Java: …” log line.
- `HORIZON_PREPARE_JOBS` can stay at `1`; it limits extraction I/O rather than JVMs now.

### `horizon-android`

`prepare_if_needed` currently links `horizon-prepare` and falls back to the Java
path. Either:

- remove the in-process fallback and require the launcher to prepare first, or
- keep a small check-only path that tells the user to run the launcher.

Do not enable `bundled-tables` on `horizon-android` just to keep the fallback:
that embeds the bundle a second time in `libmain.so`. The launcher already runs
the preparer before starting the game, and the client skips preparation when
`horizon-resources.json` exists.

The existing `targetSdk 28` execution of the extracted preparer remains
unchanged.

## Build and release flow

CI job order:

1. **Table job** (JDK 25):
   - run the current `horizon-prepare --prepare` into a scratch folder;
   - run `horizon/tools/package_tables.py`;
   - produce `horizon-tables.zip` and `tables-manifest.json`;
   - keep the bundle as a build artifact, not a committed file.
2. **Android native job** (Rust + NDK, no Java for Cargo):
   - set `HORIZON_TABLES_ZIP` to the artifact;
   - build `horizon-prepare` with `--features bundled-tables`;
   - copy it to `app/src/main/jniLibs/arm64-v8a/libhorizon_prepare.so`;
   - build `horizon-android` normally;
   - run Gradle with the JDK required by Android.
3. **Release checks**:
   - `horizon-prepare --launch-api` reports `"bundled_tables": true` and the
     bundle hash;
   - the APK contains `lib/arm64-v8a/libhorizon_prepare.so` and no separate
     `horizon-tables.zip` asset;
   - a smoke run on a device with no JRE succeeds.

The local developer build without the feature still works, but it uses the Java
backend. The Android release build must fail if the feature is missing, not fall
back to Java at runtime.

## Size and storage

The bundle is already compressed; embedding it means the `.so` grows by roughly
the zip size. `gameplay-facts.json` alone is about 56 MB raw, so plan for tens of
megabytes.

Two on-device copies currently exist because `HorizonPrepare.kt` copies
`libhorizon_prepare.so` out of the APK into `files/horizon/prepare/`. Either:

- accept the duplicate storage; or
- execute the preparer directly from `applicationInfo.nativeLibraryDir` and
  remove the copy.

Embedding in the preparer is the distribution model: no asset extraction, no
download, and no network access.

## Testing

Unit tests:

- a valid bundle extracts and verifies;
- a wrong Minecraft version is rejected;
- a wrong file hash is rejected;
- a missing file is rejected;
- `../` and absolute paths are rejected;
- an interrupted overlay does not write a passing stamp;
- `--prepare` with the feature enabled does not call `java::find_runtime`.

Integration tests:

- compare the embedded bundle's contents with a desktop Java-prepared folder;
- JSON compared as parsed values, NBT compared as tags; byte equality is not
  required;
- `--check` passes on a prepared folder;
- re-running preparation with the same bundle reuses verified output.

Android test:

- clean install with no Java runtime and no JRE folder;
- clear the Horizon home;
- provision the pinned files and prepare;
- confirm no `java` process is spawned;
- confirm the resource files exist and the game launches into a world;
- update the APK with a new bundle and confirm the old manifest is invalidated.

## Implementation order

1. Add `horizon/tools/package_tables.py` and the bundle manifest.
2. Add the `bundled-tables` feature, `build.rs` embedding, and the runtime
   `embedded_tables()` accessor.
3. Add `prepare_bundled` and the verification/overlay code.
4. Add `tables_backend` / `tables_key` to `horizon-resources.json`; bump
   `OUTPUT_VERSION`.
5. Extend `--launch-api` with the bundle state and hash.
6. Remove the JRE download and Java environment from the Android launch path.
7. Remove or reduce the `horizon-android` in-process fallback.
8. Add the CI table job and release checks.
9. Test on a clean device with no Java.
10. Remove dead Java-only Android code for Horizon, keeping the desktop backend.

## Acceptance criteria

- `HORIZON_TABLES_ZIP=… cargo rustc -p horizon-prepare --features bundled-tables
  --target aarch64-linux-android` succeeds with no JDK.
- The built preparer runs `--prepare` with `JAVA_HOME` unset and no `java` on
  `PATH`.
- The Android app installs and prepares with no JRE downloaded and no `java`
  process spawned.
- `horizon-prepare --check` passes.
- The game launches from the prepared resources.
- The APK contains the bundle inside `libhorizon_prepare.so`, not as an asset.
- The desktop Java backend still works for development and parity checks.
- No jars, assets, prepared resources, table bundles, or `.local/` content are
  committed to the public repository.

## Risks

| Risk | Mitigation |
|---|---|
| APK and `.so` size grow by tens of MB | Measure the bundle before release; reduce its table set if the size is unacceptable. |
| The device stores the preparer twice | Execute from `nativeLibraryDir` or accept the copy. |
| The release build omits the feature and falls back to Java | Release check on `--launch-api` and a no-Java smoke test. |
| The bundle is stale or mismatched | Embed the manifest; verify hashes and the pinned Minecraft version at runtime. |
| Zip path traversal | Use `enclosed_name()` and reject absolute or parent paths. |
| Partial overlay leaves a broken folder | Write to staging, verify, then publish; no check stamp until complete. |
| Licensing/public-tree violation | Generate in CI, never commit the bundle, review distribution. |
| One bundle per Minecraft version | This fits the pinned 26.3 release; a multi-version package needs separate bundles. |
| Build memory/time from a large `include_bytes!` | Keep the zip compressed; measure compile and link time. |

## Out of scope

Replacing the embedded bundle with Rust-native table generators is a later
project. This plan only removes the JVM by compiling precomputed tables into the
preparer library.
