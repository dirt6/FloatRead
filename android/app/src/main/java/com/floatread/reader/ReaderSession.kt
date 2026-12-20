package com.floatread.reader

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONTokener

@SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
class ReaderSession(
    private val context: Context,
    val webView: WebView,
    private val onOpenNotes: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onFocusModeChanged: (Int) -> Unit = {},
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val assetLoader: WebViewAssetLoader
    private val bridge = Bridge()
    private var fileId: String? = null
    private var loadedUrl: String? = null

    init {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_DEFAULT
            textZoom = 100
            setSupportZoom(true)
        }
        webView.setBackgroundColor(ContextCompat.getColor(context, R.color.page))
        webView.isVerticalScrollBarEnabled = true
        webView.isHorizontalScrollBarEnabled = false
        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .addPathHandler("/files/", WebViewAssetLoader.InternalStoragePathHandler(context, Store.libraryDir))
            .build()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (url.host == "appassets.androidplatform.net") {
                    val asset = serveAsset(url)
                    if (asset != null) return asset
                }
                return assetLoader.shouldInterceptRequest(url)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == "appassets.androidplatform.net") return false
                if (url.scheme == "http" || url.scheme == "https") {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, url).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    } catch (_: Exception) {
                    }
                }
                return true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    reportError("页面加载失败：${error.description}")
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                val text = "${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.e("FloatReadWeb", text)
                } else {
                    Log.d("FloatReadWeb", text)
                }
                return true
            }
        }
        webView.addJavascriptInterface(bridge, "FloatReadNative")
    }

    private fun serveAsset(url: Uri): WebResourceResponse? {
        val path = url.path ?: return null
        if (!path.startsWith("/assets/")) return null
        val relative = path.removePrefix("/assets/")
        if (relative.isBlank() || relative.contains("..")) return null
        val mime = when {
            relative.endsWith(".mjs") || relative.endsWith(".js") -> "text/javascript"
            relative.endsWith(".html") -> "text/html"
            relative.endsWith(".css") -> "text/css"
            relative.endsWith(".json") -> "application/json"
            relative.endsWith(".svg") -> "image/svg+xml"
            relative.endsWith(".png") -> "image/png"
            relative.endsWith(".wasm") -> "application/wasm"
            else -> return null
        }
        return try {
            val stream = context.assets.open(relative)
            val encoding = if (mime.startsWith("text/") || mime == "application/json" || mime == "image/svg+xml") "utf-8" else null
            WebResourceResponse(mime, encoding, stream)
        } catch (_: Exception) {
            null
        }
    }

    fun load(file: DocFile, compact: Boolean) {
        fileId = file.id
        val url = ReaderUrls.readerUrl(file, compact, Store.isDark())
        loadedUrl = url
        webView.loadUrl(url)
    }

    fun currentFileId(): String? = fileId

    fun flush() {
        try {
            webView.evaluateJavascript("(function(){try{if(window.__frFlush)window.__frFlush();}catch(e){}})()", null)
        } catch (_: Exception) {
        }
    }

    fun readSelection(callback: (String) -> Unit) {
        val js = "(function(){try{var s=window.getSelection();return s?s.toString():'';}catch(e){return '';}})()"
        try {
            webView.evaluateJavascript(js) { value ->
                val text = try {
                    val parsed = JSONTokener(value ?: "null").nextValue()
                    if (parsed is String) parsed else ""
                } catch (_: Exception) {
                    ""
                }
                callback(text)
            }
        } catch (_: Exception) {
            callback("")
        }
    }

    fun reload() {
        loadedUrl?.let { webView.loadUrl(it) }
    }

    fun destroy() {
        try {
            webView.stopLoading()
            webView.removeJavascriptInterface("FloatReadNative")
            webView.loadUrl("about:blank")
            webView.destroy()
        } catch (_: Exception) {
        }
    }

    private fun reportError(message: String) {
        Log.e("FloatRead", message)
        mainHandler.post { onError(message) }
    }

    inner class Bridge {
        @JavascriptInterface
        fun onProgress(json: String) {
            val id = fileId ?: return
            Store.saveProgress(id, json)
        }

        @JavascriptInterface
        fun openNotes() {
            mainHandler.post {
                readSelection { text -> mainHandler.post { onOpenNotes(text) } }
            }
        }

        @JavascriptInterface
        fun onError(message: String) {
            reportError(message)
        }

        @JavascriptInterface
        fun getAnnotations(): String {
            val id = fileId ?: return "[]"
            return try {
                Store.fileSync(id)?.annotations?.takeIf { it.isNotBlank() } ?: "[]"
            } catch (_: Exception) {
                "[]"
            }
        }

        @JavascriptInterface
        fun saveAnnotations(json: String) {
            val id = fileId ?: return
            try {
                Store.saveAnnotationsBlocking(id, json)
            } catch (_: Exception) {
            }
        }

        /** 0 = 释放焦点，1 = 为文字选择临时获取焦点，2 = 为输入获取焦点并显示输入法。 */
        @JavascriptInterface
        fun requestInputFocus() {
            mainHandler.post { onFocusModeChanged(2) }
        }

        @JavascriptInterface
        fun requestSelectionFocus() {
            mainHandler.post { onFocusModeChanged(1) }
        }

        @JavascriptInterface
        fun releaseInputFocus() {
            mainHandler.post { onFocusModeChanged(0) }
        }
    }
}
