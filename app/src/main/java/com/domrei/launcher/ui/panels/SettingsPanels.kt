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
    controlsState: ControlsSettingsState = ControlsSettingsState(),
) {
    val colors = LauncherTheme.colors
    var selectedCategory by remember { mutableStateOf(SettingsCategory.HORIZON_SETTINGS) }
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
                SettingsCategory.HORIZON_SETTINGS -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DisplaySettingsCard(displayState, showJavaRenderer = false, minResolutionScale = 50)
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
        resolutionScale = displayState.resolutionScale,
        onResolutionScaleChange = displayState.onResolutionScaleChange,
        ignoreNotch = displayState.ignoreNotch,
        onIgnoreNotchChange = displayState.onIgnoreNotchChange,
        surfaceVsync = displayState.surfaceVsync,
        onSurfaceVsyncChange = displayState.onSurfaceVsyncChange,
        sustainedPerformanceMode = displayState.sustainedPerformanceMode,
        onSustainedPerformanceModeChange = displayState.onSustainedPerformanceModeChange,
        minResolutionScale = minResolutionScale,
        showVulkanDriver = showVulkanDriver,
    )
}

@Composable
internal fun DisplayAndRendererSettingsContent(
    resolutionScale: Int,
    onResolutionScaleChange: (Int) -> Unit,
    ignoreNotch: Boolean = false,
    onIgnoreNotchChange: (Boolean) -> Unit = {},
    surfaceVsync: Boolean = false,
    onSurfaceVsyncChange: (Boolean) -> Unit = {},
    sustainedPerformanceMode: Boolean = false,
    onSustainedPerformanceModeChange: (Boolean) -> Unit = {},
    minResolutionScale: Int = 25,
    showVulkanDriver: Boolean = true,
) {
    val colors = LauncherTheme.colors

    DomreiCard(modifier = Modifier.fillMaxWidth()) {
        // Resolution Scaler
        DomreiLabeledSlider(
            title = stringResource(R.string.settings_res_scale_title),
            subtitle = stringResource(R.string.settings_res_scale_description),
            valueLabel = "$resolutionScale%",
            value = resolutionScale.toFloat(),
            onValueChange = { onResolutionScaleChange(it.roundToInt().coerceIn(minResolutionScale, 200)) },
            valueRange = minResolutionScale.toFloat()..200f,
            modifier = Modifier.fillMaxWidth(),
        )

        DomreiDivider()

        // Ignore Notch
        DomreiSwitchRow(
            title = stringResource(R.string.settings_ignore_notch_title),
            subtitle = stringResource(R.string.settings_ignore_notch_description),
            checked = ignoreNotch,
            onCheckedChange = onIgnoreNotchChange,
            framed = false,
            modifier = Modifier.fillMaxWidth(),
        )

        DomreiDivider()

        // Enable Sustained Performance Mode
        DomreiSwitchRow(
            title = stringResource(R.string.settings_sustained_perf_title),
            subtitle = stringResource(R.string.settings_sustained_perf_description),
            checked = sustainedPerformanceMode,
            onCheckedChange = onSustainedPerformanceModeChange,
            framed = false,
            modifier = Modifier.fillMaxWidth(),
        )

        // Force Enable VSync
        AnimatedVisibility(
            visible = true,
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
