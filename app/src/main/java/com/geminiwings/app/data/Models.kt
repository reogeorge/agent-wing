package com.geminiwings.app.data

import android.graphics.Rect

data class UiNodeInfo(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val className: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean = false
) {
    val label: String
        get() = when {
            text.isNotBlank() && contentDesc.isNotBlank() && text != contentDesc -> "$text ($contentDesc)"
            text.isNotBlank() -> text
            contentDesc.isNotBlank() -> contentDesc
            else -> ""
        }
}

data class ScreenObservation(
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val uiTreeText: String,
    val nodes: Map<Int, UiNodeInfo>,
    val screenshotBase64: String? = null
) {
    val clickableCount: Int
        get() = nodes.values.count { it.clickable || it.editable || it.checkable }

    val stateHash: Int
        get() = "$packageName|$uiTreeText".hashCode()
}

enum class VisionMode(val label: String) {
    AUTO("Auto"),
    ALWAYS("Always"),
    TREE_ONLY("Tree Only");

    companion object {
        fun fromName(name: String?): VisionMode =
            entries.firstOrNull { it.name == name } ?: AUTO
    }
}

sealed interface AgentState {
    data object Idle : AgentState
    data object Listening : AgentState
    data class Running(val step: Int, val maxSteps: Int, val status: String) : AgentState
    data class Confirming(val prompt: String) : AgentState
    data class Error(val message: String) : AgentState
}

enum class LogLevel {
    INFO,
    ACTION,
    WARN,
    ERROR
}

data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val message: String
)
