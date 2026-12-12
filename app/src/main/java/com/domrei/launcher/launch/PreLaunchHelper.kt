package com.domrei.launcher.launch

import android.content.Context
import androidx.compose.animation.core.tween
import com.domrei.gameengine.HyperOsDisplayOptimizer
import com.domrei.launcher.minecraft.DownloadFileItem
import com.domrei.launcher.minecraft.DownloadStageStatus
import com.domrei.launcher.minecraft.InstallProgressSnapshot
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.domrei.launcher.*
import com.domrei.launcher.launch.*
import com.domrei.launcher.ui.components.*
import com.domrei.launcher.ui.dialogs.*
import com.domrei.launcher.ui.panels.*
import com.domrei.launcher.R

internal enum class PreLaunchStage {
    VERIFY_FILES,
    PREPARE,
    LAUNCH,
}

internal fun buildPreLaunchSnapshot(
    context: Context,
    accountLabel: String,
    instanceFilesLabel: String,
    activeStage: PreLaunchStage,
    stageProgress: Float,
    overallProgress: Float,
    statusTitle: String,
    statusSubtitle: String? = null,
    currentDetail: String,
    downloadedMb: Float = 0f,
    totalMb: Float = 0f,
    speedMbPerSec: Float = 0f,
    hasTransferMetrics: Boolean = false,
    errorMessage: String? = null,
): InstallProgressSnapshot {
    val activeOrder = activeStage.ordinal
    val hasError = !errorMessage.isNullOrBlank()
    fun statusFor(stage: PreLaunchStage): DownloadStageStatus = when {
        hasError && stage == activeStage -> DownloadStageStatus.ERROR
        stage.ordinal < activeOrder -> DownloadStageStatus.DONE
        stage == activeStage -> DownloadStageStatus.DOWNLOADING
        else -> DownloadStageStatus.WAITING
    }
    fun progressFor(stage: PreLaunchStage): Float = when {
        stage.ordinal < activeOrder -> 1f
        stage == activeStage -> stageProgress.coerceIn(0f, 1f)
        else -> 0f
    }
    val items = buildList {
        add(
            DownloadFileItem(
                fileName = instanceFilesLabel,
                sizeMb = 25f,
                progress = progressFor(PreLaunchStage.VERIFY_FILES),
                status = statusFor(PreLaunchStage.VERIFY_FILES),
            ),
        )
        add(
            DownloadFileItem(
                fileName = context.getString(R.string.launch_step_prepare_resources),
                sizeMb = 19f,
                progress = progressFor(PreLaunchStage.PREPARE),
                status = statusFor(PreLaunchStage.PREPARE),
            ),
        )
        add(
            DownloadFileItem(
                fileName = context.getString(R.string.launch_step_build_spec),
                sizeMb = 0.5f,
                progress = progressFor(PreLaunchStage.LAUNCH),
                status = statusFor(PreLaunchStage.LAUNCH),
            ),
        )
    }
    return InstallProgressSnapshot(
        progress = overallProgress.coerceIn(0f, 1f),
        currentFileName = currentDetail,
        downloadedMb = downloadedMb,
        totalMb = totalMb,
        speedMbPerSec = speedMbPerSec,
        files = items,
        isComplete = !hasError && overallProgress >= 0.999f,
        errorMessage = errorMessage,
        statusTitle = statusTitle,
        statusSubtitle = statusSubtitle,
        hasTransferMetrics = hasTransferMetrics,
    )
}

