package com.gradescan.local.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.gradescan.local.R
import com.gradescan.local.databinding.DialogM3AlertBinding

enum class M3DialogActionRole { PRIMARY, DANGER, NEUTRAL }

data class M3DialogAction(
    val label: String,
    val role: M3DialogActionRole = M3DialogActionRole.NEUTRAL,
    val dismissOnClick: Boolean = true,
    val onClick: (() -> Unit)? = null,
)

/**
 * Material 3 alert dialog: 28dp surfaceContainerHigh container, 24sp headline, supportive body
 * in a bounded scroll area and text actions. Two actions sit end-aligned in one row; three or
 * more stack full-width (end-aligned text) so translated labels and large font scales still fit.
 * Tapping outside / Back invokes [onCancel] but action clicks do not, which lets callers discard a
 * pending export only when the dialog is genuinely canceled.
 */
class M3AlertDialog(
    private val host: Activity,
    private val title: String,
    private val message: String,
    private val actions: List<M3DialogAction>,
    private val cancelable: Boolean = true,
    private val onCancel: (() -> Unit)? = null,
) : Dialog(host) {
    private lateinit var binding: DialogM3AlertBinding

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCanceledOnTouchOutside(cancelable)
        setCancelable(cancelable)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = DialogM3AlertBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.32f)
            setGravity(Gravity.CENTER)
        }
        binding.dialogTitle.text = title
        binding.dialogMessage.text = message
        ViewCompat.setAccessibilityHeading(binding.dialogTitle, true)
        binding.dialogMessageScroll.maxHeight =
            (host.resources.displayMetrics.heightPixels * 0.45f).toInt()
        renderActions()
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(dialogWidth(), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun cancel() {
        onCancel?.invoke()
        super.cancel()
    }

    private fun renderActions() {
        val container = binding.dialogActions
        container.removeAllViews()
        if (actions.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        val stacked = actions.size >= 3
        container.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        container.gravity = if (stacked) Gravity.END else Gravity.END or Gravity.CENTER_VERTICAL
        for ((index, action) in actions.withIndex()) {
            val button = TextView(host).apply {
                text = action.label
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(host.getColor(colorFor(action.role)))
                includeFontPadding = false
                gravity = if (stacked) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.CENTER
                minHeight = dp(48)
                minWidth = dp(64)
                setPadding(dp(16), 0, dp(16), 0)
                isClickable = true
                isFocusable = true
                isAllCaps = false
                applySelectableBackground(this)
                contentDescription = action.label
            }
            button.setOnClickListener {
                if (action.dismissOnClick) dismiss()
                action.onClick?.invoke()
            }
            val params = if (stacked) {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = if (index == 0) 0 else dp(2) }
            } else {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = if (index == 0) 0 else dp(4) }
            }
            container.addView(button, params)
        }
    }

    private fun colorFor(role: M3DialogActionRole): Int = when (role) {
        // A darker primary token keeps 14sp action text >= 4.5:1 on surfaceContainerHigh.
        M3DialogActionRole.PRIMARY -> R.color.brand_teal_dark
        M3DialogActionRole.DANGER -> R.color.m3_error
        M3DialogActionRole.NEUTRAL -> R.color.m3_on_surface_variant
    }

    private fun applySelectableBackground(view: View) {
        val value = TypedValue()
        if (host.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)) {
            view.setBackgroundResource(value.resourceId)
        }
    }

    private fun dialogWidth(): Int = minOf(
        (host.resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(240)),
        dp(480),
    )

    private fun dp(value: Int): Int = (value * host.resources.displayMetrics.density).toInt()
}
