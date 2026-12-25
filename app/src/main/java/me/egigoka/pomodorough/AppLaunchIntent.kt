package me.egigoka.pomodorough

import android.content.Intent

internal sealed interface AppLaunchAction {
    data class TypedStart(val text: String, val autoSubmit: Boolean) : AppLaunchAction
    data class OpenDestination(val route: AppDestinationRoute) : AppLaunchAction
}

internal enum class AppDestinationRoute { Today, Mountains, Settings }

/**
 * DESIGN §8 & §10: parses app shortcuts, assistant intents, and deep links.
 * Typed start text is forwarded verbatim to Core `start.parse.v1`.
 */
internal object AppLaunchIntent {
    const val ActionTypedStart = "me.egigoka.pomodorough.action.TYPED_START"
    const val ExtraStartText = "text"

    fun parse(intent: Intent?): AppLaunchAction? {
        if (intent == null) return null
        if (intent.action == ActionTypedStart) {
            val text = intent.getStringExtra(ExtraStartText)
                ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: ""
            return AppLaunchAction.TypedStart(text = text, autoSubmit = text.isNotBlank())
        }
        val uri = intent.data ?: return null
        if (uri.scheme != "pomodorough") return null
        return when (uri.host?.lowercase()) {
            "start" -> {
                val text = uri.getQueryParameter("text").orEmpty()
                AppLaunchAction.TypedStart(text = text, autoSubmit = text.isNotBlank())
            }
            "today", "timer", "tasks" -> AppLaunchAction.OpenDestination(AppDestinationRoute.Today)
            "mountains", "history" -> AppLaunchAction.OpenDestination(AppDestinationRoute.Mountains)
            "settings", "sync" -> AppLaunchAction.OpenDestination(AppDestinationRoute.Settings)
            else -> null
        }
    }
}
