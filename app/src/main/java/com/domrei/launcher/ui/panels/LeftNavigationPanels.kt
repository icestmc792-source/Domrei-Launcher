package com.domrei.launcher.ui.panels

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.domrei.launcher.ui.theme.LauncherColorTokens
import com.domrei.launcher.ui.theme.LauncherTheme
import com.domrei.uicomponents.DomreiButton
import com.domrei.uicomponents.DomreiButtonVariant
import com.domrei.uicomponents.DomreiCard
import com.domrei.uicomponents.DomreiDivider
import com.domrei.uicomponents.DomreiSegmentedControl
import com.domrei.uicomponents.DomreiUiTheme
import com.domrei.uicomponents.domreiPressClickable
import com.domrei.uicomponents.domreiSurface
import com.domrei.skinview.SkinAnimations
import com.domrei.skinview.SkinModel
import com.domrei.skinview.SkinViewer
import com.domrei.skinview.SkinViewerConfig
import kotlinx.coroutines.Dispatchers
import com.domrei.launcher.*
import com.domrei.launcher.launch.*
import com.domrei.launcher.ui.components.*
import com.domrei.launcher.ui.dialogs.*
import com.domrei.launcher.ui.panels.*
import com.domrei.launcher.R

/**
 * Unified frosted-glass container that houses BOTH the left Navigation Rail Bar (`84.dp`)
 * and the expandable Destination Panel (`Instances`, `Account`, `Settings`) inside the same `Box`,
 * separated by a vertical divider line (`1.dp`) and animated open/closed via `AnimatedVisibility`.
 */
