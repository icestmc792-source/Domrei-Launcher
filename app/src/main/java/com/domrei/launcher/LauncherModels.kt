package com.domrei.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.animation.core.Animatable
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import com.domrei.gameengine.DomreiGameEngine
import com.domrei.gameengine.GameEngineStatus
import com.domrei.gameengine.renderer.RendererConfigSpec
import com.domrei.gameengine.renderer.RendererConfigState
import com.domrei.gameengine.renderer.RendererDescriptor
import com.domrei.gameengine.renderer.RendererPlugin
import com.domrei.gameengine.renderer.VulkanDriverDescriptor
import com.domrei.gameengine.renderer.VulkanDriverInfo
import com.domrei.gameengine.runtime.InstalledJavaRuntime
import com.domrei.gameengine.runtime.JavaRuntimeVersion
import com.domrei.launcher.minecraft.InstallProgressSnapshot
import com.domrei.launcher.minecraft.MinecraftInstanceManager
import com.domrei.skinview.SkinModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import com.domrei.launcher.R
import com.domrei.launcher.ui.components.*

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Resolves a document URI's human-readable filename with segment fallback. */
internal fun ContentResolver.queryDisplayName(uri: Uri): String? {
    runCatching {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}

/** Starts [intent] with zero window transition animations when hosted inside an [Activity]. */
internal fun Context.startActivityNoTransition(
    intent: Intent,
    extraFlags: Int = Intent.FLAG_ACTIVITY_NO_ANIMATION,
) {
    val activity = findActivity()
    val noAnimIntent = Intent(intent).apply {
        flags = flags or extraFlags
    }
    if (activity != null) {
        val options = ActivityOptions.makeCustomAnimation(activity, 0, 0)
        activity.startActivity(noAnimIntent, options.toBundle())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
    } else {
        val options = ActivityOptions.makeCustomAnimation(this, 0, 0)
        startActivity(noAnimIntent, options.toBundle())
    }
}

/** Configures edge-to-edge layout, cutout rendering, and immersive system bars. */
internal fun Activity.configureFullScreenWithCutout(ignoreNotch: Boolean = true) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = when {
                !ignoreNotch -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
    hideSystemBarsImmersive()
}

/** Hides status and navigation bars unless the host is in multi-window mode. */
internal fun Activity.hideSystemBarsImmersive() {
    val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
    if (isInMultiWindowMode) {
        windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        return
    }
    windowInsetsController.systemBarsBehavior =
        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
}

/**
 * Navigation rail destinations using custom vector icons and string resources.
 * When no destination is selected (`null`), the launcher is on the default Home Screen.
 */
enum class LauncherDestination(
    @StringRes val titleRes: Int,
    @DrawableRes val iconRes: Int,
) {
    INSTANCES(R.string.nav_instances, R.drawable.ic_instances),
    ACCOUNT(R.string.nav_account, R.drawable.ic_account),
    SETTINGS(R.string.nav_settings, R.drawable.ic_settings),
}

@Immutable
data class LauncherInstance(
    val id: String,
    val name: String,
    val mcVersion: String,
    val loaderType: InstanceLoaderType = InstanceLoaderType.VANILLA,
    val loaderVersion: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val versionJsonPath: String = "",
    val clientJarPath: String = "",
    val assetIndexId: String = "",
    val mainClass: String = "",
) {
    @get:DrawableRes
    val iconRes: Int
        get() = loaderType.iconRes
}

enum class InstanceLoaderType(
    @StringRes val titleRes: Int,
    @DrawableRes val iconRes: Int,
    val enabled: Boolean,
    val keepOriginalIconColor: Boolean = false,
) {
    VANILLA(R.string.instance_type_vanilla, R.drawable.ic_instances, true),
    FABRIC(R.string.instance_type_fabric, R.drawable.ic_fabric, true, keepOriginalIconColor = true),
    HORIZON(R.string.instance_type_horizon, R.drawable.ic_horizon, true),
    OTHER(R.string.instance_type_other_not_yet, R.drawable.ic_settings, false);

    /**
     * Default instance-name format used when the add-instance flow reaches the name step
     * without a loader version (the vanilla and Horizon paths). Fabric picks its own format
     * from the selected loader version instead.
     */
    @get:StringRes
    val defaultNameFormatRes: Int
        get() = when (this) {
            FABRIC -> R.string.instance_fabric_short_format
            HORIZON -> R.string.instance_horizon_format
            else -> R.string.instance_vanilla_format
        }
}

/**
 * Renders a loader/instance icon while keeping multi-color official logos (such as Fabric)
 * completely untinted so their original colors are never modified.
 */

sealed interface AddInstanceStep {
    val stepIndex: Int

    data object SelectType : AddInstanceStep {
        override val stepIndex: Int = 0
    }

    data class SelectMinecraftVersion(
        val loaderType: InstanceLoaderType,
    ) : AddInstanceStep {
        override val stepIndex: Int = 1
    }

    data class SelectLoaderVersion(
        val loaderType: InstanceLoaderType,
        val mcVersion: String,
    ) : AddInstanceStep {
        override val stepIndex: Int = 2
    }

    data class EnterInstanceName(
        val loaderType: InstanceLoaderType,
        val mcVersion: String,
        val loaderVersion: String?,
    ) : AddInstanceStep {
        override val stepIndex: Int = 3
    }
}

data class InstanceInstallTask(
    val id: String,
    val instanceName: String,
    val loaderType: InstanceLoaderType,
    val mcVersion: String,
    val loaderVersion: String?,
    val isInstanceInstall: Boolean = true,
    val customStatusTitle: String? = null,
    val customIconRes: Int? = null,
    val customIconTint: Boolean = false,
    @StringRes val errorTitleFormatRes: Int? = null,
)

@Immutable
data class LauncherAccount(
    val id: String,
    val username: String,
    @StringRes val typeRes: Int = R.string.account_type_offline,
    val uuid: String? = null,
    val accessToken: String? = null,
    val msaRefreshToken: String? = null,
    val skinVariant: SkinModel = SkinModel.AUTO,
)

internal data class LoadedRendererState(
    val availableRenderers: List<RendererDescriptor>,
    val selectedRenderer: RendererDescriptor,
    val configSpec: RendererConfigSpec,
    val configState: RendererConfigState,
)

sealed interface LauncherDialog {
    data object ChooseAccountType : LauncherDialog
    data object AddOfflineAccount : LauncherDialog
    data class RenameAccount(val account: LauncherAccount) : LauncherDialog
    data class ConfirmRemoveAccount(val account: LauncherAccount) : LauncherDialog
    data class ConfirmRemoveInstance(val instance: LauncherInstance) : LauncherDialog
    data class ConfirmRemoveRuntime(val runtime: JavaRuntimeVersion) : LauncherDialog
    data class ConfirmRemovePlugin(val plugin: RendererPlugin) : LauncherDialog
    data class ConfirmRemoveVulkanDriver(val driver: VulkanDriverInfo) : LauncherDialog
    data object AddControlLayout : LauncherDialog
    data class RenameControlLayout(val layout: ControlLayout) : LauncherDialog
    data class ConfirmRemoveControlLayout(val layout: ControlLayout) : LauncherDialog
    data class ConfirmRemoveBackground(val background: BackgroundItem) : LauncherDialog
    data object AddInstance : LauncherDialog
    data class PickAccentColor(val initialColor: Color) : LauncherDialog
}

@Immutable
internal data class DisplayPreferencesSnapshot(
    val resolutionScale: Int = DisplayPreferences.DEFAULT_RES_SCALE,
    val ignoreNotch: Boolean = DisplayPreferences.DEFAULT_IGNORE_NOTCH,
    val useAngle: Boolean = DisplayPreferences.DEFAULT_USE_ANGLE,
    val useSystemVulkanDriver: Boolean = false,
    val useSurfaceViewRendering: Boolean = true,
    val surfaceVsync: Boolean = DisplayPreferences.DEFAULT_SURFACE_VSYNC,
    val sustainedPerformanceMode: Boolean = DisplayPreferences.DEFAULT_SUSTAINED_PERF,
)

@Stable
internal class LauncherDisplayPrefsHolder {
    var resolutionScale by mutableIntStateOf(DisplayPreferences.DEFAULT_RES_SCALE)
    var ignoreNotch by mutableStateOf(DisplayPreferences.DEFAULT_IGNORE_NOTCH)
    var useAngle by mutableStateOf(DisplayPreferences.DEFAULT_USE_ANGLE)
    var useSystemVulkanDriver by mutableStateOf(false)
    var useSurfaceViewRendering by mutableStateOf(true)
    var surfaceVsync by mutableStateOf(DisplayPreferences.DEFAULT_SURFACE_VSYNC)
    var sustainedPerformanceMode by mutableStateOf(DisplayPreferences.DEFAULT_SUSTAINED_PERF)

    fun applySnapshot(snapshot: DisplayPreferencesSnapshot) {
        resolutionScale = snapshot.resolutionScale
        ignoreNotch = snapshot.ignoreNotch
        useAngle = snapshot.useAngle
        useSystemVulkanDriver = snapshot.useSystemVulkanDriver
        useSurfaceViewRendering = snapshot.useSurfaceViewRendering
        surfaceVsync = snapshot.surfaceVsync
        sustainedPerformanceMode = snapshot.sustainedPerformanceMode
    }
}

@Stable
internal class LauncherUiTaskState {
    var currentDestination by mutableStateOf<LauncherDestination?>(null)
    var isChangePanelOpen by mutableStateOf(false)
    val playLaunchExpand = Animatable(0f)
    var isPlayTransitionActive by mutableStateOf(false)
    var gameActivityStartedForTransition by mutableStateOf(false)
    var playButtonPosInRoot by mutableStateOf<Offset?>(null)
    var playButtonSizePx by mutableStateOf<IntSize?>(null)
    var transitionSourcePosInRoot by mutableStateOf<Offset?>(null)
    var transitionSourceSizePx by mutableStateOf<IntSize?>(null)
    var transitionLabelTitle by mutableStateOf("")
    var launchingInstanceName by mutableStateOf("")

    var activeInstallTask by mutableStateOf<InstanceInstallTask?>(null)
    var installSnapshot by mutableStateOf<InstallProgressSnapshot?>(null)
    var activeRuntimeTask by mutableStateOf<InstanceInstallTask?>(null)
    var runtimeSnapshot by mutableStateOf<InstallProgressSnapshot?>(null)
    var activeAuthTask by mutableStateOf<InstanceInstallTask?>(null)
    var authSnapshot by mutableStateOf<InstallProgressSnapshot?>(null)
    var skinRefreshKey by mutableIntStateOf(0)
    var activeEngineTask by mutableStateOf<InstanceInstallTask?>(null)
    var engineSnapshot by mutableStateOf<InstallProgressSnapshot?>(null)
    var activeEngineLaunchJob by mutableStateOf<Job?>(null)
    var isProgressBarExpanded by mutableStateOf(false)
    var displayedInstallTask by mutableStateOf<InstanceInstallTask?>(null)

    var activeDialog by mutableStateOf<LauncherDialog?>(null)
    var displayedDialog by mutableStateOf<LauncherDialog?>(null)
    var dialogInputText by mutableStateOf("")
    var isMicrosoftLoginOpen by mutableStateOf(false)
}

@Stable
internal class LauncherViewportBridge(
    val context: Context,
    val isInPreview: Boolean,
    val coroutineScope: CoroutineScope,
    val soundPlayer: LauncherSoundPlayer?,
    val instanceManager: MinecraftInstanceManager,
    val gameEngine: DomreiGameEngine,
    val accountStore: AccountStore,
    val appearancePrefs: AppearancePreferences,
    val engineStatus: GameEngineStatus,
    val selectedAccount: LauncherAccount?,
    val activeUsername: String,
    val launchUsername: String,
    val animSpeed: Float,
    val isEnginePreparing: Boolean,
    val isDownloadingRuntime: Boolean,
    val sharedTimeSeconds: State<Float>,
    val dialogBlurProgress: State<Float>,
    val effectiveProgressTask: InstanceInstallTask?,
    val effectiveSnapshot: InstallProgressSnapshot?,
    val wardrobeCapesByAccountId: MutableMap<String, List<MinecraftCape>>,
    val wardrobeSkinUrlsByAccountId: MutableMap<String, String>,
    val controlsController: ControlsLayoutController? = null,
    val onAccountsChange: (List<LauncherAccount>) -> Unit,
    val onSelectedAccountIdChange: (String) -> Unit,
    val onInstancesChange: (List<LauncherInstance>) -> Unit,
    val onSelectedInstanceIdChange: (String) -> Unit,
    val onAccentColorChange: (Color) -> Unit,
    val onRefreshRenderersAndSelection: () -> Unit,
    val onRefreshVulkanDriversAndSelection: () -> Unit,
    val onDeleteInstalledRuntime: (JavaRuntimeVersion) -> Unit,
    val onCancelRuntimeDownload: () -> Unit,
    val onStartMicrosoftAuthVerification: (String) -> Unit,
    val verifyAccountProfile: suspend (LauncherAccount) -> Result<Pair<LauncherAccount, MinecraftProfileData>>,
)

@Stable
data class BackdropSurfaceState(
    val screenWidth: Dp,
    val screenHeight: Dp,
    val backgroundConfig: BackgroundConfig,
    val sharedTimeSeconds: State<Float>,
    val blurredBackgroundLayer: GraphicsLayer? = null,
    val blurredBackgroundScale: Float = 1f,
    val backgroundRootOffset: Offset = Offset.Zero,
    val backgroundFrameTick: () -> Int = { 0 },
    val isSuspended: Boolean = false,
)

@Stable
data class InstancesPanelState(
    val instances: List<LauncherInstance>,
    val selectedInstanceId: String,
    val onInstanceSelect: (LauncherInstance) -> Unit,
    val onAddInstanceClick: () -> Unit,
    val onRemoveInstance: (LauncherInstance) -> Unit,
    val onReorderInstances: (List<LauncherInstance>) -> Unit = {},
)

@Stable
data class AccountPanelState(
    val accounts: List<LauncherAccount>,
    val selectedAccountId: String,
    val onAccountSelect: (LauncherAccount) -> Unit,
    val onAddAccountClick: () -> Unit,
    val onRequestRenameAccount: (LauncherAccount) -> Unit,
    val onRefreshAccount: (LauncherAccount) -> Unit = {},
    val onRemoveAccount: (LauncherAccount) -> Unit,
    val onReorderAccounts: (List<LauncherAccount>) -> Unit = {},
    val wardrobeCapesByAccountId: Map<String, List<MinecraftCape>> = emptyMap(),
    val wardrobeSkinUrlsByAccountId: Map<String, String> = emptyMap(),
    val wardrobeLabySkinsByAccountId: Map<String, List<LabySkinHistoryItem>> = emptyMap(),
    val wardrobeSkinHistoryErrorsByAccountId: Map<String, String?> = emptyMap(),
    val wardrobeLoadingAccountId: String? = null,
    val wardrobeSkinsLoadingAccountId: String? = null,
    val wardrobeBusyAccountId: String? = null,
    val wardrobeErrorMessage: String? = null,
    val onLoadWardrobeProfile: (LauncherAccount) -> Unit = {},
    val onLoadWardrobeSkinHistory: (LauncherAccount) -> Unit = {},
    val onUploadWardrobeSkin: (LauncherAccount) -> Unit = {},
    val onApplyWardrobeSkin: (LauncherAccount, Bitmap, SkinModel) -> Unit = { _, _, _ -> },
    val onChangeWardrobeSkinModel: (LauncherAccount, SkinModel) -> Unit = { _, _ -> },
    val onSelectWardrobeCape: (LauncherAccount, MinecraftCape?) -> Unit = { _, _ -> },
    val onClearWardrobeError: () -> Unit = {},
    val skinRefreshKey: Int = 0,
)

@Stable
data class AppearanceSettingsState(
    val backgroundConfig: BackgroundConfig,
    val backgrounds: List<BackgroundItem> = emptyList(),
    val selectedBackgroundId: String = AppearancePreferences.DEFAULT_BACKGROUND_ID,
    val accentColor: Color,
    val isImportingBackground: Boolean,
    val backgroundImportError: String?,
    val onImportBackgroundClick: () -> Unit,
    val onSelectBackground: (BackgroundItem) -> Unit = {},
    val onRequestRemoveBackground: (BackgroundItem) -> Unit = {},
    val onConfirmRemoveBackground: (BackgroundItem) -> Unit = {},
    val onAccentColorChange: (Color) -> Unit,
    val onOpenAccentColorPicker: () -> Unit,
)

@Stable
data class DisplayRendererSettingsState(
    val selectedRendererDescriptor: RendererDescriptor,
    val availableRenderers: List<RendererDescriptor>,
    val onRendererSelect: (RendererDescriptor) -> Unit,
    val rendererConfigSpec: RendererConfigSpec,
    val rendererConfigState: RendererConfigState,
    val rendererConfigSummary: String,
    val onRendererConfigStateChange: (RendererConfigState) -> Unit,
    val onResetRendererConfig: () -> Unit,
    val isImportingRendererPlugin: Boolean = false,
    val rendererPluginImportError: String? = null,
    val onImportRendererPluginClick: () -> Unit = {},
    val onRequestDeletePlugin: (RendererPlugin) -> Unit = {},
    val resolutionScale: Int,
    val onResolutionScaleChange: (Int) -> Unit,
    val ignoreNotch: Boolean = false,
    val onIgnoreNotchChange: (Boolean) -> Unit = {},
    val useAngle: Boolean = false,
    val onUseAngleChange: (Boolean) -> Unit = {},
    val surfaceVsync: Boolean = false,
    val onSurfaceVsyncChange: (Boolean) -> Unit = {},
    val useSurfaceViewRendering: Boolean = true,
    val onUseSurfaceViewRenderingChange: (Boolean) -> Unit = {},
    val sustainedPerformanceMode: Boolean = false,
    val onSustainedPerformanceModeChange: (Boolean) -> Unit = {},
    val useSystemVulkanDriver: Boolean = false,
    val onUseSystemVulkanDriverChange: (Boolean) -> Unit = {},
    val selectedVulkanDriverDescriptor: VulkanDriverDescriptor = VulkanDriverDescriptor.defaultOption(),
    val availableVulkanDrivers: List<VulkanDriverDescriptor> = listOf(VulkanDriverDescriptor.defaultOption()),
    val onVulkanDriverSelect: (VulkanDriverDescriptor) -> Unit = {},
    val isImportingVulkanDriver: Boolean = false,
    val vulkanDriverImportError: String? = null,
    val onImportVulkanDriverClick: () -> Unit = {},
    val onRequestDeleteVulkanDriver: (VulkanDriverInfo) -> Unit = {},
)

@Stable
data class JavaTweakSettingsState(
    val autoSelectRuntime: Boolean = true,
    val onAutoSelectRuntimeChange: (Boolean) -> Unit = {},
    val selectedJavaRuntime: JavaRuntimeVersion = JavaPreferences.DEFAULT_RUNTIME,
    val onSelectedJavaRuntimeChange: (JavaRuntimeVersion) -> Unit = {},
    val memoryBounds: MemoryAllocationBounds = JavaPreferences.computeMemoryBounds(JavaPreferences.FALLBACK_DEVICE_RAM_MB),
    val allocatedMemoryMb: Int = memoryBounds.recommendedMemoryMb,
    val onAllocatedMemoryChange: (Int) -> Unit = {},
    val customJvmArgs: String = "",
    val onCustomJvmArgsChange: (String) -> Unit = {},
    val onResetCustomJvmArgs: () -> Unit = {},
    val installedRuntimes: Map<JavaRuntimeVersion, InstalledJavaRuntime?> = emptyMap(),
    val downloadingRuntime: JavaRuntimeVersion? = null,
    val runtimeDownloadProgress: Float? = null,
    val runtimeDownloadStage: String? = null,
    val runtimeErrorByVersion: Map<JavaRuntimeVersion, String> = emptyMap(),
    val onDownloadRuntime: (JavaRuntimeVersion) -> Unit = {},
    val onReinstallRuntime: (JavaRuntimeVersion) -> Unit = {},
    val onCancelRuntimeDownload: () -> Unit = {},
    val onRequestDeleteRuntime: (JavaRuntimeVersion) -> Unit = {},
    val isImportingRuntime: Boolean = false,
    val runtimeImportError: String? = null,
    val onImportRuntimeClick: () -> Unit = {},
)

@Stable
data class ControlsSettingsState(
    val layouts: List<ControlLayout> = emptyList(),
    val selectedLayoutId: String = "",
    val onSelectLayout: (ControlLayout) -> Unit = {},
    val onImportLayoutClick: () -> Unit = {},
    val onNewLayoutClick: () -> Unit = {},
    val onEditLayout: (ControlLayout, Offset?, IntSize?) -> Unit = { _, _, _ -> },
    val onRequestRenameLayout: (ControlLayout) -> Unit = {},
    val onRequestRemoveLayout: (ControlLayout) -> Unit = {},
    val isImportingLayout: Boolean = false,
    val layoutImportError: String? = null,
)
