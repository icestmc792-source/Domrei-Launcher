package com.domrei.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlin.math.ceil
import kotlin.math.roundToInt
import com.domrei.gameengine.HyperOsDisplayOptimizer
import com.domrei.launcher.minecraft.InstallProgressSnapshot
import com.domrei.launcher.minecraft.MinecraftInstanceManager
import com.domrei.launcher.ui.theme.DomreiLauncherTheme
import com.domrei.launcher.ui.theme.LauncherColorTokens
import com.domrei.uicomponents.LocalDomreiTapFeedback
import com.domrei.uicomponents.domreiDismissFocusOnOutsideTap
import com.domrei.skinview.SkinModel
import com.domrei.skinview.SkinUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.domrei.launcher.*
import com.domrei.launcher.launch.*
import com.domrei.launcher.ui.components.*
import com.domrei.launcher.ui.dialogs.*
import com.domrei.launcher.ui.panels.*

class LauncherActivity : ComponentActivity() {
    private var skipInitialResumeRefreshRateApply = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NativeExitReporter.reportIfNew(this)
        if (CrashReporter.launchCrashActivityIfPending(this)) {
            return
        }
        CrashReporter.install(this)
        enableEdgeToEdge()
        configureFullScreenWithCutout()
        // Pre-warm SharedPreferences XML files off the main thread in parallel with Compose startup.
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                getSharedPreferences("domrei_accounts", MODE_PRIVATE)
                getSharedPreferences("domrei_appearance", MODE_PRIVATE)
                getSharedPreferences("domrei_display_preferences", MODE_PRIVATE)
                getSharedPreferences("domrei_control_layouts", MODE_PRIVATE)
            }
        }
        HyperOsDisplayOptimizer.applyPreferredRefreshRate(this)
        skipInitialResumeRefreshRateApply = true

        setContent {
            DomreiLauncherTheme {
                LauncherScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (skipInitialResumeRefreshRateApply) {
            skipInitialResumeRefreshRateApply = false
            return
        }
        HyperOsDisplayOptimizer.applyPreferredRefreshRate(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBarsImmersive()
        }
    }
}

/**
 * Main launcher screen opened directly without a blocking splash screen.
 */
