package me.egigoka.pomodorough.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.FontStyle
import android.os.Build
import android.os.LocaleList
import android.text.BoringLayout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.format.DateFormat
import android.util.DisplayMetrics
import android.util.TypedValue
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.max

/** The four texts one widget render shows, resolved once so measurement and views agree. */
internal data class WidgetCopy(
    val phase: String,
    val task: String,
    val status: String,
    val toggle: String,
) {
    companion object {
        fun from(context: Context, snapshot: WidgetSnapshot): WidgetCopy = WidgetCopy(
            phase = WidgetText.phaseLabel(context, snapshot.phase),
            task = WidgetText.taskTitle(context, snapshot),
            status = WidgetText.status(context, snapshot.timing),
            toggle = WidgetText.toggleLabel(context, snapshot.timing),
        )
    }
}

/** Font sizes in sp shared by the widget views and [WidgetTextMeasure]. */
internal object WidgetType {
    const val PhaseSp = 16f
    const val TaskSp = 13f
    const val StatusSp = 13f
    const val ToggleSp = 14f
}

/**
 * Measures widget text the way a single-line host `TextView` lays it out. `TypedValue` applies
 * the system font scale, including the non-linear curve on Android 14 and later.
 */
internal object WidgetTextMeasure {
    fun lines(context: Context, copy: WidgetCopy): WidgetLines {
        val configuration = context.resources.configuration
        val metrics = context.resources.displayMetrics
        fun measure(text: String, sp: Float, typeface: Typeface) =
            extent(text, sp, hostTypeface(typeface, configuration), metrics)
        return WidgetLines(
            phase = measure(copy.phase, WidgetType.PhaseSp, Typeface.DEFAULT_BOLD),
            task = measure(copy.task, WidgetType.TaskSp, Typeface.DEFAULT),
            status = measure(copy.status, WidgetType.StatusSp, Typeface.DEFAULT),
            toggleLabel = toggleExtent(copy.toggle, configuration) {
                measure(it, WidgetType.ToggleSp, ButtonTypeface)
            },
        )
    }

    /**
     * The host theme styles the button label: the AOSP Material button draws it in medium weight,
     * other themes may use regular. Medium is never narrower, so the label is measured in medium.
     */
    private val ButtonTypeface: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /**
     * The host theme also decides whether a button draws its label in capitals (the AOSP Material
     * button does, Pixel's does not), so the toggle reserves room for the larger of the two.
     */
    private fun toggleExtent(
        label: String,
        configuration: Configuration,
        measure: (String) -> TextExtent,
    ): TextExtent {
        val asWritten = measure(label)
        val capitals = measure(label.uppercase(configuration.locales[0]))
        return TextExtent(max(asWritten.width, capitals.width), max(asWritten.height, capitals.height))
    }

    /** A host `TextView` thickens its typeface by the system bold-text adjustment (Android 12+). */
    private fun hostTypeface(typeface: Typeface, configuration: Configuration): Typeface {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return typeface
        val adjustment = configuration.fontWeightAdjustment
        if (adjustment == 0 || adjustment == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED) return typeface
        val weight = (typeface.weight + adjustment).coerceIn(FontStyle.FONT_WEIGHT_MIN, FontStyle.FONT_WEIGHT_MAX)
        return Typeface.create(typeface, weight, typeface.isItalic)
    }

    private fun extent(text: String, sp: Float, typeface: Typeface, metrics: DisplayMetrics): TextExtent {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics)
            this.typeface = typeface
        }
        val width = ceil(paint.measureText(text)).toInt()
        return TextExtent(
            width = width / metrics.density,
            height = singleLineHeight(text, paint, width) / metrics.density,
        )
    }

    /**
     * A single-line `TextView` keeps font padding and, from Android 9, grows the line to the
     * fallback fonts it draws with (Arabic-Indic digits, CJK, Thai, emoji). The primary font's
     * metrics alone are shorter than such a line. The view lays simple left-to-right text out
     * with `BoringLayout` and other text with `StaticLayout`, which round fallback extents
     * differently, so the line reserves the taller of the two.
     */
    private fun singleLineHeight(text: String, paint: TextPaint, width: Int): Int {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, max(width, 1))
            .setIncludePad(true)
            .setMaxLines(1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) layout.setUseLineSpacingFromFallbacks(true)
        return max(layout.build().height, boringHeight(text, paint))
    }

    /** `BoringLayout` measures fallback fonts from Android 13; before that, the primary font only. */
    private fun boringHeight(text: String, paint: TextPaint): Int {
        val metrics = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            BoringLayout.isBoring(text, paint, TextDirectionHeuristics.FIRSTSTRONG_LTR, true, null)
        } else {
            BoringLayout.isBoring(text, paint)
        } ?: return 0
        return metrics.bottom - metrics.top
    }
}

/**
 * The values that change widget text and its extents: configuration values, copied because
 * Android reuses the object, and the wall-clock style the status line writes an end time in.
 */
internal data class TextMeasurementInputs(
    val fontScale: Float,
    val densityDpi: Int,
    val locales: LocaleList,
    val fontWeightAdjustment: Int,
    val wallClock: WallClockStyle,
) {
    /**
     * A context that localizes and measures with these inputs. A Glance session keeps the context
     * it started with, so measuring with that context alone can use an older configuration.
     */
    // The locales are the system's current ones copied into a measuring context; the app's
    // language does not change, so no Play language download applies.
    @SuppressLint("AppBundleLocaleChanges")
    fun measuringContext(base: Context): Context {
        val configuration = Configuration(base.resources.configuration)
        configuration.fontScale = fontScale
        configuration.densityDpi = densityDpi
        configuration.setLocales(locales)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            configuration.fontWeightAdjustment = fontWeightAdjustment
        }
        return base.createConfigurationContext(configuration)
    }

    companion object {
        fun from(
            context: Context,
            configuration: Configuration = context.resources.configuration,
        ) = TextMeasurementInputs(
            fontScale = configuration.fontScale,
            densityDpi = configuration.densityDpi,
            locales = configuration.locales,
            fontWeightAdjustment = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                configuration.fontWeightAdjustment
            } else {
                0
            },
            wallClock = WallClockStyle.current(context),
        )
    }
}

/**
 * The 12/24-hour setting and time zone an end time is written with. The status line reads both
 * when it formats, so this value only marks that a render made before a change is out of date.
 */
internal data class WallClockStyle(val is24Hour: Boolean, val timeZoneId: String) {
    companion object {
        fun current(context: Context) = WallClockStyle(DateFormat.is24HourFormat(context), TimeZone.getDefault().id)
    }
}
