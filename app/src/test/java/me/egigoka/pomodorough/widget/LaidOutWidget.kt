package me.egigoka.pomodorough.widget

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.unit.DpSize

/** Inflates and lays the views out the way the launcher does, at the current configuration. */
internal fun layOut(context: Context, remoteViews: RemoteViews, size: DpSize): View {
    val host = FrameLayout(context)
    val root = remoteViews.apply(context, host)
    host.addView(root)
    val density = context.resources.displayMetrics.density
    val width = View.MeasureSpec.makeMeasureSpec((size.width.value * density).toInt(), View.MeasureSpec.EXACTLY)
    val height = View.MeasureSpec.makeMeasureSpec((size.height.value * density).toInt(), View.MeasureSpec.EXACTLY)
    host.measure(width, height)
    host.layout(0, 0, host.measuredWidth, host.measuredHeight)
    return root
}

internal fun texts(root: View): List<String> = views(root).filterIsInstance<TextView>()
    .filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
    .map { it.text.toString() }

internal fun views(root: View): List<View> = buildList {
    fun visit(view: View) {
        if (view.visibility != View.VISIBLE) return
        add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
    }
    visit(root)
}

/** The whole widget opens the app; the toggle is the smallest clickable view inside it. */
internal fun toggle(root: View): View = views(root).filter { it.isClickable }.minBy { it.width * it.height }

internal fun View.hasAccessibleLabel(): Boolean =
    (this is TextView && text.isNotEmpty()) || !contentDescription.isNullOrEmpty()

/** Offset of [view] in [root], in pixels. */
internal fun offsetIn(view: View, root: View): Pair<Int, Int> {
    var left = 0
    var top = 0
    var current: View = view
    while (current !== root) {
        left += current.left
        top += current.top
        current = current.parent as View
    }
    return left to top
}
