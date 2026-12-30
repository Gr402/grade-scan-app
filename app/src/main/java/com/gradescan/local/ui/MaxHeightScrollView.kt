package com.gradescan.local.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.ScrollView

/**
 * ScrollView that wraps its content up to [maxHeight] and then scrolls. Used by the MD3 dialogs
 * so a short student history stays compact while a long one cannot grow past the window.
 */
class MaxHeightScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ScrollView(context, attrs, defStyleAttr) {
    var maxHeight: Int = Int.MAX_VALUE
        set(value) {
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maxHeight != Int.MAX_VALUE && maxHeight > 0) {
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST),
            )
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}
