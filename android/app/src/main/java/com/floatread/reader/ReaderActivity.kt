package com.floatread.reader

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity

class ReaderActivity : ComponentActivity() {
    companion object {
        const val EXTRA_FILE_ID = "file_id"

        fun launch(context: Context, fileId: String) {
            val intent = Intent(context, ReaderActivity::class.java).apply {
                putExtra(EXTRA_FILE_ID, fileId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.startActivity(intent)
        }
    }

    private var session: ReaderSession? = null
    private var notesPanel: NotesPanel? = null
    private var currentFile: DocFile? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 全屏打开时收起悬浮窗，避免同时出现两份。
        FloatingReaderService.stop(this)

        setContentView(R.layout.activity_reader)

        val fileId = intent.getStringExtra(EXTRA_FILE_ID) ?: Store.lastIdValue()
        val doc = fileId?.let { Store.fileSync(it) }
        if (doc == null) {
            toast("文件不存在")
            finish()
            return
        }
        currentFile = doc
        findViewById<TextView>(R.id.tvReaderTitle).text = doc.name

        val web = findViewById<WebView>(R.id.readerWebView)
        val notesHost = findViewById<FrameLayout>(R.id.readerNotesHost)

        var panelRef: NotesPanel? = null
        val readerSession = ReaderSession(
            context = this,
            webView = web,
            onOpenNotes = { selection ->
                currentFile?.let { panelRef?.toggle(it.id, selection) }
            },
            onError = { message -> toast("阅读器提示：$message") }
        )
        session = readerSession
        val panel = NotesPanel(this, selectionProvider = { callback -> readerSession.readSelection(callback) })
        notesPanel = panel
        panelRef = panel
        panel.attach(notesHost)

        loadDocument(doc)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnReaderFloat).setOnClickListener { currentFile?.let { openInFloat(it) } }
    }

    private fun loadDocument(doc: DocFile) {
        currentFile = doc
        findViewById<TextView>(R.id.tvReaderTitle).text = doc.name
        notesPanel?.close()
        session?.load(doc, false)
        Store.markOpened(doc.id)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val id = intent.getStringExtra(EXTRA_FILE_ID) ?: return
        val doc = Store.fileSync(id) ?: return
        if (doc.id != currentFile?.id) {
            loadDocument(doc)
        }
    }

    private fun openInFloat(doc: DocFile) {
        if (!OverlayPermission.canDraw(this)) {
            toast("请先开启「显示在其他应用上层」权限")
            OverlayPermission.openSettings(this)
            return
        }
        session?.flush()
        notesPanel?.saveNow()
        Handler(Looper.getMainLooper()).postDelayed({
            FloatingReaderService.start(this, doc.id)
            finish()
        }, 160)
    }

    override fun onPause() {
        super.onPause()
        session?.flush()
        notesPanel?.onPause()
    }

    override fun onDestroy() {
        session?.destroy()
        super.onDestroy()
    }
}
