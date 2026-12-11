package com.domrei.launcher

import com.domrei.gameengine.controls.GameControlJoystick
import com.domrei.gameengine.controls.GameControlLayoutDocument

/**
 * A playable touch layout for a Horizon instance that has no saved layout yet.
 *
 * The control-layout editor writes layouts for the Java engine; a fresh Horizon install that has
 * never opened the editor would otherwise show nothing. This mirrors the usual phone layout:
 * a movement stick, a drag-anywhere look area, and the action buttons. It is only a fallback: a
 * saved layout (the editor's) always wins.
 */
internal object HorizonDefaultLayout {
    fun document(): GameControlLayoutDocument = GameControlLayoutDocument(
        // No built-in buttons: a layout saved in the editor is used when there is one, and a
        // fresh install starts with the movement stick and the look area only. Every button a
        // player wants comes from their own layout.
        buttons = emptyList(),
        joysticks = listOf(
            GameControlJoystick(id = "move", xFraction = 0.04f, yFraction = 0.52f, sizeDp = 150f),
        ),
    )
}
