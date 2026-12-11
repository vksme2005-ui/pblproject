package com.twinview.app.ui.common

import com.twinview.app.domain.result.AppError

/** Screen-level load state shared by list/detail screens. */
sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Loaded<T>(val data: T, val refreshing: Boolean = false) : LoadState<T>
    data class Failed(val error: AppError) : LoadState<Nothing>
}

/** One-off UI effects (navigation, snackbars) delivered through a Channel. */
sealed interface UiEvent {
    data class Message(val text: UiText) : UiEvent
    data class Error(val error: AppError) : UiEvent
    data object NavigateBack : UiEvent
    data class Navigate(val action: Int, val args: android.os.Bundle? = null) : UiEvent
    data object SessionEnded : UiEvent
}

/** Text that can be a resource or a literal, resolved in the view layer. */
sealed interface UiText {
    data class Res(val id: Int, val args: List<Any> = emptyList()) : UiText
    data class Raw(val value: String) : UiText

    fun resolve(context: android.content.Context): String = when (this) {
        is Res -> context.getString(id, *args.map { if (it is UiText) it.resolve(context) else it }.toTypedArray())
        is Raw -> value
    }
}
