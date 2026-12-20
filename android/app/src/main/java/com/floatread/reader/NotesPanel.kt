package com.floatread.reader

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout

class NotesPanel(
    private val context: Context,
    private val selectionProvider: ((String) -> Unit) -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
) {
    val view: View = LayoutInflater.from(context).inflate(R.layout.view_notes_panel, null, false)
    private val edit: EditText = view.findViewById(R.id.notesEdit)
    private val handler = Handler(Looper.getMainLooper())
    private var host: FrameLayout? = null
    private var fileId: String? = null
    private var visible = false
    private var pendingSelection = ""
    private val saveRunnable = Runnable { saveNow() }

    init {
        view.visibility = View.GONE
        view.findViewById<View>(R.id.notesDoneBtn).setOnClickListener { close() }
        view.findViewById<View>(R.id.notesQuoteBtn).setOnClickListener {
            selectionProvider { text ->
                handler.post {
                    val chosen = text.ifBlank { pendingSelection }
                    if (chosen.isBlank()) {
                        context.toast("先在阅读区选中文字，再点引用")
                    } else {
                        appendQuote(chosen)
                        pendingSelection = ""
                    }
                }
            }
        }
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (visible) scheduleSave()
            }
        })
    }

    fun attach(frame: FrameLayout) {
        host = frame
        if (view.parent == null) {
            view.visibility = View.GONE
            frame.addView(view)
        }
    }

    fun isOpen(): Boolean = visible

    fun toggle(id: String, selection: String = "") {
        if (visible) close() else open(id, selection)
    }

    fun open(id: String, selection: String = "") {
        val frame = host ?: return
        fileId = id
        pendingSelection = selection.trim()
        val notes = Store.fileSync(id)?.notes ?: ""
        edit.setText(notes)
        edit.setSelection(edit.text.length)

        val total = frame.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        val margin = context.dp(6)
        val maxHeight = (total - context.dp(28)).coerceAtLeast(context.dp(120))
        val minHeight = context.dp(140).coerceAtMost(maxHeight)
        val desired = (total * 0.48f).toInt().coerceIn(minHeight, maxHeight)
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            desired,
            Gravity.BOTTOM
        ).apply {
            setMargins(margin, 0, margin, margin)
        }
        view.layoutParams = params
        view.visibility = View.VISIBLE
        view.bringToFront()
        visible = true
        onVisibilityChanged(true)
        handler.postDelayed({
            edit.requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }, 80)
    }

    fun close() {
        val wasVisible = visible
        saveNow()
        view.visibility = View.GONE
        visible = false
        pendingSelection = ""
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(edit.windowToken, 0)
        } catch (_: Exception) {
        }
        edit.clearFocus()
        if (wasVisible) onVisibilityChanged(false)
    }

    fun saveNow() {
        handler.removeCallbacks(saveRunnable)
        val id = fileId ?: return
        Store.saveNotes(id, edit.text.toString())
    }

    fun onPause() {
        saveNow()
    }

    private fun scheduleSave() {
        handler.removeCallbacks(saveRunnable)
        handler.postDelayed(saveRunnable, 500)
    }

    private fun appendQuote(text: String) {
        val quoted = text.trim().lines().joinToString("\n") { "> $it" }
        val current = edit.text.toString()
        edit.append((if (current.isBlank()) "" else "\n\n") + quoted + "\n")
        edit.setSelection(edit.text.length)
        scheduleSave()
    }
}
