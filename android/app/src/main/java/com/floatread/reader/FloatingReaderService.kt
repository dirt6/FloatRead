package com.floatread.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs

class FloatingReaderService : Service() {

    companion object {
        const val ACTION_SHOW = "com.floatread.reader.action.SHOW_FLOAT"
        const val ACTION_STOP = "com.floatread.reader.action.STOP_FLOAT"
        const val EXTRA_FILE_ID = "file_id"
        private const val NOTIF_ID = 4301
        private const val CHANNEL_ID = "float_reading"
        private const val PREFS = "float_window"
        private const val KEY_W = "w"
        private const val KEY_H = "h"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        private const val KEY_BALL_X = "ball_x"
        private const val KEY_BALL_Y = "ball_y"

        fun start(context: Context, fileId: String) {
            val intent = Intent(context, FloatingReaderService::class.java).apply {
                action = ACTION_SHOW
                putExtra(EXTRA_FILE_ID, fileId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, FloatingReaderService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private var rootView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var ballView: View? = null
    private var ballParams: WindowManager.LayoutParams? = null
    private var webView: WebView? = null
    private var session: ReaderSession? = null
    private var notesPanel: NotesPanel? = null
    private var currentFile: DocFile? = null
    private var loadedFileId: String? = null
    private var windowAdded = false
    private var minimized = false
    private var closing = false
    private var touchSlop = 0
    private var notificationManager: NotificationManager? = null
    private var foregroundStarted = false
    private var webFocusMode = 0
    private var selectionLocked = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannel()
        SyncManager.onFloatingActive(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }

        // 先把前台通知挂起来，避免 startForegroundService 超时。
        if (!foregroundStarted) {
            startForegroundCompat(buildNotification(currentFile?.name ?: "正在打开…", currentFile?.id, minimized))
            foregroundStarted = true
        }

        val fileId = intent?.getStringExtra(EXTRA_FILE_ID) ?: Store.lastIdValue()
        if (fileId == null) {
            toast("还没有可以阅读的文件")
            stopSelf()
            return START_NOT_STICKY
        }
        val file = Store.fileSync(fileId)
        if (file == null) {
            toast("文件已不存在")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!OverlayPermission.canDraw(this)) {
            toast("请先在浮读中开启「显示在其他应用上层」权限")
            stopSelf()
            return START_NOT_STICKY
        }

        currentFile = file
        Store.markOpened(file.id)
        ensureOverlay()
        showWindow(file)
        updateNotification()
        return START_NOT_STICKY
    }

    private fun createChannel() {
        val manager = notificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "悬浮阅读",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "悬浮窗阅读时显示的通知"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(fileName: String?, fileId: String?, minimizedState: Boolean): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("浮读 · 悬浮阅读")
            .setContentText(if (minimizedState) "已收起为悬浮球：$fileName" else (fileName ?: "正在打开…"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setSilent(true)

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        if (fileId != null) {
            builder.setContentIntent(
                PendingIntent.getActivity(
                    this,
                    2001,
                    Intent(this, ReaderActivity::class.java).apply {
                        putExtra(ReaderActivity.EXTRA_FILE_ID, fileId)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    flags
                )
            )
            builder.addAction(
                R.drawable.ic_notification,
                "全屏",
                PendingIntent.getActivity(
                    this,
                    2002,
                    Intent(this, ReaderActivity::class.java).apply {
                        putExtra(ReaderActivity.EXTRA_FILE_ID, fileId)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    flags
                )
            )
        } else {
            builder.setContentIntent(
                PendingIntent.getActivity(
                    this,
                    2001,
                    Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    flags
                )
            )
        }
        builder.addAction(
            R.drawable.ic_notification,
            "关闭",
            PendingIntent.getService(
                this,
                2003,
                Intent(this, FloatingReaderService::class.java).setAction(ACTION_STOP),
                flags
            )
        )
        return builder.build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification() {
        val file = currentFile ?: return
        val notification = buildNotification(file.name, file.id, minimized)
        if (foregroundStarted) {
            startForegroundCompat(notification)
        } else {
            notificationManager?.notify(NOTIF_ID, notification)
        }
    }

    private fun ensureOverlay() {
        if (rootView != null) return
        val inflater = LayoutInflater.from(this)
        val root = inflater.inflate(R.layout.view_floating_reader, null)
        rootView = root
        root.clipToOutline = true
        (root as? OverlayRootLayout)?.onOutsideTouch = { handleOutsideTouch() }

        val title = root.findViewById<TextView>(R.id.floatTitle)
        val titleBar = root.findViewById<View>(R.id.floatTitleBar)
        val webHost = root.findViewById<FrameLayout>(R.id.floatWebHost)
        val buttonExpand = root.findViewById<View>(R.id.floatBtnExpand)
        val buttonMin = root.findViewById<View>(R.id.floatBtnMin)
        val buttonClose = root.findViewById<View>(R.id.floatBtnClose)
        val buttonSelect = root.findViewById<View>(R.id.floatBtnSelect)
        val buttonCopy = root.findViewById<View>(R.id.floatBtnCopy)
        val buttonDone = root.findViewById<View>(R.id.floatBtnDone)
        val resizeHandle = root.findViewById<View>(R.id.floatResizeHandle)

        val reader = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true
        }
        webHost.addView(reader)
        webView = reader

        val newSession = ReaderSession(
            context = this,
            webView = reader,
            onOpenNotes = { selection -> toggleNotes(selection) },
            onError = { message -> toast("阅读器提示：$message") },
            onFocusModeChanged = { mode -> handleJsFocusMode(mode) }
        )
        session = newSession
        val panel = NotesPanel(
            this,
            selectionProvider = { callback -> newSession.readSelection(callback) },
            onVisibilityChanged = { visible -> handleNotesVisibility(visible) }
        )
        notesPanel = panel
        panel.attach(webHost)

        val dragListener = makeDragListener()
        titleBar.setOnTouchListener(dragListener)
        title.setOnTouchListener(dragListener)
        buttonExpand.setOnClickListener { expandToFullScreen() }
        buttonMin.setOnClickListener { minimize() }
        buttonClose.setOnClickListener { shutdown() }
        buttonSelect.setOnClickListener { enterSelectionMode() }
        buttonCopy.setOnClickListener { copySelection() }
        buttonDone.setOnClickListener { exitSelectionMode() }
        updateSelectionUi()

        resizeHandle.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startWidth = 0
            private var startHeight = 0

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val params = overlayParams ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startWidth = params.width
                        startHeight = params.height
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val screen = screenSize()
                        val minWidth = dp(230)
                        val minHeight = dp(250)
                        val maxWidth = (screen.x - params.x).coerceAtLeast(minWidth)
                        val maxHeight = (screen.y - params.y).coerceAtLeast(minHeight)
                        params.width = (startWidth + (event.rawX - downX)).toInt().coerceIn(minWidth, maxWidth)
                        params.height = (startHeight + (event.rawY - downY)).toInt().coerceIn(minHeight, maxHeight)
                        try {
                            windowManager.updateViewLayout(rootView, params)
                        } catch (_: Exception) {
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        saveGeometry()
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun toggleNotes(selection: String = "") {
        val file = currentFile ?: return
        if (selectionLocked) {
            selectionLocked = false
            updateSelectionUi()
        }
        notesPanel?.toggle(file.id, selection)
    }

    private fun updateSelectionUi() {
        val root = rootView ?: return
        (root as? OverlayRootLayout)?.suppressActionMode = selectionLocked
        root.findViewById<View>(R.id.floatBtnSelect)?.visibility =
            if (selectionLocked) View.GONE else View.VISIBLE
        root.findViewById<View>(R.id.floatBtnCopy)?.visibility =
            if (selectionLocked) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.floatBtnDone)?.visibility =
            if (selectionLocked) View.VISIBLE else View.GONE
    }

    private fun enterSelectionMode() {
        if (!windowAdded) return
        if (notesPanel?.isOpen() == true) {
            toast("请先关闭笔记")
            return
        }
        selectionLocked = true
        updateSelectionUi()
        clearWebInputAndReset()
        applyFocusMode(1)
        try {
            webView?.isFocusableInTouchMode = true
            webView?.requestFocusFromTouch()
        } catch (_: Exception) {
        }
        mainHandler.postDelayed({
            if (!selectionLocked) return@postDelayed
            try {
                webView?.requestFocusFromTouch()
            } catch (_: Exception) {
            }
        }, 100)
        toast("选字模式：长按选择文字，然后点“复制”")
    }

    private fun exitSelectionMode() {
        if (!selectionLocked) return
        selectionLocked = false
        updateSelectionUi()
        clearWebInputAndReset()
        applyFocusMode(0)
    }

    private fun copySelection() {
        val s = session ?: return
        s.readSelection { text ->
            mainHandler.post {
                val cleaned = text.replace("\u0000", "")
                if (cleaned.isBlank()) {
                    toast("先在页面上长按选中文字")
                    return@post
                }
                try {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("浮读", cleaned))
                    toast("已复制；点“完成”退出选字模式")
                } catch (err: Exception) {
                    toast("复制失败：${err.message}")
                }
            }
        }
    }

    private fun handleJsFocusMode(mode: Int) {
        if (notesPanel?.isOpen() == true) return
        if (mode == 1) return
        if (selectionLocked) {
            if (mode == 2) {
                selectionLocked = false
                updateSelectionUi()
                applyFocusMode(2)
            }
            return
        }
        applyFocusMode(mode)
    }

    private fun handleNotesVisibility(open: Boolean) {
        if (open) {
            if (selectionLocked) {
                selectionLocked = false
                updateSelectionUi()
            }
            webFocusMode = -1
            setWindowFocusable(true)
            return
        }
        clearWebInputAndReset()
        applyFocusMode(0)
    }

    private fun applyFocusMode(mode: Int) {
        if (!windowAdded) return
        val params = overlayParams ?: return
        val currentlyFocusable = (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
        if (mode == 0) {
            if (!currentlyFocusable && webFocusMode == 0) return
            setWindowFocusable(false)
            hideWebIme()
            try {
                webView?.clearFocus()
            } catch (_: Exception) {
            }
            webFocusMode = 0
            return
        }
        setWindowFocusable(true)
        if (mode == 1) {
            if (currentlyFocusable && webFocusMode == 1) return
            if (webFocusMode == 2) hideWebIme()
            webFocusMode = 1
            return
        }
        webFocusMode = 2
        mainHandler.postDelayed({ showWebImeIfNeeded() }, 80)
        mainHandler.postDelayed({ showWebImeIfNeeded() }, 240)
    }

    private fun setWindowFocusable(focusable: Boolean) {
        if (!windowAdded) return
        val root = rootView ?: return
        val params = overlayParams ?: return
        val currentlyFocusable = (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
        if (currentlyFocusable == focusable) return
        params.flags = if (focusable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        try {
            windowManager.updateViewLayout(root, params)
        } catch (_: Exception) {
        }
    }

    private fun showWebImeIfNeeded() {
        if (!windowAdded || webFocusMode != 2 || notesPanel?.isOpen() == true) return
        val wv = webView ?: return
        try {
            wv.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(wv, InputMethodManager.SHOW_IMPLICIT)
        } catch (_: Exception) {
        }
    }

    private fun hideWebIme() {
        val token = webView?.windowToken ?: rootView?.windowToken ?: return
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(token, 0)
        } catch (_: Exception) {
        }
    }

    private fun clearWebInputAndReset() {
        try {
            webView?.evaluateJavascript(
                "(function(){try{var a=document.activeElement;if(a&&typeof a.blur==='function')a.blur();var s=window.getSelection&&window.getSelection();if(s&&typeof s.removeAllRanges==='function')s.removeAllRanges();if(window.__frResetFocus)window.__frResetFocus();}catch(e){}})()",
                null
            )
        } catch (_: Exception) {
        }
    }

    private fun resetInputForHide() {
        if (selectionLocked) {
            selectionLocked = false
            updateSelectionUi()
        }
        clearWebInputAndReset()
        applyFocusMode(0)
    }

    private fun handleOutsideTouch() {
        if (!windowAdded) return
        if (selectionLocked) return
        val params = overlayParams ?: return
        if ((params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0) return
        if (notesPanel?.isOpen() == true) {
            notesPanel?.close()
            return
        }
        clearWebInputAndReset()
        applyFocusMode(0)
    }

    private fun makeDragListener(): View.OnTouchListener {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        return View.OnTouchListener { v, event ->
            val params = overlayParams ?: return@OnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) dragging = true
                    if (dragging) {
                        val screen = screenSize()
                        val topInset = statusBarHeight()
                        params.x = (startX + dx).toInt().coerceIn(0, (screen.x - params.width).coerceAtLeast(0))
                        params.y = (startY + dy).toInt().coerceIn(topInset, (screen.y - params.height).coerceAtLeast(topInset))
                        try {
                            windowManager.updateViewLayout(rootView, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) saveGeometry()
                    true
                }
                else -> false
            }
        }
    }

    private fun screenSize(): Point {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Point(metrics.widthPixels, metrics.heightPixels)
        }
    }

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun saveGeometry() {
        val params = overlayParams ?: return
        prefs.edit()
            .putInt(KEY_W, params.width)
            .putInt(KEY_H, params.height)
            .putInt(KEY_X, params.x)
            .putInt(KEY_Y, params.y)
            .apply()
    }

    private fun showWindow(file: DocFile) {
        val root = rootView ?: return
        if (windowAdded) {
            val changed = loadedFileId != file.id
            if (changed) loadFile(file) else resumeWebView()
            root.findViewById<TextView>(R.id.floatTitle).text = file.name
            return
        }
        val screen = screenSize()
        val topInset = statusBarHeight()
        val minWidth = dp(230)
        val minHeight = dp(250)
        val maxWidth = (screen.x - dp(8)).coerceAtLeast(minWidth)
        val maxHeight = (screen.y - topInset - dp(12)).coerceAtLeast(minHeight)
        val defaultWidth = (screen.x * 0.72f).toInt().coerceIn(minWidth, maxWidth)
        val defaultHeight = (screen.y * 0.56f).toInt().coerceIn(minHeight, maxHeight)
        val width = prefs.getInt(KEY_W, defaultWidth).coerceIn(minWidth, maxWidth)
        val height = prefs.getInt(KEY_H, defaultHeight).coerceIn(minHeight, maxHeight)
        val maxX = (screen.x - width).coerceAtLeast(0)
        val maxY = (screen.y - height).coerceAtLeast(topInset)
        val x = prefs.getInt(KEY_X, maxX - dp(8)).coerceIn(0, maxX)
        val y = prefs.getInt(KEY_Y, (screen.y * 0.12f).toInt()).coerceIn(topInset, maxY)

        val params = WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        overlayParams = params
        try {
            windowManager.addView(root, params)
            windowAdded = true
            webFocusMode = 0
            selectionLocked = false
            updateSelectionUi()
            minimized = false
            removeBall()
            root.findViewById<TextView>(R.id.floatTitle).text = file.name
            val changed = loadedFileId != file.id
            if (changed || webView?.url.isNullOrBlank()) loadFile(file) else resumeWebView()
        } catch (err: Exception) {
            toast("无法显示悬浮窗：${err.message}")
            stopSelf()
        }
    }

    private fun loadFile(file: DocFile) {
        val s = session ?: return
        notesPanel?.close()
        if (selectionLocked) {
            selectionLocked = false
            updateSelectionUi()
        }
        applyFocusMode(0)
        loadedFileId = file.id
        try {
            (webView as? WebView)?.onResume()
            webView?.resumeTimers()
        } catch (_: Exception) {
        }
        s.load(file, true)
    }

    private fun resumeWebView() {
        try {
            webView?.onResume()
            webView?.resumeTimers()
        } catch (_: Exception) {
        }
    }

    private fun minimize() {
        val root = rootView ?: return
        session?.flush()
        notesPanel?.close()
        resetInputForHide()
        try {
            webView?.onPause()
            webView?.pauseTimers()
        } catch (_: Exception) {
        }
        if (windowAdded) {
            try {
                windowManager.removeView(root)
            } catch (_: Exception) {
            }
            windowAdded = false
        }
        saveGeometry()
        minimized = true
        showBall()
        updateNotification()
    }

    private fun showBall() {
        if (ballView != null) return
        val size = dp(54)
        val ball = TextView(this).apply {
            text = "浮"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.on_accent))
            background = ContextCompat.getDrawable(context, R.drawable.bg_ball)
            elevation = dp(6).toFloat()
            contentDescription = "回到浮读"
        }
        val screen = screenSize()
        val topInset = statusBarHeight()
        val x = prefs.getInt(KEY_BALL_X, screen.x - size - dp(8)).coerceIn(0, (screen.x - size).coerceAtLeast(0))
        val y = prefs.getInt(KEY_BALL_Y, (screen.y * 0.55f).toInt()).coerceIn(topInset, (screen.y - size).coerceAtLeast(topInset))
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        ballParams = params
        ball.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startX = 0
            private var startY = 0
            private var moved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val p = ballParams ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = p.x
                        startY = p.y
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) moved = true
                        if (moved) {
                            val s = screenSize()
                            p.x = (startX + dx).toInt().coerceIn(0, (s.x - p.width).coerceAtLeast(0))
                            p.y = (startY + dy).toInt().coerceIn(statusBarHeight(), (s.y - p.height).coerceAtLeast(statusBarHeight()))
                            try {
                                windowManager.updateViewLayout(v, p)
                            } catch (_: Exception) {
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (moved) {
                            prefs.edit().putInt(KEY_BALL_X, p.x).putInt(KEY_BALL_Y, p.y).apply()
                        } else {
                            restoreFromBall()
                        }
                        return true
                    }
                }
                return false
            }
        })
        try {
            windowManager.addView(ball, params)
            ballView = ball
        } catch (err: Exception) {
            toast("无法显示悬浮球：${err.message}")
        }
    }

    private fun removeBall() {
        val ball = ballView ?: return
        try {
            windowManager.removeView(ball)
        } catch (_: Exception) {
        }
        ballView = null
        ballParams = null
    }

    private fun restoreFromBall() {
        removeBall()
        val file = currentFile ?: return
        minimized = false
        showWindow(file)
        updateNotification()
    }

    private fun expandToFullScreen() {
        val file = currentFile ?: return
        session?.flush()
        notesPanel?.close()
        exitSelectionMode()
        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_FILE_ID, file.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(intent)
            mainHandler.postDelayed({ if (!closing) stopSelf() }, 180)
        } catch (err: Exception) {
            toast("无法展开全屏：${err.message}")
        }
    }

    private fun shutdown() {
        if (closing) return
        closing = true
        session?.flush()
        notesPanel?.saveNow()
        mainHandler.postDelayed({ stopSelf() }, 200)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val screen = screenSize()
        if (windowAdded) {
            val params = overlayParams ?: return
            val topInset = statusBarHeight()
            params.width = params.width.coerceAtMost((screen.x - dp(8)).coerceAtLeast(dp(230)))
            params.height = params.height.coerceAtMost((screen.y - topInset - dp(12)).coerceAtLeast(dp(250)))
            params.x = params.x.coerceIn(0, (screen.x - params.width).coerceAtLeast(0))
            params.y = params.y.coerceIn(topInset, (screen.y - params.height).coerceAtLeast(topInset))
            try {
                windowManager.updateViewLayout(rootView, params)
            } catch (_: Exception) {
            }
        }
        val ball = ballView
        val bp = ballParams
        if (ball != null && bp != null) {
            bp.x = bp.x.coerceIn(0, (screen.x - bp.width).coerceAtLeast(0))
            bp.y = bp.y.coerceIn(statusBarHeight(), (screen.y - bp.height).coerceAtLeast(statusBarHeight()))
            try {
                windowManager.updateViewLayout(ball, bp)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        if (!closing) {
            try {
                session?.flush()
                notesPanel?.saveNow()
            } catch (_: Exception) {
            }
        }
        mainHandler.removeCallbacksAndMessages(null)
        val root = rootView
        if (windowAdded && root != null) {
            try {
                windowManager.removeView(root)
            } catch (_: Exception) {
            }
        }
        windowAdded = false
        removeBall()
        try {
            session?.destroy()
        } catch (_: Exception) {
        }
        session = null
        webView = null
        rootView = null
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        try {
            notificationManager?.cancel(NOTIF_ID)
        } catch (_: Exception) {
        }
        SyncManager.onFloatingInactive()
        super.onDestroy()
    }
}
