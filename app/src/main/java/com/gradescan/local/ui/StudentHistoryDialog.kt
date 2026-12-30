package com.gradescan.local.ui

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.gradescan.local.R
import com.gradescan.local.databinding.DialogStudentHistoryBinding
import com.gradescan.local.domain.model.GradeRules
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * MD3 student history window. It is read/edited through suspend callbacks supplied by the
 * activity, so every save goes through the same ViewModel/repository path as the rest of the app.
 */
class StudentHistoryDialog(
    private val host: AppCompatActivity,
    initialDetail: StudentHistoryDetail,
    private val loadDetail: suspend () -> StudentHistoryDetail?,
    private val saveGrade: suspend (Int?, String?) -> Result<HistoricalGradeEditResult>,
    private val onEnterIdentity: (String) -> Unit,
) : Dialog(host) {
    private val binding = DialogStudentHistoryBinding.inflate(host.layoutInflater)
    private var detail: StudentHistoryDetail = initialDetail
    private var editingCurrent = false
    private var editingEntry: GradeHistoryEntry? = null
    private var busy = false

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(binding.root)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.32f)
            setGravity(Gravity.CENTER)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        setCanceledOnTouchOutside(true)
        binding.studentDialogScroll.maxHeight =
            (host.resources.displayMetrics.heightPixels * 0.62f).toInt()
        ViewCompat.setAccessibilityHeading(binding.studentDialogTitle, true)
        binding.studentDialogClose.setOnClickListener { dismiss() }
        binding.studentDialogDone.setOnClickListener { dismiss() }
        binding.studentIdentityCard.setOnClickListener {
            if (busy) return@setOnClickListener
            val studentId = detail.studentId
            dismiss()
            onEnterIdentity(studentId)
        }
        binding.currentGradeCard.setOnClickListener {
            if (!busy) beginEdit(current = true, entry = null)
        }
        binding.gradeEditCancel.setOnClickListener { if (!busy) closeEditor() }
        binding.gradeEditSave.setOnClickListener { saveEdit() }
        binding.gradeEditInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveEdit()
                true
            } else {
                false
            }
        }
        binding.gradeEditInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                binding.gradeEditError.visibility = View.GONE
            }
        })
        bindAll()
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(dialogWidth(), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun dismiss() {
        hideKeyboard()
        super.dismiss()
    }

    private fun bindAll() {
        binding.studentIdentityName.text = detail.name
        binding.studentIdentityMeta.text =
            "班级 ${detail.className} · 学号 ${detail.studentNumber ?: "名单未提供"}"
        binding.studentIdentityCard.contentDescription =
            "姓名 ${detail.name}，班级 ${detail.className}，学号 ${detail.studentNumber ?: "名单未提供"}。点击进入该学生的身份空间"

        val hasCurrent = detail.currentValue != null
        binding.currentGradeValue.text = detail.currentValue?.toString() ?: "未录入"
        binding.currentGradeValue.setTextSize(if (hasCurrent) 28f else 22f)
        binding.currentGradeValue.setTextColor(
            host.getColor(if (hasCurrent) R.color.m3_on_surface else R.color.m3_on_surface_variant)
        )
        binding.currentGradeSubtitle.text = currentSubtitle()
        binding.currentGradeCard.contentDescription = if (hasCurrent) {
            "当前有效成绩 ${detail.currentValue}，点击修改"
        } else {
            "当前未录入成绩，点击录入或修改"
        }
        renderHistory()
    }

    private fun currentSubtitle(): String {
        if (detail.currentRevision == 0L && detail.currentValue == null) {
            return "尚未录入成绩 · 点击可录入"
        }
        val parts = ArrayList<String>(3)
        parts.add(if (detail.currentValue == null) "已清除" else "有效成绩")
        detail.currentSourceLabel?.let { parts.add(it) }
        detail.currentUpdatedAt?.let { parts.add("更新于 ${formatDateTime(it)}") }
        return parts.joinToString(" · ")
    }

    private fun renderHistory() {
        val container = binding.studentHistoryEntries
        container.removeAllViews()
        binding.studentHistoryEmpty.visibility =
            if (detail.history.isEmpty()) View.VISIBLE else View.GONE
        for ((index, entry) in detail.history.withIndex()) {
            container.addView(
                buildHistoryRow(entry),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = if (index == 0) dp(4) else 0
                },
            )
            if (index != detail.history.lastIndex) {
                val divider = View(host).apply {
                    setBackgroundColor(host.getColor(R.color.m3_outline_variant))
                }
                container.addView(
                    divider,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                        marginStart = dp(12); marginEnd = dp(12)
                    },
                )
            }
        }
    }

    private fun buildHistoryRow(entry: GradeHistoryEntry): LinearLayout {
        val row = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(12), dp(8), dp(8), dp(8))
            setBackgroundResource(R.drawable.bg_history_row)
            isClickable = true
            isFocusable = true
        }
        val textColumn = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        val valueView = TextView(host).apply {
            text = entry.value?.toString() ?: "已清除"
            textSize = if (entry.value != null) 18f else 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(
                host.getColor(if (entry.value != null) R.color.m3_on_surface else R.color.m3_on_surface_variant)
            )
            includeFontPadding = false
        }
        textColumn.addView(valueView)
        val meta = TextView(host).apply {
            text = "${formatDateTime(entry.timestamp)} · ${entry.sourceLabel} · ${entry.eventLabel}"
            textSize = 12f
            setTextColor(host.getColor(R.color.m3_on_surface_variant))
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        textColumn.addView(meta)
        row.addView(
            textColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val editIcon = ImageView(host).apply {
            setImageResource(R.drawable.ic_edit)
            imageTintList = ColorStateList.valueOf(host.getColor(R.color.m3_on_surface_variant))
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        row.addView(editIcon, LinearLayout.LayoutParams(dp(40), dp(40)))
        row.contentDescription = buildString {
            append("历史记录 ")
            append(entry.value?.let { "$it 分" } ?: "已清除")
            append("，")
            append(formatDateTime(entry.timestamp))
            append("，")
            append(entry.sourceLabel)
            append("，")
            append(entry.eventLabel)
            append("，点击修改")
        }
        row.setOnClickListener {
            if (!busy) beginEdit(current = false, entry = entry)
        }
        return row
    }

    private fun beginEdit(current: Boolean, entry: GradeHistoryEntry?) {
        if (busy) return
        editingCurrent = current
        editingEntry = entry
        binding.gradeEditorTitle.text = if (current) "修改当前成绩" else "修改历史成绩"
        binding.gradeEditorHint.text = if (current) {
            "保存后会追加一条修订记录，原有历史不会被删除。输入 0–100；留空并保存表示清除当前成绩。"
        } else {
            val label = entry?.value?.let { "$it 分" } ?: "已清除"
            "将历史记录“$label（${formatDateTime(entry?.timestamp ?: 0)}）”保存为新的当前成绩；原历史记录会保留。输入 0–100；留空并保存表示清除成绩。"
        }
        val value = if (current) detail.currentValue else entry?.value
        binding.gradeEditInput.setText(value?.toString() ?: "")
        binding.gradeEditInput.setSelection(binding.gradeEditInput.text?.length ?: 0)
        binding.gradeEditError.visibility = View.GONE
        binding.gradeEditorPanel.visibility = View.VISIBLE
        binding.gradeEditInput.isEnabled = true
        binding.gradeEditCancel.isEnabled = true
        binding.gradeEditSave.isEnabled = true
        binding.gradeEditSave.text = "保存修改"
        binding.gradeEditSave.setTextColor(host.getColor(R.color.m3_on_primary))
        binding.gradeEditInput.requestFocus()
        binding.studentDialogScroll.post {
            binding.studentDialogScroll.scrollTo(0, binding.gradeEditorPanel.top)
            if (isShowing && binding.gradeEditorPanel.visibility == View.VISIBLE) {
                val imm = host.getSystemService(InputMethodManager::class.java)
                imm?.showSoftInput(binding.gradeEditInput, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun closeEditor() {
        binding.gradeEditorPanel.visibility = View.GONE
        binding.gradeEditError.visibility = View.GONE
        editingCurrent = false
        editingEntry = null
        hideKeyboard()
    }

    private fun saveEdit() {
        if (busy) return
        binding.gradeEditError.visibility = View.GONE
        val text = binding.gradeEditInput.text?.toString()?.trim().orEmpty()
        val newValue = if (text.isEmpty()) {
            null
        } else {
            GradeRules.parseDraft(text).getOrElse {
                showEditError("成绩必须是 0–100 的整数")
                return
            }
        }
        val relatedAuditId = if (editingCurrent) detail.currentAuditId else editingEntry?.auditId
        setBusy(true)
        host.lifecycleScope.launch {
            val result = saveGrade(newValue, relatedAuditId)
            if (!isShowing) return@launch
            result.onSuccess { editResult ->
                val refreshed = runCatching { loadDetail() }.getOrNull()
                if (refreshed == null) {
                    setBusy(false)
                    showEditError("成绩已保存，但无法读取最新记录。请关闭窗口后重新打开。")
                    return@onSuccess
                }
                detail = refreshed
                setBusy(false)
                closeEditor()
                bindAll()
                Toast.makeText(
                    host,
                    if (editResult.changed) "已保存当前成绩" else "成绩未变化",
                    Toast.LENGTH_SHORT,
                ).show()
            }.onFailure { error ->
                setBusy(false)
                showEditError(error.message ?: "保存失败，请重试")
            }
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        binding.gradeEditInput.isEnabled = !value
        binding.gradeEditCancel.isEnabled = !value
        binding.gradeEditSave.isEnabled = !value
        binding.gradeEditSave.text = if (value) "保存中…" else "保存修改"
        binding.gradeEditSave.setTextColor(
            host.getColor(if (value) R.color.m3_on_surface_variant else R.color.m3_on_primary)
        )
        binding.studentIdentityCard.isEnabled = !value
        binding.currentGradeCard.isEnabled = !value
    }

    private fun showEditError(message: String) {
        binding.gradeEditError.text = message
        binding.gradeEditError.visibility = View.VISIBLE
        binding.gradeEditError.announceForAccessibility(message)
    }

    private fun hideKeyboard() {
        val imm = host.getSystemService(InputMethodManager::class.java) ?: return
        imm.hideSoftInputFromWindow(binding.gradeEditInput.windowToken, 0)
        binding.gradeEditInput.clearFocus()
    }

    private fun formatDateTime(timestamp: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))

    private fun dialogWidth(): Int = minOf(
        (host.resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(240)),
        dp(480),
    )

    private fun dp(value: Int): Int = (value * host.resources.displayMetrics.density).toInt()
}
