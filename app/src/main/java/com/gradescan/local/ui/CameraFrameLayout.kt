package com.gradescan.local.ui

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.roundToInt

/**
 * Camera card container. In the compact weighted layout it behaves as a normal FrameLayout.
 * In the wide adaptive layout it is measured with width=match_parent and height=wrap_content:
 * its height then follows the ACTUAL upright camera frame aspect reported by CameraX (e.g.
 * 960x1280 portrait -> 3:4), so a tablet/large-window pane has no pillarbox bars.
 */
class CameraFrameLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    var frameAspectRatio: Float = 960f / 1280f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val lp = layoutParams
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        if (lp != null && lp.height == ViewGroup.LayoutParams.WRAP_CONTENT &&
            widthMode == MeasureSpec.EXACTLY && frameAspectRatio > 0f
        ) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val height = (width / frameAspectRatio).roundToInt().coerceAtLeast(1)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
}
