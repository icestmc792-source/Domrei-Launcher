package com.domrei.launcher.launch

import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.tween
import com.domrei.gameengine.GameEngineState
import com.domrei.gameengine.GameLaunchRequest
import com.domrei.gameengine.HyperOsDisplayOptimizer
import com.domrei.gameengine.renderer.RendererDescriptor
import com.domrei.gameengine.renderer.VulkanDriverDescriptor
import com.domrei.gameengine.runtime.JavaRuntimeVersion
import com.domrei.launcher.minecraft.DownloadFileItem
import com.domrei.launcher.minecraft.DownloadStageStatus
import com.domrei.launcher.minecraft.InstallProgressSnapshot
import java.io.File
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
    VERIFY_ACCOUNT,
    VERIFY_FILES,
    PREPARE_RUNTIME,
    PREPARE_RENDERER,
    BUILD_SPEC,
}

internal data class EngineStageDisplay(
    val title: String,
    val detail: String,
)

internal fun formatEngineStageDisplay(
    context: Context,
    state: GameEngineState,
    runtimeLabel: String,
    rendererLabel: String,
    instanceName: String,
    rawStage: String,
): EngineStageDisplay {
    val cleanStage = rawStage.trim()
    val isDownloading = cleanStage.startsWith("Downloading", ignoreCase = true)
    val isExtracting = cleanStage.startsWith("Extracting", ignoreCase = true)
    return when (state) {
        GameEngineState.PREPARING_RUNTIME -> {
            val title = when {
                isDownloading -> context.getString(R.string.launch_title_downloading_format, runtimeLabel)
                isExtracting -> context.getString(R.string.launch_title_extracting_format, runtimeLabel)
                else -> context.getString(R.string.launch_title_preparing_format, runtimeLabel)
            }
            EngineStageDisplay(title = title, detail = cleanStage.ifEmpty { title })
        }
        GameEngineState.PREPARING_RENDERER -> {
            val title = when {
                isDownloading -> context.getString(R.string.launch_title_downloading_format, rendererLabel)
                isExtracting -> context.getString(R.string.launch_title_extracting_format, rendererLabel)
                else -> context.getString(R.string.launch_title_preparing_format, rendererLabel)
            }
            EngineStageDisplay(title = title, detail = cleanStage.ifEmpty { title })
        }
        GameEngineState.BUILDING_SPEC -> EngineStageDisplay(
            title = context.getString(R.string.launch_title_starting_format, instanceName),
            detail = cleanStage.ifEmpty { context.getString(R.string.launch_detail_building_config) },
        )
        else -> EngineStageDisplay(
            title = context.getString(R.string.launch_title_starting_format, instanceName),
            detail = cleanStage,
        )
    }
}

