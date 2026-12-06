package me.egigoka.pomodorough.ui

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import me.egigoka.pomodorough.locale.CatalogLocale

// R55-AV29: stringResource and pluralStringResource format numbers in the system locale.
// These variants format them in the catalog language, like the text around them. Reading
// LocalConfiguration recomposes the caller when the locale changes, as stringResource does.

@Composable
@ReadOnlyComposable
internal fun catalogStringResource(@StringRes id: Int, vararg args: Any): String {
    LocalConfiguration.current
    return CatalogLocale.string(LocalContext.current, id, *args)
}

@Composable
@ReadOnlyComposable
internal fun catalogPluralStringResource(@PluralsRes id: Int, count: Int, vararg args: Any): String {
    LocalConfiguration.current
    return CatalogLocale.quantityString(LocalContext.current, id, count, *args)
}
