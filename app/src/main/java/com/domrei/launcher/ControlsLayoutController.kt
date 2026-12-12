package com.domrei.launcher

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.domrei.launcher.ui.components.PlayExpandEasing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Stable
internal class ControlsLayoutController(
    private val store: ControlLayoutStore?,
    private val coroutineScope: CoroutineScope,
    private val context: Context,
    private val ui: LauncherUiTaskState,
    private val onLaunchPicker: () -> Unit,
) {
    var layouts by mutableStateOf<List<ControlLayout>>(
        if (store == null) listOf(ControlLayout("preview_default", "Default")) else emptyList(),
    )
        private set

    var selectedLayoutId by mutableStateOf(if (store == null) "preview_default" else "")
        private set

    var isImportingLayout by mutableStateOf(false)
        private set

    var layoutImportError by mutableStateOf<String?>(null)
        private set

    var dynamicGestures by mutableStateOf(HorizonGraphics.gestureEnabled(context))
        private set

    fun updateDynamicGestures(enabled: Boolean) {
        if (dynamicGestures == enabled) return
        dynamicGestures = enabled
        HorizonGraphics.setGestureEnabled(context, enabled)
    }

    suspend fun loadInitial() {
        val activeStore = store ?: return
        val (loaded, selected) = withContext(Dispatchers.IO) {
            val all = activeStore.loadLayouts()
            val sel = activeStore.loadSelectedLayoutId()
            val effectiveSel = if (all.any { it.id == sel }) sel else all.firstOrNull()?.id.orEmpty()
            all to effectiveSel
        }
        layouts = loaded
        selectedLayoutId = selected
    }

    fun selectLayout(layout: ControlLayout) {
        selectedLayoutId = layout.id
        layoutImportError = null
        val activeStore = store ?: return
        coroutineScope.launch(Dispatchers.IO) {
            activeStore.saveSelectedLayoutId(layout.id)
        }
    }

    fun createLayout(name: String) {
        val activeStore = store ?: return
        val trimmed = ControlLayoutStore.validateControlLayoutName(name) ?: return
        coroutineScope.launch {
            val created = withContext(Dispatchers.IO) { activeStore.createLayout(trimmed) }
            val updated = withContext(Dispatchers.IO) { activeStore.loadLayouts() }
            layouts = updated
            selectedLayoutId = created.id
            layoutImportError = null
        }
    }

    fun renameLayout(layoutId: String, newName: String) {
        val activeStore = store ?: return
        val trimmed = ControlLayoutStore.validateControlLayoutName(newName) ?: return
        coroutineScope.launch {
            val updated = withContext(Dispatchers.IO) { activeStore.renameLayout(layoutId, trimmed) }
            layouts = updated
        }
    }

    fun removeLayout(layout: ControlLayout) {
        val activeStore = store ?: return
        coroutineScope.launch {
            val (remaining, nextSelected) = withContext(Dispatchers.IO) {
                activeStore.removeLayout(layout.id)
            }
            layouts = remaining
            selectedLayoutId = nextSelected
        }
    }

    fun importFromUri(uri: Uri?) {
        val activeStore = store ?: return
        if (uri == null || isImportingLayout) return
        coroutineScope.launch {
            isImportingLayout = true
            layoutImportError = null
            activeStore.importLayoutUri(uri)
                .onSuccess { imported ->
                    val updated = withContext(Dispatchers.IO) { activeStore.loadLayouts() }
                    layouts = updated
                    selectedLayoutId = imported.id
                    Toast.makeText(
                        context,
                        context.getString(R.string.settings_controls_import_success_format, imported.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    layoutImportError = err.message ?: context.getString(R.string.settings_controls_import_failed)
                }
            isImportingLayout = false
        }
    }

    fun openEditor(layout: ControlLayout, anchorPosInRoot: Offset?, anchorSizePx: IntSize?) {
        coroutineScope.launch {
            launchControlLayoutEditorWithTransition(
                context = context,
                ui = ui,
                layout = layout,
                anchorPosInRoot = anchorPosInRoot,
                anchorSizePx = anchorSizePx,
            )
        }
    }

    fun toSettingsState(): ControlsSettingsState = ControlsSettingsState(
        layouts = layouts,
        selectedLayoutId = selectedLayoutId,
        onSelectLayout = ::selectLayout,
        onImportLayoutClick = onLaunchPicker,
        onNewLayoutClick = {
            ui.dialogInputText = ""
            ui.activeDialog = LauncherDialog.AddControlLayout
        },
        onEditLayout = ::openEditor,
        onRequestRenameLayout = { layout ->
            ui.dialogInputText = layout.name
            ui.activeDialog = LauncherDialog.RenameControlLayout(layout)
        },
        onRequestRemoveLayout = { layout ->
            ui.activeDialog = LauncherDialog.ConfirmRemoveControlLayout(layout)
        },
        isImportingLayout = isImportingLayout,
        layoutImportError = layoutImportError,
        dynamicGestures = dynamicGestures,
        onDynamicGesturesChange = ::updateDynamicGestures,
    )
}

@Composable
internal fun rememberControlsLayoutController(
    context: Context,
    isInPreview: Boolean,
    coroutineScope: CoroutineScope,
    ui: LauncherUiTaskState,
): ControlsLayoutController {
    val store = remember(context, isInPreview) {
        if (isInPreview) null else ControlLayoutStore(context)
    }
    var controllerRef by remember { mutableStateOf<ControlsLayoutController?>(null) }
    val pickerLauncher = if (!isInPreview) {
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri -> controllerRef?.importFromUri(uri) }
    } else {
        null
    }
    val controller = remember(store, coroutineScope, context, ui, pickerLauncher) {
        ControlsLayoutController(
            store = store,
            coroutineScope = coroutineScope,
            context = context,
            ui = ui,
            onLaunchPicker = {
                pickerLauncher?.launch(arrayOf("application/json", "text/plain", "*/*"))
            },
        ).also { controllerRef = it }
    }
    LaunchedEffect(controller) {
        controller.loadInitial()
    }
    return controller
}

internal suspend fun launchControlLayoutEditorWithTransition(
    context: Context,
    ui: LauncherUiTaskState,
    layout: ControlLayout,
    anchorPosInRoot: Offset?,
    anchorSizePx: IntSize?,
) {
    if (ui.isPlayTransitionActive) return
    ui.transitionSourcePosInRoot = anchorPosInRoot
    ui.transitionSourceSizePx = anchorSizePx
    ui.transitionLabelTitle = context.getString(R.string.action_edit)
    ui.launchingInstanceName = layout.name
    ui.isPlayTransitionActive = true
    try {
        ui.playLaunchExpand.snapTo(0f)
        ui.playLaunchExpand.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 380, easing = PlayExpandEasing),
        )
        ui.gameActivityStartedForTransition = true
        val editorIntent = ControlLayoutEditorActivity.createIntent(context, layout)
        context.startActivityNoTransition(editorIntent)
    } catch (err: Throwable) {
        ui.gameActivityStartedForTransition = false
        ui.isPlayTransitionActive = false
        ui.transitionSourcePosInRoot = null
        ui.transitionSourceSizePx = null
        ui.transitionLabelTitle = ""
        ui.launchingInstanceName = ""
        ui.playLaunchExpand.snapTo(0f)
        throw err
    }
}
