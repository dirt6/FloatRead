package com.floatread.reader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PENDING_FILE_ID = "pending_file_id"
    }

    val hasOverlayPermission = mutableStateOf(false)
    val hasNotificationPermission = mutableStateOf(true)
    val overlayPrompt = mutableStateOf<DocFile?>(null)
    val pendingFileId = mutableStateOf<String?>(null)
    private var pendingFloatFileId: String? = null

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importUris(uris)
    }

    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasNotificationPermission.value = granted || Build.VERSION.SDK_INT < 33
    }

    private val sendLocalLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) handleSendLocal(uris)
    }
    private var pendingSendPeerId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(applicationContext)
        hasOverlayPermission.value = OverlayPermission.canDraw(this)
        hasNotificationPermission.value = hasNotificationPermissionNow()
        pendingFileId.value = intent.getStringExtra(EXTRA_PENDING_FILE_ID)

        maybeAskNotificationPermission()
        setContent {
            FloatReadAppTheme {
                MainScreen(activity = this)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        SyncManager.onUiVisible(this)
    }

    override fun onStop() {
        SyncManager.onUiHidden()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_PENDING_FILE_ID)?.let { pendingFileId.value = it }
        handlePendingFile()
    }

    override fun onResume() {
        super.onResume()
        hasOverlayPermission.value = OverlayPermission.canDraw(this)
        hasNotificationPermission.value = hasNotificationPermissionNow()
        Store.refresh()
        pendingFloatFileId?.let { id ->
            if (OverlayPermission.canDraw(this)) {
                pendingFloatFileId = null
                FloatingReaderService.start(this, id)
            }
        }
        handlePendingFile()
    }

    private fun hasNotificationPermissionNow(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun maybeAskNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (hasNotificationPermissionNow()) return
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        if (prefs.getBoolean("asked_notification", false)) return
        prefs.edit().putBoolean("asked_notification", true).apply()
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun handlePendingFile() {
        val id = pendingFileId.value ?: return
        pendingFileId.value = null
        val doc = Store.fileSync(id) ?: return
        if (OverlayPermission.canDraw(this)) {
            FloatingReaderService.start(this, doc.id)
        } else {
            pendingFloatFileId = doc.id
            overlayPrompt.value = doc
        }
    }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermissionNow()) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun openAppSettings() {
        try {
            val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun openNotificationSettings() {
        try {
            val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            openAppSettings()
        }
    }

    fun openOverlaySettings() {
        OverlayPermission.openSettings(this)
    }

    fun openImportPicker() {
        try {
            importLauncher.launch(arrayOf("*/*"))
        } catch (err: Exception) {
            toast("无法打开文件选择器：${err.message}")
        }
    }

    fun startLocalSend(peerId: String) {
        pendingSendPeerId = peerId
        try {
            sendLocalLauncher.launch(arrayOf("*/*"))
        } catch (err: Exception) {
            toast("无法打开文件选择器：${err.message}")
        }
    }

    private fun handleSendLocal(uris: List<Uri>) {
        val peerId = pendingSendPeerId ?: return
        pendingSendPeerId = null
        lifecycleScope.launch {
            val docs = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    try {
                        Store.importUri(uri)
                    } catch (err: Exception) {
                        null
                    }
                }
            }
            Store.refresh()
            if (docs.isEmpty()) {
                toast("导入失败，请重试")
            } else {
                SyncManager.sendFiles(peerId, docs.map { it.id })
            }
        }
    }

    private fun importUris(uris: List<Uri>) {
        lifecycleScope.launch {
            val docs = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    try {
                        Store.importUri(uri)
                    } catch (err: Exception) {
                        null
                    }
                }
            }
            Store.refresh()
            if (docs.isEmpty()) {
                toast("导入失败，请重试")
            } else {
                toast("已导入 ${docs.size} 个文件")
                if (docs.size == 1) openFloat(docs.first())
            }
        }
    }

    fun openFloat(doc: DocFile) {
        if (OverlayPermission.canDraw(this)) {
            FloatingReaderService.start(this, doc.id)
        } else {
            pendingFloatFileId = doc.id
            overlayPrompt.value = doc
        }
    }

    fun openFullscreen(doc: DocFile) {
        ReaderActivity.launch(this, doc.id)
    }

    fun goToOverlaySettingsFor(doc: DocFile) {
        pendingFloatFileId = doc.id
        overlayPrompt.value = null
        OverlayPermission.openSettings(this)
    }

    fun dismissOverlayPrompt() {
        overlayPrompt.value = null
        pendingFloatFileId = null
    }

    fun openFullscreenFromPrompt(doc: DocFile) {
        overlayPrompt.value = null
        pendingFloatFileId = null
        openFullscreen(doc)
    }

    fun deleteFile(doc: DocFile) {
        Store.delete(doc.id)
        toast("已删除")
    }
}
