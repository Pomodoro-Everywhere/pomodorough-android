package me.egigoka.pomodorough.widget

import android.content.Context
import android.content.res.Resources
import android.text.TextUtils
import android.view.View
import androidx.glance.layout.Alignment
import androidx.glance.text.TextAlign
import me.egigoka.pomodorough.locale.CatalogLocale

/**
 * R55-AV30: the launcher lays the widget out in the system direction, and Glance has no way to
 * set a view's layout direction (from API 33 its views resolve it from the launcher's locale).
 * An ar-EG home screen therefore put the English phase name on the right and the button on the
 * left. When the catalog language reads the other way, the widget mirrors its relative placement
 * so that the result follows the catalog. Text alignment is absolute, so it follows the catalog
 * directly.
 */
internal data class WidgetDirection(val catalogRtl: Boolean, val launcherRtl: Boolean) {
    /** True when the launcher's direction is the opposite of the catalog's. */
    val mirrored: Boolean get() = catalogRtl != launcherRtl

    /** The relative alignment that puts content at the catalog's start edge. */
    val catalogStart: Alignment.Horizontal get() = if (mirrored) Alignment.End else Alignment.Start

    /** The absolute text alignment of the catalog's start edge. */
    val textAlign: TextAlign get() = if (catalogRtl) TextAlign.Right else TextAlign.Left

    companion object {
        fun of(context: Context): WidgetDirection = WidgetDirection(
            catalogRtl = CatalogLocale.layoutDirection(context) == View.LAYOUT_DIRECTION_RTL,
            // The launcher runs with the system locale, not the app's own locale.
            launcherRtl = TextUtils.getLayoutDirectionFromLocale(
                Resources.getSystem().configuration.locales[0],
            ) == View.LAYOUT_DIRECTION_RTL,
        )
    }
}
