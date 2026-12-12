package com.domrei.launcher.ui.panels

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.domrei.gameengine.renderer.RendererConfigSpec
import com.domrei.gameengine.renderer.RendererConfigState
import com.domrei.gameengine.renderer.RendererDescriptor
import com.domrei.gameengine.renderer.RendererPlugin
import com.domrei.gameengine.renderer.VulkanDriverDescriptor
import com.domrei.gameengine.renderer.VulkanDriverInfo
import com.domrei.gameengine.runtime.InstalledJavaRuntime
import com.domrei.gameengine.runtime.JavaRuntimeVersion
import com.domrei.launcher.ui.theme.LauncherColorTokens
import com.domrei.launcher.ui.theme.LauncherTheme
import com.domrei.launcher.ui.theme.formatColorHex
import com.domrei.uicomponents.DomreiButton
import com.domrei.uicomponents.DomreiButtonVariant
import com.domrei.uicomponents.DomreiCard
import com.domrei.uicomponents.DomreiDivider
import com.domrei.uicomponents.DomreiDropdownCard
import com.domrei.uicomponents.DomreiDropdownOption
import com.domrei.uicomponents.DomreiIconButton
import com.domrei.uicomponents.DomreiLabeledSlider
import com.domrei.uicomponents.DomreiProgressBar
import com.domrei.uicomponents.DomreiSwitch
import com.domrei.uicomponents.DomreiSwitchRow
import com.domrei.uicomponents.DomreiTextField
import com.domrei.uicomponents.DomreiUiTheme
import com.domrei.uicomponents.domreiPressClickable
import com.domrei.uicomponents.domreiSurface
import com.domrei.launcher.*
import com.domrei.launcher.launch.*
import com.domrei.launcher.ui.components.*
import com.domrei.launcher.ui.dialogs.*
import com.domrei.launcher.ui.panels.*
import com.domrei.launcher.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal enum class SettingsCategory(
    @StringRes val titleRes: Int,
    @DrawableRes val iconRes: Int,
) {
    JAVA_SETTINGS(
        titleRes = R.string.settings_category_java_settings,
        iconRes = R.drawable.ic_java_tweak,
    ),
    HORIZON_SETTINGS(
        titleRes = R.string.settings_category_horizon_settings,
        iconRes = R.drawable.ic_display_renderer,
    ),
    CONTROLS(
        titleRes = R.string.settings_category_controls,
        iconRes = R.drawable.ic_controls,
    ),
    APPEARANCE(
        titleRes = R.string.settings_category_appearance,
        iconRes = R.drawable.ic_appearance,
    ),
}