@Composable
fun LauncherScreen(
    modifier: Modifier = Modifier,
    backgroundConfig: BackgroundConfig? = null,
) {
    val context = LocalContext.current
    val isInPreview = LocalInspectionMode.current
    val appearancePrefs = remember(context) { AppearancePreferences(context) }
    var backgroundItems by remember {
        mutableStateOf(
            if (isInPreview) {
                listOf(
                    BackgroundItem(
                        id = AppearancePreferences.DEFAULT_BACKGROUND_ID,
                        name = context.getString(R.string.settings_bg_default_name),
                        source = BackgroundSource.MinecraftSunset(),
                        isBuiltIn = true,
                    ),
                )
            } else {
                appearancePrefs.loadBackgroundItems()
            },
        )
    }
    var selectedBackgroundId by remember {
        mutableStateOf(
            if (isInPreview) {
                AppearancePreferences.DEFAULT_BACKGROUND_ID
            } else {
                appearancePrefs.loadSelectedBackgroundId(backgroundItems)
            },
        )
    }
    var currentBackground by remember(backgroundConfig) {
        mutableStateOf(
            backgroundConfig ?: BackgroundConfig(
                source = (backgroundItems.firstOrNull { it.id == selectedBackgroundId } ?: backgroundItems.first()).source,
            ),
        )
    }
    var accentColor by remember {
        mutableStateOf(
            if (isInPreview) {
                LauncherColorTokens.DefaultAccent
            } else {
                appearancePrefs.loadAccentColor()
            },
        )
    }
    var isImportingBackground by remember { mutableStateOf(false) }
    var backgroundImportError by remember { mutableStateOf<String?>(null) }

    val coroutineScope = rememberCoroutineScope()
    val ui = remember { LauncherUiTaskState() }
    val hostLifecycleOwner = remember(context) { context.findActivity() as? LifecycleOwner }
    val instanceManager = remember(context) { MinecraftInstanceManager(context) }
    val refreshControlsLayoutSelectionRef = remember { arrayOf<(() -> Unit)?>(null) }
    val refreshDisplayResolutionRef = remember { arrayOf<(() -> Unit)?>(null) }
    // The overlay screen (the control layout editor, or Horizon itself) is started behind the
    // play-button expand overlay. When it finishes, this Activity resumes with the overlay still
    // at fullscreen black, so collapse it back and refresh anything the overlay may have changed
    // (a saved control layout, a display preference). Without this the launcher returns to a
    // stuck black screen.
    DisposableEffect(hostLifecycleOwner) {
        val owner = hostLifecycleOwner ?: return@DisposableEffect onDispose {}
        var hasPausedOnce = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                hasPausedOnce = true
            } else if (event == Lifecycle.Event.ON_RESUME) {
                if (ui.gameActivityStartedForTransition) {
                    ui.gameActivityStartedForTransition = false
                    coroutineScope.launch {
                        ui.playLaunchExpand.animateTo(
                            targetValue = 0f,
                            animationSpec = PlayCollapseSpring,
                        )
                        ui.isPlayTransitionActive = false
                        ui.transitionSourcePosInRoot = null
                        ui.transitionSourceSizePx = null
                        ui.transitionLabelTitle = ""
                        ui.launchingInstanceName = ""
                        if (hasPausedOnce) {
                            refreshControlsLayoutSelectionRef[0]?.invoke()
                            refreshDisplayResolutionRef[0]?.invoke()
                        }
                    }
                } else if (hasPausedOnce) {
                    refreshControlsLayoutSelectionRef[0]?.invoke()
                    refreshDisplayResolutionRef[0]?.invoke()
                }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
        }
    }
    val displayPrefs = remember(context) { DisplayPreferences(context) }
    val displayPrefsState = remember(displayPrefs) { LauncherDisplayPrefsHolder() }
    val horizonDisplayPrefs = remember(context) {
        DisplayPreferences(context, DisplayScope.HORIZON)
    }
    val horizonDisplayPrefsState = remember(horizonDisplayPrefs) {
        LauncherDisplayPrefsHolder()
    }
    // Display preferences touch SharedPreferences XML and a JSON file; hydrate them off the main
    // thread so frame 1 never waits on disk I/O. Defaults are used until this completes (a few ms).
    LaunchedEffect(displayPrefs, horizonDisplayPrefs, isInPreview) {
        if (!isInPreview) {
            val javaSnapshot = withContext(Dispatchers.IO) {
                DisplayPreferencesSnapshot(
                    resolutionScale = displayPrefs.loadResolutionScale(),
                    ignoreNotch = displayPrefs.loadIgnoreNotch(),
                    useAngle = displayPrefs.loadUseAngle(),
                    useSystemVulkanDriver = displayPrefs.loadUseSystemVulkanDriver(),
                    useSurfaceViewRendering = displayPrefs.loadUseSurfaceViewRendering(),
                    surfaceVsync = displayPrefs.loadSurfaceVsync(),
                    sustainedPerformanceMode = displayPrefs.loadSustainedPerformanceMode(),
                )
            }
            val horizonSnapshot = withContext(Dispatchers.IO) {
                DisplayPreferencesSnapshot(
                    resolutionScale = horizonDisplayPrefs.loadResolutionScale(),
                    ignoreNotch = horizonDisplayPrefs.loadIgnoreNotch(),
                    useAngle = false,
                    useSystemVulkanDriver = horizonDisplayPrefs.loadUseSystemVulkanDriver(),
                    useSurfaceViewRendering = false,
                    surfaceVsync = horizonDisplayPrefs.loadSurfaceVsync(),
                    sustainedPerformanceMode = horizonDisplayPrefs.loadSustainedPerformanceMode(),
                )
            }
            displayPrefsState.applySnapshot(javaSnapshot)
            horizonDisplayPrefsState.applySnapshot(horizonSnapshot)
        }
    }
    val displayState = remember(
        horizonDisplayPrefsState.resolutionScale,
        horizonDisplayPrefsState.ignoreNotch,
        horizonDisplayPrefsState.surfaceVsync,
        horizonDisplayPrefsState.sustainedPerformanceMode,
    ) {
        DisplayRendererSettingsState(
            resolutionScale = horizonDisplayPrefsState.resolutionScale,
            onResolutionScaleChange = { newScale ->
                horizonDisplayPrefs.saveResolutionScale(newScale)
                horizonDisplayPrefsState.resolutionScale = newScale
            },
            ignoreNotch = horizonDisplayPrefsState.ignoreNotch,
            onIgnoreNotchChange = { enabled ->
                horizonDisplayPrefs.saveIgnoreNotch(enabled)
                horizonDisplayPrefsState.ignoreNotch = enabled
            },
            surfaceVsync = horizonDisplayPrefsState.surfaceVsync,
            onSurfaceVsyncChange = { enabled ->
                horizonDisplayPrefs.saveSurfaceVsync(enabled)
                horizonDisplayPrefsState.surfaceVsync = enabled
            },
            sustainedPerformanceMode = horizonDisplayPrefsState.sustainedPerformanceMode,
            onSustainedPerformanceModeChange = { enabled ->
                horizonDisplayPrefs.saveSustainedPerformanceMode(enabled)
                horizonDisplayPrefsState.sustainedPerformanceMode = enabled
            },
        )
    }
    refreshDisplayResolutionRef[0] = {
        coroutineScope.launch {
            val javaScale = withContext(Dispatchers.IO) { displayPrefs.loadResolutionScale() }
            if (displayPrefsState.resolutionScale != javaScale) {
                displayPrefsState.resolutionScale = javaScale
            }
            val horizonScale =
                withContext(Dispatchers.IO) { horizonDisplayPrefs.loadResolutionScale() }
            if (horizonDisplayPrefsState.resolutionScale != horizonScale) {
                horizonDisplayPrefsState.resolutionScale = horizonScale
            }
        }
    }
    val initialInstances = remember {
        instanceManager.loadInstances().filter { it.loaderType == InstanceLoaderType.HORIZON }
    }
    var instances by remember { mutableStateOf(initialInstances) }
    val initialSelectedInstanceId = remember {
        instanceManager.loadSelectedInstanceId()
            .takeIf { saved -> initialInstances.any { it.id == saved } }
            ?: initialInstances.firstOrNull()?.id.orEmpty()
    }
    var selectedInstanceId by remember { mutableStateOf(initialSelectedInstanceId) }
    var lastPersistedInstanceId by remember { mutableStateOf(initialSelectedInstanceId) }
    var lastPersistedInstances by remember { mutableStateOf(initialInstances) }
    // Remember the selected instance across app restarts off the main thread
    LaunchedEffect(selectedInstanceId) {
        if (selectedInstanceId != lastPersistedInstanceId) {
            lastPersistedInstanceId = selectedInstanceId
            withContext(Dispatchers.IO) {
                instanceManager.saveSelectedInstanceId(selectedInstanceId)
            }
        }
    }
    // Persist instance ordering across app restarts off the main thread
    LaunchedEffect(instances) {
        if (instances != lastPersistedInstances) {
            lastPersistedInstances = instances
            withContext(Dispatchers.IO) {
                instanceManager.saveInstancesOrder(instances)
            }
        }
    }

    val effectiveProgressTask: InstanceInstallTask? =
        ui.activeInstallTask ?: ui.activeEngineTask ?: ui.activeAuthTask

    if (effectiveProgressTask != null) {
        ui.displayedInstallTask = effectiveProgressTask
    }
    val effectiveSnapshot: InstallProgressSnapshot? = when {
        ui.activeInstallTask != null -> ui.installSnapshot
        ui.activeEngineTask != null -> ui.engineSnapshot
        ui.activeAuthTask != null -> ui.authSnapshot
        else -> null
    }

    LaunchedEffect(ui.activeInstallTask?.id) {
        val task = ui.activeInstallTask ?: return@LaunchedEffect
        if (!task.isInstanceInstall) return@LaunchedEffect
        ui.installSnapshot = null
        fun reportHorizonPrepare(version: String, stage: String, fraction: Float) {
            ui.installSnapshot = InstallProgressSnapshot(
                progress = fraction.coerceIn(0f, 1f),
                currentFileName = stage,
                downloadedMb = 0f,
                totalMb = 0f,
                speedMbPerSec = 0f,
                statusTitle = "Preparing Horizon $version",
                statusSubtitle = stage,
            )
        }
        if (task.loaderType == InstanceLoaderType.HORIZON) {
            val root = withContext(Dispatchers.IO) { HorizonLauncher.ensureRoot(context) }
            val version = HorizonLauncher.pinnedVersion(context) ?: task.mcVersion
            // Horizon has no Java instance files: only the instance record is written, and the
            // game folder stays empty. Every Horizon instance shares the pinned Minecraft files
            // and the prepared resources, though, so download and prepare them here when they are
            // missing (shown in this same progress bar) so the first Play starts immediately. When
            // they already exist this is a quick check. The record is saved first, so a cancelled
            // or failed download still leaves the instance, and Play retries the same preparation.
            val installed = LauncherInstance(
                id = task.id,
                name = task.instanceName,
                mcVersion = version,
                loaderType = InstanceLoaderType.HORIZON,
            )
            instanceManager.saveInstance(installed)
            instances = instanceManager.loadInstances()
                .filter { it.loaderType == InstanceLoaderType.HORIZON }
            selectedInstanceId = installed.id
            reportHorizonPrepare(version, "Checking Horizon resources", 0f)
            val prepared = HorizonResourceInstaller.ensure(
                context = context,
                root = root,
                version = version,
            ) { stage, fraction ->
                reportHorizonPrepare(version, stage, fraction)
            }
            if (prepared.isFailure) {
                val message = prepared.exceptionOrNull()?.message ?: "preparation failed"
                ui.installSnapshot = InstallProgressSnapshot(
                    progress = 1f,
                    currentFileName = message,
                    downloadedMb = 0f,
                    totalMb = 0f,
                    speedMbPerSec = 0f,
                    statusTitle = "Preparing Horizon $version",
                    errorMessage = message,
                )
                delay(4000L)
            } else {
                delay(700L)
            }
            ui.activeInstallTask = null
            ui.isProgressBarExpanded = false
            return@LaunchedEffect
        }
        val result = instanceManager.installInstance(
            taskId = task.id,
            instanceName = task.instanceName,
            loaderType = task.loaderType,
            mcVersion = task.mcVersion,
            loaderVersion = task.loaderVersion,
            includeAssets = true,
            onProgress = { snapshot ->
                ui.installSnapshot = snapshot
            },
        )
        result.onSuccess { installed ->
            instances = instanceManager.loadInstances()
            selectedInstanceId = installed.id
            delay(1100L)
        }.onFailure { err ->
            if (err is CancellationException) throw err
            Log.e("LauncherScreen", "Instance install failed for ${task.mcVersion}", err)
            delay(2600L)
        }
        ui.activeInstallTask = null
        ui.isProgressBarExpanded = false
    }

    val accountStore = remember(context) { AccountStore(context) }
    val initialAccounts = remember { accountStore.loadAccounts() }
    var accounts by remember { mutableStateOf(initialAccounts) }
    val initialSelectedAccountId = remember {
        accountStore.loadSelectedAccountId()
            .takeIf { saved -> initialAccounts.any { it.id == saved } }
            ?: initialAccounts.firstOrNull()?.id.orEmpty()
    }
    var selectedAccountId by remember { mutableStateOf(initialSelectedAccountId) }
    var lastPersistedAccounts by remember { mutableStateOf(initialAccounts) }
    var lastPersistedAccountId by remember { mutableStateOf(initialSelectedAccountId) }
    if (!isInPreview) {
        LaunchedEffect(Unit) {
            launch(Dispatchers.IO) { LauncherPreloader.preloadNetwork() }
            launch(Dispatchers.IO) { AccountSkinManager.preloadAll(context, initialAccounts) }
        }
    }
    // Persist the account list and the current selection across app restarts off the main thread
    LaunchedEffect(accounts) {
        if (accounts != lastPersistedAccounts) {
            lastPersistedAccounts = accounts
            withContext(Dispatchers.IO) {
                accountStore.saveAccounts(accounts)
            }
        }
    }
    LaunchedEffect(selectedAccountId) {
        if (selectedAccountId != lastPersistedAccountId) {
            lastPersistedAccountId = selectedAccountId
            withContext(Dispatchers.IO) {
                accountStore.saveSelectedAccountId(selectedAccountId)
            }
        }
    }
    val selectedAccount = remember(accounts, selectedAccountId) {
        accounts.firstOrNull { it.id == selectedAccountId } ?: accounts.firstOrNull()
    }
    val wardrobeCapesByAccountId = remember { mutableStateMapOf<String, List<MinecraftCape>>() }
    val wardrobeSkinUrlsByAccountId = remember { mutableStateMapOf<String, String>() }
    val wardrobeLabySkinsByAccountId = remember { mutableStateMapOf<String, List<LabySkinHistoryItem>>() }
    val wardrobeSkinHistoryErrorsByAccountId = remember { mutableStateMapOf<String, String?>() }
    var wardrobeLoadingAccountId by remember { mutableStateOf<String?>(null) }
    var wardrobeSkinsLoadingAccountId by remember { mutableStateOf<String?>(null) }
    var wardrobeBusyAccountId by remember { mutableStateOf<String?>(null) }
    var wardrobeErrorMessage by remember { mutableStateOf<String?>(null) }
    var wardrobeUploadTargetAccountId by remember { mutableStateOf<String?>(null) }

    // Auto-sync official Minecraft skins/capes on IO, prioritizing the selected account first
    // so frame 1 stays free of disk stats and duplicate concurrent syncs are avoided.
    LaunchedEffect(accounts, selectedAccount?.id) {
        val selectedId = selectedAccount?.id
        val prioritizedAccounts = accounts.sortedByDescending { it.id == selectedId }
        val selectedNeedsRefresh = withContext(Dispatchers.IO) {
            val acc = prioritizedAccounts.firstOrNull { it.id == selectedId }
            if (acc != null && AccountSkinManager.isMicrosoftAccount(acc) &&
                (!AccountSkinManager.hasSkin(context, acc) || !AccountSkinManager.hasCapeChecked(context, acc))
            ) {
                AccountSkinManager.syncAccountSkin(context, acc)
                true
            } else {
                false
            }
        }
        if (selectedNeedsRefresh) {
            ui.skinRefreshKey++
        }
        val remainingSynced = withContext(Dispatchers.IO) {
            var synced = false
            prioritizedAccounts.forEach { acc ->
                if (acc.id != selectedId &&
                    AccountSkinManager.isMicrosoftAccount(acc) &&
                    (!AccountSkinManager.hasSkin(context, acc) || !AccountSkinManager.hasCapeChecked(context, acc))
                ) {
                    AccountSkinManager.syncAccountSkin(context, acc)
                    synced = true
                }
            }
            synced
        }
        if (remainingSynced) {
            ui.skinRefreshKey++
        }
    }
    val defaultPlayerName = stringResource(R.string.default_player_name)
    val activeUsername = selectedAccount?.username ?: ""
    val launchUsername = selectedAccount?.username ?: defaultPlayerName

    if (ui.activeDialog != null) {
        ui.displayedDialog = ui.activeDialog
    }

    // Animate modal backdrop opacity without recomposing LauncherScreen on every frame.
    val dialogBlurProgress = remember { Animatable(0f) }
    val dialogBlurState = remember(dialogBlurProgress) { dialogBlurProgress.asState() }
    LaunchedEffect(ui.activeDialog != null) {
        val isOpen = ui.activeDialog != null
        dialogBlurProgress.animateTo(
            targetValue = if (isOpen) 1f else 0f,
            animationSpec = tween(
                durationMillis = if (isOpen) 150 else 125,
                easing = SmoothTabSwitchEasing,
            ),
        )
    }

    // Shared animation clock so the real-time Gaussian-blurred rail backdrop matches the live background.
    // Freeze it while a dialog is open: everything behind the dialog is blurred anyway, so this avoids
    // redrawing the background + re-recording the blurred backdrop every frame during dialog animation.
    // Static sources (image / solid color) never advance the clock at all — no needless invalidations.
    val animSpeed = when {
        ui.activeDialog != null -> 0f
        else -> when (val source = currentBackground.source) {
            is BackgroundSource.MinecraftSunset -> source.animationSpeed
            is BackgroundSource.Gif, is BackgroundSource.Video -> 1f
            else -> 0f
        }
    }
    val sharedTimeSeconds = rememberBackgroundTimeState(animSpeed)

    val importSelectedMedia: (Uri?) -> Unit = { pickedUri ->
        if (pickedUri != null) {
            coroutineScope.launch {
                isImportingBackground = true
                backgroundImportError = null
                appearancePrefs.importCustomBackground(pickedUri)
                    .onSuccess { importedItem ->
                        backgroundItems = appearancePrefs.loadBackgroundItems()
                        selectedBackgroundId = importedItem.id
                        currentBackground = currentBackground.copy(source = importedItem.source)
                    }
                    .onFailure { err ->
                        backgroundImportError = err.message ?: context.getString(R.string.settings_bg_import_failed)
                    }
                isImportingBackground = false
            }
        }
    }

    val mediaPickerLauncher = if (!isInPreview) {
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri -> importSelectedMedia(uri) }
    } else {
        null
    }
    val launchMediaPicker: () -> Unit = {
        mediaPickerLauncher?.launch(arrayOf("image/*", "video/*"))
    }

    suspend fun <T> runWithValidMojangSession(
        initialAccount: LauncherAccount,
        block: suspend (LauncherAccount, String) -> Result<T>,
    ): Result<Pair<LauncherAccount, T>> {
        var workingAccount = accounts.firstOrNull { it.id == initialAccount.id } ?: initialAccount
        var token = workingAccount.accessToken?.takeIf { it.isNotBlank() }

        suspend fun refreshTokens(target: LauncherAccount): LauncherAccount {
            val refreshToken = target.msaRefreshToken?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException(context.getString(R.string.microsoft_refresh_missing_token))
            val authResult = MicrosoftAuthenticator.refreshAccount(refreshToken).getOrThrow()
            val refreshed = target.copy(
                username = authResult.username,
                uuid = authResult.uuid,
                accessToken = authResult.accessToken,
                msaRefreshToken = authResult.refreshToken ?: target.msaRefreshToken,
            )
            wardrobeCapesByAccountId[refreshed.id] = authResult.capes
            authResult.skinUrl?.let { wardrobeSkinUrlsByAccountId[refreshed.id] = it }
            val nextAccounts = accounts.map { if (it.id == refreshed.id) refreshed else it }
            accounts = nextAccounts
            accountStore.saveAccounts(nextAccounts)
            return refreshed
        }

        if (token == null) {
            workingAccount = runCatching { refreshTokens(workingAccount) }
                .getOrElse { return Result.failure(it) }
            token = workingAccount.accessToken.orEmpty()
        }

        val firstAttempt = block(workingAccount, token)
        if (firstAttempt.isSuccess) {
            return Result.success(workingAccount to firstAttempt.getOrThrow())
        }
        val firstErr = firstAttempt.exceptionOrNull()
        if (firstErr is MojangUnauthorizedException && !workingAccount.msaRefreshToken.isNullOrBlank()) {
            workingAccount = runCatching { refreshTokens(workingAccount) }
                .getOrElse { return Result.failure(it) }
            val retryToken = workingAccount.accessToken.orEmpty()
            return block(workingAccount, retryToken).map { workingAccount to it }
        }
        return Result.failure(firstErr ?: IllegalStateException("Mojang API request failed"))
    }

    val loadWardrobeProfile: (LauncherAccount) -> Unit = { account ->
        if (wardrobeLoadingAccountId != account.id && wardrobeBusyAccountId != account.id) {
            coroutineScope.launch {
                wardrobeLoadingAccountId = account.id
                wardrobeErrorMessage = null
                runWithValidMojangSession(account) { _, token ->
                    MicrosoftAuthenticator.getMinecraftProfile(token)
                }.onSuccess { (latestAcc, profile) ->
                    wardrobeCapesByAccountId[latestAcc.id] = profile.capes
                    profile.skinUrl?.let { url ->
                        wardrobeSkinUrlsByAccountId[latestAcc.id] = url
                        val downloaded = AccountSkinManager.downloadAndSaveSkin(context, profile.uuid, url)
                        if (downloaded != null) {
                            AccountSkinManager.saveSkinBitmap(context, latestAcc, downloaded)
                        }
                    }
                    if (profile.capeUrl != null) {
                        val capeLoaded = AccountSkinManager.loadCapeOptionAsync(profile.capeUrl)
                        if (capeLoaded != null) {
                            AccountSkinManager.saveCapeBitmap(context, latestAcc, capeLoaded.first)
                        }
                    } else {
                        AccountSkinManager.deleteCape(context, latestAcc, markChecked = true)
                    }
                    val detectedSlim = withContext(Dispatchers.IO) {
                        SkinUtils.isSlim(AccountSkinManager.loadSkin(context, latestAcc))
                    }
                    val syncedVariant = when {
                        latestAcc.skinVariant == SkinModel.AUTO && detectedSlim == profile.isSlim -> SkinModel.AUTO
                        profile.isSlim -> SkinModel.SLIM
                        else -> SkinModel.CLASSIC
                    }
                    val updatedAcc = latestAcc.copy(
                        username = profile.username,
                        uuid = profile.uuid,
                        skinVariant = syncedVariant,
                    )
                    if (updatedAcc != latestAcc) {
                        val nextAccounts = accounts.map { if (it.id == updatedAcc.id) updatedAcc else it }
                        accounts = nextAccounts
                        accountStore.saveAccounts(nextAccounts)
                    }
                    ui.skinRefreshKey++
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    wardrobeErrorMessage = err.message ?: err.javaClass.simpleName
                }
                if (wardrobeLoadingAccountId == account.id) {
                    wardrobeLoadingAccountId = null
                }
            }
        }
    }

    val wardrobeSkinHistoryJobs = remember { mutableMapOf<String, kotlinx.coroutines.Job>() }
    val startWardrobeSkinHistoryFetch: (LauncherAccount, Long) -> Unit = { account, delayMs ->
        val uuid = account.uuid?.takeIf { it.isNotBlank() }
        if (account.typeRes == R.string.account_type_microsoft && uuid != null) {
            wardrobeSkinHistoryJobs.remove(account.id)?.cancel()
            lateinit var job: kotlinx.coroutines.Job
            job = coroutineScope.launch {
                try {
                    if (delayMs > 0L) {
                        delay(delayMs)
                    }
                    wardrobeSkinsLoadingAccountId = account.id
                    wardrobeSkinHistoryErrorsByAccountId.remove(account.id)
                    LabySkinApi.fetchSkinHistory(uuid, username = account.username).onSuccess { historyItems ->
                        // Decode embedded textures and preload active/initial entries concurrently so
                        // current-skin hash deduplication and initial 3D tiles are ready immediately.
                        val preloadTargets = (historyItems.filter { it.embeddedPngBase64 != null || it.isActive } +
                            historyItems.filter { !it.isActive }.take(6)).distinctBy { it.id }
                        preloadTargets.map { item ->
                            launch(Dispatchers.IO) {
                                LabySkinApi.loadSkinBitmapAsync(item)
                            }
                        }.forEach { it.join() }
                        wardrobeLabySkinsByAccountId[account.id] = historyItems
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        if (wardrobeLabySkinsByAccountId[account.id].isNullOrEmpty()) {
                            wardrobeSkinHistoryErrorsByAccountId[account.id] =
                                err.message ?: context.getString(R.string.wardrobe_skins_history_unavailable)
                        }
                    }
                } finally {
                    if (wardrobeSkinHistoryJobs[account.id] === job) {
                        wardrobeSkinHistoryJobs.remove(account.id)
                        if (wardrobeSkinsLoadingAccountId == account.id) {
                            wardrobeSkinsLoadingAccountId = null
                        }
                    }
                }
            }
            wardrobeSkinHistoryJobs[account.id] = job
        }
    }
    val loadWardrobeSkinHistory: (LauncherAccount) -> Unit = { account ->
        startWardrobeSkinHistoryFetch(account, 0L)
    }

    val applyWardrobeSkin: (
        LauncherAccount,
        SkinModel?,
        suspend () -> Pair<ByteArray, Bitmap>,
    ) -> Unit = { account, preferredModel, prepareSkin ->
        if (wardrobeBusyAccountId == null) {
            coroutineScope.launch {
                wardrobeBusyAccountId = account.id
                wardrobeErrorMessage = null
                try {
                    val (pngBytes, normBitmap) = withContext(Dispatchers.IO) { prepareSkin() }
                    val targetSlim = when (account.skinVariant) {
                        SkinModel.CLASSIC -> false
                        SkinModel.SLIM -> true
                        SkinModel.AUTO -> when (preferredModel) {
                            SkinModel.CLASSIC -> false
                            SkinModel.SLIM -> true
                            SkinModel.AUTO, null -> SkinUtils.isSlim(normBitmap)
                        }
                    }
                    if (account.typeRes != R.string.account_type_microsoft) {
                        AccountSkinManager.saveSkinBitmap(context, account, normBitmap)
                        ui.skinRefreshKey++
                    } else {
                        runWithValidMojangSession(account) { _, token ->
                            MicrosoftAuthenticator.uploadSkin(token, pngBytes, slim = targetSlim)
                        }.onSuccess { (latestAcc, profile) ->
                            AccountSkinManager.saveSkinBitmap(context, latestAcc, normBitmap)
                            wardrobeCapesByAccountId[latestAcc.id] = profile.capes
                            profile.skinUrl?.let { wardrobeSkinUrlsByAccountId[latestAcc.id] = it }
                            ui.skinRefreshKey++
                            startWardrobeSkinHistoryFetch(latestAcc, 1000L)
                        }.onFailure { err ->
                            if (err is CancellationException) throw err
                            wardrobeErrorMessage = err.message ?: "Failed to upload skin"
                        }
                    }
                } catch (err: Throwable) {
                    if (err is CancellationException) throw err
                    wardrobeErrorMessage = err.message ?: context.getString(R.string.wardrobe_invalid_skin_size)
                } finally {
                    if (wardrobeBusyAccountId == account.id) {
                        wardrobeBusyAccountId = null
                    }
                }
            }
        }
    }

    val uploadWardrobeSkinUri: (LauncherAccount, Uri) -> Unit = { account, uri ->
        applyWardrobeSkin(account, null) {
            val bytes = AccountSkinManager.readSkinPngForMojangUpload(context, uri)
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IllegalArgumentException(context.getString(R.string.wardrobe_invalid_skin_size))
            bytes to SkinUtils.normalizeSkin(decoded)
        }
    }

    val applyWardrobePreviousSkin: (LauncherAccount, Bitmap, SkinModel) -> Unit = { account, bitmap, model ->
        applyWardrobeSkin(account, model) {
            val normalized = SkinUtils.normalizeSkin(bitmap)
            AccountSkinManager.encodeSkinToPngBytes(normalized) to normalized
        }
    }

    val skinPickerLauncher = if (!isInPreview) {
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { pickedUri ->
            val targetId = wardrobeUploadTargetAccountId
            wardrobeUploadTargetAccountId = null
            val targetAcc = targetId?.let { id -> accounts.firstOrNull { it.id == id } }
            if (pickedUri != null && targetAcc != null) {
                uploadWardrobeSkinUri(targetAcc, pickedUri)
            }
        }
    } else {
        null
    }

    val launchWardrobeSkinPicker: (LauncherAccount) -> Unit = { account ->
        if (wardrobeBusyAccountId == null) {
            wardrobeUploadTargetAccountId = account.id
            skinPickerLauncher?.launch(arrayOf("image/png", "image/*"))
        }
    }

    val changeWardrobeSkinModel: (LauncherAccount, SkinModel) -> Unit = { account, nextModel ->
        if (wardrobeBusyAccountId == null && account.skinVariant != nextModel) {
            coroutineScope.launch {
                val previousModel = account.skinVariant
                wardrobeBusyAccountId = account.id
                wardrobeErrorMessage = null
                val optimisticAccounts = accounts.map {
                    if (it.id == account.id) it.copy(skinVariant = nextModel) else it
                }
                accounts = optimisticAccounts
                if (account.typeRes != R.string.account_type_microsoft) {
                    accountStore.saveAccounts(optimisticAccounts)
                } else {
                    val currentLatest = optimisticAccounts.firstOrNull { it.id == account.id }
                        ?: account.copy(skinVariant = nextModel)
                    val targetSlim = when (nextModel) {
                        SkinModel.CLASSIC -> false
                        SkinModel.SLIM -> true
                        SkinModel.AUTO -> withContext(Dispatchers.IO) {
                            SkinUtils.isSlim(AccountSkinManager.loadSkin(context, currentLatest))
                        }
                    }
                    val activeSkinUrl = wardrobeSkinUrlsByAccountId[account.id]
                    runWithValidMojangSession(currentLatest) { acc, token ->
                        val pngBytes = AccountSkinManager.loadSkinPngBytesForVariantSwitch(
                            context = context,
                            account = acc,
                            skinUrl = activeSkinUrl,
                        )
                        val uploadAttempt = if (pngBytes != null) {
                            MicrosoftAuthenticator.uploadSkin(token, pngBytes, slim = targetSlim)
                        } else {
                            Result.failure(IllegalStateException("Missing cached skin texture"))
                        }
                        when {
                            uploadAttempt.isSuccess -> uploadAttempt
                            uploadAttempt.exceptionOrNull() is MojangUnauthorizedException -> uploadAttempt
                            !activeSkinUrl.isNullOrBlank() ->
                                MicrosoftAuthenticator.setSkinVariantByUrl(token, activeSkinUrl, slim = targetSlim)
                            else -> uploadAttempt
                        }
                    }.onSuccess { (latestAcc, profile) ->
                        wardrobeCapesByAccountId[latestAcc.id] = profile.capes
                        profile.skinUrl?.let { wardrobeSkinUrlsByAccountId[latestAcc.id] = it }
                        val finalAccounts = accounts.map {
                            if (it.id == latestAcc.id) latestAcc.copy(skinVariant = nextModel) else it
                        }
                        accounts = finalAccounts
                        accountStore.saveAccounts(finalAccounts)
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        val rolledBack = accounts.map {
                            if (it.id == account.id) it.copy(skinVariant = previousModel) else it
                        }
                        accounts = rolledBack
                        wardrobeErrorMessage = err.message ?: "Failed to update skin model"
                    }
                }
                if (wardrobeBusyAccountId == account.id) {
                    wardrobeBusyAccountId = null
                }
            }
        }
    }

    val selectWardrobeCape: (LauncherAccount, MinecraftCape?) -> Unit = { account, cape ->
        if (wardrobeBusyAccountId == null) {
            coroutineScope.launch {
                wardrobeBusyAccountId = account.id
                wardrobeErrorMessage = null
                if (cape == null) {
                    runWithValidMojangSession(account) { _, token ->
                        MicrosoftAuthenticator.hideActiveCape(token)
                    }.onSuccess { (latestAcc, profile) ->
                        AccountSkinManager.deleteCape(context, latestAcc, markChecked = true)
                        if (profile != null) {
                            wardrobeCapesByAccountId[latestAcc.id] = profile.capes
                        } else {
                            wardrobeCapesByAccountId[latestAcc.id] =
                                wardrobeCapesByAccountId[latestAcc.id].orEmpty().map { it.copy(active = false) }
                        }
                        ui.skinRefreshKey++
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        wardrobeErrorMessage = err.message ?: "Failed to remove cape"
                    }
                } else {
                    runWithValidMojangSession(account) { _, token ->
                        MicrosoftAuthenticator.setActiveCape(token, cape.id)
                    }.onSuccess { (latestAcc, profile) ->
                        val loadedCape = AccountSkinManager.loadCapeOptionAsync(cape.url)
                        if (loadedCape != null) {
                            AccountSkinManager.saveCapeBitmap(context, latestAcc, loadedCape.first)
                        } else {
                            AccountSkinManager.syncAccountSkin(context, latestAcc, force = true)
                        }
                        if (profile != null) {
                            wardrobeCapesByAccountId[latestAcc.id] = profile.capes
                        } else {
                            wardrobeCapesByAccountId[latestAcc.id] =
                                wardrobeCapesByAccountId[latestAcc.id].orEmpty().map {
                                    it.copy(active = it.id == cape.id)
                                }
                        }
                        ui.skinRefreshKey++
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        wardrobeErrorMessage = err.message ?: "Failed to equip cape"
                    }
                }
                if (wardrobeBusyAccountId == account.id) {
                    wardrobeBusyAccountId = null
                }
            }
        }
    }

    val soundPlayer = remember(context, isInPreview) {
        if (isInPreview) null else LauncherSoundPlayer(context)
    }
    DisposableEffect(soundPlayer) {
        onDispose {
            soundPlayer?.release()
        }
    }

    val startMicrosoftAuthVerification: (String) -> Unit = { code ->
        coroutineScope.launch {
            val authTaskId = "msa_auth_${System.currentTimeMillis()}"
            ui.activeAuthTask = InstanceInstallTask(
                id = authTaskId,
                instanceName = context.getString(R.string.microsoft_login_title),
                loaderType = InstanceLoaderType.VANILLA,
                mcVersion = "Authenticating…",
                loaderVersion = null,
                isInstanceInstall = false,
                customStatusTitle = context.getString(R.string.microsoft_login_title),
                customIconRes = R.drawable.ic_microsoft,
            )
            ui.authSnapshot = InstallProgressSnapshot(
                progress = 0.15f,
                currentFileName = context.getString(R.string.microsoft_verify_token),
                downloadedMb = 0f,
                totalMb = 0f,
                speedMbPerSec = 0f,
            )

            MicrosoftAuthenticator.authenticateWithCode(code) { stepMessage, progress ->
                ui.authSnapshot = InstallProgressSnapshot(
                    progress = progress,
                    currentFileName = stepMessage,
                    downloadedMb = 0f,
                    totalMb = 0f,
                    speedMbPerSec = 0f,
                    statusTitle = context.getString(R.string.microsoft_login_title),
                    statusSubtitle = stepMessage,
                )
            }.onSuccess { result ->
                val existing = findExistingMicrosoftAccount(
                    accounts = accounts,
                    uuid = result.uuid,
                    username = result.username,
                )
                val accountId = existing?.id ?: "ms_${result.uuid}"
                val newAcc = LauncherAccount(
                    id = accountId,
                    username = result.username,
                    typeRes = R.string.account_type_microsoft,
                    uuid = result.uuid,
                    accessToken = result.accessToken,
                    msaRefreshToken = result.refreshToken,
                    skinVariant = existing?.skinVariant
                        ?: if (result.isSlim) SkinModel.SLIM else SkinModel.AUTO,
                )
                wardrobeCapesByAccountId[newAcc.id] = result.capes
                result.skinUrl?.let { wardrobeSkinUrlsByAccountId[newAcc.id] = it }

                if (result.skinUrl != null) {
                    ui.authSnapshot = InstallProgressSnapshot(
                        progress = 0.95f,
                        currentFileName = context.getString(R.string.microsoft_syncing_skin),
                        downloadedMb = 0f,
                        totalMb = 0f,
                        speedMbPerSec = 0f,
                    )
                    val downloaded = AccountSkinManager.downloadAndSaveSkin(context, result.uuid, result.skinUrl)
                    if (downloaded != null) {
                        AccountSkinManager.saveSkinBitmap(context, newAcc, downloaded)
                    }
                } else {
                    AccountSkinManager.syncAccountSkin(context, newAcc, force = true)
                }

                if (result.capeUrl != null) {
                    val downloadedCape = AccountSkinManager.downloadAndSaveCape(context, result.uuid, result.capeUrl)
                    if (downloadedCape != null) {
                        AccountSkinManager.saveCapeBitmap(context, newAcc, downloadedCape)
                    }
                } else {
                    AccountSkinManager.deleteCape(context, newAcc)
                }
                val updatedAccounts = if (existing != null) {
                    accounts.map { if (it.id == existing.id) newAcc else it }
                } else {
                    accounts + newAcc
                }
                accounts = updatedAccounts
                selectedAccountId = newAcc.id
                accountStore.saveAccounts(updatedAccounts)
                accountStore.saveSelectedAccountId(newAcc.id)
                ui.skinRefreshKey++

                ui.authSnapshot = InstallProgressSnapshot(
                    progress = 1.0f,
                    currentFileName = context.getString(R.string.microsoft_login_success_named, result.username),
                    downloadedMb = 0f,
                    totalMb = 0f,
                    speedMbPerSec = 0f,
                )
                delay(1200)
                ui.activeAuthTask = null
                ui.authSnapshot = null
            }.onFailure { ex ->
                Log.e("MicrosoftAuth", "Authentication failed", ex)
                val errorMsg = ex.message ?: context.getString(
                    R.string.microsoft_login_failed,
                    context.getString(R.string.error_unknown),
                )
                ui.authSnapshot = InstallProgressSnapshot(
                    progress = 1.0f,
                    currentFileName = errorMsg,
                    downloadedMb = 0f,
                    totalMb = 0f,
                    speedMbPerSec = 0f,
                )
                Toast.makeText(context, errorMsg, Toast.LENGTH_LONG).show()
                delay(2500)
                ui.activeAuthTask = null
                ui.authSnapshot = null
            }
        }
    }

    val refreshMicrosoftAccount: (LauncherAccount) -> Unit = { account ->
        val refreshToken = account.msaRefreshToken
        if (refreshToken.isNullOrBlank()) {
            Toast.makeText(context, context.getString(R.string.microsoft_refresh_missing_token), Toast.LENGTH_SHORT).show()
            ui.isMicrosoftLoginOpen = true
        } else {
            coroutineScope.launch {
                val refreshTaskId = "msa_refresh_${account.id}"
                ui.activeAuthTask = InstanceInstallTask(
                    id = refreshTaskId,
                    instanceName = account.username,
                    loaderType = InstanceLoaderType.VANILLA,
                    mcVersion = "Refreshing…",
                    loaderVersion = null,
                    isInstanceInstall = false,
                    customStatusTitle = context.getString(R.string.microsoft_refreshing_title),
                    customIconRes = R.drawable.ic_microsoft,
                )
                ui.authSnapshot = InstallProgressSnapshot(
                    progress = 0.15f,
                    currentFileName = context.getString(R.string.microsoft_refresh_token_step),
                    downloadedMb = 0f,
                    totalMb = 0f,
                    speedMbPerSec = 0f,
                )

                MicrosoftAuthenticator.refreshAccount(refreshToken) { stepMessage, progress ->
                    ui.authSnapshot = InstallProgressSnapshot(
                        progress = progress,
                        currentFileName = stepMessage,
                        downloadedMb = 0f,
                        totalMb = 0f,
                        speedMbPerSec = 0f,
                        statusTitle = context.getString(R.string.microsoft_refreshing_title),
                        statusSubtitle = stepMessage,
                    )
                }.onSuccess { result ->
                    val updatedAccount = account.copy(
                        username = result.username,
                        uuid = result.uuid,
                        accessToken = result.accessToken,
                        msaRefreshToken = result.refreshToken ?: account.msaRefreshToken,
                        skinVariant = when {
                            account.skinVariant != SkinModel.AUTO ->
                                if (result.isSlim) SkinModel.SLIM else SkinModel.CLASSIC
                            result.isSlim -> SkinModel.SLIM
                            else -> SkinModel.AUTO
                        },
                    )
                    wardrobeCapesByAccountId[updatedAccount.id] = result.capes
                    result.skinUrl?.let { wardrobeSkinUrlsByAccountId[updatedAccount.id] = it }

                    if (result.skinUrl != null) {
                        ui.authSnapshot = InstallProgressSnapshot(
                            progress = 0.95f,
                            currentFileName = context.getString(R.string.microsoft_syncing_skin),
                            downloadedMb = 0f,
                            totalMb = 0f,
                            speedMbPerSec = 0f,
                        )
                        val downloaded = AccountSkinManager.downloadAndSaveSkin(context, result.uuid, result.skinUrl)
                        if (downloaded != null) {
                            AccountSkinManager.saveSkinBitmap(context, updatedAccount, downloaded)
                        }
                    } else {
                        AccountSkinManager.syncAccountSkin(context, updatedAccount, force = true)
                    }

                    if (result.capeUrl != null) {
                        val downloadedCape = AccountSkinManager.downloadAndSaveCape(context, result.uuid, result.capeUrl)
                        if (downloadedCape != null) {
                            AccountSkinManager.saveCapeBitmap(context, updatedAccount, downloadedCape)
                        }
                    } else {
                        AccountSkinManager.deleteCape(context, updatedAccount)
                    }

                    val updatedAccounts = accounts.map { if (it.id == account.id) updatedAccount else it }
                    accounts = updatedAccounts
                    accountStore.saveAccounts(updatedAccounts)
                    ui.skinRefreshKey++

                    ui.authSnapshot = InstallProgressSnapshot(
                        progress = 1.0f,
                        currentFileName = context.getString(R.string.microsoft_refresh_success),
                        downloadedMb = 0f,
                        totalMb = 0f,
                        speedMbPerSec = 0f,
                    )
                    delay(1200)
                    ui.activeAuthTask = null
                    ui.authSnapshot = null
                }.onFailure { ex ->
                    Log.e("MicrosoftAuth", "Refresh failed", ex)
                    val errorMsg = context.getString(
                        R.string.microsoft_refresh_failed,
                        ex.message ?: context.getString(R.string.error_unknown),
                    )
                    ui.authSnapshot = InstallProgressSnapshot(
                        progress = 1.0f,
                        currentFileName = errorMsg,
                        downloadedMb = 0f,
                        totalMb = 0f,
                        speedMbPerSec = 0f,
                    )
                    Toast.makeText(context, errorMsg, Toast.LENGTH_LONG).show()
                    delay(2500)
                    ui.activeAuthTask = null
                    ui.authSnapshot = null
                }
            }
        }
    }

    val instancesState = remember(instances, selectedInstanceId) {
        InstancesPanelState(
            instances = instances,
            selectedInstanceId = selectedInstanceId,
            onInstanceSelect = { instance -> selectedInstanceId = instance.id },
            onAddInstanceClick = { ui.activeDialog = LauncherDialog.AddInstance },
            onRemoveInstance = { instance -> ui.activeDialog = LauncherDialog.ConfirmRemoveInstance(instance) },
            onReorderInstances = { instances = it },
        )
    }
    val accountState = remember(
        accounts,
        selectedAccountId,
        wardrobeLoadingAccountId,
        wardrobeSkinsLoadingAccountId,
        wardrobeBusyAccountId,
        wardrobeErrorMessage,
        ui.skinRefreshKey,
    ) {
        AccountPanelState(
            accounts = accounts,
            selectedAccountId = selectedAccountId,
            onAccountSelect = { account -> selectedAccountId = account.id },
            onAddAccountClick = {
                ui.dialogInputText = ""
                ui.activeDialog = LauncherDialog.ChooseAccountType
            },
            onRequestRenameAccount = { account ->
                ui.dialogInputText = account.username
                ui.activeDialog = LauncherDialog.RenameAccount(account)
            },
            onRefreshAccount = refreshMicrosoftAccount,
            onRemoveAccount = { account -> ui.activeDialog = LauncherDialog.ConfirmRemoveAccount(account) },
            onReorderAccounts = { accounts = it },
            wardrobeCapesByAccountId = wardrobeCapesByAccountId,
            wardrobeSkinUrlsByAccountId = wardrobeSkinUrlsByAccountId,
            wardrobeLabySkinsByAccountId = wardrobeLabySkinsByAccountId,
            wardrobeSkinHistoryErrorsByAccountId = wardrobeSkinHistoryErrorsByAccountId,
            wardrobeLoadingAccountId = wardrobeLoadingAccountId,
            wardrobeSkinsLoadingAccountId = wardrobeSkinsLoadingAccountId,
            wardrobeBusyAccountId = wardrobeBusyAccountId,
            wardrobeErrorMessage = wardrobeErrorMessage,
            onLoadWardrobeProfile = loadWardrobeProfile,
            onLoadWardrobeSkinHistory = loadWardrobeSkinHistory,
            onUploadWardrobeSkin = launchWardrobeSkinPicker,
            onApplyWardrobeSkin = applyWardrobePreviousSkin,
            onChangeWardrobeSkinModel = changeWardrobeSkinModel,
            onSelectWardrobeCape = selectWardrobeCape,
            onClearWardrobeError = { wardrobeErrorMessage = null },
            skinRefreshKey = ui.skinRefreshKey,
        )
    }
    val appearanceState = remember(
        currentBackground,
        backgroundItems,
        selectedBackgroundId,
        accentColor,
        isImportingBackground,
        backgroundImportError,
    ) {
        AppearanceSettingsState(
            backgroundConfig = currentBackground,
            backgrounds = backgroundItems,
            selectedBackgroundId = selectedBackgroundId,
            accentColor = accentColor,
            isImportingBackground = isImportingBackground,
            backgroundImportError = backgroundImportError,
            onImportBackgroundClick = launchMediaPicker,
            onSelectBackground = { item ->
                backgroundImportError = null
                selectedBackgroundId = item.id
                currentBackground = BackgroundConfig(source = item.source)
                coroutineScope.launch(Dispatchers.IO) {
                    appearancePrefs.selectBackground(item)
                }
            },
            onRequestRemoveBackground = { item ->
                if (!item.isBuiltIn) {
                    ui.activeDialog = LauncherDialog.ConfirmRemoveBackground(item)
                }
            },
            onConfirmRemoveBackground = { target ->
                coroutineScope.launch {
                    val (updatedItems, nextSelectedId) = withContext(Dispatchers.IO) {
                        appearancePrefs.removeBackground(target.id)
                    }
                    backgroundItems = updatedItems
                    selectedBackgroundId = nextSelectedId
                    val activeItem = updatedItems.firstOrNull { it.id == nextSelectedId } ?: updatedItems.first()
                    currentBackground = BackgroundConfig(source = activeItem.source)
                }
            },
            onAccentColorChange = { newAccent ->
                accentColor = newAccent
                appearancePrefs.saveAccentColor(newAccent)
            },
            onOpenAccentColorPicker = {
                ui.activeDialog = LauncherDialog.PickAccentColor(initialColor = accentColor)
            },
        )
    }
    val controlsController = rememberControlsLayoutController(
        context = context,
        isInPreview = isInPreview,
        coroutineScope = coroutineScope,
        ui = ui,
    )
    refreshControlsLayoutSelectionRef[0] = {
        coroutineScope.launch { controlsController.loadInitial() }
    }

    val viewportBridge = remember(
        selectedAccount,
        activeUsername,
        launchUsername,
        animSpeed,
        effectiveProgressTask,
        effectiveSnapshot,
        controlsController,
        ui.skinRefreshKey,
    ) {
        LauncherViewportBridge(
            context = context,
            isInPreview = isInPreview,
            coroutineScope = coroutineScope,
            soundPlayer = soundPlayer,
            instanceManager = instanceManager,
            accountStore = accountStore,
            appearancePrefs = appearancePrefs,
            selectedAccount = selectedAccount,
            activeUsername = activeUsername,
            launchUsername = launchUsername,
            animSpeed = animSpeed,
            sharedTimeSeconds = sharedTimeSeconds,
            dialogBlurProgress = dialogBlurState,
            effectiveProgressTask = effectiveProgressTask,
            effectiveSnapshot = effectiveSnapshot,
            wardrobeCapesByAccountId = wardrobeCapesByAccountId,
            wardrobeSkinUrlsByAccountId = wardrobeSkinUrlsByAccountId,
            controlsController = controlsController,
            onAccountsChange = { accounts = it },
            onSelectedAccountIdChange = { selectedAccountId = it },
            onInstancesChange = { instances = it },
            onSelectedInstanceIdChange = { selectedInstanceId = it },
            onAccentColorChange = { accentColor = it },
            onStartMicrosoftAuthVerification = startMicrosoftAuthVerification,
            verifyAccountProfile = { accountToVerify ->
                runWithValidMojangSession(accountToVerify) { _, token ->
                    MicrosoftAuthenticator.getMinecraftProfile(token)
                }
            },
        )
    }

    LauncherScreenBody(
        ui = ui,
        instancesState = instancesState,
        accountState = accountState,
        appearanceState = appearanceState,
        displayState = displayState,
        bridge = viewportBridge,
        modifier = modifier,
    )
}

