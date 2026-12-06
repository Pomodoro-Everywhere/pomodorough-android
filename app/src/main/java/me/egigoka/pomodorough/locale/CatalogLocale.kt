package me.egigoka.pomodorough.locale

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.text.PluralRules
import android.text.TextUtils
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.util.Locale
import me.egigoka.pomodorough.R

/**
 * R55-AV12 and R55-AV29: numbers, times and dates are written in the language of the string
 * catalog that shows them. A system locale without a translation (ar-EG) falls back to the
 * English catalog, so it gets "25 min", not English text around Arabic-Indic digits.
 * R55-AV30 and R55-AV31: layout direction and plural choice follow the catalog language too.
 */
internal object CatalogLocale {
    /**
     * Android picks the string catalog from the configured locale list; `catalog_language_tag`
     * names the language of the catalog it picked. The first configured locale in that language
     * keeps its regional conventions; otherwise the catalog language itself is used.
     */
    fun of(context: Context): Locale {
        val configured = context.resources.configuration.locales
        val catalog = Locale.forLanguageTag(context.getString(R.string.catalog_language_tag))
        // Pseudo-locales rewrite every catalog string, this tag included, into an invalid tag.
        if (catalog.language.isEmpty()) return configured[0] ?: Locale.getDefault()
        return (0 until configured.size())
            .map { configured[it] }
            .firstOrNull { it.language == catalog.language }
            ?: catalog
    }

    /** [Context.getString] with format arguments, formatted in the catalog language. */
    fun string(context: Context, @StringRes id: Int, vararg args: Any): String =
        String.format(of(context), context.getString(id), *args)

    /**
     * [android.content.res.Resources.getQuantityString] with the plural chosen by the catalog
     * language's rules, formatted in the catalog language.
     */
    fun quantityString(context: Context, @PluralsRes id: Int, count: Int, vararg args: Any): String {
        val locale = of(context)
        val text = pluralResources(context, locale).getQuantityText(id, count)
        return String.format(locale, text.toString(), *args)
    }

    /**
     * The [android.view.View] layout direction of the catalog language. An ar-EG system reads the
     * English catalog left to right; a right-to-left catalog, ar-XB included, stays right to left.
     * [TextUtils.getLayoutDirectionFromLocale] also honors the "Force RTL layout direction" option.
     */
    fun layoutDirection(context: Context): Int = TextUtils.getLayoutDirectionFromLocale(of(context))

    // Resources choose the plural with the rules of the first configured locale, so a ja-JP
    // system (one plural form) read "1 minutes" from the English catalog, and fa-IR "0 pomodoro".
    // Resources configured for the catalog locale choose it with the catalog's rules. When both
    // rule sets agree (every bundled language and pseudo-locale), the app's own resources stay.
    private fun pluralResources(context: Context, catalog: Locale): Resources {
        val configuration = context.resources.configuration
        val configured = configuration.locales[0] ?: return context.resources
        if (PluralRules.forLocale(catalog) == PluralRules.forLocale(configured)) return context.resources
        val catalogConfiguration = Configuration(configuration).apply { setLocale(catalog) }
        return context.createConfigurationContext(catalogConfiguration).resources
    }
}
