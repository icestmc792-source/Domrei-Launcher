package com.domrei.launcher.ui.dialogs

import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.annotation.DrawableRes
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.domrei.launcher.minecraft.FabricLoaderVersionEntry
import com.domrei.launcher.minecraft.MinecraftVersionFilter
import com.domrei.launcher.minecraft.MinecraftVersionManifest
import com.domrei.launcher.minecraft.OfficialMinecraftApi
import com.domrei.launcher.ui.theme.LauncherColorTokens
import com.domrei.launcher.ui.theme.LauncherTheme
import com.domrei.launcher.ui.theme.colorToHsv
import com.domrei.launcher.ui.theme.formatColorHex
import com.domrei.launcher.ui.theme.hsvToColor
import com.domrei.launcher.ui.theme.parseHexColorOrNull
import com.domrei.uicomponents.DomreiBadge
import com.domrei.uicomponents.DomreiBadgeTone
import com.domrei.uicomponents.DomreiButton
import com.domrei.uicomponents.DomreiButtonVariant
import com.domrei.uicomponents.DomreiCard
import com.domrei.uicomponents.DomreiChip
import com.domrei.uicomponents.DomreiTextField
import com.domrei.uicomponents.DomreiUiTheme
import com.domrei.uicomponents.domreiPressClickable
import com.domrei.launcher.*
import com.domrei.launcher.launch.*
import com.domrei.launcher.ui.components.*
import com.domrei.launcher.ui.dialogs.*
import com.domrei.launcher.ui.panels.*
import com.domrei.launcher.R