internal fun buildPreLaunchSnapshot(
    context: Context,
    includeAccountVerify: Boolean,
    accountLabel: String,
    instanceFilesLabel: String,
    runtimeLabel: String,
    rendererLabel: String,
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
        if (includeAccountVerify) {
            add(
                DownloadFileItem(
                    fileName = accountLabel,
                    sizeMb = 1f,
                    progress = progressFor(PreLaunchStage.VERIFY_ACCOUNT),
                    status = statusFor(PreLaunchStage.VERIFY_ACCOUNT),
                ),
            )
        }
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
                fileName = context.getString(R.string.launch_step_prepare_runtime, runtimeLabel),
                sizeMb = 19f,
                progress = progressFor(PreLaunchStage.PREPARE_RUNTIME),
                status = statusFor(PreLaunchStage.PREPARE_RUNTIME),
            ),
        )
        add(
            DownloadFileItem(
                fileName = context.getString(R.string.launch_step_prepare_renderer, rendererLabel),
                sizeMb = 6f,
                progress = progressFor(PreLaunchStage.PREPARE_RENDERER),
                status = statusFor(PreLaunchStage.PREPARE_RENDERER),
            ),
        )
        add(
            DownloadFileItem(
                fileName = context.getString(R.string.launch_step_build_spec),
                sizeMb = 0.5f,
                progress = progressFor(PreLaunchStage.BUILD_SPEC),
                status = statusFor(PreLaunchStage.BUILD_SPEC),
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

internal fun buildRuntimeDownloadSnapshot(
    context: Context,
    runtime: JavaRuntimeVersion,
    fraction: Float,
    stage: String,
    downloadedMb: Float = 0f,
    totalMb: Float = 0f,
    speedMbPerSec: Float = 0f,
    errorMessage: String? = null,
): InstallProgressSnapshot {
    val clamped = fraction.coerceIn(0f, 1f)
    val hasError = !errorMessage.isNullOrBlank()
    val isComplete = !hasError && clamped >= 0.999f

    val activeStageIndex = when {
        clamped >= 0.72f -> 2
        clamped >= 0.45f -> 1
        else -> 0
    }
    fun statusFor(idx: Int): DownloadStageStatus = when {
        hasError && idx == activeStageIndex -> DownloadStageStatus.ERROR
        isComplete || idx < activeStageIndex -> DownloadStageStatus.DONE
        idx == activeStageIndex -> DownloadStageStatus.DOWNLOADING
        else -> DownloadStageStatus.WAITING
    }
    fun progressFor(idx: Int): Float = when {
        isComplete || idx < activeStageIndex -> 1f
        idx == activeStageIndex -> when (idx) {
            0 -> ((clamped - 0.03f) / 0.42f).coerceIn(0f, 1f)
            1 -> ((clamped - 0.45f) / 0.25f).coerceIn(0f, 1f)
            else -> ((clamped - 0.72f) / 0.28f).coerceIn(0f, 1f)
        }
        else -> 0f
    }

    val title = when {
        isComplete -> context.getString(R.string.install_complete_format, runtime.displayName)
        clamped >= 0.72f && stage.startsWith("Extracting", ignoreCase = true) ->
            context.getString(R.string.launch_title_extracting_format, runtime.displayName)
        clamped >= 0.72f ->
            context.getString(R.string.launch_title_preparing_format, runtime.displayName)
        else -> context.getString(R.string.launch_title_downloading_format, runtime.displayName)
    }

    val hasTransfer = !isComplete && !hasError && activeStageIndex < 2 && totalMb > 0f
    val subtitle = when {
        hasTransfer -> context.getString(
            R.string.download_speed_format,
            String.format(Locale.US, "%.1f", downloadedMb.coerceIn(0f, totalMb)),
            String.format(Locale.US, "%.1f", totalMb),
            String.format(Locale.US, "%.1f", speedMbPerSec.coerceAtLeast(0f)),
        )
        stage.isNotBlank() && stage != title -> stage
        else -> runtime.supportedMinecraftRange
    }

    val items = listOf(
        DownloadFileItem(
            fileName = context.getString(R.string.runtime_step_universal),
            sizeMb = 0f,
            progress = progressFor(0),
            status = statusFor(0),
        ),
        DownloadFileItem(
            fileName = context.getString(R.string.runtime_step_binaries),
            sizeMb = 0f,
            progress = progressFor(1),
            status = statusFor(1),
        ),
        DownloadFileItem(
            fileName = context.getString(R.string.runtime_step_extract),
            sizeMb = 0f,
            progress = progressFor(2),
            status = statusFor(2),
        ),
    )

    return InstallProgressSnapshot(
        progress = clamped,
        currentFileName = errorMessage ?: stage,
        downloadedMb = downloadedMb,
        totalMb = totalMb,
        speedMbPerSec = speedMbPerSec,
        files = items,
        isComplete = isComplete,
        errorMessage = errorMessage,
        statusTitle = title,
        statusSubtitle = subtitle,
        hasTransferMetrics = hasTransfer,
    )
}

internal suspend fun executePlayLaunch(
    targetInstance: LauncherInstance,
    ui: LauncherUiTaskState,
    bridge: LauncherViewportBridge,
    accounts: List<LauncherAccount>,
    preferredRuntime: JavaRuntimeVersion?,
    allocatedMemoryMb: Int,
    customJvmArgs: String,
    selectedRendererDescriptor: RendererDescriptor,
    useSystemVulkanDriver: Boolean,
    selectedVulkanDriverDescriptor: VulkanDriverDescriptor,
    horizonUseSystemVulkanDriver: Boolean,
    horizonVulkanDriverDescriptor: VulkanDriverDescriptor,
    resolutionScale: Int,
    ignoreNotch: Boolean,
    useAngle: Boolean,
    useSurfaceViewRendering: Boolean,
    sustainedPerformanceMode: Boolean,
    surfaceVsync: Boolean,
    javaHome: String?,
) {
val initialAccount = bridge.selectedAccount
                val accountToVerify = initialAccount?.takeIf {
                    AccountSkinManager.isMicrosoftAccount(it)
                }
                val isMicrosoftVerify = accountToVerify != null
                val accountName = initialAccount?.username ?: bridge.launchUsername
                val accountStageLabel = bridge.context.getString(
                    R.string.launch_step_verify_account,
                    accountName,
                )
                var filesStageLabel = bridge.context.getString(
                    R.string.launch_step_verify_files,
                    targetInstance.name,
                )
                var currentRuntimeLabel = preferredRuntime?.displayName ?: "Internal"
                val filesBase = if (isMicrosoftVerify) 0.15f else 0f
                val filesSpan = if (isMicrosoftVerify) 0.45f else 0.50f
                val engineBase = filesBase + filesSpan
                val engineSpan = 1f - engineBase
                var lastEngineStage = PreLaunchStage.PREPARE_RUNTIME

                try {
                    // Horizon is a separate native Rust engine, not a Java mod loader, so it does
                    // not go through the Java launch path below. Its Android build does not exist
                    // yet, so fail clearly here rather than silently launching vanilla instead.
                    // TODO(horizon-android): route Horizon instances to the native engine once its
                    // Android target ships.
                    if (targetInstance.loaderType == InstanceLoaderType.HORIZON) {
                        // Horizon runs as its own native Activity (HorizonLauncher) in this process.
                        // On Play it needs two things: Java 25 (its exporters) and the pinned
                        // Minecraft version (its prepare imports it). Fetch whichever is missing,
                        // with progress, before the client starts.
                        val root = HorizonLauncher.ensureRoot(bridge.context)
                        val version = HorizonLauncher.pinnedVersion(root) ?: targetInstance.mcVersion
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

                        // 1. Java 25 (the pinned runtime) for Horizon's exporters.
                        var effectiveJavaHome = javaHome
                        if (effectiveJavaHome.isNullOrBlank()) {
                            report("Java 25 runtime")
                            val runtime = bridge.gameEngine.jdkManager.ensureRuntimeInstalled(
                                version = JavaRuntimeVersion.JRE_25,
                            ) { progress -> report(progress.stage, progress.progressFraction) }
                            if (runtime.isFailure) {
                                reportFailure(runtime.exceptionOrNull()?.message ?: "Java 25 download failed")
                                delay(2600L)
                                return
                            }
                            effectiveJavaHome = runtime.getOrThrow().execHomeDir.absolutePath
                        }

                        // 2. The pinned Minecraft files Horizon's prepare imports.
                        val pinnedResult = HorizonBaseProvisioner.ensurePinnedManifest(
                            root = root,
                            version = version,
                            onProgress = { detail -> report(detail, 0.004f) },
                        )
                        if (pinnedResult.isFailure) {
                            reportFailure(
                                pinnedResult.exceptionOrNull()?.message
                                    ?: "pinned version file download failed",
                            )
                            delay(2600L)
                            return
                        }
                        val provision = HorizonBaseProvisioner.ensure(
                            rootDir = bridge.instanceManager.rootDir,
                            pinnedManifest = pinnedResult.getOrThrow(),
                            version = version,
                            onProgress = { detail, fraction -> report(detail, 0.4f * fraction) },
                        )
                        if (provision.isFailure) {
                            reportFailure(provision.exceptionOrNull()?.message ?: "download failed")
                            delay(2600L)
                            return
                        }

                        // 3. Horizon's own preparation: import, compile/run the Java exporters,
                        //    copy sounds. It runs here, not in the activity, so the launcher's bar
                        //    shows it; the activity then starts with the resources in place.
                        val resources = File(HorizonLauncher.home(bridge.context), "resources")
                        var prepareStage = "Preparing Minecraft $version"
                        var prepareFraction = 0f
                        fun reportPrepare() {
                            report(
                                prepareStage,
                                0.4f + 0.6f * prepareFraction.coerceIn(0f, 1f),
                            )
                        }
                        val java = effectiveJavaHome
                        if (java.isNullOrBlank()) {
                            reportFailure("Java 25 runtime is not available")
                            delay(2600L)
                            return
                        }
                        reportPrepare()
                        val prepared = HorizonPrepare.run(
                            context = bridge.context,
                            root = root,
                            minecraftDir = bridge.instanceManager.rootDir,
                            pinnedManifest = pinnedResult.getOrThrow(),
                            javaHome = java,
                            version = version,
                            resources = resources,
                            onMessage = { detail ->
                                prepareStage = detail
                                reportPrepare()
                            },
                            onFraction = { fraction ->
                                prepareFraction = fraction
                                reportPrepare()
                            },
                        )
                        if (prepared.isFailure) {
                            reportFailure(
                                prepared.exceptionOrNull()?.message ?: "Horizon prepare failed",
                            )
                            delay(2600L)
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
                            logManager = bridge.gameEngine.logManager,
                            javaHome = effectiveJavaHome,
                            account = horizonAccount,
                            vulkanDriverLibPath = if (horizonUseSystemVulkanDriver) {
                                null
                            } else {
                                horizonVulkanDriverDescriptor.driverInfo?.primaryLibFile?.absolutePath
                            },
                            vulkanIcdPath = if (horizonUseSystemVulkanDriver) {
                                null
                            } else {
                                horizonVulkanDriverDescriptor.driverInfo?.icdFile?.absolutePath
                            },
                        )
                        return
                    }

                    ui.activeEngineTask = InstanceInstallTask(
                        id = "launch_${targetInstance.id}_${System.currentTimeMillis()}",
                        instanceName = targetInstance.name,
                        loaderType = targetInstance.loaderType,
                        mcVersion = targetInstance.mcVersion,
                        loaderVersion = targetInstance.loaderVersion,
                        isInstanceInstall = false,
                        customStatusTitle = if (isMicrosoftVerify) {
                            bridge.context.getString(R.string.launch_verifying_account_title)
                        } else {
                            bridge.context.getString(R.string.launch_verifying_files_title)
                        },
                    )

                    // 1. Verify Microsoft account token & profile before touching game launch
                    var verifiedAccount = initialAccount
                    if (accountToVerify != null) {
                        val accountTitle = bridge.context.getString(R.string.launch_verifying_account_title)
                        val accountSubtitle = bridge.context.getString(
                            R.string.launch_verifying_account_subtitle,
                            accountToVerify.username,
                        )
                        ui.engineSnapshot = buildPreLaunchSnapshot(
                            context = bridge.context,
                            includeAccountVerify = true,
                            accountLabel = accountStageLabel,
                            instanceFilesLabel = filesStageLabel,
                            runtimeLabel = currentRuntimeLabel,
                            rendererLabel = selectedRendererDescriptor.displayName,
                            activeStage = PreLaunchStage.VERIFY_ACCOUNT,
                            stageProgress = 0.25f,
                            overallProgress = 0.04f,
                            statusTitle = accountTitle,
                            statusSubtitle = accountSubtitle,
                            currentDetail = bridge.context.getString(R.string.microsoft_verify_token),
                        )
                        val accountResult = bridge.verifyAccountProfile(accountToVerify)
                        val accountError = accountResult.exceptionOrNull()
                        if (accountError != null) {
                            if (accountError is CancellationException) throw accountError
                            val errText = accountError.message
                                ?: bridge.context.getString(R.string.launch_verify_account_failed)
                            ui.engineSnapshot = buildPreLaunchSnapshot(
                                context = bridge.context,
                                includeAccountVerify = true,
                                accountLabel = accountStageLabel,
                                instanceFilesLabel = filesStageLabel,
                                runtimeLabel = currentRuntimeLabel,
                                rendererLabel = selectedRendererDescriptor.displayName,
                                activeStage = PreLaunchStage.VERIFY_ACCOUNT,
                                stageProgress = 1f,
                                overallProgress = 0.04f,
                                statusTitle = accountTitle,
                                statusSubtitle = accountSubtitle,
                                currentDetail = errText,
                                errorMessage = errText,
                            )
                            delay(2600L)
                            return
                        }
                        val (latestAcc, profile) = accountResult.getOrThrow()
                        bridge.wardrobeCapesByAccountId[latestAcc.id] = profile.capes
                        profile.skinUrl?.let { bridge.wardrobeSkinUrlsByAccountId[latestAcc.id] = it }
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
                        verifiedAccount = updatedAcc
                    }

                    // 2. Verify & repair game files (version JSON, client JAR, libraries, assets)
                    val checkFilesTitle = bridge.context.getString(R.string.launch_verifying_files_title)
                    val downloadFilesTitle = bridge.context.getString(R.string.launch_downloading_files_title)
                    var activeFilesTitle = checkFilesTitle
                    var didDownloadFiles = false
                    var downloadedMbLatest = 0f
                    var totalDownloadMbLatest = 0f
                    var speedMbPerSecLatest = 0f

                    ui.engineSnapshot = buildPreLaunchSnapshot(
                        context = bridge.context,
                        includeAccountVerify = isMicrosoftVerify,
                        accountLabel = accountStageLabel,
                        instanceFilesLabel = filesStageLabel,
                        runtimeLabel = currentRuntimeLabel,
                        rendererLabel = selectedRendererDescriptor.displayName,
                        activeStage = PreLaunchStage.VERIFY_FILES,
                        stageProgress = 0f,
                        overallProgress = filesBase,
                        statusTitle = checkFilesTitle,
                        statusSubtitle = "${targetInstance.name} • ${targetInstance.mcVersion}",
                        currentDetail = bridge.context.getString(
                            R.string.launch_verifying_file_detail,
                            targetInstance.mcVersion,
                        ),
                    )
                    val verifyResult = bridge.instanceManager.verifyAndRepairInstance(
                        instance = targetInstance,
                        includeAssets = true,
                    ) { update ->
                        if (update.isDownloading) {
                            didDownloadFiles = true
                            downloadedMbLatest = update.downloadedMb
                            totalDownloadMbLatest = update.totalDownloadMb
                            speedMbPerSecLatest = update.speedMbPerSec
                            val missingTotal = update.missingFilesCount.coerceAtLeast(1)
                            val doneCount = update.completedFilesCount.coerceIn(0, missingTotal)
                            activeFilesTitle = downloadFilesTitle
                            filesStageLabel = bridge.context.getString(
                                R.string.launch_step_download_files,
                                doneCount,
                                missingTotal,
                            )
                            val dlSubtitle = bridge.context.getString(
                                R.string.launch_downloading_files_subtitle,
                                doneCount,
                                missingTotal,
                                String.format(Locale.US, "%.1f", update.downloadedMb),
                                String.format(Locale.US, "%.1f", update.totalDownloadMb.coerceAtLeast(0.01f)),
                                String.format(Locale.US, "%.1f", update.speedMbPerSec),
                            )
                            ui.engineSnapshot = buildPreLaunchSnapshot(
                                context = bridge.context,
                                includeAccountVerify = isMicrosoftVerify,
                                accountLabel = accountStageLabel,
                                instanceFilesLabel = filesStageLabel,
                                runtimeLabel = currentRuntimeLabel,
                                rendererLabel = selectedRendererDescriptor.displayName,
                                activeStage = PreLaunchStage.VERIFY_FILES,
                                stageProgress = update.fraction,
                                overallProgress = update.fraction,
                                statusTitle = downloadFilesTitle,
                                statusSubtitle = dlSubtitle,
                                currentDetail = bridge.context.getString(
                                    R.string.downloading_item_format,
                                    update.currentFileName,
                                ),
                                downloadedMb = update.downloadedMb,
                                totalMb = update.totalDownloadMb,
                                speedMbPerSec = update.speedMbPerSec,
                                hasTransferMetrics = true,
                            )
                        } else {
                            activeFilesTitle = checkFilesTitle
                            ui.engineSnapshot = buildPreLaunchSnapshot(
                                context = bridge.context,
                                includeAccountVerify = isMicrosoftVerify,
                                accountLabel = accountStageLabel,
                                instanceFilesLabel = filesStageLabel,
                                runtimeLabel = currentRuntimeLabel,
                                rendererLabel = selectedRendererDescriptor.displayName,
                                activeStage = PreLaunchStage.VERIFY_FILES,
                                stageProgress = update.fraction,
                                overallProgress = filesBase + update.fraction * filesSpan,
                                statusTitle = checkFilesTitle,
                                statusSubtitle = "${targetInstance.name} • ${update.currentFileName}",
                                currentDetail = bridge.context.getString(
                                    R.string.launch_verifying_file_detail,
                                    update.currentFileName,
                                ),
                            )
                        }
                    }
                    val verifyError = verifyResult.exceptionOrNull()
                    if (verifyError != null) {
                        if (verifyError is CancellationException) throw verifyError
                        val errText = verifyError.message
                            ?: bridge.context.getString(R.string.launch_verify_files_failed)
                        ui.engineSnapshot = buildPreLaunchSnapshot(
                            context = bridge.context,
                            includeAccountVerify = isMicrosoftVerify,
                            accountLabel = accountStageLabel,
                            instanceFilesLabel = filesStageLabel,
                            runtimeLabel = currentRuntimeLabel,
                            rendererLabel = selectedRendererDescriptor.displayName,
                            activeStage = PreLaunchStage.VERIFY_FILES,
                            stageProgress = 1f,
                            overallProgress = filesBase,
                            statusTitle = activeFilesTitle,
                            statusSubtitle = targetInstance.name,
                            currentDetail = errText,
                            downloadedMb = downloadedMbLatest,
                            totalMb = totalDownloadMbLatest,
                            speedMbPerSec = speedMbPerSecLatest,
                            hasTransferMetrics = didDownloadFiles && totalDownloadMbLatest > 0f,
                            errorMessage = errText,
                        )
                        delay(2600L)
                        return
                    }

                    // 3. Prepare runtime, renderer, build launch spec & launch into GameActivity
                    runCatching { ControlLayoutStore(bridge.context).syncIndexToDisk() }
                    val hostActivity = bridge.context.findActivity()
                    val (rawW, rawH) = if (hostActivity != null) {
                        HyperOsDisplayOptimizer.resolveLaunchDisplayBounds(hostActivity)
                    } else {
                        val dm = bridge.context.resources.displayMetrics
                        dm.widthPixels to dm.heightPixels
                    }
                    val inMultiWindow = hostActivity != null && hostActivity.isInMultiWindowMode
                    val (scaledWidth, scaledHeight) = HyperOsDisplayOptimizer.computeScaledResolution(
                        containerWidth = rawW,
                        containerHeight = rawH,
                        resolutionScale = resolutionScale,
                        enforceLandscapeFloor = !inMultiWindow,
                    )
                    val effectiveUsername = verifiedAccount?.username ?: bridge.launchUsername

                    val request = GameLaunchRequest(
                        instanceName = targetInstance.name,
                        minecraftVersion = targetInstance.mcVersion,
                        loaderType = when (targetInstance.loaderType) {
                            InstanceLoaderType.FABRIC -> "Fabric"
                            InstanceLoaderType.HORIZON -> "Horizon"
                            else -> "Vanilla"
                        },
                        loaderVersion = targetInstance.loaderVersion,
                        minecraftRootDir = bridge.instanceManager.rootDir,
                        instanceGameDir = bridge.instanceManager.gameDirFor(targetInstance.id),
                        username = effectiveUsername,
                        uuid = verifiedAccount?.uuid
                            ?: GameLaunchRequest.generateOfflineUuid(effectiveUsername),
                        accessToken = verifiedAccount?.accessToken ?: "0",
                        minMemoryMb = JavaPreferences.resolveMinMemoryMb(allocatedMemoryMb),
                        maxMemoryMb = allocatedMemoryMb,
                        preferredRuntime = preferredRuntime,
                        preferredRenderer = selectedRendererDescriptor.effectiveType,
                        preferredRendererDescriptorId = selectedRendererDescriptor.id,
                        windowWidth = scaledWidth,
                        windowHeight = scaledHeight,
                        resolutionScale = resolutionScale,
                        ignoreNotch = ignoreNotch,
                        useAngle = useAngle,
                        useSystemVulkanDriver = useSystemVulkanDriver,
                        vulkanDriverLibPath = if (useSystemVulkanDriver) {
                            null
                        } else {
                            selectedVulkanDriverDescriptor.driverInfo?.primaryLibFile?.absolutePath
                        },
                        vulkanIcdPath = if (useSystemVulkanDriver) {
                            null
                        } else {
                            selectedVulkanDriverDescriptor.driverInfo?.icdFile?.absolutePath
                        },
                        useSurfaceViewRendering = useSurfaceViewRendering,
                        sustainedPerformanceMode = sustainedPerformanceMode,
                        surfaceVsync = surfaceVsync,
                        extraJvmArgs = JavaPreferences.parseJvmArguments(customJvmArgs),
                    )
                    val launchResult = bridge.gameEngine.launchGame(
                        request = request,
                        scope = bridge.coroutineScope,
                        onLaunchGameActivity = { launchCtx, gameIntent ->
                            ui.launchingInstanceName = targetInstance.name
                            ui.isPlayTransitionActive = true
                            try {
                                ui.playLaunchExpand.snapTo(0f)
                                ui.playLaunchExpand.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(
                                        durationMillis = 420,
                                        easing = PlayExpandEasing,
                                    ),
                                )
                                // Reset transient chrome only once full-screen black covers the launcher
                                // so background panels do not animate mid-resize.
                                ui.activeEngineTask = null
                                ui.engineSnapshot = null
                                ui.isProgressBarExpanded = false
                                ui.isChangePanelOpen = false
                                ui.currentDestination = null
                                ui.gameActivityStartedForTransition = true
                                (hostActivity ?: launchCtx).startActivityNoTransition(
                                    intent = gameIntent,
                                    extraFlags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION,
                                )
                            } catch (err: Throwable) {
                                ui.gameActivityStartedForTransition = false
                                ui.isPlayTransitionActive = false
                                ui.launchingInstanceName = ""
                                ui.playLaunchExpand.snapTo(0f)
                                throw err
                            }
                        },
                    ) { stage, fraction ->
                        val state = bridge.gameEngine.status.value.state
                        currentRuntimeLabel = bridge.gameEngine.status.value.activeRuntime?.displayName
                            ?: currentRuntimeLabel
                        val currentRendererLabel = bridge.gameEngine.status.value.activeRendererDisplayName
                            ?: bridge.gameEngine.status.value.activeRenderer?.displayName
                            ?: selectedRendererDescriptor.displayName
                        val activeEngineStage = when {
                            state == GameEngineState.BUILDING_SPEC || fraction >= 0.88f ->
                                PreLaunchStage.BUILD_SPEC
                            state == GameEngineState.PREPARING_RENDERER || fraction >= 0.60f ->
                                PreLaunchStage.PREPARE_RENDERER
                            else ->
                                PreLaunchStage.PREPARE_RUNTIME
                        }
                        lastEngineStage = activeEngineStage
                        val stageProg = when (activeEngineStage) {
                            PreLaunchStage.PREPARE_RUNTIME -> (fraction / 0.60f).coerceIn(0f, 1f)
                            PreLaunchStage.PREPARE_RENDERER -> ((fraction - 0.60f) / 0.28f).coerceIn(0f, 1f)
                            else -> ((fraction - 0.88f) / 0.12f).coerceIn(0f, 1f)
                        }
                        val engineDisplay = formatEngineStageDisplay(
                            context = bridge.context,
                            state = state,
                            runtimeLabel = currentRuntimeLabel,
                            rendererLabel = currentRendererLabel,
                            instanceName = targetInstance.name,
                            rawStage = stage,
                        )
                        ui.engineSnapshot = buildPreLaunchSnapshot(
                            context = bridge.context,
                            includeAccountVerify = isMicrosoftVerify,
                            accountLabel = accountStageLabel,
                            instanceFilesLabel = filesStageLabel,
                            runtimeLabel = currentRuntimeLabel,
                            rendererLabel = currentRendererLabel,
                            activeStage = activeEngineStage,
                            stageProgress = stageProg,
                            overallProgress = engineBase + fraction.coerceIn(0f, 1f) * engineSpan,
                            statusTitle = engineDisplay.title,
                            statusSubtitle = engineDisplay.detail,
                            currentDetail = engineDisplay.detail,
                        )
                    }
                    val launchError = launchResult.exceptionOrNull()
                    if (launchError != null) {
                        if (launchError is CancellationException) throw launchError
                        ui.isPlayTransitionActive = false
                        ui.gameActivityStartedForTransition = false
                        ui.launchingInstanceName = ""
                        ui.playLaunchExpand.snapTo(0f)
                        val errText = launchError.message
                            ?: bridge.context.getString(R.string.launch_prepare_failed)
                        ui.engineSnapshot = buildPreLaunchSnapshot(
                            context = bridge.context,
                            includeAccountVerify = isMicrosoftVerify,
                            accountLabel = accountStageLabel,
                            instanceFilesLabel = filesStageLabel,
                            runtimeLabel = currentRuntimeLabel,
                            rendererLabel = selectedRendererDescriptor.displayName,
                            activeStage = lastEngineStage,
                            stageProgress = 1f,
                            overallProgress = engineBase,
                            statusTitle = bridge.context.getString(R.string.launch_title_starting_format, targetInstance.name),
                            statusSubtitle = targetInstance.name,
                            currentDetail = errText,
                            errorMessage = errText,
                        )
                        delay(2600L)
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
