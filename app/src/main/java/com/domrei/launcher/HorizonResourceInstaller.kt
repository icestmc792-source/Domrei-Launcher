package com.domrei.launcher

import android.content.Context
import java.io.File

/**
 * Downloads the pinned Minecraft files and prepares Horizon's resources, but only the parts that
 * are missing. Horizon's client cannot play without them, so this is shared by the add-instance
 * flow (where it runs eagerly, right after the instance is named) and the launch flow (where it is
 * the fallback when an instance is played before preparation finished).
 *
 * Everything here is Java-free and needs no preparer root: the version pins are bundled in the APK
 * ([HorizonLauncher.horizonPins]), the generated data is bundled in the APK (built by
 * `.github/workflows/horizon-resources.yml`), and the launcher downloads the pinned game files into
 * `data/data`. The native `horizon-prepare` copies the assets, sounds and the extras from those
 * files (`--assets-only`, `sounds`). No JRE is downloaded or run. [onStage] reports a
 * human-readable stage and an overall `0..1` fraction.
 */
internal object HorizonResourceInstaller {
    /**
     * Makes sure the pinned game files and the prepared resources exist, downloading or copying
     * only what is missing. Returns the preparer's `--check` result: a success means the resource
     * folder is complete and the game can start.
     */
    suspend fun ensure(
        context: Context,
        root: File,
        version: String,
        onStage: (stage: String, fraction: Float) -> Unit,
    ): Result<Unit> {
        val gameFiles = HorizonLauncher.gameFilesDir(context)
        val resources = HorizonLauncher.resourcesDir(context)

        onStage("Checking Horizon resources", 0.01f)
        val alreadyPrepared = HorizonPrepare.check(context, root, resources)
        if (alreadyPrepared.isSuccess) {
            onStage("Horizon resources ready", 1f)
            return alreadyPrepared
        }

        val pins = HorizonLauncher.horizonPins(context)
            ?: return Result.failure(
                IllegalStateException("the app's bundled Horizon pins are missing"),
            )

        val pinned = HorizonBaseProvisioner.ensurePinnedManifest(
            root = root,
            pins = pins,
            version = version,
        ) { detail -> onStage(detail, 0.02f) }
        val manifest = pinned.getOrElse { return Result.failure(it) }

        val provision = HorizonBaseProvisioner.ensure(
            rootDir = gameFiles,
            pinnedManifest = manifest,
            version = version,
        ) { detail, fraction -> onStage(detail, 0.03f + 0.45f * fraction) }
        if (provision.isFailure) return provision

        onStage("Installing generated data", 0.5f)
        val generated = HorizonPrepare.installGenerated(context, resources)
        if (generated.isFailure) return generated

        onStage("Importing assets", 0.6f)
        val assets = HorizonPrepare.assetsOnly(context, root, gameFiles, manifest, version, resources)
        if (assets.isFailure) return assets

        // `assetsOnly` already imports the title panorama, Unifont, the built-in packs and the
        // languages; the sounds are the one extra it leaves out, so they are copied here before
        // the final check.
        if (!File(resources, "assets/minecraft/sounds.json").isFile) {
            onStage("Copying sounds", 0.75f)
            val sounds = HorizonPrepare.addAssets(
                context,
                "sounds",
                root,
                gameFiles,
                manifest,
                resources,
            )
            if (sounds.isFailure) return sounds
        }

        onStage("Verifying resources", 0.9f)
        val checked = HorizonPrepare.check(context, root, resources)
        if (checked.isSuccess) onStage("Horizon resources ready", 1f)
        return checked
    }
}