@Composable
internal fun LauncherDialogOverlay(
    activeDialog: LauncherDialog?,
    displayedDialog: LauncherDialog?,
    dialogInputText: String,
    onDialogInputTextChange: (String) -> Unit,
    isMicrosoftLoginOpen: Boolean,
    accounts: List<LauncherAccount>,
    selectedAccountId: String,
    instances: List<LauncherInstance>,
    controlLayouts: List<ControlLayout>,
    activeInstallTask: InstanceInstallTask?,
    onDismissDialog: () -> Unit,
    onSelectOfflineAccount: () -> Unit,
    onSelectMicrosoftAccount: () -> Unit,
    onRenameAccountConfirm: (String, String) -> Unit,
    onConfirmRemoveAccount: (LauncherAccount) -> Unit,
    onConfirmRemoveInstance: (LauncherInstance) -> Unit,
    onAddControlLayoutConfirm: (String) -> Unit,
    onRenameControlLayoutConfirm: (String, String) -> Unit,
    onConfirmRemoveControlLayout: (ControlLayout) -> Unit,
    onConfirmRemoveBackground: (BackgroundItem) -> Unit,
    onAddOfflineAccountConfirm: (String) -> Unit,
    onInstallInstance: (InstanceLoaderType, String, String?, String) -> Unit,
    onApplyAccentColor: (Color) -> Unit,
    onCloseMicrosoftLogin: () -> Unit,
    onMicrosoftCodeCaptured: (String) -> Unit,
) {
    var isDialogInputFocused by remember(activeDialog) { mutableStateOf(false) }
    FullScreenBlurDialog(
        visible = activeDialog != null,
        isKeyboardActive = isDialogInputFocused,
        onDismiss = onDismissDialog,
    ) {
        when (val dialog = displayedDialog) {
            is LauncherDialog.RenameAccount -> {
                val trimmedName = dialogInputText.trim()
                val renameError = if (trimmedName.isEmpty()) {
                    null
                } else {
                    validateUsername(
                        username = trimmedName,
                        accounts = accounts,
                        ignoreAccountId = dialog.account.id,
                        accountTypeRes = dialog.account.typeRes,
                    )
                }
                LauncherTextInputDialogContent(
                    title = stringResource(R.string.rename_account),
                    value = dialogInputText,
                    onValueChange = onDialogInputTextChange,
                    confirmText = stringResource(R.string.action_save),
                    confirmIconRes = R.drawable.ic_check,
                    label = stringResource(R.string.label_username),
                    onFocusChange = { isDialogInputFocused = it },
                    errorText = renameError?.let { stringResource(it.messageRes) },
                    confirmEnabled = trimmedName.isNotEmpty() && renameError == null,
                    onCancel = onDismissDialog,
                    onConfirm = {
                        if (trimmedName.isNotEmpty() && renameError == null) {
                            onRenameAccountConfirm(dialog.account.id, trimmedName)
                        }
                    },
                )
            }
            is LauncherDialog.ConfirmRemoveAccount -> {
                LauncherConfirmDialogContent(
                    title = stringResource(R.string.dialog_confirm_remove_account_title),
                    message = stringResource(R.string.dialog_confirm_remove_account_message, dialog.account.username),
                    confirmText = stringResource(R.string.action_remove),
                    onCancel = onDismissDialog,
                    onConfirm = { onConfirmRemoveAccount(dialog.account) },
                )
            }
            is LauncherDialog.ConfirmRemoveInstance -> {
                LauncherConfirmDialogContent(
                    title = stringResource(R.string.dialog_confirm_remove_instance_title),
                    message = stringResource(R.string.dialog_confirm_remove_instance_message, dialog.instance.name),
                    confirmText = stringResource(R.string.action_remove),
                    onCancel = onDismissDialog,
                    onConfirm = { onConfirmRemoveInstance(dialog.instance) },
                )
            }
            is LauncherDialog.AddControlLayout -> {
                val trimmedName = dialogInputText.trim()
                val duplicate = trimmedName.isNotEmpty() && ControlLayoutStore.isControlLayoutNameTaken(
                    candidate = trimmedName,
                    existing = controlLayouts,
                )
                LauncherTextInputDialogContent(
                    title = stringResource(R.string.dialog_new_control_layout_title),
                    value = dialogInputText,
                    onValueChange = onDialogInputTextChange,
                    confirmText = stringResource(R.string.action_new),
                    confirmIconRes = R.drawable.ic_add,
                    label = stringResource(R.string.label_layout_name),
                    onFocusChange = { isDialogInputFocused = it },
                    errorText = if (duplicate) stringResource(R.string.error_layout_name_exists) else null,
                    confirmEnabled = trimmedName.isNotEmpty() && !duplicate,
                    onCancel = onDismissDialog,
                    onConfirm = {
                        if (trimmedName.isNotEmpty() && !duplicate) {
                            onAddControlLayoutConfirm(trimmedName)
                        }
                    },
                )
            }
            is LauncherDialog.RenameControlLayout -> {
                val trimmedName = dialogInputText.trim()
                val duplicate = trimmedName.isNotEmpty() && ControlLayoutStore.isControlLayoutNameTaken(
                    candidate = trimmedName,
                    existing = controlLayouts,
                    ignoreLayoutId = dialog.layout.id,
                )
                LauncherTextInputDialogContent(
                    title = stringResource(R.string.dialog_rename_control_layout_title),
                    value = dialogInputText,
                    onValueChange = onDialogInputTextChange,
                    confirmText = stringResource(R.string.action_save),
                    confirmIconRes = R.drawable.ic_check,
                    label = stringResource(R.string.label_layout_name),
                    onFocusChange = { isDialogInputFocused = it },
                    errorText = if (duplicate) stringResource(R.string.error_layout_name_exists) else null,
                    confirmEnabled = trimmedName.isNotEmpty() && !duplicate,
                    onCancel = onDismissDialog,
                    onConfirm = {
                        if (trimmedName.isNotEmpty() && !duplicate) {
                            onRenameControlLayoutConfirm(dialog.layout.id, trimmedName)
                        }
                    },
                )
            }
            is LauncherDialog.ConfirmRemoveControlLayout -> {
                LauncherConfirmDialogContent(
                    title = stringResource(R.string.dialog_confirm_remove_control_layout_title),
                    message = stringResource(R.string.dialog_confirm_remove_control_layout_message, dialog.layout.name),
                    confirmText = stringResource(R.string.action_remove),
                    onCancel = onDismissDialog,
                    onConfirm = { onConfirmRemoveControlLayout(dialog.layout) },
                )
            }
            is LauncherDialog.ConfirmRemoveBackground -> {
                LauncherConfirmDialogContent(
                    title = stringResource(R.string.dialog_confirm_remove_background_title),
                    message = stringResource(R.string.dialog_confirm_remove_background_message, dialog.background.name),
                    confirmText = stringResource(R.string.action_remove),
                    onCancel = onDismissDialog,
                    onConfirm = { onConfirmRemoveBackground(dialog.background) },
                )
            }
            is LauncherDialog.ChooseAccountType -> {
                ChooseAccountTypeDialogContent(
                    onSelectOffline = {
                        isDialogInputFocused = false
                        onSelectOfflineAccount()
                    },
                    onSelectMicrosoft = onSelectMicrosoftAccount,
                )
            }
            is LauncherDialog.AddOfflineAccount -> {
                val trimmedName = dialogInputText.trim()
                val addError = if (trimmedName.isEmpty()) {
                    null
                } else {
                    validateUsername(
                        username = trimmedName,
                        accounts = accounts,
                        accountTypeRes = R.string.account_type_offline,
                    )
                }
                LauncherTextInputDialogContent(
                    title = stringResource(R.string.dialog_add_offline_account_title),
                    value = dialogInputText,
                    onValueChange = onDialogInputTextChange,
                    confirmText = stringResource(R.string.action_add),
                    confirmIconRes = R.drawable.ic_add,
                    label = stringResource(R.string.label_username),
                    onFocusChange = { isDialogInputFocused = it },
                    errorText = addError?.let { stringResource(it.messageRes) },
                    confirmEnabled = trimmedName.isNotEmpty() && addError == null,
                    onCancel = onDismissDialog,
                    onConfirm = {
                        if (trimmedName.isNotEmpty() && addError == null) {
                            onAddOfflineAccountConfirm(trimmedName)
                        }
                    },
                )
            }
            is LauncherDialog.AddInstance -> {
                AddInstanceDialogContent(
                    onFocusChange = { isDialogInputFocused = it },
                    existingInstanceNames = buildSet {
                        instances.forEach { add(it.name) }
                        activeInstallTask?.instanceName?.let { add(it) }
                    },
                    onCancel = onDismissDialog,
                    onInstall = onInstallInstance,
                )
            }
            is LauncherDialog.PickAccentColor -> {
                AccentColorPickerDialogContent(
                    initialColor = dialog.initialColor,
                    onFocusChange = { isDialogInputFocused = it },
                    onCancel = onDismissDialog,
                    onApply = onApplyAccentColor,
                )
            }
            null -> Unit
        }
    }

    if (isMicrosoftLoginOpen) {
        MicrosoftLoginScreen(
            onClose = onCloseMicrosoftLogin,
            onCodeCaptured = onMicrosoftCodeCaptured,
        )
    }
}

