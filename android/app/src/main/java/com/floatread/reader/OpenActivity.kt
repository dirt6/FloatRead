package com.floatread.reader

import android.content.ComponentCallbacks
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OpenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val uris = extractUris(intent)
        if (uris.isEmpty()) {
            goHome()
            finish()
            return
        }
        toast("正在导入…")
        lifecycleScope.launch {
            val docs = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    try {
                        Store.importUri(uri)
                    } catch (err: Exception) {
                        Log.e("FloatRead", "import failed: ${err.message}")
                        null
                    }
                }
            }
            Store.refresh()
            if (docs.isEmpty()) {
                toast("导入失败，请重试")
                goHome()
                finish()
                return@launch
            }
            val primary = docs.first()
            if (OverlayPermission.canDraw(this@OpenActivity)) {
                FloatingReaderService.start(this@OpenActivity, primary.id)
                if (docs.size > 1) toast("已导入 ${docs.size} 个文件，正在打开第一个")
            } else {
                val home = Intent(this@OpenActivity, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_PENDING_FILE_ID, primary.id)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(home)
            }
            finish()
        }
    }

    private fun goHome() {
        try {
            val home = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(home)
        } catch (_: Exception) {
        }
    }

    private fun addIfFile(uri: Uri?, out: MutableList<Uri>) {
        if (uri == null) return
        val scheme = uri.scheme
        if (scheme == "content" || scheme == "file") out.add(uri)
    }

    private fun extractUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val result = ArrayList<Uri>()
        when (intent.action) {
            Intent.ACTION_VIEW -> addIfFile(intent.data, result)
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                addIfFile(uri, result)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                val list = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                list?.forEach { addIfFile(it, result) }
            }
        }
        if (result.isEmpty() && intent.clipData != null) {
            val clip = intent.clipData!!
            for (i in 0 until clip.itemCount) {
                addIfFile(clip.getItemAt(i).uri, result)
            }
        }
        if (result.isEmpty()) addIfFile(intent.data, result)
        return result.distinct()
    }
}