internal suspend fun executePlayLaunch(
    targetInstance: LauncherInstance,
    ui: LauncherUiTaskState,
    bridge: LauncherViewportBridge,
    accounts: List<LauncherAccount>,
    resolutionScale: Int,
    ignoreNotch: Boolean,
    sustainedPerformanceMode: Boolean,
    surfaceVsync: Boolean,
) {
val initialAccount = bridge.selectedAccount
                val accountToVerify = initialAccount?.takeIf {
                    AccountSkinManager.isMicrosoftAccount(it)
                }
                val isMicrosoftVerify = accountToVerify != null
                val accountName = initialAccount?.username ?: bridge.launchUsername
                var filesStageLabel = bridge.context.getString(
                    R.string.launch_step_verify_files,
                    targetInstance.name,
                )
                val filesBase = if (isMicrosoftVerify) 0.15f else 0f
                val filesSpan = if (isMicrosoftVerify) 0.45f else 0.50f

                try {
                    // Horizon is a separate native Rust engine, not a Java mod loader, so it does
                    // not go through the Java launch path below. Its Android build does not exist
                    // yet, so fail clearly here rather than silently launching vanilla instead.
                    // TODO(horizon-android): route Horizon instances to the native engine once its
                    // Android target ships.
                    if (targetInstance.loaderType == InstanceLoaderType.HORIZON) {
                        // Horizon runs as its own native Activity (HorizonLauncher) in this process.
                        // It needs the pinned Minecraft files (the pins bundled in the APK name
                        // them) and the generated data bundled in the APK. Fetch whichever is
                        // missing, with progress, before the client starts. No Java, no root zip.
                        val root = HorizonLauncher.ensureRoot(bridge.context)
                        val version = HorizonLauncher.pinnedVersion(bridge.context) ?: targetInstance.mcVersion
                        ui.activeEngineTask = InstanceInstallTask(
                            id = "horizon_prepare_${targetInstance.id}",
                            instanceName = targetInstance.name,
                            loaderType = targetInstance.loaderType,
                            mcVersion = version,
                            loaderVersion = targetInstance.loaderVersion,
                            isInstanceInstall = false,
                            customStatusTitle = "Preparing Horizon $version",
                        )
                        fun report(stage: String, fraction: Float = 0f) {
                            ui.engineSnapshot = InstallProgressSnapshot(
                                progress = fraction,
                                currentFileName = stage,
                                downloadedMb = 0f,
                                totalMb = 1f,
                                speedMbPerSec = 0f,
                                files = emptyList(),
                                isComplete = false,
                                statusTitle = "Preparing Horizon $version",
                                statusSubtitle = stage,
                            )
                        }
                        fun reportFailure(error: String) {
                            ui.engineSnapshot = InstallProgressSnapshot(
                                progress = 0f,
                                currentFileName = error,
                                downloadedMb = 0f,
                                totalMb = 1f,
                                speedMbPerSec = 0f,
                                files = emptyList(),
                                isComplete = false,
                                statusTitle = targetInstance.name,
                                statusSubtitle = error,
                                errorMessage = error,
                            )
                        }

                        // The selected Microsoft account's session: refresh/verify it here (the
                        // Java path does the same) so the client gets a token the session
                        // service still accepts. Without it online-mode servers refuse to admit
                        // the player even though the launcher is signed in.
                        var horizonAccount = initialAccount
                        if (accountToVerify != null) {
                            report("Verifying ${accountToVerify.username}", 0.005f)
                            val accountResult = bridge.verifyAccountProfile(accountToVerify)
                            val accountError = accountResult.exceptionOrNull()
                            if (accountError != null) {
                                if (accountError is CancellationException) throw accountError
                                reportFailure(
                                    accountError.message
                                        ?: bridge.context.getString(R.string.launch_verify_account_failed),
                                )
                                delay(2600L)
                                return
                            }
                            val (latestAcc, profile) = accountResult.getOrThrow()
                            bridge.wardrobeCapesByAccountId[latestAcc.id] = profile.capes
                            profile.skinUrl?.let {
                                bridge.wardrobeSkinUrlsByAccountId[latestAcc.id] = it
                            }
                            val updatedAcc = latestAcc.copy(
                                username = profile.username,
                                uuid = profile.uuid,
                            )
                            if (updatedAcc != latestAcc) {
                                val nextAccounts = accounts.map {
                                    if (it.id == updatedAcc.id) updatedAcc else it
                                }
                                bridge.onAccountsChange(nextAccounts)
                                bridge.accountStore.saveAccounts(nextAccounts)
                            }
                            horizonAccount = updatedAcc
                        }

                        // Java-free preparation: download the pinned game files into data/data,
                        // overlay the generated data bundled in the APK onto the prepared folder
                        // in Android/data, and let the native preparer copy assets, sounds and the
                        // extras. No JRE is downloaded or run. The add-instance flow runs the same
                        // work eagerly, so it is shared through [HorizonResourceInstaller].
                        val resources = HorizonLauncher.resourcesDir(bridge.context)
                        val prepared = HorizonResourceInstaller.ensure(
                            context = bridge.context,
                            root = root,
                            version = version,
                        ) { stage, fraction -> report(stage, fraction) }
                        if (prepared.isFailure) {
                            reportFailure(
                                "Horizon resources are not prepared: " +
                                    (prepared.exceptionOrNull()?.message ?: "missing files") +
                                    "\nResources folder: " + resources.absolutePath,
                            )
                            delay(6000L)
                            return
                        }

                        ui.isPlayTransitionActive = false
                        ui.gameActivityStartedForTransition = false
                        ui.launchingInstanceName = ""
                        ui.playLaunchExpand.snapTo(0f)
                        HorizonLauncher.launch(
                            context = bridge.context,
                            instance = targetInstance,
                            instanceManager = bridge.instanceManager,
                            account = horizonAccount,
                        )
                        return
                    }

                } catch (err: CancellationException) {
                    if (!ui.gameActivityStartedForTransition) {
                        ui.isPlayTransitionActive = false
                        ui.launchingInstanceName = ""
                        ui.playLaunchExpand.snapTo(0f)
                    }
                    throw err
                } finally {
                    ui.activeEngineTask = null
                    ui.engineSnapshot = null
                    ui.isProgressBarExpanded = false
                    ui.activeEngineLaunchJob = null
                }
}