@Composable
internal fun LauncherTextInputDialogContent(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    confirmText: String,
    label: String,
    confirmIconRes: Int? = null,
    onFocusChange: (Boolean) -> Unit = {},
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    errorText: String? = null,
    confirmEnabled: Boolean = true,
) {
    val colors = LauncherTheme.colors
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val modalShape = DomreiUiTheme.shapes.container
    Column(
        modifier = Modifier
            .width(320.dp)
            .clip(modalShape)
            .background(colors.dialogSurface)
            .border(1.dp, colors.borderModal, modalShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    // Tapping anywhere on the dialog card outside the text field closes the soft keyboard
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                },
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            color = colors.textPrimary,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
        )

        DomreiTextField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            errorText = errorText?.takeIf { it.isNotBlank() },
            onFocusChange = onFocusChange,
            onDone = {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DomreiButton(
                text = stringResource(R.string.action_cancel),
                variant = DomreiButtonVariant.SUBTLE,
                leadingContent = {
                    DomreiActionButtonIcon(iconRes = R.drawable.ic_cancel, size = 13.dp)
                },
                onClick = {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    onCancel()
                },
            )
            DomreiButton(
                text = confirmText,
                variant = DomreiButtonVariant.PRIMARY,
                enabled = confirmEnabled,
                leadingContent = confirmIconRes?.let { iconRes ->
                    { DomreiActionButtonIcon(iconRes = iconRes, size = 14.dp) }
                },
                onClick = {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    onConfirm()
                },
            )
        }
    }
}

@Composable
internal fun LauncherConfirmDialogContent(
    title: String,
    message: String,
    confirmText: String,
    confirmIconRes: Int? = R.drawable.ic_remove,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LauncherTheme.colors
    val modalShape = DomreiUiTheme.shapes.container

    Column(
        modifier = Modifier
            .width(320.dp)
            .clip(modalShape)
            .background(colors.dialogSurface)
            .border(1.dp, colors.borderModal, modalShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            color = colors.textPrimary,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
        )

        Text(
            text = message,
            color = colors.textSubtle,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.sp,
            ),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DomreiButton(
                text = stringResource(R.string.action_cancel),
                variant = DomreiButtonVariant.SUBTLE,
                leadingContent = {
                    DomreiActionButtonIcon(iconRes = R.drawable.ic_cancel, size = 13.dp)
                },
                onClick = onCancel,
            )
            DomreiButton(
                text = confirmText,
                variant = DomreiButtonVariant.DANGER,
                leadingContent = confirmIconRes?.let { iconRes ->
                    { DomreiActionButtonIcon(iconRes = iconRes, size = 14.dp) }
                },
                onClick = onConfirm,
            )
        }
    }
}

@Composable
internal fun ChooseAccountTypeDialogContent(
    onSelectOffline: () -> Unit,
    onSelectMicrosoft: () -> Unit,
) {
    val colors = LauncherTheme.colors
    val modalShape = DomreiUiTheme.shapes.container

    Column(
        modifier = Modifier
            .width(360.dp)
            .clip(modalShape)
            .background(colors.dialogSurface)
            .border(1.dp, colors.borderModal, modalShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.add_account),
            color = colors.textPrimary,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            ),
        )

        // Two options side by side: Left = Offline, Right = Microsoft
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Left Option: {disconnected_icon} Offline
            AccountTypeOptionCard(
                modifier = Modifier.weight(1f),
                iconRes = R.drawable.ic_offline,
                title = stringResource(R.string.account_type_offline_name),
                iconTint = colors.iconPrimary,
                onClick = onSelectOffline,
            )

            // Right Option: {Microsoft_logo} Microsoft
            AccountTypeOptionCard(
                modifier = Modifier.weight(1f),
                iconRes = R.drawable.ic_microsoft,
                title = stringResource(R.string.account_type_microsoft_name),
                iconTint = Color.Unspecified,
                onClick = onSelectMicrosoft,
            )
        }
    }
}

@Composable
internal fun AccountTypeOptionCard(
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int,
    title: String,
    iconTint: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    val colors = LauncherTheme.colors

    DomreiCard(
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 18.dp, horizontal = 12.dp),
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = title,
                tint = iconTint,
                modifier = Modifier.size(36.dp),
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = title,
                color = colors.textPrimary,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun MicrosoftLoginScreen(
    onClose: () -> Unit,
    onCodeCaptured: (String) -> Unit,
) {
    val colors = LauncherTheme.colors
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isLoadingPage by remember { mutableStateOf(true) }

    BackHandler(enabled = true) {
        if (webViewRef?.canGoBack() == true) {
            webViewRef?.goBack()
        } else {
            onClose()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF1E1E1E)),
    ) {
        // Full-screen WebView
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        setSupportZoom(true)
                        builtInZoomControls = true
                        displayZoomControls = false
                        userAgentString = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                    }
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                    clearHistory()
                    clearCache(true)
                    clearFormData()

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                            if (MicrosoftAuthenticator.isRedirectUrl(url)) {
                                val code = MicrosoftAuthenticator.extractCode(url)
                                if (!code.isNullOrBlank()) {
                                    view.stopLoading()
                                    onCodeCaptured(code)
                                    return true
                                }
                                if (url.contains("error=") || url.contains("res=cancel")) {
                                    onClose()
                                    return true
                                }
                            }
                            return false
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            isLoadingPage = true
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            isLoadingPage = false
                        }
                    }

                    loadUrl(MicrosoftAuthenticator.LOGIN_URL)
                    webViewRef = this
                }
            },
        )

        // Page Loading Progress Bar at top edge
        if (isLoadingPage) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .align(Alignment.TopCenter),
                color = colors.accent,
                trackColor = colors.transparent,
            )
        }

        // Floating Close Button at top-right (48dp touch target around 36dp visual button)
        val closeShape = DomreiUiTheme.shapes.control
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 10.dp, end = 10.dp)
                .size(48.dp)
                .domreiPressClickable(
                    pressScale = 0.90f,
                    role = Role.Button,
                    onClick = onClose,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(closeShape)
                    .background(Color(0x99000000))
                    .border(1.dp, Color(0x33FFFFFF), closeShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_cancel),
                    contentDescription = stringResource(R.string.action_cancel),
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

internal fun Modifier.pointerDragPosition(
    onPosition: (Offset, IntSize) -> Unit,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        down.consume()
        onPosition(down.position, size)
        drag(down.id) { change ->
            change.consume()
            onPosition(change.position, size)
        }
    }
}