@Composable
internal fun SettingsPanelContent(
    appearanceState: AppearanceSettingsState,
    displayState: DisplayRendererSettingsState,
    horizonDisplayState: DisplayRendererSettingsState,
    javaState: JavaTweakSettingsState,
    controlsState: ControlsSettingsState = ControlsSettingsState(),
) {
    val colors = LauncherTheme.colors
    var selectedCategory by remember { mutableStateOf(SettingsCategory.JAVA_SETTINGS) }
    val categoryScrollState = rememberScrollState()
    val categoryTabBounds = remember { mutableStateMapOf<SettingsCategory, Pair<Float, Float>>() }
    val indicatorCenterX = remember { Animatable(0f) }
    var indicatorInitialized by remember { mutableStateOf(false) }
    var viewportWidthPx by remember { mutableIntStateOf(0) }

    val selectedTabBounds = categoryTabBounds[selectedCategory]
    LaunchedEffect(selectedCategory, selectedTabBounds) {
        val bounds = selectedTabBounds ?: return@LaunchedEffect
        val targetCenterX = bounds.first + bounds.second * 0.5f
        if (!indicatorInitialized) {
            indicatorCenterX.snapTo(targetCenterX)
            indicatorInitialized = true
        } else {
            indicatorCenterX.animateTo(
                targetValue = targetCenterX,
                animationSpec = tween(durationMillis = 280, easing = SmoothTabSwitchEasing),
            )
        }
    }
    LaunchedEffect(selectedCategory, selectedTabBounds, viewportWidthPx) {
        val bounds = selectedTabBounds ?: return@LaunchedEffect
        if (viewportWidthPx > 0 && categoryScrollState.maxValue > 0) {
            val targetScroll = (bounds.first + bounds.second * 0.5f - viewportWidthPx * 0.5f)
                .roundToInt()
                .coerceIn(0, categoryScrollState.maxValue)
            categoryScrollState.animateScrollTo(
                value = targetScroll,
                animationSpec = tween(durationMillis = 280, easing = SmoothTabSwitchEasing),
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Top Category Tab Bar ("Display and Renderer", "Java Tweak", "Controls", "Appearance", "UI Components") with smooth gliding indicator
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    if (coords.size.width != viewportWidthPx) {
                        viewportWidthPx = coords.size.width
                    }
                }
                .horizontalScroll(categoryScrollState)
                .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Box {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val uiShapes = DomreiUiTheme.shapes
                    SettingsCategory.entries.forEach { category ->
                        val isSelected = selectedCategory == category
                        val tabShape = uiShapes.control
                        val tabBgState = animateColorAsState(
                            targetValue = if (isSelected) colors.surfaceCardSelected else colors.transparent,
                            animationSpec = tween(durationMillis = 240, easing = SmoothTabSwitchEasing),
                            label = "settingsCategoryBg",
                        )
                        val tabBorderState = animateColorAsState(
                            targetValue = if (isSelected) colors.borderSelectedCard else colors.transparent,
                            animationSpec = tween(durationMillis = 240, easing = SmoothTabSwitchEasing),
                            label = "settingsCategoryBorder",
                        )
                        val tabContentColor by animateColorAsState(
                            targetValue = if (isSelected) colors.accent else colors.textButton,
                            animationSpec = tween(durationMillis = 240, easing = SmoothTabSwitchEasing),
                            label = "settingsCategoryContent",
                        )

                        Box(
                            modifier = Modifier
                                .onGloballyPositioned { coords ->
                                    val bounds = coords.positionInParent().x to coords.size.width.toFloat()
                                    if (categoryTabBounds[category] != bounds) {
                                        categoryTabBounds[category] = bounds
                                    }
                                }
                                .semantics { selected = isSelected }
                                .domreiPressClickable(
                                    pressScale = 0.96f,
                                    role = Role.Tab,
                                    onClick = { selectedCategory = category },
                                )
                                .domreiSurface(
                                    shape = tabShape,
                                    backgroundColor = tabBgState,
                                    borderColor = tabBorderState,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    start = 14.dp,
                                    end = 14.dp,
                                    top = 9.dp,
                                    bottom = 11.dp,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    painter = painterResource(id = category.iconRes),
                                    contentDescription = null,
                                    tint = tabContentColor,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(category.titleRes),
                                    color = tabContentColor,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontSize = 13.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Gliding active indicator bar along the bottom edge of the selected category tab
                val indicatorHalfWidthPx = with(LocalDensity.current) { 12.dp.toPx() }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(bottom = 3.dp)
                        .graphicsLayer {
                            translationX = indicatorCenterX.value - indicatorHalfWidthPx
                            alpha = if (indicatorInitialized) 1f else 0f
                        }
                        .width(24.dp)
                        .height(3.dp)
                        .clip(DomreiUiTheme.shapes.indicator)
                        .background(colors.accent),
                )
            }
        }

        DomreiDivider()

        // Category content area kept warm across switches with smooth GPU slide & crossfade
        WarmDirectionalPageHost(
            pages = SettingsCategory.entries,
            selectedPage = selectedCategory,
            horizontal = true,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets(bottom = 21.dp))),
        ) { category, _ ->
            when (category) {
                SettingsCategory.JAVA_SETTINGS -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DisplaySettingsCard(displayState, showJavaRenderer = true)
                        JavaTweakSettingsContent(
                            autoSelectRuntime = javaState.autoSelectRuntime,
                            onAutoSelectRuntimeChange = javaState.onAutoSelectRuntimeChange,
                            selectedJavaRuntime = javaState.selectedJavaRuntime,
                            onSelectedJavaRuntimeChange = javaState.onSelectedJavaRuntimeChange,
                            memoryBounds = javaState.memoryBounds,
                            allocatedMemoryMb = javaState.allocatedMemoryMb,
                            onAllocatedMemoryChange = javaState.onAllocatedMemoryChange,
                            customJvmArgs = javaState.customJvmArgs,
                            onCustomJvmArgsChange = javaState.onCustomJvmArgsChange,
                            onResetCustomJvmArgs = javaState.onResetCustomJvmArgs,
                            installedRuntimes = javaState.installedRuntimes,
                            downloadingRuntime = javaState.downloadingRuntime,
                            runtimeDownloadProgress = javaState.runtimeDownloadProgress,
                            runtimeDownloadStage = javaState.runtimeDownloadStage,
                            runtimeErrorByVersion = javaState.runtimeErrorByVersion,
                            onDownloadRuntime = javaState.onDownloadRuntime,
                            onReinstallRuntime = javaState.onReinstallRuntime,
                            onCancelRuntimeDownload = javaState.onCancelRuntimeDownload,
                            onRequestDeleteRuntime = javaState.onRequestDeleteRuntime,
                            isImportingRuntime = javaState.isImportingRuntime,
                            runtimeImportError = javaState.runtimeImportError,
                            onImportRuntimeClick = javaState.onImportRuntimeClick,
                        )
                    }
                }
                SettingsCategory.HORIZON_SETTINGS -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DisplaySettingsCard(horizonDisplayState, showJavaRenderer = false, minResolutionScale = 50, showVulkanDriver = false)
                    }
                }
                SettingsCategory.CONTROLS -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ControlsSettingsContent(controlsState = controlsState)
                }
                SettingsCategory.APPEARANCE -> {
                    val accentColor = appearanceState.accentColor
                    val backgroundImportError = appearanceState.backgroundImportError
                    val backgrounds = appearanceState.backgrounds
                    val selectedBackground = remember(backgrounds, appearanceState.selectedBackgroundId) {
                        backgrounds.firstOrNull { it.id == appearanceState.selectedBackgroundId }
                            ?: backgrounds.firstOrNull()
                    }
                    var isBackgroundDropdownOpen by remember { mutableStateOf(false) }
                    LaunchedEffect(backgroundImportError) {
                        if (!backgroundImportError.isNullOrBlank()) {
                            isBackgroundDropdownOpen = true
                        }
                    }

                    val accentHex = remember(accentColor) { formatColorHex(accentColor) }
                    val isDefaultAccent = remember(accentColor) {
                        accentHex == formatColorHex(LauncherColorTokens.DefaultAccent)
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Appearance Card: Background dropdown + Accent Color separated by a divider line
                        DomreiCard(modifier = Modifier.fillMaxWidth()) {
                            DomreiDropdownCard(
                                selectedValue = selectedBackground?.name
                                    ?: stringResource(R.string.settings_bg_default_name),
                                expanded = isBackgroundDropdownOpen,
                                onExpandedChange = { isBackgroundDropdownOpen = it },
                                label = stringResource(R.string.settings_bg_title),
                                selectedPrefix = stringResource(R.string.settings_bg_current_prefix),
                                hasOptions = backgrounds.isNotEmpty(),
                                framed = false,
                                headerAction = {
                                    DomreiButton(
                                        text = stringResource(
                                            if (appearanceState.isImportingBackground) {
                                                R.string.action_importing
                                            } else {
                                                R.string.action_import
                                            },
                                        ),
                                        variant = DomreiButtonVariant.SECONDARY,
                                        enabled = !appearanceState.isImportingBackground,
                                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                                        fontSize = 11.sp,
                                        contentSpacing = 5.dp,
                                        leadingContent = {
                                            if (appearanceState.isImportingBackground) {
                                                CircularProgressIndicator(
                                                    color = colors.accent,
                                                    strokeWidth = 1.8.dp,
                                                    modifier = Modifier.size(12.dp),
                                                )
                                            } else {
                                                DomreiActionButtonIcon(
                                                    iconRes = R.drawable.ic_import,
                                                    contentDescription = stringResource(R.string.action_import),
                                                    size = 13.dp,
                                                )
                                            }
                                        },
                                        onClick = appearanceState.onImportBackgroundClick,
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (!backgroundImportError.isNullOrBlank()) {
                                    Text(
                                        text = backgroundImportError,
                                        color = colors.errorText,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                                    )
                                }
                                backgrounds.forEach { bgItem ->
                                    val isSelected = bgItem.id == selectedBackground?.id
                                    DomreiDropdownOption(
                                        selected = isSelected,
                                        onClick = {
                                            appearanceState.onSelectBackground(bgItem)
                                            isBackgroundDropdownOpen = false
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            BackgroundPreviewThumbnail(
                                                item = bgItem,
                                                isSelected = isSelected,
                                            )
                                            Text(
                                                text = bgItem.name,
                                                color = if (isSelected) colors.accent else colors.textPrimary,
                                                style = MaterialTheme.typography.bodyLarge.copy(
                                                    fontSize = 13.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                ),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (!bgItem.isBuiltIn) {
                                                DomreiButton(
                                                    text = stringResource(R.string.action_remove),
                                                    variant = DomreiButtonVariant.DANGER,
                                                    enabled = !appearanceState.isImportingBackground,
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                                    fontSize = 11.sp,
                                                    contentSpacing = 5.dp,
                                                    leadingContent = {
                                                        DomreiActionButtonIcon(
                                                            iconRes = R.drawable.ic_remove,
                                                            size = 13.dp,
                                                        )
                                                    },
                                                    onClick = {
                                                        appearanceState.onRequestRemoveBackground(bgItem)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Divider line between the Background and Accent Color sections
                            DomreiDivider()

                            // Accent Color section -> [{current color}            {reset}]
                            Text(
                                text = stringResource(R.string.settings_accent_title),
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )

                            AppearanceSelectorResetRow(
                                label = accentHex,
                                resetEnabled = !isDefaultAccent,
                                onSelectClick = appearanceState.onOpenAccentColorPicker,
                                onResetClick = {
                                    appearanceState.onAccentColorChange(LauncherColorTokens.DefaultAccent)
                                },
                                leadingSwatch = {
                                    val swatchShape = DomreiUiTheme.shapes.badge
                                    Box(
                                        modifier = Modifier
                                            .width(28.dp)
                                            .height(18.dp)
                                            .clip(swatchShape)
                                            .background(accentColor)
                                            .border(1.dp, colors.borderModal, swatchShape),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlsSettingsContent(
    controlsState: ControlsSettingsState,
) {
    val colors = LauncherTheme.colors
    val uiShapes = DomreiUiTheme.shapes
    var isLayoutDropdownOpen by remember { mutableStateOf(false) }
    var openOptionsLayoutId by remember { mutableStateOf<String?>(null) }

    val selectedLayout = remember(controlsState.layouts, controlsState.selectedLayoutId) {
        controlsState.layouts.firstOrNull { it.id == controlsState.selectedLayoutId }
            ?: controlsState.layouts.firstOrNull()
    }

    LaunchedEffect(controlsState.layouts) {
        if (openOptionsLayoutId != null && controlsState.layouts.none { it.id == openOptionsLayoutId }) {
            openOptionsLayoutId = null
        }
    }
    LaunchedEffect(controlsState.layoutImportError) {
        if (!controlsState.layoutImportError.isNullOrBlank()) {
            isLayoutDropdownOpen = true
        }
    }

    DomreiCard(modifier = Modifier.fillMaxWidth()) {
        DomreiDropdownCard(
            selectedValue = selectedLayout?.name ?: stringResource(R.string.settings_controls_none),
            expanded = isLayoutDropdownOpen,
            onExpandedChange = { expanded ->
                if (!expanded) {
                    openOptionsLayoutId = null
                }
                isLayoutDropdownOpen = expanded
            },
            label = stringResource(R.string.settings_controls_layout_title),
            selectedPrefix = stringResource(R.string.settings_controls_current_prefix),
            hasOptions = true,
            framed = false,
            headerAction = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DomreiButton(
                    text = stringResource(
                        if (controlsState.isImportingLayout) R.string.action_importing else R.string.action_import,
                    ),
                    variant = DomreiButtonVariant.SECONDARY,
                    enabled = !controlsState.isImportingLayout,
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                    fontSize = 11.sp,
                    contentSpacing = 5.dp,
                    leadingContent = {
                        if (controlsState.isImportingLayout) {
                            CircularProgressIndicator(
                                color = colors.accent,
                                strokeWidth = 1.8.dp,
                                modifier = Modifier.size(12.dp),
                            )
                        } else {
                            DomreiActionButtonIcon(
                                iconRes = R.drawable.ic_import,
                                contentDescription = stringResource(R.string.action_import),
                                size = 13.dp,
                            )
                        }
                    },
                    onClick = {
                        openOptionsLayoutId = null
                        controlsState.onImportLayoutClick()
                    },
                )
                DomreiButton(
                    text = stringResource(R.string.action_new),
                    variant = DomreiButtonVariant.SECONDARY,
                    enabled = !controlsState.isImportingLayout,
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                    fontSize = 11.sp,
                    contentSpacing = 5.dp,
                    leadingContent = {
                        DomreiActionButtonIcon(
                            iconRes = R.drawable.ic_add,
                            contentDescription = stringResource(R.string.action_new),
                            size = 13.dp,
                        )
                    },
                    onClick = {
                        openOptionsLayoutId = null
                        controlsState.onNewLayoutClick()
                    },
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (!controlsState.layoutImportError.isNullOrBlank()) {
            Text(
                text = controlsState.layoutImportError,
                color = colors.errorText,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
        if (controlsState.layouts.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_controls_empty_hint),
                color = colors.textSubtle,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            )
        } else {
            controlsState.layouts.forEach { layout ->
                val isSelected = layout.id == selectedLayout?.id
                val isMenuOpen = openOptionsLayoutId == layout.id
                val moreBtnBg by animateColorAsState(
                    targetValue = if (isMenuOpen) colors.surfaceCardSelected else colors.transparent,
                    animationSpec = tween(durationMillis = 180),
                    label = "controlLayoutMoreBtnBg",
                )
                val moreBtnRotation by animateFloatAsState(
                    targetValue = if (isMenuOpen) 90f else 0f,
                    animationSpec = spring(
                        dampingRatio = 0.72f,
                        stiffness = 420f,
                    ),
                    label = "controlLayoutMoreBtnRotation",
                )
                var rowPosInRoot by remember(layout.id) { mutableStateOf<Offset?>(null) }
                var rowSizePx by remember(layout.id) { mutableStateOf<IntSize?>(null) }
                var editButtonPosInRoot by remember(layout.id) { mutableStateOf<Offset?>(null) }
                var editButtonSizePx by remember(layout.id) { mutableStateOf<IntSize?>(null) }

                DomreiDropdownOption(
                    selected = isSelected,
                    onClick = {
                        openOptionsLayoutId = null
                        controlsState.onSelectLayout(layout)
                        isLayoutDropdownOpen = false
                    },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                if (coords.isAttached) {
                                    rowPosInRoot = coords.positionInRoot()
                                    rowSizePx = coords.size
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = layout.name,
                                    color = if (isSelected) colors.accent else colors.textPrimary,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = 13.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AnimatedVisibility(
                                visible = isMenuOpen,
                                enter = fadeIn(
                                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                ) + expandHorizontally(
                                    animationSpec = spring(
                                        dampingRatio = 0.82f,
                                        stiffness = 440f,
                                    ),
                                    expandFrom = Alignment.End,
                                ),
                                exit = fadeOut(
                                    animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
                                ) + shrinkHorizontally(
                                    animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
                                    shrinkTowards = Alignment.End,
                                ),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    DomreiButton(
                                        text = stringResource(R.string.action_edit),
                                        variant = DomreiButtonVariant.SECONDARY,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        contentSpacing = 5.dp,
                                        leadingContent = {
                                            DomreiActionButtonIcon(iconRes = R.drawable.ic_edit, size = 13.dp)
                                        },
                                        modifier = Modifier.onGloballyPositioned { coords ->
                                            if (coords.isAttached) {
                                                editButtonPosInRoot = coords.positionInRoot()
                                                editButtonSizePx = coords.size
                                            }
                                        },
                                        onClick = {
                                            val anchorPos = editButtonPosInRoot ?: rowPosInRoot
                                            val anchorSize = editButtonSizePx ?: rowSizePx
                                            controlsState.onEditLayout(layout, anchorPos, anchorSize)
                                        },
                                    )
                                    DomreiButton(
                                        text = stringResource(R.string.action_rename),
                                        variant = DomreiButtonVariant.SECONDARY,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        contentSpacing = 5.dp,
                                        leadingContent = {
                                            DomreiActionButtonIcon(iconRes = R.drawable.ic_rename, size = 13.dp)
                                        },
                                        onClick = {
                                            controlsState.onRequestRenameLayout(layout)
                                        },
                                    )
                                    DomreiButton(
                                        text = stringResource(R.string.action_remove),
                                        variant = DomreiButtonVariant.DANGER,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        contentSpacing = 5.dp,
                                        leadingContent = {
                                            DomreiActionButtonIcon(iconRes = R.drawable.ic_remove, size = 13.dp)
                                        },
                                        onClick = {
                                            controlsState.onRequestRemoveLayout(layout)
                                        },
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .domreiPressClickable(
                                        pressScale = 0.90f,
                                        role = Role.Button,
                                        onClick = {
                                            openOptionsLayoutId = if (isMenuOpen) null else layout.id
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(uiShapes.control)
                                        .background(moreBtnBg),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_more_horiz),
                                        contentDescription = stringResource(R.string.action_more_options),
                                        tint = colors.textSecondary,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .graphicsLayer { rotationZ = moreBtnRotation },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun BackgroundPreviewThumbnail(
    item: BackgroundItem,
    isSelected: Boolean,
) {
    val uiColors = DomreiUiTheme.colors
    val thumbShape = DomreiUiTheme.shapes.badge
    val borderColor = if (isSelected) uiColors.accentBorderStrong else uiColors.borderControl
    var previewBitmap by remember(item.id, item.filePath) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(item.id, item.filePath, item.source) {
        val filePath = item.filePath
        if (item.isBuiltIn || filePath.isNullOrBlank()) {
            previewBitmap = null
            return@LaunchedEffect
        }
        previewBitmap = withContext(Dispatchers.IO) {
            decodeBackgroundThumbnailBitmap(filePath = filePath, source = item.source)
        }
    }

    Box(
        modifier = Modifier
            .width(46.dp)
            .height(28.dp)
            .clip(thumbShape)
            .background(Color(0xFF0A1120))
            .border(1.dp, borderColor, thumbShape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            item.source is BackgroundSource.MinecraftSunset -> {
                MinecraftSunsetBackground(
                    source = BackgroundSource.MinecraftSunset(
                        animationSpeed = 0f,
                        showStars = true,
                        showClouds = true,
                    ),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            previewBitmap != null -> {
                Image(
                    bitmap = previewBitmap!!,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Low,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> {
                DomreiActionButtonIcon(
                    iconRes = R.drawable.ic_media,
                    contentDescription = item.name,
                    size = 15.dp,
                )
            }
        }
    }
}

private fun decodeBackgroundThumbnailBitmap(
    filePath: String,
    source: BackgroundSource,
): ImageBitmap? = runCatching {
    val file = File(filePath)
    if (!file.isFile) return null
    when (source) {
        is BackgroundSource.Video -> {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        160,
                        100,
                    )
                } else {
                    retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                frame?.asImageBitmap()
            } finally {
                runCatching { retriever.release() }
            }
        }
        is BackgroundSource.Image,
        is BackgroundSource.Gif -> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 160 || bounds.outHeight / sample > 160) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
        }
        is BackgroundSource.MinecraftSunset,
        is BackgroundSource.SolidColor -> null
    }
}.getOrNull()

@Composable
internal fun AppearanceSelectorResetRow(
    label: String,
    resetEnabled: Boolean,
    onSelectClick: () -> Unit,
    onResetClick: () -> Unit,
    selectorEnabled: Boolean = true,
    leadingSwatch: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DomreiButton(
            text = label,
            variant = DomreiButtonVariant.SECONDARY,
            enabled = selectorEnabled,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
            leadingContent = leadingSwatch,
            onClick = onSelectClick,
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = 12.dp),
        )

        DomreiButton(
            text = stringResource(R.string.action_reset),
            variant = DomreiButtonVariant.SECONDARY,
            enabled = resetEnabled,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            leadingContent = {
                DomreiActionButtonIcon(iconRes = R.drawable.ic_reset, size = 14.dp)
            },
            onClick = onResetClick,
        )
    }
}

@Composable
private fun DisplaySettingsCard(
    displayState: DisplayRendererSettingsState,
    showJavaRenderer: Boolean,
    minResolutionScale: Int = 25,
    showVulkanDriver: Boolean = true,
) {
    DisplayAndRendererSettingsContent(
        showJavaRenderer = showJavaRenderer,
        minResolutionScale = minResolutionScale,
        showVulkanDriver = showVulkanDriver,
            selectedRendererDescriptor = displayState.selectedRendererDescriptor,
            availableRenderers = displayState.availableRenderers,
            onRendererSelect = displayState.onRendererSelect,
            rendererConfigSpec = displayState.rendererConfigSpec,
            rendererConfigState = displayState.rendererConfigState,
            rendererConfigSummary = displayState.rendererConfigSummary,
            onRendererConfigStateChange = displayState.onRendererConfigStateChange,
            onResetRendererConfig = displayState.onResetRendererConfig,
            isImportingRendererPlugin = displayState.isImportingRendererPlugin,
            rendererPluginImportError = displayState.rendererPluginImportError,
            onImportRendererPluginClick = displayState.onImportRendererPluginClick,
            onRequestDeletePlugin = displayState.onRequestDeletePlugin,
            resolutionScale = displayState.resolutionScale,
            onResolutionScaleChange = displayState.onResolutionScaleChange,
            ignoreNotch = displayState.ignoreNotch,
            onIgnoreNotchChange = displayState.onIgnoreNotchChange,
            useAngle = displayState.useAngle,
            onUseAngleChange = displayState.onUseAngleChange,
            surfaceVsync = displayState.surfaceVsync,
            onSurfaceVsyncChange = displayState.onSurfaceVsyncChange,
            useSurfaceViewRendering = displayState.useSurfaceViewRendering,
            onUseSurfaceViewRenderingChange = displayState.onUseSurfaceViewRenderingChange,
            sustainedPerformanceMode = displayState.sustainedPerformanceMode,
            onSustainedPerformanceModeChange = displayState.onSustainedPerformanceModeChange,
            useSystemVulkanDriver = displayState.useSystemVulkanDriver,
            onUseSystemVulkanDriverChange = displayState.onUseSystemVulkanDriverChange,
            selectedVulkanDriverDescriptor = displayState.selectedVulkanDriverDescriptor,
            availableVulkanDrivers = displayState.availableVulkanDrivers,
            onVulkanDriverSelect = displayState.onVulkanDriverSelect,
            isImportingVulkanDriver = displayState.isImportingVulkanDriver,
            vulkanDriverImportError = displayState.vulkanDriverImportError,
            onImportVulkanDriverClick = displayState.onImportVulkanDriverClick,
            onRequestDeleteVulkanDriver = displayState.onRequestDeleteVulkanDriver,
        )
}

@Composable
internal fun DisplayAndRendererSettingsContent(
    selectedRendererDescriptor: RendererDescriptor,
    availableRenderers: List<RendererDescriptor>,
    onRendererSelect: (RendererDescriptor) -> Unit,
    rendererConfigSpec: RendererConfigSpec,
    rendererConfigState: RendererConfigState,
    rendererConfigSummary: String,
    onRendererConfigStateChange: (RendererConfigState) -> Unit,
    onResetRendererConfig: () -> Unit,
    isImportingRendererPlugin: Boolean = false,
    rendererPluginImportError: String? = null,
    onImportRendererPluginClick: () -> Unit = {},
    onRequestDeletePlugin: (RendererPlugin) -> Unit = {},
    resolutionScale: Int,
    onResolutionScaleChange: (Int) -> Unit,
    ignoreNotch: Boolean = false,
    onIgnoreNotchChange: (Boolean) -> Unit = {},
    useAngle: Boolean = false,
    onUseAngleChange: (Boolean) -> Unit = {},
    surfaceVsync: Boolean = false,
    onSurfaceVsyncChange: (Boolean) -> Unit = {},
    useSurfaceViewRendering: Boolean = true,
    onUseSurfaceViewRenderingChange: (Boolean) -> Unit = {},
    sustainedPerformanceMode: Boolean = false,
    onSustainedPerformanceModeChange: (Boolean) -> Unit = {},
    useSystemVulkanDriver: Boolean = false,
    onUseSystemVulkanDriverChange: (Boolean) -> Unit = {},
    selectedVulkanDriverDescriptor: VulkanDriverDescriptor = VulkanDriverDescriptor.defaultOption(),
    availableVulkanDrivers: List<VulkanDriverDescriptor> = listOf(VulkanDriverDescriptor.defaultOption()),
    onVulkanDriverSelect: (VulkanDriverDescriptor) -> Unit = {},
    isImportingVulkanDriver: Boolean = false,
    vulkanDriverImportError: String? = null,
    onImportVulkanDriverClick: () -> Unit = {},
    onRequestDeleteVulkanDriver: (VulkanDriverInfo) -> Unit = {},
    showJavaRenderer: Boolean = true,
    minResolutionScale: Int = 25,
    showVulkanDriver: Boolean = true,
) {
    val colors = LauncherTheme.colors
    var isRendererDropdownOpen by remember { mutableStateOf(false) }
    var isConfigDropdownOpen by remember { mutableStateOf(false) }
    var isVulkanDriverDropdownOpen by remember { mutableStateOf(false) }
    LaunchedEffect(useSystemVulkanDriver) {
        if (useSystemVulkanDriver) {
            isVulkanDriverDropdownOpen = false
        }
    }

    DomreiCard(modifier = Modifier.fillMaxWidth()) {
        if (showJavaRenderer) {
            // 1. MojoLauncher Renderer Selector + External Plugins
            DomreiDropdownCard(
                selectedValue = selectedRendererDescriptor.displayName,
                expanded = isRendererDropdownOpen,
                onExpandedChange = { isRendererDropdownOpen = it },
                label = stringResource(R.string.settings_renderer_title),
                selectedPrefix = stringResource(R.string.settings_current_renderer_prefix),
                hasOptions = availableRenderers.isNotEmpty(),
                framed = false,
                headerAction = {
                    DomreiButton(
                        text = stringResource(
                            if (isImportingRendererPlugin) R.string.action_importing else R.string.action_import,
                        ),
                        variant = DomreiButtonVariant.SECONDARY,
                        enabled = !isImportingRendererPlugin,
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                        fontSize = 11.sp,
                        contentSpacing = 5.dp,
                        leadingContent = {
                            if (isImportingRendererPlugin) {
                                CircularProgressIndicator(
                                    color = colors.accent,
                                    strokeWidth = 1.8.dp,
                                    modifier = Modifier.size(12.dp),
                                )
                            } else {
                                DomreiActionButtonIcon(
                                    iconRes = R.drawable.ic_import,
                                    contentDescription = stringResource(R.string.action_import),
                                    size = 13.dp,
                                )
                            }
                        },
                        onClick = onImportRendererPluginClick,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (!rendererPluginImportError.isNullOrBlank()) {
                    Text(
                        text = rendererPluginImportError,
                        color = colors.errorText,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
                availableRenderers.forEach { descriptor ->
                    val isSelected = descriptor.id == selectedRendererDescriptor.id
                    val pluginInfo = descriptor.pluginInfo
                    DomreiDropdownOption(
                        selected = isSelected,
                        onClick = {
                            onRendererSelect(descriptor)
                            isRendererDropdownOpen = false
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = descriptor.displayName,
                                        color = if (isSelected) colors.accent else colors.textPrimary,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 13.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (descriptor.isPlugin) {
                                        InlineTagLabel(
                                            text = stringResource(R.string.settings_plugin_badge),
                                            color = colors.accent,
                                        )
                                    }
                                }
                                Text(
                                    text = descriptor.subtitle,
                                    color = colors.textSubtle,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (pluginInfo != null && !pluginInfo.isInstalledApp) {
                                DomreiIconButton(
                                    variant = DomreiButtonVariant.DANGER,
                                    size = 30.dp,
                                    onClick = { onRequestDeletePlugin(pluginInfo) },
                                ) {
                                    DomreiActionButtonIcon(
                                        iconRes = R.drawable.ic_remove,
                                        contentDescription = stringResource(R.string.action_remove),
                                        size = 14.dp,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Renderer Configuration (for Configurable Plugins)
            AnimatedVisibility(
                visible = rendererConfigSpec.isNotEmpty,
                enter = fadeIn(tween(durationMillis = 180)) + expandVertically(tween(durationMillis = 220, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(durationMillis = 140)) + shrinkVertically(tween(durationMillis = 180, easing = FastOutSlowInEasing)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    DomreiDivider()
                    DomreiDropdownCard(
                        selectedValue = rendererConfigSummary,
                        expanded = isConfigDropdownOpen,
                        onExpandedChange = { isConfigDropdownOpen = it },
                        label = stringResource(R.string.settings_renderer_config_title),
                        framed = false,
                        headerAction = {
                            DomreiButton(
                                text = stringResource(R.string.action_reset),
                                variant = DomreiButtonVariant.SECONDARY,
                                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                                fontSize = 11.sp,
                                contentSpacing = 5.dp,
                                leadingContent = {
                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_reset, size = 13.dp)
                                },
                                onClick = onResetRendererConfig,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rendererConfigSpec.selectables.forEach { selectable ->
                                var isSelectableOpen by remember(selectable.key) { mutableStateOf(false) }
                                val currentValue = rendererConfigState.selectedValues[selectable.key]
                                    ?: selectable.defaultValue
                                val isChecked = if (selectable.checkBeforeUsage) {
                                    rendererConfigState.selectedEnabled[selectable.key] ?: selectable.defaultChecked
                                } else {
                                    true
                                }
                                val displayOptionLabel = selectable.optionLabels[currentValue] ?: currentValue

                                DomreiDropdownCard(
                                    selectedValue = displayOptionLabel,
                                    expanded = isSelectableOpen,
                                    onExpandedChange = { isSelectableOpen = it },
                                    label = selectable.title,
                                    enabled = isChecked,
                                    headerAction = if (selectable.checkBeforeUsage) {
                                        {
                                            DomreiSwitch(
                                                checked = isChecked,
                                                onCheckedChange = { checked ->
                                                    onRendererConfigStateChange(
                                                        rendererConfigState.copy(
                                                            selectedEnabled = rendererConfigState.selectedEnabled +
                                                                (selectable.key to checked),
                                                        ),
                                                    )
                                                },
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (!selectable.description.isNullOrBlank()) {
                                        Text(
                                            text = selectable.description.orEmpty(),
                                            color = colors.textSubtle,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                        )
                                    }
                                    selectable.options.forEach { option ->
                                        val isOptionSelected = option == currentValue
                                        DomreiDropdownOption(
                                            selected = isOptionSelected,
                                            onClick = {
                                                onRendererConfigStateChange(
                                                    rendererConfigState.copy(
                                                        selectedValues = rendererConfigState.selectedValues +
                                                            (selectable.key to option),
                                                    ),
                                                )
                                                isSelectableOpen = false
                                            },
                                        ) {
                                            Text(
                                                text = selectable.optionLabels[option] ?: option,
                                                color = if (isOptionSelected) colors.accent else colors.textPrimary,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isOptionSelected) FontWeight.Bold else FontWeight.Normal,
                                                ),
                                            )
                                        }
                                    }
                                }
                            }

                            rendererConfigSpec.toggleables.forEach { toggleable ->
                                val checked = rendererConfigState.toggledKeys[toggleable.key]
                                    ?: toggleable.defaultEnabled
                                DomreiSwitchRow(
                                    title = toggleable.title,
                                    subtitle = toggleable.description,
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        onRendererConfigStateChange(
                                            rendererConfigState.copy(
                                                toggledKeys = rendererConfigState.toggledKeys +
                                                    (toggleable.key to isChecked),
                                            ),
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            rendererConfigSpec.customizables.forEach { custom ->
                                val currentText = rendererConfigState.customValues[custom.key]
                                    ?: custom.defaultValue
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    DomreiTextField(
                                        value = currentText,
                                        onValueChange = { next ->
                                            val filtered = if (custom.isNumber) {
                                                next.filter { it.isDigit() || it == '-' }
                                            } else {
                                                next
                                            }
                                            onRendererConfigStateChange(
                                                rendererConfigState.copy(
                                                    customValues = rendererConfigState.customValues +
                                                        (custom.key to filtered),
                                                ),
                                            )
                                        },
                                        label = custom.title,
                                        placeholder = custom.defaultValue,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (!custom.description.isNullOrBlank()) {
                                        Text(
                                            text = custom.description.orEmpty(),
                                            color = colors.textSubtle,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            DomreiDivider()
        }

        // 3. Resolution Scaler
        val shownResolutionScale = resolutionScale.coerceIn(minResolutionScale, 200)
        DomreiLabeledSlider(
            title = stringResource(R.string.settings_res_scale_title),
            subtitle = stringResource(R.string.settings_res_scale_description),
            valueLabel = "$shownResolutionScale%",
            value = shownResolutionScale.toFloat(),
            onValueChange = {
                onResolutionScaleChange(it.roundToInt().coerceIn(minResolutionScale, 200))
            },
            valueRange = minResolutionScale.toFloat()..200f,
            modifier = Modifier.fillMaxWidth(),
        )

        DomreiDivider()

        // 4. Ignore Notch
        DomreiSwitchRow(
            title = stringResource(R.string.settings_ignore_notch_title),
            subtitle = stringResource(R.string.settings_ignore_notch_description),
            checked = ignoreNotch,
            onCheckedChange = onIgnoreNotchChange,
            framed = false,
            modifier = Modifier.fillMaxWidth(),
        )

        DomreiDivider()

        // 5. Use System Vulkan Driver & Vulkan Driver selector
        if (showVulkanDriver) {
        DomreiSwitchRow(
            title = stringResource(R.string.settings_system_vulkan_title),
            subtitle = stringResource(R.string.settings_system_vulkan_description),
            checked = useSystemVulkanDriver,
            onCheckedChange = onUseSystemVulkanDriverChange,
            framed = false,
            modifier = Modifier.fillMaxWidth(),
        )

        AnimatedVisibility(
            visible = !useSystemVulkanDriver,
            enter = fadeIn(tween(durationMillis = 180)) + expandVertically(tween(durationMillis = 220, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(durationMillis = 140)) + shrinkVertically(tween(durationMillis = 180, easing = FastOutSlowInEasing)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DomreiDivider()
                DomreiDropdownCard(
                    selectedValue = selectedVulkanDriverDescriptor.displayName,
                    expanded = isVulkanDriverDropdownOpen,
                    onExpandedChange = { isVulkanDriverDropdownOpen = it },
                    label = stringResource(R.string.settings_vulkan_driver_title),
                    selectedPrefix = stringResource(R.string.settings_current_vulkan_driver_prefix),
                    hasOptions = availableVulkanDrivers.isNotEmpty(),
                    framed = false,
                    headerAction = {
                        DomreiButton(
                            text = stringResource(
                                if (isImportingVulkanDriver) R.string.action_importing else R.string.action_import,
                            ),
                            variant = DomreiButtonVariant.SECONDARY,
                            enabled = !isImportingVulkanDriver,
                            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                            fontSize = 11.sp,
                            contentSpacing = 5.dp,
                            leadingContent = {
                                if (isImportingVulkanDriver) {
                                    CircularProgressIndicator(
                                        color = colors.accent,
                                        strokeWidth = 1.8.dp,
                                        modifier = Modifier.size(12.dp),
                                    )
                                } else {
                                    DomreiActionButtonIcon(
                                        iconRes = R.drawable.ic_import,
                                        contentDescription = stringResource(R.string.action_import),
                                        size = 13.dp,
                                    )
                                }
                            },
                            onClick = onImportVulkanDriverClick,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (!vulkanDriverImportError.isNullOrBlank()) {
                        Text(
                            text = vulkanDriverImportError,
                            color = colors.errorText,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                    availableVulkanDrivers.forEach { driver ->
                        val isSelected = driver.id == selectedVulkanDriverDescriptor.id
                        val driverInfo = driver.driverInfo
                        DomreiDropdownOption(
                            selected = isSelected,
                            onClick = {
                                onVulkanDriverSelect(driver)
                                isVulkanDriverDropdownOpen = false
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = driver.displayName,
                                            color = if (isSelected) colors.accent else colors.textPrimary,
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontSize = 13.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (!driver.isDefault) {
                                            InlineTagLabel(
                                                text = stringResource(R.string.settings_vulkan_driver_badge),
                                                color = colors.accent,
                                            )
                                        }
                                    }
                                    Text(
                                        text = driver.subtitle,
                                        color = colors.textSubtle,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (driverInfo != null) {
                                    DomreiIconButton(
                                        variant = DomreiButtonVariant.DANGER,
                                        size = 30.dp,
                                        onClick = { onRequestDeleteVulkanDriver(driverInfo) },
                                    ) {
                                        DomreiActionButtonIcon(
                                            iconRes = R.drawable.ic_remove,
                                            contentDescription = stringResource(R.string.action_remove),
                                            size = 14.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }

        DomreiDivider()

        // 7. Enable Sustained Performance Mode
        DomreiSwitchRow(
            title = stringResource(R.string.settings_sustained_perf_title),
            subtitle = stringResource(R.string.settings_sustained_perf_description),
            checked = sustainedPerformanceMode,
            onCheckedChange = onSustainedPerformanceModeChange,
            framed = false,
            modifier = Modifier.fillMaxWidth(),
        )

        if (showJavaRenderer) {
            DomreiDivider()

            // 8. Use Alternate Surface Rendering (SurfaceView vs TextureView)
            DomreiSwitchRow(
                title = stringResource(R.string.settings_surface_view_title),
                subtitle = stringResource(R.string.settings_surface_view_description),
                checked = useSurfaceViewRendering,
                onCheckedChange = onUseSurfaceViewRenderingChange,
                framed = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 9. Force Enable VSync (the Java surface, or Horizon's present mode)
        AnimatedVisibility(
            visible = !showJavaRenderer || useSurfaceViewRendering,
            enter = fadeIn(tween(durationMillis = 180)) + expandVertically(tween(durationMillis = 220, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(durationMillis = 140)) + shrinkVertically(tween(durationMillis = 180, easing = FastOutSlowInEasing)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DomreiDivider()
                DomreiSwitchRow(
                    title = stringResource(R.string.settings_surface_vsync_title),
                    subtitle = stringResource(R.string.settings_surface_vsync_description),
                    checked = surfaceVsync,
                    onCheckedChange = onSurfaceVsyncChange,
                    framed = false,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (showJavaRenderer) {
            DomreiDivider()

            // 10. Use ANGLE (GLES wrapper backend override)
            DomreiSwitchRow(
                title = stringResource(R.string.settings_use_angle_title),
                subtitle = stringResource(R.string.settings_use_angle_description),
                checked = useAngle,
                onCheckedChange = onUseAngleChange,
                framed = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun JavaTweakSettingsContent(
    autoSelectRuntime: Boolean,
    onAutoSelectRuntimeChange: (Boolean) -> Unit,
    selectedJavaRuntime: JavaRuntimeVersion,
    onSelectedJavaRuntimeChange: (JavaRuntimeVersion) -> Unit,
    memoryBounds: MemoryAllocationBounds,
    allocatedMemoryMb: Int,
    onAllocatedMemoryChange: (Int) -> Unit,
    customJvmArgs: String,
    onCustomJvmArgsChange: (String) -> Unit,
    onResetCustomJvmArgs: () -> Unit,
    installedRuntimes: Map<JavaRuntimeVersion, InstalledJavaRuntime?>,
    downloadingRuntime: JavaRuntimeVersion?,
    runtimeDownloadProgress: Float?,
    runtimeDownloadStage: String?,
    runtimeErrorByVersion: Map<JavaRuntimeVersion, String>,
    onDownloadRuntime: (JavaRuntimeVersion) -> Unit,
    onReinstallRuntime: (JavaRuntimeVersion) -> Unit,
    onCancelRuntimeDownload: () -> Unit,
    onRequestDeleteRuntime: (JavaRuntimeVersion) -> Unit,
    isImportingRuntime: Boolean,
    runtimeImportError: String?,
    onImportRuntimeClick: () -> Unit,
) {
    val colors = LauncherTheme.colors
    val uiShapes = DomreiUiTheme.shapes
    var isRuntimeDropdownOpen by remember { mutableStateOf(false) }
    var openOptionsRuntime by remember { mutableStateOf<JavaRuntimeVersion?>(null) }

    LaunchedEffect(isRuntimeDropdownOpen) {
        if (!isRuntimeDropdownOpen) {
            openOptionsRuntime = null
        }
    }

    val currentValueText = if (autoSelectRuntime) {
        stringResource(R.string.settings_runtime_auto_label)
    } else {
        selectedJavaRuntime.displayName
    }
    val isAnyDownloading = downloadingRuntime != null
    val isBusy = isAnyDownloading || isImportingRuntime

    DomreiCard(modifier = Modifier.fillMaxWidth()) {
        // 1. Runtime Manager Dropdown (with compact Import button inside top-right)
        DomreiDropdownCard(
            selectedValue = currentValueText,
            expanded = isRuntimeDropdownOpen,
            onExpandedChange = { isRuntimeDropdownOpen = it },
            label = stringResource(R.string.settings_java_runtime_manager_title),
            selectedPrefix = stringResource(R.string.settings_current_runtime_prefix),
            framed = false,
            headerAction = {
            DomreiButton(
                text = stringResource(
                    if (isImportingRuntime) R.string.action_importing else R.string.action_import,
                ),
                variant = DomreiButtonVariant.SECONDARY,
                enabled = !isBusy,
                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                fontSize = 11.sp,
                contentSpacing = 5.dp,
                leadingContent = {
                    if (isImportingRuntime) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            strokeWidth = 1.8.dp,
                            modifier = Modifier.size(12.dp),
                        )
                    } else {
                        DomreiActionButtonIcon(
                            iconRes = R.drawable.ic_import,
                            contentDescription = stringResource(R.string.action_import),
                            size = 13.dp,
                        )
                    }
                },
                onClick = onImportRuntimeClick,
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        JavaRuntimeVersion.entries.forEach { runtime ->
            val installedInfo = installedRuntimes[runtime]
            val isInstalled = installedInfo != null
            val isActive = !autoSelectRuntime && selectedJavaRuntime == runtime
            val isDownloadingThis = downloadingRuntime == runtime
            val isMenuOpen = openOptionsRuntime == runtime
            val runtimeError = runtimeErrorByVersion[runtime]
            val moreBtnBg by animateColorAsState(
                targetValue = if (isMenuOpen) colors.surfaceCardSelected else colors.transparent,
                animationSpec = tween(durationMillis = 180),
                label = "runtimeMoreBtnBg_${runtime.dirName}",
            )
            val moreBtnRotation by animateFloatAsState(
                targetValue = if (isMenuOpen) 90f else 0f,
                animationSpec = spring(
                    dampingRatio = 0.72f,
                    stiffness = 420f,
                ),
                label = "runtimeMoreBtnRotation_${runtime.dirName}",
            )

            DomreiDropdownOption(
                selected = isActive,
                onClick = if (!autoSelectRuntime) {
                    {
                        openOptionsRuntime = null
                        onSelectedJavaRuntimeChange(runtime)
                        isRuntimeDropdownOpen = false
                    }
                } else {
                    null
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = runtime.displayName,
                            color = if (isActive) colors.accent else colors.textPrimary,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 13.sp,
                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )

                        Text(
                            text = runtime.supportedMinecraftRange,
                            color = colors.textSubtle,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        when {
                            isDownloadingThis -> {
                                DomreiButton(
                                    text = stringResource(R.string.action_cancel),
                                    variant = DomreiButtonVariant.DANGER,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    contentSpacing = 5.dp,
                                    leadingContent = {
                                        DomreiActionButtonIcon(iconRes = R.drawable.ic_cancel, size = 12.dp)
                                    },
                                    onClick = onCancelRuntimeDownload,
                                )
                            }
                            !isInstalled -> {
                                DomreiButton(
                                    text = stringResource(R.string.action_download),
                                    variant = DomreiButtonVariant.PRIMARY,
                                    enabled = !isBusy,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    contentSpacing = 5.dp,
                                    leadingContent = {
                                        DomreiActionButtonIcon(iconRes = R.drawable.ic_download, size = 13.dp)
                                    },
                                    onClick = {
                                        openOptionsRuntime = null
                                        onDownloadRuntime(runtime)
                                    },
                                )
                            }
                            else -> {
                                AnimatedVisibility(
                                    visible = isMenuOpen,
                                    enter = fadeIn(
                                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                    ) + expandHorizontally(
                                        animationSpec = spring(
                                            dampingRatio = 0.82f,
                                            stiffness = 440f,
                                        ),
                                        expandFrom = Alignment.End,
                                    ),
                                    exit = fadeOut(
                                        animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
                                    ) + shrinkHorizontally(
                                        animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
                                        shrinkTowards = Alignment.End,
                                    ),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        DomreiButton(
                                            text = stringResource(R.string.action_reinstall),
                                            variant = DomreiButtonVariant.SECONDARY,
                                            enabled = !isBusy,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                            contentSpacing = 5.dp,
                                            leadingContent = {
                                                DomreiActionButtonIcon(iconRes = R.drawable.ic_reinstall, size = 13.dp)
                                            },
                                            onClick = {
                                                openOptionsRuntime = null
                                                onReinstallRuntime(runtime)
                                            },
                                        )
                                        DomreiButton(
                                            text = stringResource(R.string.action_remove),
                                            variant = DomreiButtonVariant.DANGER,
                                            enabled = !isBusy,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                            contentSpacing = 5.dp,
                                            leadingContent = {
                                                DomreiActionButtonIcon(iconRes = R.drawable.ic_remove, size = 13.dp)
                                            },
                                            onClick = {
                                                openOptionsRuntime = null
                                                onRequestDeleteRuntime(runtime)
                                            },
                                        )
                                    }
                                }

                                // {•••} More options button for Reinstall / Remove (44dp hit target around 32dp visual pill)
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .domreiPressClickable(
                                            enabled = !isBusy,
                                            pressScale = 0.90f,
                                            role = Role.Button,
                                            onClick = {
                                                openOptionsRuntime = if (isMenuOpen) null else runtime
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(uiShapes.control)
                                            .background(moreBtnBg),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_more_horiz),
                                            contentDescription = stringResource(R.string.action_more_options),
                                            tint = colors.textSecondary,
                                            modifier = Modifier
                                                .size(20.dp)
                                                .graphicsLayer { rotationZ = moreBtnRotation },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (isDownloadingThis) {
                    DomreiProgressBar(
                        progress = runtimeDownloadProgress,
                        label = runtimeDownloadStage ?: stringResource(
                            R.string.runtime_downloading_format,
                            runtime.displayName,
                        ),
                        showPercent = true,
                    )
                } else if (!runtimeError.isNullOrBlank()) {
                    Text(
                        text = runtimeError,
                        color = colors.errorText,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

        if (!runtimeImportError.isNullOrBlank()) {
            Text(
                text = runtimeImportError,
                color = colors.errorText,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        DomreiDivider()

        // 2. Automatic Runtime Selection Switch
        DomreiSwitchRow(
            title = stringResource(R.string.settings_auto_runtime_title),
            checked = autoSelectRuntime,
            onCheckedChange = onAutoSelectRuntimeChange,
            framed = false,
        )

        DomreiDivider()

        // 3. Allocated RAM (Memory) Slider (dynamic bounds & default from device RAM)
        val memorySliderSteps = remember(memoryBounds) {
            ((memoryBounds.maxMemoryMb - memoryBounds.minMemoryMb) / memoryBounds.stepMb - 1)
                .coerceAtLeast(0)
        }

        DomreiLabeledSlider(
            title = stringResource(R.string.settings_memory_title),
            valueLabel = stringResource(R.string.settings_memory_value_format, allocatedMemoryMb),
            value = allocatedMemoryMb.toFloat(),
            onValueChange = { raw ->
                onAllocatedMemoryChange(JavaPreferences.snapMemoryMb(raw.roundToInt(), memoryBounds))
            },
            valueRange = memoryBounds.minMemoryMb.toFloat()..memoryBounds.maxMemoryMb.toFloat(),
            steps = memorySliderSteps,
            enabled = memoryBounds.maxMemoryMb > memoryBounds.minMemoryMb,
            modifier = Modifier.fillMaxWidth(),
        )

        DomreiDivider()

        // 4. Custom JVM Arguments
        Text(
            text = stringResource(R.string.settings_jvm_args_title),
            color = colors.textPrimary,
            style = MaterialTheme.typography.titleSmall.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DomreiTextField(
                value = customJvmArgs,
                onValueChange = onCustomJvmArgsChange,
                placeholder = stringResource(R.string.settings_jvm_args_hint),
                singleLine = true,
                imeAction = ImeAction.Done,
                modifier = Modifier.weight(1f),
            )

            DomreiButton(
                text = stringResource(R.string.action_clear),
                variant = DomreiButtonVariant.SECONDARY,
                enabled = customJvmArgs.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                fontSize = 12.sp,
                contentSpacing = 5.dp,
                leadingContent = {
                    DomreiActionButtonIcon(iconRes = R.drawable.ic_cancel, size = 13.dp)
                },
                onClick = onResetCustomJvmArgs,
            )
        }
    }
}
