package me.egigoka.pomodorough.locale

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.text.PluralRules
import android.text.TextUtils
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import me.egigoka.pomodorough.R

/**
 * R55-AV12 and R55-AV29: numbers, times and dates are written in the language of the string
 * catalog that shows them. A system locale without a translation (ar-EG) falls back to the
 * English catalog, so it gets "25 min", not English text around Arabic-Indic digits.
 * R55-AV30 and R55-AV31: layout direction and plural choice follow the catalog language too.
 */
internal object CatalogLocale {
    private val localeTags = ConcurrentHashMap<String, Locale>()
    private val pluralRulesEqual = ConcurrentHashMap<String, Boolean>()
    private val pluralResourcesCache = WeakHashMap<Resources, CachedPluralResources>()

    /**
     * Android picks the string catalog from the configured locale list; `catalog_language_tag`
     * names the language of the catalog it picked. The first configured locale in that language
     * keeps its regional conventions; otherwise the catalog language itself is used.
     */
    fun of(context: Context): Locale {
        val configured = context.resources.configuration.locales
        val tag = context.getString(R.string.catalog_language_tag)
        val catalog = localeTags.computeIfAbsent(tag, Locale::forLanguageTag)
        // Pseudo-locales rewrite every catalog string, this tag included, into an invalid tag.
        if (catalog.language.isEmpty()) return configured[0] ?: Locale.getDefault()
        for (index in 0 until configured.size()) {
            val candidate = configured[index]
            if (candidate.language == catalog.language) return candidate
        }
        return catalog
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
        val resources = context.resources
        val configuration = resources.configuration
        val configured = configuration.locales[0] ?: return resources
        val catalogTag = catalog.toLanguageTag()
        val configuredTag = configured.toLanguageTag()
        val sameRules = pluralRulesEqual.computeIfAbsent("$catalogTag|$configuredTag") {
            PluralRules.forLocale(catalog) == PluralRules.forLocale(configured)
        }
        if (sameRules) return resources
        val localesKey = configuration.locales.toLanguageTags()
        synchronized(pluralResourcesCache) {
            val cached = pluralResourcesCache[resources]
            if (cached != null && cached.localesKey == localesKey && cached.catalogTag == catalogTag) {
                return cached.resources
            }
        }
        val catalogConfiguration = Configuration(configuration).apply { setLocale(catalog) }
        val created = context.createConfigurationContext(catalogConfiguration).resources
        synchronized(pluralResourcesCache) {
            pluralResourcesCache[resources] = CachedPluralResources(localesKey, catalogTag, created)
        }
        return created
    }

    private class CachedPluralResources(
        val localesKey: String,
        val catalogTag: String,
        val resources: Resources,
    )
}