@Composable
internal fun AccentColorPickerDialogContent(
    initialColor: Color,
    title: String = stringResource(R.string.dialog_color_picker_title),
    onFocusChange: (Boolean) -> Unit = {},
    onCancel: () -> Unit,
    onApply: (Color) -> Unit,
) {
    val colors = LauncherTheme.colors
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // Keep preview state local so scrubbing never recomposes the root theme or invalidates
    // the full-screen blur behind the modal dialog.
    val initialHsv = remember(initialColor) { colorToHsv(initialColor) }
    var hue by remember(initialColor) { androidx.compose.runtime.mutableFloatStateOf(initialHsv[0]) }
    var saturation by remember(initialColor) { androidx.compose.runtime.mutableFloatStateOf(initialHsv[1]) }
    var brightness by remember(initialColor) { androidx.compose.runtime.mutableFloatStateOf(initialHsv[2]) }
    var previewColor by remember(initialColor) { mutableStateOf(initialColor) }
    var hexInput by remember(initialColor) { mutableStateOf(formatColorHex(initialColor)) }

    fun updateFromHsv(newH: Float = hue, newS: Float = saturation, newV: Float = brightness) {
        val normalizedH = ((newH % 360f) + 360f) % 360f
        val clampedS = newS.coerceIn(0f, 1f)
        val clampedV = newV.coerceIn(0f, 1f)
        if (normalizedH == hue && clampedS == saturation && clampedV == brightness) return
        hue = normalizedH
        saturation = clampedS
        brightness = clampedV
        val picked = hsvToColor(normalizedH, clampedS, clampedV)
        previewColor = picked
        val nextHex = formatColorHex(picked)
        if (hexInput != nextHex) {
            hexInput = nextHex
        }
    }

    val valueMaskBrush = remember {
        Brush.verticalGradient(listOf(LauncherColorTokens.Transparent, LauncherColorTokens.Black))
    }
    val hueSpectrumBrush = remember {
        Brush.horizontalGradient(LauncherColorTokens.HueSpectrum)
    }

    val uiShapes = DomreiUiTheme.shapes
    val modalShape = uiShapes.container
    Column(
        modifier = Modifier
            .width(460.dp)
            .clip(modalShape)
            .background(colors.dialogSurface)
            .border(1.dp, colors.borderModal, modalShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                },
            )
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )

            // Instant local color comparison preview badge (previous -> selected)
            val swatchPillShape = uiShapes.badge
            Row(
                modifier = Modifier
                    .clip(swatchPillShape)
                    .border(1.dp, colors.borderModal, swatchPillShape),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(24.dp)
                        .height(20.dp)
                        .background(initialColor),
                )
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(20.dp)
                        .background(previewColor),
                )
            }
        }

        // Interactive 2D Saturation x Value gradient + Hue spectrum + Hex
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 2D Saturation (X) x Brightness (Y) Square
            val pureHueColor = remember(hue) { hsvToColor(hue, 1f, 1f) }
            val huePadBrush = remember(pureHueColor) {
                Brush.horizontalGradient(listOf(LauncherColorTokens.White, pureHueColor))
            }
            val padShape = uiShapes.container
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(132.dp)
                    .clip(padShape)
                    .border(1.dp, colors.borderButton, padShape)
                    .pointerDragPosition { pos, padSize ->
                        if (padSize.width > 0 && padSize.height > 0) {
                            val sx = (pos.x / padSize.width.toFloat()).coerceIn(0f, 1f)
                            val vy = 1f - (pos.y / padSize.height.toFloat()).coerceIn(0f, 1f)
                            updateFromHsv(newS = sx, newV = vy)
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRect(brush = huePadBrush)
                    drawRect(brush = valueMaskBrush)
                    val cx = saturation * size.width
                    val cy = (1f - brightness) * size.height
                    drawCircle(
                        color = colors.black.copy(alpha = 0.55f),
                        radius = 8.dp.toPx(),
                        center = Offset(cx, cy),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
                    )
                    drawCircle(
                        color = colors.white,
                        radius = 6.5.dp.toPx(),
                        center = Offset(cx, cy),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
                    )
                }
            }

            // Right Controls: Hue bar + Hex input
            Column(
                modifier = Modifier.width(196.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.dialog_color_picker_hue),
                    color = colors.textMuted,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )

                val hueShape = uiShapes.control
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                        .clip(hueShape)
                        .border(1.dp, colors.borderButton, hueShape)
                        .pointerDragPosition { pos, barSize ->
                            if (barSize.width > 0) {
                                val h = (pos.x / barSize.width.toFloat()).coerceIn(0f, 1f) * 360f
                                updateFromHsv(newH = h)
                            }
                        },
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawRect(brush = hueSpectrumBrush)
                        val thumbX = (hue / 360f).coerceIn(0f, 1f) * size.width
                        drawCircle(
                            color = colors.black.copy(alpha = 0.50f),
                            radius = 7.dp.toPx(),
                            center = Offset(thumbX, size.height * 0.5f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
                        )
                        drawCircle(
                            color = colors.white,
                            radius = 5.5.dp.toPx(),
                            center = Offset(thumbX, size.height * 0.5f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
                        )
                    }
                }

                // Hex input using DomreiTextField tinted to previewColor
                DomreiUiTheme(
                    colors = DomreiUiTheme.colors.copy(
                        accent = previewColor,
                    ),
                ) {
                    DomreiTextField(
                        value = hexInput,
                        onValueChange = { next ->
                            val filtered = next.uppercase().filter { it == '#' || it in '0'..'9' || it in 'A'..'F' }.take(9)
                            hexInput = filtered
                            parseHexColorOrNull(filtered)?.let { parsed ->
                                val hsv = colorToHsv(parsed)
                                if (hsv[1] > 0.01f && hsv[2] > 0.01f) {
                                    hue = hsv[0]
                                }
                                saturation = hsv[1]
                                brightness = hsv[2]
                                previewColor = parsed
                            }
                        },
                        label = stringResource(R.string.dialog_color_picker_hex_label),
                        onFocusChange = onFocusChange,
                        onDone = {
                            focusManager.clearFocus(force = true)
                            keyboardController?.hide()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Bottom actions: Cancel (left) + Apply (right)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DomreiButton(
                text = stringResource(R.string.action_cancel),
                variant = DomreiButtonVariant.SUBTLE,
                leadingContent = {
                    DomreiActionButtonIcon(iconRes = R.drawable.ic_cancel, size = 13.dp)
                },
                onClick = {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    onCancel()
                },
            )

            DomreiUiTheme(
                colors = DomreiUiTheme.colors.copy(
                    accent = if (previewColor.luminance() < 0.22f) colors.textPrimary else previewColor,
                    surfaceControlSelected = previewColor.copy(alpha = 0.22f),
                    borderSelected = previewColor.copy(alpha = 0.58f),
                ),
            ) {
                DomreiButton(
                    text = stringResource(R.string.action_apply),
                    variant = DomreiButtonVariant.PRIMARY,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    leadingContent = {
                        DomreiActionButtonIcon(iconRes = R.drawable.ic_check, size = 14.dp)
                    },
                    onClick = {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        onApply(previewColor)
                    },
                )
            }
        }
    }
}