@Composable
fun UnifiedLeftRailAndPanel(
    selectedDestination: LauncherDestination?,
    onDestinationClick: (LauncherDestination) -> Unit,
    instancesState: InstancesPanelState,
    accountState: AccountPanelState,
    appearanceState: AppearanceSettingsState,
    displayState: DisplayRendererSettingsState,
    horizonDisplayState: DisplayRendererSettingsState,
    javaState: JavaTweakSettingsState,
    backdropState: BackdropSurfaceState,
    modifier: Modifier = Modifier,
    controlsState: ControlsSettingsState = ControlsSettingsState(),
) {
    val colors = LauncherTheme.colors
    val outerMargin = 5.dp
    val railWidth = 84.dp
    val unifiedShape = DomreiUiTheme.shapes.container
    val panelWidth = (backdropState.screenWidth - outerMargin * 2 - railWidth).coerceAtLeast(0.dp)

    // Keep track of the last active destination so the panel content stays rendered while AnimatedVisibility shrinks out
    var displayedDestination by remember { mutableStateOf(selectedDestination ?: LauncherDestination.ACCOUNT) }
    if (selectedDestination != null) {
        displayedDestination = selectedDestination
    }

    Box(
        modifier = modifier
            .padding(outerMargin)
            .fillMaxHeight()
            .clip(unifiedShape),
    ) {
        // 1. Real-time Gaussian Blurred Backdrop Layer shared across all panels
        val outerMarginPx = with(LocalDensity.current) { outerMargin.roundToPx() }
        FrostedGlassBackdrop(
            blurredBackgroundLayer = backdropState.blurredBackgroundLayer,
            blurredBackgroundScale = backdropState.blurredBackgroundScale,
            backgroundRootOffset = backdropState.backgroundRootOffset,
            backgroundFrameTick = backdropState.backgroundFrameTick,
            sharedTimeSeconds = backdropState.sharedTimeSeconds,
            backgroundConfig = backdropState.backgroundConfig,
            screenWidth = backdropState.screenWidth,
            screenHeight = backdropState.screenHeight,
            fallbackOffsetX = { -outerMarginPx },
            fallbackOffsetY = { -outerMarginPx },
        )

        // 2. Unified frosted glass outer border around the combined Rail + Panel box
        Box(
            modifier = Modifier
                .matchParentSize()
                .border(
                    width = 1.dp,
                    brush = colors.railBorderBrush,
                    shape = unifiedShape,
                ),
        )

        // 3. Foreground Row: [Left Rail Bar] | [AnimatedVisibility(Divider Line + Destination Panel)]
        val railButtonBounds = remember { mutableStateMapOf<LauncherDestination, Pair<Float, Float>>() }
        val railIndicatorCenterY = remember { Animatable(0f) }
        var railWasOpen by remember { mutableStateOf(false) }
        val targetRailBounds = selectedDestination?.let { railButtonBounds[it] }
        LaunchedEffect(selectedDestination, targetRailBounds) {
            if (selectedDestination != null && targetRailBounds != null) {
                val targetCenterY = targetRailBounds.first + targetRailBounds.second * 0.5f
                if (!railWasOpen) {
                    railIndicatorCenterY.snapTo(targetCenterY)
                    railWasOpen = true
                } else {
                    railIndicatorCenterY.animateTo(
                        targetValue = targetCenterY,
                        animationSpec = tween(durationMillis = 280, easing = SmoothTabSwitchEasing),
                    )
                }
            } else if (selectedDestination == null) {
                railWasOpen = false
            }
        }
        val railIndicatorAlpha by animateFloatAsState(
            targetValue = if (selectedDestination != null && targetRailBounds != null) 1f else 0f,
            animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            label = "railIndicatorAlpha",
        )

        Row(
            modifier = Modifier.fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left Side: Navigation Rail Buttons (Instances, Account, Settings) + smooth gliding active indicator
            Box(
                modifier = Modifier
                    .width(railWidth)
                    .fillMaxHeight()
                    .padding(vertical = 12.dp, horizontal = 8.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Top),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LauncherDestination.entries.forEach { destination ->
                        val isSelected = selectedDestination == destination
                        NavigationRailButton(
                            destination = destination,
                            selected = isSelected,
                            onClick = { onDestinationClick(destination) },
                            modifier = Modifier.onGloballyPositioned { coords ->
                                val bounds = coords.positionInParent().y to coords.size.height.toFloat()
                                if (railButtonBounds[destination] != bounds) {
                                    railButtonBounds[destination] = bounds
                                }
                            },
                        )
                    }
                }

                val indicatorHalfHeightPx = with(LocalDensity.current) { 9.dp.toPx() }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 5.dp)
                        .graphicsLayer {
                            translationY = railIndicatorCenterY.value - indicatorHalfHeightPx
                            alpha = railIndicatorAlpha
                        }
                        .width(3.dp)
                        .height(18.dp)
                        .clip(RoundedCornerShape(50))
                        .background(colors.accent),
                )
            }

            // Right Side inside the same Box: Vertical Divider Line + Destination Panel with AnimatedVisibility
            AnimatedVisibility(
                visible = selectedDestination != null,
                enter = fadeIn(
                    animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                ) + expandHorizontally(
                    animationSpec = spring(
                        dampingRatio = 0.82f,
                        stiffness = 340f,
                    ),
                    expandFrom = Alignment.Start,
                ),
                exit = fadeOut(
                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                ) + shrinkHorizontally(
                    animationSpec = spring(
                        dampingRatio = 0.88f,
                        stiffness = 380f,
                    ),
                    shrinkTowards = Alignment.Start,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .width(panelWidth)
                        .fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Vertical Divider Line between the Rail Bar side and the Panel side
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(colors.railDividerBrush),
                    )

                    // Panel Content kept warm across tabs with GPU-accelerated directional slide + crossfade
                    WarmDirectionalPageHost(
                        pages = LauncherDestination.entries,
                        selectedPage = displayedDestination,
                        horizontal = false,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) { destination, isTabActive ->
                        when (destination) {
                            LauncherDestination.INSTANCES -> InstancesPanelContent(
                                instances = instancesState.instances,
                                selectedInstanceId = instancesState.selectedInstanceId,
                                onInstanceSelect = instancesState.onInstanceSelect,
                                onAddInstanceClick = instancesState.onAddInstanceClick,
                                onRemoveInstance = instancesState.onRemoveInstance,
                                onReorderInstances = instancesState.onReorderInstances,
                            )
                            LauncherDestination.ACCOUNT -> AccountPanelContent(
                                accounts = accountState.accounts,
                                selectedAccountId = accountState.selectedAccountId,
                                onAccountSelect = accountState.onAccountSelect,
                                onAddAccountClick = accountState.onAddAccountClick,
                                onRequestRenameAccount = accountState.onRequestRenameAccount,
                                onRefreshAccount = accountState.onRefreshAccount,
                                onRemoveAccount = accountState.onRemoveAccount,
                                skinRefreshKey = accountState.skinRefreshKey,
                                isSuspended = backdropState.isSuspended || !isTabActive || selectedDestination == null,
                                onReorderAccounts = accountState.onReorderAccounts,
                                wardrobeCapesByAccountId = accountState.wardrobeCapesByAccountId,
                                wardrobeSkinUrlsByAccountId = accountState.wardrobeSkinUrlsByAccountId,
                                wardrobeLabySkinsByAccountId = accountState.wardrobeLabySkinsByAccountId,
                                wardrobeSkinHistoryErrorsByAccountId = accountState.wardrobeSkinHistoryErrorsByAccountId,
                                wardrobeLoadingAccountId = accountState.wardrobeLoadingAccountId,
                                wardrobeSkinsLoadingAccountId = accountState.wardrobeSkinsLoadingAccountId,
                                wardrobeBusyAccountId = accountState.wardrobeBusyAccountId,
                                wardrobeErrorMessage = accountState.wardrobeErrorMessage,
                                onLoadWardrobeProfile = accountState.onLoadWardrobeProfile,
                                onLoadWardrobeSkinHistory = accountState.onLoadWardrobeSkinHistory,
                                onUploadWardrobeSkin = accountState.onUploadWardrobeSkin,
                                onApplyWardrobeSkin = accountState.onApplyWardrobeSkin,
                                onChangeWardrobeSkinModel = accountState.onChangeWardrobeSkinModel,
                                onSelectWardrobeCape = accountState.onSelectWardrobeCape,
                                onClearWardrobeError = accountState.onClearWardrobeError,
                            )
                            LauncherDestination.SETTINGS -> SettingsPanelContent(
                                appearanceState = appearanceState,
                                displayState = displayState,
                                horizonDisplayState = horizonDisplayState,
                                javaState = javaState,
                                controlsState = controlsState,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InstancesPanelContent(
    instances: List<LauncherInstance>,
    selectedInstanceId: String,
    onInstanceSelect: (LauncherInstance) -> Unit,
    onAddInstanceClick: () -> Unit,
    onRemoveInstance: (LauncherInstance) -> Unit,
    onReorderInstances: (List<LauncherInstance>) -> Unit = {},
) {
    val colors = LauncherTheme.colors
    val uiShapes = DomreiUiTheme.shapes
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Top-Left "Add Instance" Button
        val addInstanceText = stringResource(R.string.add_instance)
        DomreiButton(
            text = addInstanceText,
            variant = DomreiButtonVariant.SECONDARY,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
            leadingContent = {
                Icon(
                    painter = painterResource(id = R.drawable.ic_add),
                    contentDescription = addInstanceText,
                    tint = colors.iconPrimary,
                    modifier = Modifier.size(20.dp),
                )
            },
            onClick = onAddInstanceClick,
        )

        DomreiDivider()

        // Instances List below "Add Instance" button
        if (instances.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_instances),
                    contentDescription = null,
                    tint = colors.iconMuted,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.no_instances_installed),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        } else {
            val lazyListState = rememberLazyListState()
            val haptic = LocalHapticFeedback.current
            val soundPlayer = LocalLauncherSoundPlayer.current
            // Instance ID whose {•••} options menu is currently expanded
            var openOptionsInstanceId by remember { mutableStateOf<String?>(null) }
            val reorderState = rememberReorderableState(
                listState = lazyListState,
                totalItemsCount = { instances.size },
                onMove = { from, to -> onReorderInstances(instances.reorder(from, to)) },
            )

            LazyColumn(
                state = lazyListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top),
            ) {
                items(
                    count = instances.size,
                    key = { index -> instances[index].id },
                ) { index ->
                    val instance = instances[index]
                    val isDragging = reorderState.isItemDragging(index, instance.id)
                    val itemModifier = if (isDragging) Modifier else Modifier.animateItem()

                    val isSelected = instance.id == selectedInstanceId
                    val isMenuOpen = openOptionsInstanceId == instance.id
                    val instanceName = instance.name
                    val subtitle = if (instance.loaderType == InstanceLoaderType.FABRIC && !instance.loaderVersion.isNullOrBlank()) {
                        stringResource(R.string.instance_subtitle_fabric, instance.mcVersion, instance.loaderVersion)
                    } else if (instance.loaderType == InstanceLoaderType.HORIZON) {
                        stringResource(R.string.instance_subtitle_horizon, instance.mcVersion)
                    } else {
                        stringResource(R.string.instance_subtitle_vanilla, instance.mcVersion)
                    }
                    val itemShape = uiShapes.container
                    val itemBgState = animateColorAsState(
                        targetValue = when {
                            isDragging -> colors.surfaceCardSelected
                            isSelected -> colors.surfaceCardSelected
                            else -> colors.surfaceCard
                        },
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        label = "panelInstanceItemBg",
                    )
                    val itemBorderState = animateColorAsState(
                        targetValue = when {
                            isDragging -> colors.accent
                            isSelected -> colors.borderSelectedCard
                            else -> colors.borderSubtle
                        },
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        label = "panelInstanceItemBorder",
                    )
                    val titleColor by animateColorAsState(
                        targetValue = if (isSelected) colors.accent else colors.textPrimary,
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        label = "panelInstanceTitleColor",
                    )
                    val moreBtnBg by animateColorAsState(
                        targetValue = if (isMenuOpen) colors.surfaceCardSelected else colors.transparent,
                        animationSpec = tween(durationMillis = 180),
                        label = "instanceMoreBtnBg",
                    )
                    val moreBtnRotation by animateFloatAsState(
                        targetValue = if (isMenuOpen) 90f else 0f,
                        animationSpec = spring(
                            dampingRatio = 0.72f,
                            stiffness = 420f,
                        ),
                        label = "instanceMoreBtnRotation",
                    )

                    Box(
                        modifier = itemModifier
                            .fillMaxWidth()
                            .reorderableItem(
                                state = reorderState,
                                key = instance.id,
                                index = index,
                                enabled = instances.size > 1,
                                haptic = haptic,
                                soundPlayer = soundPlayer,
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .domreiPressClickable(
                                    pressScale = 0.98f,
                                    onClick = {
                                        if (!reorderState.isDragging && !reorderState.justFinishedDrag) {
                                            openOptionsInstanceId = null
                                            onInstanceSelect(instance)
                                        }
                                    },
                                )
                                .domreiSurface(
                                    shape = itemShape,
                                    backgroundColor = itemBgState,
                                    borderColor = itemBorderState,
                                    borderWidth = if (isDragging) 1.5.dp else 1.dp,
                                )
                                .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                InstanceLoaderIcon(
                                    loaderType = instance.loaderType,
                                    contentDescription = instanceName,
                                    defaultTint = titleColor,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = instanceName,
                                        color = titleColor,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = subtitle,
                                        color = colors.white.copy(alpha = 0.60f),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            // Right: More options {•••} (plus smoothly animated inline Remove)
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
                                    DomreiButton(
                                        text = stringResource(R.string.action_remove),
                                        variant = DomreiButtonVariant.DANGER,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        contentSpacing = 5.dp,
                                        leadingContent = {
                                            DomreiActionButtonIcon(iconRes = R.drawable.ic_remove, size = 13.dp)
                                        },
                                        onClick = {
                                            openOptionsInstanceId = null
                                            onRemoveInstance(instance)
                                        },
                                    )
                                }

                                // {•••} More options button (44dp hit target around 32dp visual pill)
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .domreiPressClickable(
                                            pressScale = 0.90f,
                                            role = Role.Button,
                                            onClick = {
                                                openOptionsInstanceId =
                                                    if (isMenuOpen) null else instance.id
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
internal fun AccountPanelContent(
    accounts: List<LauncherAccount>,
    selectedAccountId: String,
    onAccountSelect: (LauncherAccount) -> Unit,
    onAddAccountClick: () -> Unit,
    onRequestRenameAccount: (LauncherAccount) -> Unit,
    onRefreshAccount: (LauncherAccount) -> Unit = {},
    onRemoveAccount: (LauncherAccount) -> Unit,
    skinRefreshKey: Int = 0,
    isSuspended: Boolean = false,
    onReorderAccounts: (List<LauncherAccount>) -> Unit = {},
    wardrobeCapesByAccountId: Map<String, List<MinecraftCape>> = emptyMap(),
    wardrobeSkinUrlsByAccountId: Map<String, String> = emptyMap(),
    wardrobeLabySkinsByAccountId: Map<String, List<LabySkinHistoryItem>> = emptyMap(),
    wardrobeSkinHistoryErrorsByAccountId: Map<String, String?> = emptyMap(),
    wardrobeLoadingAccountId: String? = null,
    wardrobeSkinsLoadingAccountId: String? = null,
    wardrobeBusyAccountId: String? = null,
    wardrobeErrorMessage: String? = null,
    onLoadWardrobeProfile: (LauncherAccount) -> Unit = {},
    onLoadWardrobeSkinHistory: (LauncherAccount) -> Unit = {},
    onUploadWardrobeSkin: (LauncherAccount) -> Unit = {},
    onApplyWardrobeSkin: (LauncherAccount, Bitmap, SkinModel) -> Unit = { _, _, _ -> },
    onChangeWardrobeSkinModel: (LauncherAccount, SkinModel) -> Unit = { _, _ -> },
    onSelectWardrobeCape: (LauncherAccount, MinecraftCape?) -> Unit = { _, _ -> },
    onClearWardrobeError: () -> Unit = {},
) {
    val colors = LauncherTheme.colors
    val uiShapes = DomreiUiTheme.shapes
    val selectedAccount = remember(accounts, selectedAccountId) {
        accounts.firstOrNull { it.id == selectedAccountId } ?: accounts.firstOrNull()
    }
    val hasAccount = selectedAccount != null
    // Read from pre-decoded memory cache / Dispatchers.IO so tab switching never stalls on bitmaps.
    val skin = if (hasAccount) {
        rememberAccountSkinState(selectedAccount, skinRefreshKey)
    } else {
        rememberNoAccountSkin()
    }
    val cape = rememberAccountCapeState(selectedAccount, skinRefreshKey)
    val previewUsername = selectedAccount?.username ?: ""

    // Account ID whose {•••} options menu is currently expanded, or whose Wardrobe panel is open
    var openOptionsAccountId by remember { mutableStateOf<String?>(null) }
    var wardrobeAccountId by remember { mutableStateOf<String?>(null) }
    val wardrobeAccount = remember(accounts, wardrobeAccountId) {
        wardrobeAccountId?.let { targetId ->
            accounts.firstOrNull { it.id == targetId }
        }
    }
    LaunchedEffect(accounts, wardrobeAccountId) {
        if (wardrobeAccountId != null && wardrobeAccount == null) {
            wardrobeAccountId = null
        }
    }
    LaunchedEffect(wardrobeAccount?.id, wardrobeAccount?.uuid) {
        val target = wardrobeAccount ?: return@LaunchedEffect
        onClearWardrobeError()
        if (target.typeRes == R.string.account_type_microsoft) {
            onLoadWardrobeProfile(target)
            onLoadWardrobeSkinHistory(target)
        }
    }
    BackHandler(enabled = wardrobeAccount != null) {
        onClearWardrobeError()
        wardrobeAccountId = null
    }

    val previewSkinModel = selectedAccount?.skinVariant ?: SkinModel.CLASSIC

    // Idle animation, rotatable by dragging, NOT auto-rotating
    val accountSkinConfig = remember(previewUsername, previewSkinModel) {
        SkinViewerConfig(
            model = previewSkinModel,
            animation = SkinAnimations.Idle,
            autoRotate = false,
            dragToRotate = true,
            allowPitch = true,
            pinchToZoom = false,
            doubleTapToReset = true,
            initialYaw = -20f,
            initialPitch = 6f,
            initialZoom = 1.15f,
            backgroundColor = LauncherColorTokens.TransparentArgb,
            transparentBackground = true,
            nameTag = previewUsername,
            nameTagScale = 1.15f,
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Dismiss {•••} menu when tapping outside inside the panel
        if (openOptionsAccountId != null && wardrobeAccount == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { openOptionsAccountId = null },
                    ),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Left Side: Switches smoothly between Account List and Wardrobe Panel
            AnimatedContent(
                targetState = wardrobeAccount?.id,
                transitionSpec = {
                    smoothDirectionalSwitchSpec(
                        horizontal = true,
                        forward = targetState != null,
                    )
                },
                label = "accountListToWardrobeContent",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) { activeWardrobeId ->
                val activeWardrobeAccount = activeWardrobeId?.let { id ->
                    accounts.firstOrNull { it.id == id }
                }
                if (activeWardrobeAccount != null) {
                    val activeWardrobeSkin = rememberAccountSkinState(activeWardrobeAccount, skinRefreshKey)
                    val activeWardrobeHead = rememberAccountSkinHeadState(activeWardrobeAccount, skinRefreshKey)
                    AccountWardrobePanelContent(
                        account = activeWardrobeAccount,
                        skinBitmap = activeWardrobeSkin,
                        skinHeadBitmap = activeWardrobeHead,
                        skinRefreshKey = skinRefreshKey,
                        activeSkinUrl = wardrobeSkinUrlsByAccountId[activeWardrobeAccount.id],
                        labySkinHistory = wardrobeLabySkinsByAccountId[activeWardrobeAccount.id].orEmpty(),
                        skinHistoryError = wardrobeSkinHistoryErrorsByAccountId[activeWardrobeAccount.id],
                        capes = wardrobeCapesByAccountId[activeWardrobeAccount.id].orEmpty(),
                        isLoadingProfile = wardrobeLoadingAccountId == activeWardrobeAccount.id,
                        isLoadingLabySkins = wardrobeSkinsLoadingAccountId == activeWardrobeAccount.id,
                        isBusy = wardrobeBusyAccountId == activeWardrobeAccount.id,
                        isSuspended = isSuspended,
                        errorMessage = wardrobeErrorMessage,
                        onBackClick = {
                            onClearWardrobeError()
                            wardrobeAccountId = null
                        },
                        onRefreshClick = {
                            onLoadWardrobeProfile(activeWardrobeAccount)
                            onLoadWardrobeSkinHistory(activeWardrobeAccount)
                        },
                        onUploadSkinClick = { onUploadWardrobeSkin(activeWardrobeAccount) },
                        onApplyPreviousSkin = { bmp, model ->
                            onApplyWardrobeSkin(activeWardrobeAccount, bmp, model)
                        },
                        onSelectSkinModel = { model -> onChangeWardrobeSkinModel(activeWardrobeAccount, model) },
                        onSelectCape = { capeItem -> onSelectWardrobeCape(activeWardrobeAccount, capeItem) },
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Top-Left "Add Account" Button
                        val addAccountText = stringResource(R.string.add_account)
                        DomreiButton(
                            text = addAccountText,
                            variant = DomreiButtonVariant.SECONDARY,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
                            leadingContent = {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_add),
                                    contentDescription = addAccountText,
                                    tint = colors.iconPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            onClick = {
                                openOptionsAccountId = null
                                onAddAccountClick()
                            },
                        )

                        DomreiDivider()

                        // Account List: [{profileskinhead} {username}     {•••}]
                        val lazyListState = rememberLazyListState()
                        val haptic = LocalHapticFeedback.current
                        val soundPlayer = LocalLauncherSoundPlayer.current
                        val reorderState = rememberReorderableState(
                            listState = lazyListState,
                            totalItemsCount = { accounts.size },
                            onMove = { from, to -> onReorderAccounts(accounts.reorder(from, to)) },
                            onDragStart = { openOptionsAccountId = null },
                        )

                        LazyColumn(
                            state = lazyListState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top),
                        ) {
                            items(
                                count = accounts.size,
                                key = { index -> accounts[index].id },
                            ) { index ->
                                val account = accounts[index]
                                val isDragging = reorderState.isItemDragging(index, account.id)
                                val itemModifier = if (isDragging) Modifier else Modifier.animateItem()

                                val isSelected = account.id == selectedAccount?.id
                                val isMenuOpen = openOptionsAccountId == account.id
                                val itemShape = uiShapes.container
                                val itemBgState = animateColorAsState(
                                    targetValue = when {
                                        isDragging -> colors.surfaceCardSelected
                                        isSelected -> colors.surfaceCardSelected
                                        else -> colors.surfaceCard
                                    },
                                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                    label = "accountItemBg",
                                )
                                val itemBorderState = animateColorAsState(
                                    targetValue = when {
                                        isDragging -> colors.accent
                                        isSelected -> colors.borderSelectedCard
                                        else -> colors.borderSubtle
                                    },
                                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                    label = "accountItemBorder",
                                )
                                val titleColor by animateColorAsState(
                                    targetValue = if (isSelected) colors.accent else colors.textPrimary,
                                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                    label = "accountTitleColor",
                                )
                                val moreBtnBg by animateColorAsState(
                                    targetValue = if (isMenuOpen) colors.surfaceCardSelected else colors.transparent,
                                    animationSpec = tween(durationMillis = 180),
                                    label = "moreBtnBg",
                                )
                                val moreBtnRotation by animateFloatAsState(
                                    targetValue = if (isMenuOpen) 90f else 0f,
                                    animationSpec = spring(
                                        dampingRatio = 0.72f,
                                        stiffness = 420f,
                                    ),
                                    label = "moreBtnRotation",
                                )

                                Box(
                                    modifier = itemModifier
                                        .fillMaxWidth()
                                        .reorderableItem(
                                            state = reorderState,
                                            key = account.id,
                                            index = index,
                                            enabled = accounts.size > 1,
                                            haptic = haptic,
                                            soundPlayer = soundPlayer,
                                        ),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .domreiPressClickable(
                                                    pressScale = 0.98f,
                                                    onClick = {
                                                        if (!reorderState.isDragging && !reorderState.justFinishedDrag) {
                                                            openOptionsAccountId = null
                                                            onAccountSelect(account)
                                                        }
                                                    },
                                                )
                                                .domreiSurface(
                                                    shape = itemShape,
                                                    backgroundColor = itemBgState,
                                                    borderColor = itemBorderState,
                                                    borderWidth = if (isDragging) 1.5.dp else 1.dp,
                                                )
                                                .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            // Left: {profileskinhead} {username}
                                            Row(
                                                modifier = Modifier.weight(1f),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                val itemSkinHead = rememberAccountSkinHeadState(
                                                    account = account,
                                                    skinRefreshKey = skinRefreshKey,
                                                )
                                                val headModifier = Modifier
                                                    .size(28.dp)
                                                    .clip(uiShapes.control)
                                                    .border(
                                                        width = 1.dp,
                                                        color = colors.borderModal,
                                                        shape = uiShapes.control,
                                                    )
                                                if (itemSkinHead != null) {
                                                    Image(
                                                        bitmap = itemSkinHead,
                                                        contentDescription = account.username,
                                                        filterQuality = FilterQuality.None,
                                                        contentScale = ContentScale.FillBounds,
                                                        modifier = headModifier,
                                                    )
                                                } else {
                                                    Box(modifier = headModifier.background(colors.surfaceCardMuted))
                                                }
                                                Spacer(modifier = Modifier.width(12.dp))
                                                Column(
                                                    verticalArrangement = Arrangement.Center,
                                                ) {
                                                    Text(
                                                        text = account.username,
                                                        color = titleColor,
                                                        style = MaterialTheme.typography.bodyLarge.copy(
                                                            fontSize = 14.sp,
                                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                        ),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    ) {
                                                        Icon(
                                                            painter = painterResource(
                                                                id = if (account.typeRes == R.string.account_type_microsoft) R.drawable.ic_microsoft else R.drawable.ic_offline,
                                                            ),
                                                            contentDescription = null,
                                                            tint = if (account.typeRes == R.string.account_type_microsoft) Color.Unspecified else colors.textMuted,
                                                            modifier = Modifier.size(11.dp),
                                                        )
                                                        Text(
                                                            text = stringResource(account.typeRes),
                                                            color = colors.textMuted,
                                                            style = MaterialTheme.typography.labelSmall.copy(
                                                                fontSize = 10.sp,
                                                                fontWeight = FontWeight.Normal,
                                                            ),
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }
                                            }

                                            // Right: More options {•••} (plus Refresh / Wardrobe / Remove for Microsoft; Rename / Remove for Offline)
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
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                    ) {
                                                        if (account.typeRes == R.string.account_type_microsoft) {
                                                            DomreiButton(
                                                                text = stringResource(R.string.action_refresh),
                                                                variant = DomreiButtonVariant.SECONDARY,
                                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                                fontSize = 12.sp,
                                                                contentSpacing = 4.dp,
                                                                leadingContent = {
                                                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_refresh, size = 13.dp)
                                                                },
                                                                onClick = {
                                                                    openOptionsAccountId = null
                                                                    onRefreshAccount(account)
                                                                },
                                                            )
                                                        } else {
                                                            DomreiButton(
                                                                text = stringResource(R.string.action_rename),
                                                                variant = DomreiButtonVariant.SECONDARY,
                                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                                fontSize = 12.sp,
                                                                contentSpacing = 4.dp,
                                                                leadingContent = {
                                                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_rename, size = 13.dp)
                                                                },
                                                                onClick = {
                                                                    openOptionsAccountId = null
                                                                    onRequestRenameAccount(account)
                                                                },
                                                            )
                                                        }

                                                        DomreiButton(
                                                            text = stringResource(R.string.action_wardrobe),
                                                            variant = DomreiButtonVariant.SECONDARY,
                                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                            fontSize = 12.sp,
                                                            contentSpacing = 4.dp,
                                                            leadingContent = {
                                                                DomreiActionButtonIcon(iconRes = R.drawable.ic_wardrobe, size = 13.dp)
                                                            },
                                                            onClick = {
                                                                openOptionsAccountId = null
                                                                onAccountSelect(account)
                                                                wardrobeAccountId = account.id
                                                            },
                                                        )

                                                        DomreiButton(
                                                            text = stringResource(R.string.action_remove),
                                                            variant = DomreiButtonVariant.DANGER,
                                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                            fontSize = 12.sp,
                                                            contentSpacing = 4.dp,
                                                            leadingContent = {
                                                                DomreiActionButtonIcon(iconRes = R.drawable.ic_remove, size = 13.dp)
                                                            },
                                                            onClick = {
                                                                openOptionsAccountId = null
                                                                onRemoveAccount(account)
                                                            },
                                                        )
                                                    }
                                                }

                                                // {•••} More options button (44dp hit target around 32dp visual pill)
                                                Box(
                                                    modifier = Modifier
                                                        .size(44.dp)
                                                        .domreiPressClickable(
                                                            pressScale = 0.90f,
                                                            role = Role.Button,
                                                            onClick = {
                                                                openOptionsAccountId =
                                                                    if (isMenuOpen) null else account.id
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
            }

            // Right Side: Interactive 3D Skin View above (Idle animation, rotatable by drag, NOT auto-rotating)
            Column(
                modifier = Modifier
                    .width(230.dp)
                    .fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top,
            ) {
                val skinBoxShape = uiShapes.container
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(skinBoxShape)
                        .background(colors.surfaceCard),
                    contentAlignment = Alignment.Center,
                ) {
                    SkinViewer(
                        modifier = Modifier.fillMaxSize(),
                        skin = skin,
                        cape = cape,
                        config = accountSkinConfig,
                        paused = isSuspended,
                    )

                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .border(
                                width = 1.dp,
                                color = colors.borderDefault,
                                shape = skinBoxShape,
                            ),
                    )
                }
            }
        }
    }
}

internal data class WardrobePreviousSkinDisplay(
    val key: String,
    val bitmap: Bitmap?,
    val labyItem: LabySkinHistoryItem?,
    val previewModel: SkinModel,
    val applyModel: SkinModel,
)

@Composable
internal fun AccountWardrobePanelContent(
    account: LauncherAccount,
    skinBitmap: Bitmap?,
    skinHeadBitmap: ImageBitmap?,
    skinRefreshKey: Int,
    activeSkinUrl: String?,
    labySkinHistory: List<LabySkinHistoryItem>,
    skinHistoryError: String?,
    capes: List<MinecraftCape>,
    isLoadingProfile: Boolean,
    isLoadingLabySkins: Boolean,
    isBusy: Boolean,
    isSuspended: Boolean,
    errorMessage: String?,
    onBackClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onUploadSkinClick: () -> Unit,
    onApplyPreviousSkin: (Bitmap, SkinModel) -> Unit,
    onSelectSkinModel: (SkinModel) -> Unit,
    onSelectCape: (MinecraftCape?) -> Unit,
) {
    val context = LocalContext.current
    val colors = LauncherTheme.colors
    val uiShapes = DomreiUiTheme.shapes
    val isMicrosoftAccount = account.typeRes == R.string.account_type_microsoft

    var localSkinHistory by remember(account.id, isMicrosoftAccount) {
        mutableStateOf<List<LocalSkinHistoryItem>>(emptyList())
    }
    var isLoadingLocalSkins by remember(account.id, isMicrosoftAccount) {
        mutableStateOf(!isMicrosoftAccount)
    }
    LaunchedEffect(account.id, isMicrosoftAccount, skinRefreshKey) {
        if (!isMicrosoftAccount) {
            isLoadingLocalSkins = true
            localSkinHistory = AccountSkinManager.loadOfflineSkinHistoryAsync(context, account)
        } else {
            localSkinHistory = emptyList()
        }
        isLoadingLocalSkins = false
    }

    val currentSkinHash = remember(skinBitmap) {
        skinBitmap?.let(AccountSkinManager::computeSkinContentHashCached)
    }
    val previousSkins = remember(
        isMicrosoftAccount,
        account.skinVariant,
        labySkinHistory,
        localSkinHistory,
        currentSkinHash,
        activeSkinUrl,
        skinRefreshKey,
    ) {
        if (!isMicrosoftAccount) {
            localSkinHistory
                .filter { currentSkinHash == null || it.hash != currentSkinHash }
                .map { item ->
                    WardrobePreviousSkinDisplay(
                        key = "local_${item.hash}",
                        bitmap = item.bitmap,
                        labyItem = null,
                        previewModel = account.skinVariant,
                        applyModel = account.skinVariant,
                    )
                }
        } else {
            val seenPixelHashes = hashSetOf<String>()
            if (currentSkinHash != null) seenPixelHashes.add(currentSkinHash)
            val seenRemoteKeys = hashSetOf<String>()
            val merged = mutableListOf<WardrobePreviousSkinDisplay>()

            for (item in labySkinHistory) {
                if (!activeSkinUrl.isNullOrBlank() && item.candidateUrls.any { it == activeSkinUrl }) {
                    continue
                }
                val cachedBitmap = LabySkinApi.getCachedSkinBitmap(item.id)
                if (cachedBitmap != null) {
                    val pixelHash = AccountSkinManager.computeSkinContentHashCached(cachedBitmap)
                    if (!seenPixelHashes.add(pixelHash)) continue
                } else if (item.isActive) {
                    continue
                }
                if (!seenRemoteKeys.add(item.imageHash.lowercase())) continue
                val effectiveModel = if (item.model != SkinModel.AUTO) {
                    item.model
                } else {
                    account.skinVariant
                }
                merged.add(
                    WardrobePreviousSkinDisplay(
                        key = "remote_${item.id}",
                        bitmap = cachedBitmap,
                        labyItem = item,
                        previewModel = effectiveModel,
                        applyModel = item.model,
                    ),
                )
            }
            merged
        }
    }
    val isLoadingSkins = if (isMicrosoftAccount) isLoadingLabySkins else isLoadingLocalSkins

    val modelOptions = listOf(
        stringResource(R.string.wardrobe_model_automatic),
        stringResource(R.string.wardrobe_model_classic),
        stringResource(R.string.wardrobe_model_slim),
    )
    val selectedModelIndex = when (account.skinVariant) {
        SkinModel.AUTO -> 0
        SkinModel.CLASSIC -> 1
        SkinModel.SLIM -> 2
    }
    val hasActiveCape = capes.any { it.active }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Top-Left Back button + Top-Right Refresh button and username chip
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            DomreiButton(
                text = stringResource(R.string.action_back),
                variant = DomreiButtonVariant.SECONDARY,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                contentSpacing = 5.dp,
                leadingContent = {
                    DomreiActionButtonIcon(iconRes = R.drawable.ic_back, size = 14.dp)
                },
                onClick = onBackClick,
            )

            Spacer(modifier = Modifier.width(8.dp))

            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isMicrosoftAccount) {
                    DomreiButton(
                        text = stringResource(R.string.action_refresh),
                        variant = DomreiButtonVariant.SECONDARY,
                        enabled = !isBusy && !isLoadingProfile && !isLoadingSkins,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                        fontSize = 12.sp,
                        contentSpacing = 5.dp,
                        leadingContent = {
                            if (isLoadingProfile || isLoadingSkins) {
                                CircularProgressIndicator(
                                    color = colors.accent,
                                    strokeWidth = 1.8.dp,
                                    modifier = Modifier.size(13.dp),
                                )
                            } else {
                                DomreiActionButtonIcon(iconRes = R.drawable.ic_refresh, size = 14.dp)
                            }
                        },
                        onClick = onRefreshClick,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(uiShapes.control)
                        .background(colors.surfaceCard)
                        .border(1.dp, colors.borderSubtle, uiShapes.control)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    if (skinHeadBitmap != null) {
                        Image(
                            bitmap = skinHeadBitmap,
                            contentDescription = account.username,
                            filterQuality = FilterQuality.None,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .size(18.dp)
                                .clip(uiShapes.badge),
                        )
                    }
                    Text(
                        text = account.username,
                        color = colors.textPrimary,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isBusy) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            strokeWidth = 1.8.dp,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
        }

        DomreiDivider()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    color = colors.errorText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // 1. Top: Current & Previous 3D Skins (static, no animation, horizontal scroll) + Upload
            DomreiCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = stringResource(R.string.wardrobe_skin_title),
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isLoadingSkins) {
                            Text(
                                text = stringResource(R.string.wardrobe_skins_loading),
                                color = colors.textSubtle,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    DomreiButton(
                        text = stringResource(
                            if (isBusy) R.string.wardrobe_skin_uploading else R.string.wardrobe_skin_upload,
                        ),
                        variant = DomreiButtonVariant.PRIMARY,
                        enabled = !isBusy && !isLoadingProfile,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        fontSize = 11.sp,
                        contentSpacing = 5.dp,
                        leadingContent = {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    color = colors.accent,
                                    strokeWidth = 1.8.dp,
                                    modifier = Modifier.size(12.dp),
                                )
                            } else {
                                DomreiActionButtonIcon(iconRes = R.drawable.ic_upload, size = 13.dp)
                            }
                        },
                        onClick = onUploadSkinClick,
                    )
                }

                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item(key = "__skin_current__") {
                        AccountWardrobeSkinTile(
                            label = stringResource(R.string.wardrobe_skin_current),
                            skinBitmap = skinBitmap,
                            skinModel = account.skinVariant,
                            selected = true,
                            enabled = !isBusy && !isLoadingProfile,
                            paused = isSuspended,
                            onClick = {},
                        )
                    }

                    items(
                        count = previousSkins.size,
                        key = { index -> previousSkins[index].key },
                    ) { index ->
                        val entry = previousSkins[index]
                        val resolvedBitmap = if (entry.labyItem != null) {
                            rememberLabySkinBitmapState(entry.labyItem)
                        } else {
                            entry.bitmap
                        }
                        AccountWardrobeSkinTile(
                            label = stringResource(R.string.wardrobe_skin_previous_format, index + 1),
                            skinBitmap = resolvedBitmap,
                            skinModel = entry.previewModel,
                            selected = false,
                            enabled = !isBusy && !isLoadingProfile && resolvedBitmap != null,
                            paused = isSuspended,
                            onClick = {
                                resolvedBitmap?.let { bmp ->
                                    onApplyPreviousSkin(bmp, entry.applyModel)
                                }
                            },
                        )
                    }
                }

                if (!isLoadingSkins && previousSkins.isEmpty()) {
                    val emptyText = if (isMicrosoftAccount && !skinHistoryError.isNullOrBlank()) {
                        skinHistoryError
                    } else {
                        stringResource(R.string.wardrobe_skins_empty)
                    }
                    val emptyColor = if (isMicrosoftAccount && !skinHistoryError.isNullOrBlank()) {
                        colors.errorText
                    } else {
                        colors.textMuted
                    }
                    Text(
                        text = emptyText,
                        color = emptyColor,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // 2. Middle: Select Automatic, Classic, Slim
            DomreiCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Text(
                    text = stringResource(R.string.wardrobe_skin_model_title),
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                DomreiSegmentedControl(
                    options = modelOptions,
                    selectedIndex = selectedModelIndex,
                    enabled = !isBusy && !isLoadingProfile,
                    onSelect = { index ->
                        val nextModel = when (index) {
                            1 -> SkinModel.CLASSIC
                            2 -> SkinModel.SLIM
                            else -> SkinModel.AUTO
                        }
                        onSelectSkinModel(nextModel)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 3. Bottom: Horizontal Cape List (Microsoft accounts only; offline accounts have no capes option)
            if (account.typeRes == R.string.account_type_microsoft) {
                DomreiCard(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.wardrobe_capes_title),
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isLoadingProfile) {
                            Text(
                                text = stringResource(R.string.wardrobe_capes_loading),
                                color = colors.textSubtle,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            )
                        }
                    }

                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        item(key = "__cape_none__") {
                            AccountWardrobeCapeTile(
                                label = stringResource(R.string.wardrobe_cape_none),
                                selected = !hasActiveCape,
                                enabled = !isBusy && !isLoadingProfile,
                                previewBitmap = null,
                                onClick = { onSelectCape(null) },
                            )
                        }

                        items(
                            items = capes,
                            key = { it.id },
                        ) { capeItem ->
                            val preview = rememberWardrobeCapePreviewState(capeItem.url)
                            AccountWardrobeCapeTile(
                                label = capeItem.alias,
                                selected = capeItem.active,
                                enabled = !isBusy && !isLoadingProfile,
                                previewBitmap = preview,
                                onClick = { onSelectCape(capeItem) },
                            )
                        }
                    }

                    if (!isLoadingProfile && capes.isEmpty()) {
                        Text(
                            text = stringResource(R.string.wardrobe_capes_empty),
                            color = colors.textMuted,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AccountWardrobeSkinTile(
    label: String,
    skinBitmap: Bitmap?,
    skinModel: SkinModel,
    selected: Boolean,
    enabled: Boolean,
    paused: Boolean,
    onClick: () -> Unit,
) {
    val colors = LauncherTheme.colors
    val uiColors = DomreiUiTheme.colors
    val uiShapes = DomreiUiTheme.shapes
    val tileBgState = animateColorAsState(
        targetValue = if (selected) uiColors.surfaceCardSelected else uiColors.surfaceControl,
        animationSpec = tween(160),
        label = "wardrobeSkinTileBg",
    )
    val tileBorderState = animateColorAsState(
        targetValue = if (selected) uiColors.borderSelected else uiColors.borderControl,
        animationSpec = tween(160),
        label = "wardrobeSkinTileBorder",
    )
    val labelColor by animateColorAsState(
        targetValue = when {
            !enabled && !selected -> colors.textDisabled
            selected -> colors.accent
            else -> colors.textSecondary
        },
        animationSpec = tween(160),
        label = "wardrobeSkinTileText",
    )
    val staticSkinConfig = remember(skinModel) {
        SkinViewerConfig(
            model = skinModel,
            animation = null,
            autoRotate = false,
            dragToRotate = false,
            allowPitch = false,
            pinchToZoom = false,
            doubleTapToReset = false,
            initialYaw = -18f,
            initialPitch = 6f,
            initialZoom = 1.34f,
            backgroundColor = LauncherColorTokens.TransparentArgb,
            transparentBackground = true,
            nameTag = null,
        )
    }

    Column(
        modifier = Modifier
            .width(74.dp)
            .domreiPressClickable(
                enabled = enabled && !selected,
                pressScale = 0.95f,
                onClick = onClick,
            )
            .domreiSurface(
                shape = uiShapes.control,
                backgroundColor = tileBgState,
                borderColor = tileBorderState,
            )
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(88.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (skinBitmap != null) {
                SkinViewer(
                    modifier = Modifier.fillMaxSize(),
                    skin = skinBitmap,
                    cape = null,
                    config = staticSkinConfig,
                    paused = paused,
                )
            } else {
                CircularProgressIndicator(
                    color = colors.accent,
                    strokeWidth = 1.8.dp,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Text(
            text = label,
            color = labelColor,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun AccountWardrobeCapeTile(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    previewBitmap: ImageBitmap?,
    onClick: () -> Unit,
) {
    val colors = LauncherTheme.colors
    val uiColors = DomreiUiTheme.colors
    val uiShapes = DomreiUiTheme.shapes
    val tileBgState = animateColorAsState(
        targetValue = if (selected) uiColors.surfaceCardSelected else uiColors.surfaceControl,
        animationSpec = tween(160),
        label = "wardrobeCapeTileBg",
    )
    val tileBorderState = animateColorAsState(
        targetValue = if (selected) uiColors.borderSelected else uiColors.borderControl,
        animationSpec = tween(160),
        label = "wardrobeCapeTileBorder",
    )
    val labelColor by animateColorAsState(
        targetValue = when {
            !enabled -> colors.textDisabled
            selected -> colors.accent
            else -> colors.textSecondary
        },
        animationSpec = tween(160),
        label = "wardrobeCapeTileText",
    )

    Column(
        modifier = Modifier
            .width(64.dp)
            .domreiPressClickable(
                enabled = enabled && !selected,
                pressScale = 0.95f,
                onClick = onClick,
            )
            .domreiSurface(
                shape = uiShapes.control,
                backgroundColor = tileBgState,
                borderColor = tileBorderState,
            )
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .width(26.dp)
                .height(42.dp)
                .clip(uiShapes.badge)
                .background(colors.surfaceInput)
                .border(1.dp, colors.borderSubtle, uiShapes.badge),
            contentAlignment = Alignment.Center,
        ) {
            if (previewBitmap != null) {
                Image(
                    bitmap = previewBitmap,
                    contentDescription = label,
                    filterQuality = FilterQuality.None,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    painter = painterResource(id = R.drawable.ic_cancel),
                    contentDescription = label,
                    tint = colors.textDim,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
        Text(
            text = label,
            color = labelColor,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