@Composable
internal fun LauncherScreenBody(
    ui: LauncherUiTaskState,
    instancesState: InstancesPanelState,
    accountState: AccountPanelState,
    appearanceState: AppearanceSettingsState,
    displayState: DisplayRendererSettingsState,
    bridge: LauncherViewportBridge,
    modifier: Modifier = Modifier,
) {
    DomreiLauncherTheme(accentColor = appearanceState.accentColor) {
    CompositionLocalProvider(
        LocalLauncherSoundPlayer provides bridge.soundPlayer,
        LocalDomreiTapFeedback provides { bridge.soundPlayer?.playBobble() },
    ) {
    BoxWithConstraints(modifier = modifier.fillMaxSize().domreiDismissFocusOnOutsideTap()) {
        LauncherBackHandlers(
            hasActiveDialog = ui.activeDialog != null,
            isProgressBarExpanded = ui.isProgressBarExpanded && bridge.effectiveProgressTask != null,
            isChangePanelOpen = ui.isChangePanelOpen,
            hasOpenDestination = ui.currentDestination != null,
            onDismissDialog = { ui.activeDialog = null },
            onCollapseProgressBar = { ui.isProgressBarExpanded = false },
            onCloseChangePanel = { ui.isChangePanelOpen = false },
            onCloseDestination = { ui.currentDestination = null },
        )
        val screenWidth = maxWidth
        val screenHeight = maxHeight
        val sceneGraphicsLayer = rememberGraphicsLayer()
        val progressBackdropLayer = rememberGraphicsLayer()
        val dialogSceneLayer = rememberGraphicsLayer()
        val dialogBlurredSceneLayer = rememberGraphicsLayer()
        val dialogBlurRecordedSize = remember { IntArray(2) }
        val dialogBlurCaptured = remember { BooleanArray(1) }
        val showDialogBlurOverlay by remember {
            derivedStateOf { ui.activeDialog != null || bridge.dialogBlurProgress.value > 0.002f }
        }
        LaunchedEffect(showDialogBlurOverlay) {
            if (!showDialogBlurOverlay) {
                dialogBlurCaptured[0] = false
            }
        }
        val backgroundGraphicsLayer = rememberGraphicsLayer()
        val blurredBackgroundLayer = rememberGraphicsLayer()
        val blurRecordClockNanos = remember { longArrayOf(0L) }
        val blurRecordedSize = remember { IntArray(2) }
        val blurRecordedConfig = remember { arrayOfNulls<BackgroundConfig>(1) }
        val progressBlurRecordClockNanos = remember { longArrayOf(0L) }
        val progressBlurRecordedSize = remember { IntArray(2) }
        val backgroundRecordedConfig = remember { arrayOfNulls<BackgroundConfig>(1) }
        val backgroundRecordedSize = remember { IntArray(2) }
        // Static backgrounds (image / solid color) never change, so the blurred backdrop only needs
        // to be recorded once per size instead of 30 times per second.
        val backgroundIsLive = remember(appearanceState.backgroundConfig.source, bridge.animSpeed) {
            bridge.animSpeed > 0f && when (appearanceState.backgroundConfig.source) {
                is BackgroundSource.MinecraftSunset,
                is BackgroundSource.Gif,
                is BackgroundSource.Video -> true
                else -> false
            }
        }
        var backgroundRootOffset by remember { mutableStateOf(Offset.Zero) }
        var backgroundFrameTick by remember { mutableIntStateOf(0) }
        val progressTransition = updateTransition(
            targetState = bridge.effectiveProgressTask != null,
            label = "progressBarVisibility",
        )
        val shouldCaptureProgressBlur =
            progressTransition.currentState || progressTransition.targetState

        val density = LocalDensity.current
        val screenWidthPx = with(density) { screenWidth.toPx() }
        val screenHeightPx = with(density) { screenHeight.toPx() }
        val bgWidthInt = screenWidthPx.roundToInt().coerceAtLeast(1)
        val bgHeightInt = screenHeightPx.roundToInt().coerceAtLeast(1)
        // Downsample offscreen blur targets to slash GPU fragment fill rate (0.25x = 1/16 pixels
        // for the 20dp panel blur, 0.5x = 1/4 pixels for the 10dp Dynamic Island progress blur).
        val panelBlurScale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.25f else 1f
        val blurWidthInt = ceil(bgWidthInt * panelBlurScale).toInt().coerceAtLeast(1)
        val blurHeightInt = ceil(bgHeightInt * panelBlurScale).toInt().coerceAtLeast(1)
        val progressBlurScale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.5f else 1f
        val topInsetPx = with(density) { 6.dp.toPx() }
        val panelBlurRadiusPx = with(density) { 20.dp.toPx() * panelBlurScale }.coerceAtLeast(1f)
        val progressBlurRadiusPx = with(density) { 10.dp.toPx() * progressBlurScale }.coerceAtLeast(1f)
        val blurPadPx = with(density) { 48.dp.toPx() }
        val maxIslandWidthPx = with(density) { 432.dp.toPx() }
        val maxIslandHeightPx = with(density) { PROGRESS_BAR_EXPANDED_HEIGHT.toPx() }
        val regionLeftPx = ((screenWidthPx - maxIslandWidthPx) * 0.5f - blurPadPx)
            .coerceAtLeast(0f)
        val regionTopPx = (topInsetPx - blurPadPx).coerceAtLeast(0f)
        val regionRightPx = ((screenWidthPx + maxIslandWidthPx) * 0.5f + blurPadPx)
            .coerceAtMost(screenWidthPx)
        val regionBottomPx = (topInsetPx + maxIslandHeightPx + blurPadPx)
            .coerceAtMost(screenHeightPx)
        val regionWidthInt = (regionRightPx - regionLeftPx).roundToInt().coerceAtLeast(1)
        val regionHeightInt = (regionBottomPx - regionTopPx).roundToInt().coerceAtLeast(1)
        val progressBlurWidthInt = ceil(regionWidthInt * progressBlurScale).toInt().coerceAtLeast(1)
        val progressBlurHeightInt = ceil(regionHeightInt * progressBlurScale).toInt().coerceAtLeast(1)
        val panelBlurEffect = remember(panelBlurRadiusPx) {
            BlurEffect(
                renderEffect = null,
                radiusX = panelBlurRadiusPx,
                radiusY = panelBlurRadiusPx,
                edgeTreatment = TileMode.Clamp,
            )
        }
        val sharedPanelBackdropLayer = when {
            bridge.isInPreview -> null
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> blurredBackgroundLayer
            else -> backgroundGraphicsLayer
        }
        val progressBlurEffect = remember(progressBlurRadiusPx) {
            BlurEffect(
                renderEffect = null,
                radiusX = progressBlurRadiusPx,
                radiusY = progressBlurRadiusPx,
                edgeTreatment = TileMode.Clamp,
            )
        }

        // Main screen content container: captures a single 0.25x downsampled blurred backdrop once
        // when any dialog opens so modal opening never stalls on per-frame full-res RenderEffect blurs.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        ui.activeDialog != null &&
                        (!dialogBlurCaptured[0] ||
                            dialogBlurRecordedSize[0] != blurWidthInt ||
                            dialogBlurRecordedSize[1] != blurHeightInt)
                    ) {
                        dialogBlurRecordedSize[0] = blurWidthInt
                        dialogBlurRecordedSize[1] = blurHeightInt
                        dialogSceneLayer.record {
                            this@drawWithContent.drawContent()
                        }
                        drawLayer(dialogSceneLayer)

                        dialogBlurredSceneLayer.clip = true
                        if (dialogBlurredSceneLayer.renderEffect != panelBlurEffect) {
                            dialogBlurredSceneLayer.renderEffect = panelBlurEffect
                        }
                        dialogBlurredSceneLayer.record(
                            size = IntSize(blurWidthInt, blurHeightInt),
                        ) {
                            scale(
                                scaleX = panelBlurScale,
                                scaleY = panelBlurScale,
                                pivot = Offset.Zero,
                            ) {
                                drawLayer(dialogSceneLayer)
                            }
                        }
                        dialogBlurCaptured[0] = true
                    } else {
                        this@drawWithContent.drawContent()
                    }
                },
        ) {
            // Scene container recorded into sceneGraphicsLayer so ProgressBar blurs the live panels
            // (Instances, Account, Settings, RightPlayAndSkinPanel) and background underneath it.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (shouldCaptureProgressBlur) {
                            val nowNanos = System.nanoTime()
                            val progressSizeChanged =
                                progressBlurRecordedSize[0] != progressBlurWidthInt ||
                                    progressBlurRecordedSize[1] != progressBlurHeightInt
                            if (progressSizeChanged ||
                                nowNanos - progressBlurRecordClockNanos[0] >= 33_000_000L
                            ) {
                                progressBlurRecordClockNanos[0] = nowNanos
                                progressBlurRecordedSize[0] = progressBlurWidthInt
                                progressBlurRecordedSize[1] = progressBlurHeightInt

                                sceneGraphicsLayer.record {
                                    this@drawWithContent.drawContent()
                                }
                                drawLayer(sceneGraphicsLayer)

                                progressBackdropLayer.clip = true
                                if (progressBackdropLayer.renderEffect != progressBlurEffect) {
                                    progressBackdropLayer.renderEffect = progressBlurEffect
                                }
                                progressBackdropLayer.record(
                                    size = IntSize(progressBlurWidthInt, progressBlurHeightInt),
                                ) {
                                    scale(
                                        scaleX = progressBlurScale,
                                        scaleY = progressBlurScale,
                                        pivot = Offset.Zero,
                                    ) {
                                        translate(left = -regionLeftPx, top = -regionTopPx) {
                                            drawLayer(sceneGraphicsLayer)
                                        }
                                    }
                                }
                            } else {
                                this@drawWithContent.drawContent()
                            }
                        } else {
                            this@drawWithContent.drawContent()
                        }
                    },
            ) {
                // 1. Single full-screen background recorded once and blurred once into blurredBackgroundLayer
                // so Tab Panel, Change button, Version panel, and Play button share identical live blur (including Video/GIF).
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                val pos = coords.positionInRoot()
                                if (pos != backgroundRootOffset) {
                                    backgroundRootOffset = pos
                                }
                            }
                        }
                        .drawWithContent {
                            @Suppress("UNUSED_EXPRESSION")
                            backgroundFrameTick
                            if (!bridge.isInPreview) {
                                // Static backgrounds (and the frozen background behind dialogs) are
                                // recorded once and then reused, instead of re-recording a
                                // full-screen layer on every vsync.
                                val bgSizeChanged = backgroundRecordedSize[0] != bgWidthInt ||
                                    backgroundRecordedSize[1] != bgHeightInt
                                if (backgroundIsLive ||
                                    bgSizeChanged ||
                                    backgroundRecordedConfig[0] != appearanceState.backgroundConfig
                                ) {
                                    backgroundGraphicsLayer.record {
                                        this@drawWithContent.drawContent()
                                    }
                                    backgroundRecordedConfig[0] = appearanceState.backgroundConfig
                                    backgroundRecordedSize[0] = bgWidthInt
                                    backgroundRecordedSize[1] = bgHeightInt
                                }
                                drawLayer(backgroundGraphicsLayer)

                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    blurredBackgroundLayer.clip = true
                                    if (blurredBackgroundLayer.renderEffect != panelBlurEffect) {
                                        blurredBackgroundLayer.renderEffect = panelBlurEffect
                                    }
                                    // Re-blur at ~30 fps instead of every vsync: the frosted panels
                                    // only need a smooth backdrop, while a full-screen 20dp blur
                                    // each frame is very expensive and causes startup jank. Static
                                    // backgrounds re-record only when the layer size changes.
                                    val nowNanos = System.nanoTime()
                                    val sizeChanged = blurRecordedSize[0] != blurWidthInt ||
                                        blurRecordedSize[1] != blurHeightInt
                                    val configChanged = blurRecordedConfig[0] != appearanceState.backgroundConfig
                                    val blurIntervalNanos =
                                        if (backgroundIsLive) 33_000_000L else Long.MAX_VALUE
                                    if (sizeChanged ||
                                        configChanged ||
                                        nowNanos - blurRecordClockNanos[0] >= blurIntervalNanos
                                    ) {
                                        blurRecordClockNanos[0] = nowNanos
                                        blurRecordedSize[0] = blurWidthInt
                                        blurRecordedSize[1] = blurHeightInt
                                        blurRecordedConfig[0] = appearanceState.backgroundConfig
                                        blurredBackgroundLayer.record(
                                            size = IntSize(blurWidthInt, blurHeightInt),
                                        ) {
                                            scale(
                                                scaleX = panelBlurScale,
                                                scaleY = panelBlurScale,
                                                pivot = Offset.Zero,
                                            ) {
                                                drawLayer(backgroundGraphicsLayer)
                                            }
                                        }
                                    }
                                }
                            } else {
                                this@drawWithContent.drawContent()
                            }
                        },
                ) {
                    LauncherBackground(
                        modifier = Modifier.fillMaxSize(),
                        config = appearanceState.backgroundConfig,
                        sharedTimeSeconds = bridge.sharedTimeSeconds,
                        onMediaFrameRendered = {
                            backgroundFrameTick = (backgroundFrameTick + 1) and 0x7FFF_FFFF
                        },
                    )
                }

                // Tap-outside scrim to close the Change panel when open
                if (ui.isChangePanelOpen && ui.currentDestination == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { ui.isChangePanelOpen = false },
                            ),
                    )
                }

                // 2. Unified Left Navigation Rail Bar + Destination Panel in the same Box
                // Separated by a vertical divider line and opening/closing with AnimatedVisibility
                UnifiedLeftRailAndPanel(
                    selectedDestination = ui.currentDestination,
                    onDestinationClick = { clicked ->
                        ui.isChangePanelOpen = false
                        ui.currentDestination = if (ui.currentDestination == clicked) {
                            null // Tapping current button returns to default Home Screen
                        } else {
                            clicked // Opens the selected destination panel
                        }
                    },
                    instancesState = instancesState,
                    accountState = accountState,
                    appearanceState = appearanceState,
                    displayState = displayState,
                    controlsState = bridge.controlsController?.toSettingsState() ?: ControlsSettingsState(),
                    backdropState = BackdropSurfaceState(
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                        backgroundConfig = appearanceState.backgroundConfig,
                        sharedTimeSeconds = bridge.sharedTimeSeconds,
                        blurredBackgroundLayer = sharedPanelBackdropLayer,
                        blurredBackgroundScale = panelBlurScale,
                        backgroundRootOffset = backgroundRootOffset,
                        backgroundFrameTick = { backgroundFrameTick },
                        isSuspended = ui.activeDialog != null || ui.isPlayTransitionActive,
                    ),
                    modifier = Modifier.align(Alignment.CenterStart),
                )

            // 3. Right Side Panel: Resizing Change Button/Panel + 3D Skin View + Play Button
            // Moves out when any left navigation rail panel (Instances, Account, Settings) opens.
            AnimatedVisibility(
                visible = ui.currentDestination == null,
                enter = fadeIn(
                    animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                ) + slideInHorizontally(
                    animationSpec = spring(
                        dampingRatio = 0.80f,
                        stiffness = 340f,
                    ),
                    initialOffsetX = { fullWidth -> fullWidth + 120 },
                ),
                exit = fadeOut(
                    animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing),
                ) + slideOutHorizontally(
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                    targetOffsetX = { fullWidth -> fullWidth + 120 },
                ),
                modifier = Modifier.align(Alignment.BottomEnd),
            ) {
                RightPlayAndSkinPanel(
                    instances = instancesState.instances,
                    selectedInstanceId = instancesState.selectedInstanceId,
                    onInstanceSelect = { instance ->
                        bridge.onSelectedInstanceIdChange(instance.id)
                        ui.isChangePanelOpen = false
                    },
                    onAddInstanceClick = {
                        ui.isChangePanelOpen = false
                        ui.activeDialog = LauncherDialog.AddInstance
                    },
                    activeUsername = bridge.activeUsername,
                    activeAccount = bridge.selectedAccount,
                    skinRefreshKey = ui.skinRefreshKey,
                    isChangePanelOpen = ui.isChangePanelOpen,
                    onChangeToggle = { ui.isChangePanelOpen = !ui.isChangePanelOpen },
                    isSuspended = ui.activeDialog != null || ui.isPlayTransitionActive,
                    isPlayExpandedHidden = ui.isPlayTransitionActive,
                    onPlayButtonPositioned = { pos, size ->
                        ui.playButtonPosInRoot = pos
                        ui.playButtonSizePx = size
                    },
                    onReorderInstances = { bridge.onInstancesChange(it) },
                    onPlayClick = {
                        if (ui.isPlayTransitionActive) {
                            return@RightPlayAndSkinPanel
                        }
                        val targetInstance = instancesState.instances.firstOrNull { it.id == instancesState.selectedInstanceId }
                            ?: instancesState.instances.firstOrNull()
                        if (targetInstance == null) {
                            ui.activeDialog = LauncherDialog.AddInstance
                        } else {
                            ui.transitionSourcePosInRoot = null
                            ui.transitionSourceSizePx = null
                            ui.transitionLabelTitle = ""
                            ui.activeEngineLaunchJob?.cancel()
                            ui.activeEngineLaunchJob = bridge.coroutineScope.launch {
                                executePlayLaunch(
                                    targetInstance = targetInstance,
                                    ui = ui,
                                    bridge = bridge,
                                    accounts = accountState.accounts,
                                    resolutionScale = displayState.resolutionScale,
                                    ignoreNotch = displayState.ignoreNotch,
                                    sustainedPerformanceMode = displayState.sustainedPerformanceMode,
                                    surfaceVsync = displayState.surfaceVsync,
                                )
                            }
                        }
                    },
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    backgroundConfig = appearanceState.backgroundConfig,
                    sharedTimeSeconds = bridge.sharedTimeSeconds,
                    blurredBackgroundLayer = sharedPanelBackdropLayer,
                    blurredBackgroundScale = panelBlurScale,
                    backgroundRootOffset = backgroundRootOffset,
                    backgroundFrameTick = { backgroundFrameTick },
                )
            }
            }

            // Tap-outside scrim to collapse the expanded Dynamic Island ProgressBar
            if (ui.isProgressBarExpanded && bridge.effectiveProgressTask != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { ui.isProgressBarExpanded = false },
                        ),
                )
            }

            // 4. Dynamic Island-style Install & Engine ProgressBar at Top-Center
            // Tap it to expand/collapse details showing what it is currently downloading or preparing!
            progressTransition.AnimatedVisibility(
                visible = { it },
                enter = fadeIn(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                ) + scaleIn(
                    initialScale = 0.65f,
                    animationSpec = spring(
                        dampingRatio = 0.72f,
                        stiffness = 380f,
                    ),
                ) + slideInVertically(
                    animationSpec = spring(
                        dampingRatio = 0.75f,
                        stiffness = 380f,
                    ),
                    initialOffsetY = { fullHeight -> -fullHeight },
                ),
                exit = fadeOut(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                ) + scaleOut(
                    targetScale = 0.70f,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                ) + slideOutVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                    targetOffsetY = { fullHeight -> -fullHeight },
                ),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp),
            ) {
                ui.displayedInstallTask?.let { task ->
                    ProgressBar(
                        task = task,
                        snapshot = bridge.effectiveSnapshot,
                        expanded = ui.isProgressBarExpanded,
                        onToggleExpand = { ui.isProgressBarExpanded = !ui.isProgressBarExpanded },
                        onCancelTask = {
                            ui.isProgressBarExpanded = false
                            if (ui.activeInstallTask != null) {
                                ui.activeInstallTask = null
                                ui.installSnapshot = null
                            }
                            if (ui.activeAuthTask != null) {
                                ui.activeAuthTask = null
                                ui.authSnapshot = null
                            }
                            if (ui.activeEngineTask != null || ui.activeEngineLaunchJob != null) {
                                ui.activeEngineLaunchJob?.cancel()
                                ui.activeEngineLaunchJob = null
                                ui.activeEngineTask = null
                                ui.engineSnapshot = null
                            }
                        },
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                        backgroundConfig = appearanceState.backgroundConfig,
                        sharedTimeSeconds = bridge.sharedTimeSeconds,
                        sceneGraphicsLayer = sceneGraphicsLayer,
                        blurredBackdropLayer = progressBackdropLayer,
                        blurredBackdropScale = progressBlurScale,
                        backdropRegionLeftPx = regionLeftPx,
                        backdropRegionTopPx = regionTopPx,
                        topInset = 6.dp,
                    )
                }
            }

            // 4b. Seamless Play-Button-to-Fullscreen resize transition overlay when launching GameActivity / Editor
            val showPlayExpandOverlay by remember {
                derivedStateOf { ui.isPlayTransitionActive || ui.playLaunchExpand.value > 0f }
            }
            if (showPlayExpandOverlay) {
                PlayLaunchExpandOverlay(
                    fractionProvider = { ui.playLaunchExpand.value },
                    playButtonPosInRoot = ui.transitionSourcePosInRoot ?: ui.playButtonPosInRoot,
                    playButtonSizePx = ui.transitionSourceSizePx ?: ui.playButtonSizePx,
                    instanceName = ui.launchingInstanceName,
                    labelTitle = ui.transitionLabelTitle,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    sharedTimeSeconds = bridge.sharedTimeSeconds,
                    blurredBackgroundLayer = sharedPanelBackdropLayer,
                    blurredBackgroundScale = panelBlurScale,
                    backgroundRootOffset = backgroundRootOffset,
                    backgroundFrameTick = { backgroundFrameTick },
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && showDialogBlurOverlay) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = bridge.dialogBlurProgress.value },
            ) {
                if (dialogBlurCaptured[0]) {
                    val invScale = 1f / panelBlurScale
                    scale(scaleX = invScale, scaleY = invScale, pivot = Offset.Zero) {
                        drawLayer(dialogBlurredSceneLayer)
                    }
                }
            }
        }

        // 5. Full-screen 20% opacity + cached downsampled blur Dialog Overlay (Rename Account, Add Account, Add Instance, Accent Color Picker)
        LauncherDialogOverlay(
            activeDialog = ui.activeDialog,
            displayedDialog = ui.displayedDialog,
            dialogInputText = ui.dialogInputText,
            onDialogInputTextChange = { ui.dialogInputText = it },
            isMicrosoftLoginOpen = ui.isMicrosoftLoginOpen,
            accounts = accountState.accounts,
            selectedAccountId = accountState.selectedAccountId,
            instances = instancesState.instances,
            controlLayouts = bridge.controlsController?.layouts.orEmpty(),
            activeInstallTask = ui.activeInstallTask,
            onDismissDialog = { ui.activeDialog = null },
            onSelectOfflineAccount = {
                ui.dialogInputText = ""
                ui.activeDialog = LauncherDialog.AddOfflineAccount
            },
            onSelectMicrosoftAccount = {
                ui.activeDialog = null
                ui.isMicrosoftLoginOpen = true
            },
            onRenameAccountConfirm = { accountId, newName ->
                bridge.onAccountsChange(
                    accountState.accounts.map {
                        if (it.id == accountId) it.copy(username = newName) else it
                    },
                )
                ui.activeDialog = null
            },
            onConfirmRemoveAccount = { target ->
                AccountSkinManager.deleteSkin(bridge.context, target)
                AccountSkinManager.deleteCape(bridge.context, target, markChecked = false)
                val remaining = accountState.accounts.filterNot { it.id == target.id }
                bridge.onAccountsChange(remaining)
                if (accountState.selectedAccountId == target.id) {
                    bridge.onSelectedAccountIdChange(remaining.firstOrNull()?.id.orEmpty())
                }
                ui.activeDialog = null
            },
            onConfirmRemoveInstance = { target ->
                bridge.instanceManager.removeInstance(target.id)
                val remaining = bridge.instanceManager.loadInstances()
                bridge.onInstancesChange(remaining)
                if (instancesState.selectedInstanceId == target.id) {
                    bridge.onSelectedInstanceIdChange(remaining.firstOrNull()?.id.orEmpty())
                }
                ui.activeDialog = null
            },
            onAddControlLayoutConfirm = { name ->
                ui.activeDialog = null
                bridge.controlsController?.createLayout(name)
            },
            onRenameControlLayoutConfirm = { layoutId, newName ->
                ui.activeDialog = null
                bridge.controlsController?.renameLayout(layoutId, newName)
            },
            onConfirmRemoveControlLayout = { layout ->
                ui.activeDialog = null
                bridge.controlsController?.removeLayout(layout)
            },
            onConfirmRemoveBackground = { background ->
                ui.activeDialog = null
                appearanceState.onConfirmRemoveBackground(background)
            },
            onAddOfflineAccountConfirm = { newName ->
                val newAcc = LauncherAccount(
                    id = "acc_${System.currentTimeMillis()}_${accountState.accounts.size}",
                    username = newName,
                    typeRes = R.string.account_type_offline,
                )
                bridge.onAccountsChange(accountState.accounts + newAcc)
                bridge.onSelectedAccountIdChange(newAcc.id)
                ui.activeDialog = null
            },
            onInstallInstance = { loaderType, mcVersion, loaderVersion, enteredName ->
                val fallbackName = when {
                    loaderType == InstanceLoaderType.FABRIC && loaderVersion != null ->
                        bridge.context.getString(R.string.instance_fabric_format, mcVersion, loaderVersion)
                    loaderType == InstanceLoaderType.HORIZON ->
                        bridge.context.getString(R.string.instance_horizon_format, mcVersion)
                    else -> bridge.context.getString(R.string.instance_vanilla_format, mcVersion)
                }
                val instanceName = enteredName.trim().ifEmpty { fallbackName }
                ui.isProgressBarExpanded = false
                ui.installSnapshot = null
                ui.activeInstallTask = InstanceInstallTask(
                    id = "inst_${System.currentTimeMillis()}",
                    instanceName = instanceName,
                    loaderType = loaderType,
                    mcVersion = mcVersion,
                    loaderVersion = loaderVersion,
                )
                ui.activeDialog = null
            },
            onApplyAccentColor = { finalColor ->
                bridge.onAccentColorChange(finalColor)
                bridge.appearancePrefs.saveAccentColor(finalColor)
                ui.activeDialog = null
            },
            onCloseMicrosoftLogin = { ui.isMicrosoftLoginOpen = false },
            onMicrosoftCodeCaptured = { code ->
                ui.isMicrosoftLoginOpen = false
                bridge.onStartMicrosoftAuthVerification(code)
            },
        )
    }
    }
    }
}

@Preview(
    showBackground = true,
    device = "spec:width=891dp,height=411dp,dpi=420,isRound=false,chinSize=0dp,orientation=landscape"
)
@Composable
fun LauncherScreenPreview() {
    DomreiLauncherTheme {
        LauncherScreen()
    }
}