/**
 * Multi-step dialog content for "Add Instance":
 * - Step 1: Select Instance Type `[ ({instance} Vanilla)   ({iconfabric} Fabric)   (Other (Not yet)) ]`
 * - Step 2: Select Minecraft Version (bigger dialog, Back button on left, Next on right)
 * - Step 3: Select Fabric Loader Version (if Fabric; bigger dialog, Back button on left, Next on right)
 * - Step 4: Enter Instance Name (Back button on left, Install button on right)
 */
@Composable
internal fun AddInstanceDialogContent(
    onFocusChange: (Boolean) -> Unit = {},
    onCancel: () -> Unit,
    existingInstanceNames: Set<String> = emptySet(),
    onInstall: (loaderType: InstanceLoaderType, mcVersion: String, loaderVersion: String?, instanceName: String) -> Unit,
) {
    val colors = LauncherTheme.colors
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    var currentStep by remember { mutableStateOf<AddInstanceStep>(AddInstanceStep.SelectType) }
    var selectedFilter by remember { mutableStateOf(MinecraftVersionFilter.RELEASE) }
    var selectedMcVersion by remember { mutableStateOf("") }
    var selectedLoaderVersion by remember { mutableStateOf("") }
    var instanceNameInput by remember { mutableStateOf("") }

    // Official Mojang manifest & Fabric supported game versions state
    var versionManifest by remember { mutableStateOf<MinecraftVersionManifest?>(null) }
    var fabricGameVersions by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isLoadingVersions by remember { mutableStateOf(false) }
    var versionsError by remember { mutableStateOf<String?>(null) }
    var manifestReloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(manifestReloadKey) {
        isLoadingVersions = true
        versionsError = null
        val manifestResult = OfficialMinecraftApi.fetchVersionManifest(forceRefresh = manifestReloadKey > 0)
        val fabricGamesResult = OfficialMinecraftApi.fetchFabricGameVersions(forceRefresh = manifestReloadKey > 0)
        manifestResult.onSuccess { manifest ->
            versionManifest = manifest
        }.onFailure { err ->
            versionsError = err.message ?: context.getString(R.string.error_loading_versions)
        }
        fabricGamesResult.onSuccess { supported ->
            fabricGameVersions = supported
        }
        isLoadingVersions = false
    }

    // Fabric Loader versions state for the chosen Minecraft version
    val activeLoaderStepMcVersion = (currentStep as? AddInstanceStep.SelectLoaderVersion)?.mcVersion
    var fabricLoaders by remember { mutableStateOf<List<FabricLoaderVersionEntry>>(emptyList()) }
    var isLoadingLoaders by remember { mutableStateOf(false) }
    var loadersError by remember { mutableStateOf<String?>(null) }
    var loaderReloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(activeLoaderStepMcVersion, loaderReloadKey) {
        val mcVer = activeLoaderStepMcVersion ?: return@LaunchedEffect
        isLoadingLoaders = true
        loadersError = null
        OfficialMinecraftApi.fetchFabricLoaders(mcVer)
            .onSuccess { list ->
                fabricLoaders = list
                if (list.isNotEmpty() && list.none { it.version == selectedLoaderVersion }) {
                    selectedLoaderVersion = list.firstOrNull { it.stable }?.version ?: list.first().version
                }
            }
            .onFailure { err ->
                loadersError = err.message ?: context.getString(R.string.error_loading_versions)
            }
        isLoadingLoaders = false
    }

    // Smoothly morph dialog width so version selection is much bigger and roomier
    val modalWidth by animateDpAsState(
        targetValue = when (currentStep) {
            is AddInstanceStep.SelectMinecraftVersion,
            is AddInstanceStep.SelectLoaderVersion -> 520.dp
            is AddInstanceStep.SelectType -> 420.dp
            is AddInstanceStep.EnterInstanceName -> 380.dp
        },
        animationSpec = spring(
            dampingRatio = 0.80f,
            stiffness = 360f,
        ),
        label = "addInstanceModalWidth",
    )

    val modalShape = DomreiUiTheme.shapes.container
    Box(
        modifier = Modifier
            .width(modalWidth)
            .clip(modalShape)
            .background(colors.dialogSurface)
            .border(1.dp, colors.borderModal, modalShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                },
            )
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        AnimatedContent(
            targetState = currentStep,
            transitionSpec = {
                val forward = targetState.stepIndex >= initialState.stepIndex
                (fadeIn(animationSpec = tween(220, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(
                        animationSpec = spring(dampingRatio = 0.80f, stiffness = 380f),
                        initialOffsetX = { fullWidth -> if (forward) fullWidth / 3 else -fullWidth / 3 },
                    ) +
                    scaleIn(initialScale = 0.94f, animationSpec = tween(220)))
                    .togetherWith(
                        fadeOut(animationSpec = tween(150, easing = FastOutSlowInEasing)) +
                            slideOutHorizontally(
                                animationSpec = tween(170, easing = FastOutSlowInEasing),
                                targetOffsetX = { fullWidth -> if (forward) -fullWidth / 3 else fullWidth / 3 },
                            ) +
                            scaleOut(targetScale = 0.94f, animationSpec = tween(150)),
                    )
                    .using(SizeTransform(clip = false))
            },
            label = "addInstanceStepAnimatedContent",
        ) { step ->
            when (step) {
                is AddInstanceStep.SelectType -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.select_instance_type),
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )

                        // Row of [{instance} Vanilla]  [{iconfabric} Fabric]  [Horizon]  [Other (Not yet)]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            InstanceLoaderType.entries.filter { it == InstanceLoaderType.HORIZON }.forEach { loaderType ->
                                val title = stringResource(loaderType.titleRes)
                                val enabled = loaderType.enabled
                                DomreiCard(
                                    modifier = Modifier.weight(1f),
                                    onClick = if (enabled) {
                                        {
                                            currentStep = AddInstanceStep.SelectMinecraftVersion(loaderType)
                                        }
                                    } else {
                                        null
                                    },
                                    contentPadding = PaddingValues(vertical = 18.dp, horizontal = 8.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        InstanceLoaderIcon(
                                            loaderType = loaderType,
                                            contentDescription = title,
                                            defaultTint = if (enabled) colors.iconPrimary else colors.iconDisabled,
                                            modifier = Modifier.size(30.dp),
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = title,
                                            color = if (enabled) colors.textPrimary else colors.textDisabled,
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontSize = 13.sp,
                                                fontWeight = if (enabled) FontWeight.Bold else FontWeight.Medium,
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DomreiButton(
                                text = stringResource(R.string.action_cancel),
                                variant = DomreiButtonVariant.SUBTLE,
                                leadingContent = {
                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_cancel, size = 13.dp)
                                },
                                onClick = onCancel,
                            )
                        }
                    }
                }

                is AddInstanceStep.SelectMinecraftVersion -> {
                    val loaderTitle = stringResource(step.loaderType.titleRes)
                    fun versionsForFilter(filter: MinecraftVersionFilter) =
                        versionManifest?.versions.orEmpty().filter { entry ->
                            val matchesType = entry.matchesFilter(filter)
                            val matchesLoader = if (step.loaderType == InstanceLoaderType.FABRIC && fabricGameVersions.isNotEmpty()) {
                                entry.id in fabricGameVersions
                            } else {
                                true
                            }
                            matchesType && matchesLoader
                        }

                    val filteredVersions = remember(
                        versionManifest,
                        selectedFilter,
                        step.loaderType,
                        fabricGameVersions,
                    ) {
                        versionsForFilter(selectedFilter)
                    }

                    LaunchedEffect(filteredVersions) {
                        if (filteredVersions.isEmpty()) {
                            selectedMcVersion = ""
                        } else if (filteredVersions.none { it.id == selectedMcVersion }) {
                            selectedMcVersion = filteredVersions.first().id
                        }
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.select_minecraft_version),
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            DomreiBadge(
                                text = loaderTitle,
                                tone = DomreiBadgeTone.ACCENT,
                                leadingContent = {
                                    InstanceLoaderIcon(
                                        loaderType = step.loaderType,
                                        contentDescription = loaderTitle,
                                        defaultTint = colors.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                        }

                        // Version Type Filter Chips: Release | Snapshot | Beta / Alpha
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val filterTabs = listOf(
                                MinecraftVersionFilter.RELEASE to R.string.version_filter_release,
                                MinecraftVersionFilter.SNAPSHOT to R.string.version_filter_snapshot,
                                MinecraftVersionFilter.OLD to R.string.version_filter_beta_alpha,
                            )
                            filterTabs.forEach { (filter, labelRes) ->
                                DomreiChip(
                                    label = stringResource(labelRes),
                                    selected = selectedFilter == filter,
                                    onClick = { selectedFilter = filter },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(215.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                isLoadingVersions && versionManifest == null -> {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            color = colors.accent,
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(28.dp),
                                        )
                                        Text(
                                            text = stringResource(R.string.loading_versions),
                                            color = colors.textSubtle,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        )
                                    }
                                }
                                versionsError != null && versionManifest == null -> {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    ) {
                                        Text(
                                            text = versionsError ?: stringResource(R.string.error_loading_versions),
                                            color = colors.errorText,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        DomreiButton(
                                            text = stringResource(R.string.action_retry),
                                            variant = DomreiButtonVariant.PRIMARY,
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                                            leadingContent = {
                                                DomreiActionButtonIcon(iconRes = R.drawable.ic_retry, size = 14.dp)
                                            },
                                            onClick = { manifestReloadKey++ },
                                        )
                                    }
                                }
                                else -> {
                                    AnimatedContent(
                                        targetState = selectedFilter,
                                        transitionSpec = {
                                            smoothDirectionalSwitchSpec(
                                                horizontal = true,
                                                forward = targetState.ordinal >= initialState.ordinal,
                                            )
                                        },
                                        label = "versionFilterAnimatedContent",
                                        modifier = Modifier.fillMaxSize(),
                                    ) { activeFilter ->
                                        val versionsForActiveFilter = remember(
                                            versionManifest,
                                            activeFilter,
                                            step.loaderType,
                                            fabricGameVersions,
                                        ) {
                                            versionsForFilter(activeFilter)
                                        }

                                        if (versionsForActiveFilter.isEmpty()) {
                                            Box(
                                                modifier = Modifier.fillMaxSize(),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.no_versions_for_filter),
                                                    color = colors.textDim,
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                                )
                                            }
                                        } else {
                                            LazyColumn(
                                                modifier = Modifier.fillMaxSize(),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                items(
                                                    items = versionsForActiveFilter,
                                                    key = { it.id },
                                                ) { entry ->
                                                    val version = entry.id
                                                    val isSelected = version == selectedMcVersion
                                                    val releaseDateLabel = remember(entry.releaseTime) {
                                                        OfficialMinecraftApi.formatReleaseDate(entry.releaseTime)
                                                    }
                                                    VersionSelectionRow(
                                                        label = version,
                                                        releaseDate = releaseDateLabel,
                                                        isSelected = isSelected,
                                                        onClick = {
                                                            selectedMcVersion = version
                                                            if (step.loaderType == InstanceLoaderType.FABRIC) {
                                                                currentStep = AddInstanceStep.SelectLoaderVersion(
                                                                    loaderType = step.loaderType,
                                                                    mcVersion = version,
                                                                )
                                                            } else {
                                                                instanceNameInput = context.getString(step.loaderType.defaultNameFormatRes, version)
                                                                currentStep = AddInstanceStep.EnterInstanceName(
                                                                    loaderType = step.loaderType,
                                                                    mcVersion = version,
                                                                    loaderVersion = null,
                                                                )
                                                            }
                                                        },
                                                        leadingIcon = { tint ->
                                                            Icon(
                                                                painter = painterResource(id = R.drawable.ic_instances),
                                                                contentDescription = version,
                                                                tint = tint,
                                                                modifier = Modifier.size(20.dp),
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

                        // Left: Back button; Right: Next button
                        val canProceed = selectedMcVersion.isNotEmpty()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DomreiButton(
                                text = stringResource(R.string.action_back),
                                variant = DomreiButtonVariant.SUBTLE,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                                leadingContent = {
                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_back, size = 14.dp)
                                },
                                onClick = { currentStep = AddInstanceStep.SelectType },
                            )
                            DomreiButton(
                                text = stringResource(R.string.action_next),
                                variant = DomreiButtonVariant.PRIMARY,
                                enabled = canProceed,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                                trailingContent = {
                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_next, size = 14.dp)
                                },
                                onClick = {
                                    if (step.loaderType == InstanceLoaderType.FABRIC) {
                                        currentStep = AddInstanceStep.SelectLoaderVersion(
                                            loaderType = step.loaderType,
                                            mcVersion = selectedMcVersion,
                                        )
                                    } else {
                                        instanceNameInput = context.getString(step.loaderType.defaultNameFormatRes, selectedMcVersion)
                                        currentStep = AddInstanceStep.EnterInstanceName(
                                            loaderType = step.loaderType,
                                            mcVersion = selectedMcVersion,
                                            loaderVersion = null,
                                        )
                                    }
                                },
                            )
                        }
                    }
                }

                is AddInstanceStep.SelectLoaderVersion -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.select_loader_version),
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            DomreiBadge(
                                text = step.mcVersion,
                                tone = DomreiBadgeTone.ACCENT,
                                leadingContent = {
                                    InstanceLoaderIcon(
                                        loaderType = InstanceLoaderType.FABRIC,
                                        contentDescription = step.mcVersion,
                                        defaultTint = colors.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(235.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                isLoadingLoaders -> {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            color = colors.accent,
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(28.dp),
                                        )
                                        Text(
                                            text = stringResource(R.string.loading_fabric_loaders),
                                            color = colors.white.copy(alpha = 0.80f),
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        )
                                    }
                                }
                                loadersError != null && fabricLoaders.isEmpty() -> {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    ) {
                                        Text(
                                            text = loadersError ?: stringResource(R.string.error_loading_versions),
                                            color = colors.errorText,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        DomreiButton(
                                            text = stringResource(R.string.action_retry),
                                            variant = DomreiButtonVariant.PRIMARY,
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                                            leadingContent = {
                                                DomreiActionButtonIcon(iconRes = R.drawable.ic_retry, size = 14.dp)
                                            },
                                            onClick = { loaderReloadKey++ },
                                        )
                                    }
                                }
                                fabricLoaders.isEmpty() -> {
                                    Text(
                                        text = stringResource(R.string.no_versions_for_filter),
                                        color = colors.white.copy(alpha = 0.70f),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                    )
                                }
                                else -> {
                                    LazyColumn(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        items(
                                            items = fabricLoaders,
                                            key = { it.version },
                                        ) { loaderEntry ->
                                            val loaderVer = loaderEntry.version
                                            val isSelected = loaderVer == selectedLoaderVersion
                                            val releaseDateLabel = remember(loaderEntry.releaseTime) {
                                                OfficialMinecraftApi.formatReleaseDate(loaderEntry.releaseTime)
                                            }
                                            VersionSelectionRow(
                                                label = loaderVer,
                                                releaseDate = releaseDateLabel,
                                                isSelected = isSelected,
                                                onClick = {
                                                    selectedLoaderVersion = loaderVer
                                                    instanceNameInput = context.getString(R.string.instance_fabric_short_format, step.mcVersion)
                                                    currentStep = AddInstanceStep.EnterInstanceName(
                                                        loaderType = step.loaderType,
                                                        mcVersion = step.mcVersion,
                                                        loaderVersion = loaderVer,
                                                    )
                                                },
                                                leadingIcon = { tint ->
                                                    InstanceLoaderIcon(
                                                        loaderType = InstanceLoaderType.FABRIC,
                                                        contentDescription = loaderVer,
                                                        defaultTint = tint,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Left: Back button; Right: Next button
                        val canProceedLoader = selectedLoaderVersion.isNotEmpty()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DomreiButton(
                                text = stringResource(R.string.action_back),
                                variant = DomreiButtonVariant.SUBTLE,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                                leadingContent = {
                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_back, size = 14.dp)
                                },
                                onClick = {
                                    currentStep = AddInstanceStep.SelectMinecraftVersion(step.loaderType)
                                },
                            )
                            DomreiButton(
                                text = stringResource(R.string.action_next),
                                variant = DomreiButtonVariant.PRIMARY,
                                enabled = canProceedLoader,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                                trailingContent = {
                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_next, size = 14.dp)
                                },
                                onClick = {
                                    instanceNameInput = context.getString(R.string.instance_fabric_short_format, step.mcVersion)
                                    currentStep = AddInstanceStep.EnterInstanceName(
                                        loaderType = step.loaderType,
                                        mcVersion = step.mcVersion,
                                        loaderVersion = selectedLoaderVersion,
                                    )
                                },
                            )
                        }
                    }
                }

                is AddInstanceStep.EnterInstanceName -> {
                    val badgeText = if (step.loaderType == InstanceLoaderType.FABRIC && step.loaderVersion != null) {
                        context.getString(R.string.instance_fabric_format, step.mcVersion, step.loaderVersion)
                    } else {
                        step.mcVersion
                    }
                    // Install stays disabled while the name is empty; typed names must also be unique.
                    val trimmedInstanceName = instanceNameInput.trim()
                    val isDuplicateName = trimmedInstanceName.isNotEmpty() &&
                        existingInstanceNames.any { it.equals(trimmedInstanceName, ignoreCase = true) }
                    val canInstall = trimmedInstanceName.isNotEmpty() && !isDuplicateName

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.enter_instance_name),
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            DomreiBadge(
                                text = badgeText,
                                tone = DomreiBadgeTone.ACCENT,
                                leadingContent = {
                                    InstanceLoaderIcon(
                                        loaderType = step.loaderType,
                                        contentDescription = badgeText,
                                        defaultTint = colors.accent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                },
                            )
                        }

                        DomreiTextField(
                            value = instanceNameInput,
                            onValueChange = { instanceNameInput = it },
                            label = stringResource(R.string.label_instance_name),
                            errorText = if (isDuplicateName) stringResource(R.string.instance_name_duplicate) else null,
                            onFocusChange = onFocusChange,
                            onDone = {
                                focusManager.clearFocus(force = true)
                                keyboardController?.hide()
                                onFocusChange(false)
                            },
                        )

                        // Left: Back button; Right: Install button
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DomreiButton(
                                text = stringResource(R.string.action_back),
                                variant = DomreiButtonVariant.SUBTLE,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                                leadingContent = {
                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_back, size = 14.dp)
                                },
                                onClick = {
                                    focusManager.clearFocus(force = true)
                                    keyboardController?.hide()
                                    onFocusChange(false)
                                    currentStep = if (step.loaderType == InstanceLoaderType.FABRIC) {
                                        AddInstanceStep.SelectLoaderVersion(step.loaderType, step.mcVersion)
                                    } else {
                                        AddInstanceStep.SelectMinecraftVersion(step.loaderType)
                                    }
                                },
                            )
                            DomreiButton(
                                text = stringResource(R.string.action_install),
                                variant = DomreiButtonVariant.PRIMARY,
                                enabled = canInstall,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                                leadingContent = {
                                    DomreiActionButtonIcon(iconRes = R.drawable.ic_install, size = 14.dp)
                                },
                                onClick = {
                                    focusManager.clearFocus(force = true)
                                    keyboardController?.hide()
                                    onFocusChange(false)
                                    onInstall(
                                        step.loaderType,
                                        step.mcVersion,
                                        step.loaderVersion,
                                        instanceNameInput,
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
