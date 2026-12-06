package me.egigoka.pomodorough.ui

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import me.egigoka.pomodorough.locale.CatalogLocale

/**
 * R55-AV30: Compose takes its layout direction from the system locale, so an ar-EG system laid
 * the English catalog out right to left and "25 min" read "min 25". The direction follows the
 * catalog language instead. Dialogs and popups inherit it from the composition.
 */
@Composable
internal fun CatalogLayoutDirection(content: @Composable () -> Unit) {
    // Reading LocalConfiguration recomposes the content when the locale changes.
    LocalConfiguration.current
    val direction = when (CatalogLocale.layoutDirection(LocalContext.current)) {
        View.LAYOUT_DIRECTION_RTL -> LayoutDirection.Rtl
        else -> LayoutDirection.Ltr
    }
    CompositionLocalProvider(LocalLayoutDirection provides direction, content = content)
}
