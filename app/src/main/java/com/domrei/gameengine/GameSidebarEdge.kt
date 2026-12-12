package com.domrei.gameengine

/** Dockable edges supported by HorizonSidebarOverlay's collapsed handle and expanded panel. */
enum class GameSidebarEdge(val isVerticalEdge: Boolean) {
    LEFT(isVerticalEdge = true),
    RIGHT(isVerticalEdge = true),
    TOP(isVerticalEdge = false),
    BOTTOM(isVerticalEdge = false),
}
