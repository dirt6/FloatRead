package com.floatread.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun FloatReadAppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val accent = colorResource(R.color.accent)
    val onAccent = colorResource(R.color.on_accent)
    val paper = colorResource(R.color.paper)
    val ink = colorResource(R.color.ink)
    val muted = colorResource(R.color.muted)
    val surface = colorResource(R.color.surface)
    val line = colorResource(R.color.line)
    val colorScheme = if (dark) {
        darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = colorResource(R.color.accent_soft),
            onPrimaryContainer = ink,
            secondary = accent,
            onSecondary = onAccent,
            background = paper,
            onBackground = ink,
            surface = surface,
            onSurface = ink,
            surfaceVariant = colorResource(R.color.paper_2),
            onSurfaceVariant = muted,
            outline = line,
            error = colorResource(R.color.warn),
            onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = colorResource(R.color.accent_soft),
            onPrimaryContainer = ink,
            secondary = accent,
            onSecondary = onAccent,
            background = paper,
            onBackground = ink,
            surface = surface,
            onSurface = ink,
            surfaceVariant = colorResource(R.color.paper_2),
            onSurfaceVariant = muted,
            outline = line,
            error = colorResource(R.color.warn),
            onError = Color.White,
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

@Composable
fun MainScreen(activity: MainActivity) {
    val files by Store.files.collectAsState()
    val lastId by Store.lastId.collectAsState()
    val defaultFloat by Store.defaultFloat.collectAsState()
    val deviceName by Store.deviceName.collectAsState()
    var tab by rememberSaveable { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    val lastFile = remember(files, lastId) { files.firstOrNull { it.id == lastId } }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    activity.overlayPrompt.value?.let { doc ->
        AlertDialog(
            onDismissRequest = { activity.dismissOverlayPrompt() },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "需要悬浮窗权限",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
            text = {
                Text(
                    "开启「显示在其他应用上层」后，就能把「${doc.name}」挂在微信、QQ 等应用上，一边看一边回复消息。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(onClick = { activity.goToOverlaySettingsFor(doc) }) {
                    Text("去开启")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { activity.openFullscreenFromPrompt(doc) }) {
                        Text("先全屏阅读", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { activity.dismissOverlayPrompt() }) {
                        Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
        )
    }

    val pairRequest by SyncManager.pairRequest.collectAsState()
    pairRequest?.let { request ->
        AlertDialog(
            onDismissRequest = { SyncManager.respondPair(false) },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "配对请求",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
            text = {
                Text(
                    "${request.name}（${platformLabel(request.platform)}）想和这台设备配对。配对后就可以互传文件。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(onClick = { SyncManager.respondPair(true) }) {
                    Text("允许")
                }
            },
            dismissButton = {
                TextButton(onClick = { SyncManager.respondPair(false) }) {
                    Text("拒绝", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = { BottomBar(tab) { tab = it } },
        floatingActionButton = {
            if (tab == 0) {
                ExtendedFloatingActionButton(
                    onClick = { activity.openImportPicker() },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(999.dp),
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text("导入文件", fontWeight = FontWeight.Medium) },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        when (tab) {
            0 -> LibraryScreen(
                modifier = Modifier.padding(padding),
                files = files,
                query = query,
                onQueryChange = { query = it },
                lastFile = lastFile,
                hasOverlayPermission = activity.hasOverlayPermission.value,
                onOpenOverlaySettings = { activity.openOverlaySettings() },
                onOpenFloat = { activity.openFloat(it) },
                onOpenFullscreen = { activity.openFullscreen(it) },
                onOpenDefault = { doc ->
                    if (defaultFloat) activity.openFloat(doc) else activity.openFullscreen(doc)
                },
                onImport = { activity.openImportPicker() },
                onDelete = { activity.deleteFile(it) },
            )
            1 -> TransferScreen(
                modifier = Modifier.padding(padding),
                deviceName = deviceName,
                files = files,
                onStartLocalSend = { activity.startLocalSend(it) },
            )
            2 -> SettingsScreen(
                modifier = Modifier.padding(padding),
                hasOverlayPermission = activity.hasOverlayPermission.value,
                hasNotificationPermission = activity.hasNotificationPermission.value,
                deviceName = deviceName,
                defaultFloat = defaultFloat,
                onOpenOverlaySettings = { activity.openOverlaySettings() },
                onRequestNotification = { activity.requestNotificationPermission() },
                onOpenNotificationSettings = { activity.openNotificationSettings() },
                onOpenAppSettings = { activity.openAppSettings() },
                onSaveDeviceName = { name ->
                    Store.setDeviceName(name)
                    context.toast("设备名称已保存")
                },
                onDefaultFloatChange = { Store.setDefaultFloat(it) },
            )
        }
    }
}

@Composable
private fun BottomBar(selected: Int, onSelect: (Int) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Column {
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(62.dp),
            ) {
                val items = listOf(
                    Triple(Icons.Default.Home, "书库", 0),
                    Triple(Icons.Default.Send, "传输", 1),
                    Triple(Icons.Default.Settings, "设置", 2),
                )
                items.forEach { (icon, label, index) ->
                    val isSelected = selected == index
                    val tint = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable { onSelect(index) },
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            icon,
                            contentDescription = label,
                            tint = tint,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            label,
                            fontSize = 11.sp,
                            color = tint,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryScreen(
    modifier: Modifier,
    files: List<DocFile>,
    query: String,
    onQueryChange: (String) -> Unit,
    lastFile: DocFile?,
    hasOverlayPermission: Boolean,
    onOpenOverlaySettings: () -> Unit,
    onOpenFloat: (DocFile) -> Unit,
    onOpenFullscreen: (DocFile) -> Unit,
    onOpenDefault: (DocFile) -> Unit,
    onImport: () -> Unit,
    onDelete: (DocFile) -> Unit,
) {
    val filtered = remember(files, query) {
        if (query.isBlank()) files else files.filter { it.name.contains(query.trim(), ignoreCase = true) }
    }
    var deleteTarget by remember { mutableStateOf<DocFile?>(null) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { LibraryHeader() }
        item { LibrarySearchField(query, onQueryChange) }
        if (!hasOverlayPermission && query.isBlank()) {
            item { OverlayBanner(onOpenOverlaySettings) }
        }
        if (query.isBlank() && lastFile != null) {
            item(key = "continue_${lastFile.id}") {
                ContinueCard(lastFile, onOpenFloat, onOpenFullscreen)
            }
        }
        if (files.isEmpty() && query.isBlank()) {
            item { EmptyState(onImport) }
        } else {
            item {
                SectionHeader("书库", filtered.size)
            }
            if (filtered.isEmpty()) {
                item {
                    Text(
                        "没有找到「${query.trim()}」",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            }
            items(filtered, key = { it.id }) { doc ->
                FileRow(
                    file = doc,
                    onClick = { onOpenDefault(doc) },
                    onFloat = { onOpenFloat(doc) },
                    onFullscreen = { onOpenFullscreen(doc) },
                    onDelete = { deleteTarget = doc },
                )
            }
        }
    }

    deleteTarget?.let { doc ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "删除文件？",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp,
                )
            },
            text = {
                Text(
                    "「${doc.name}」会从浮读书库中移除，本机副本也会删除。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(doc)
                    deleteTarget = null
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }
}

@Composable
private fun LibraryHeader() {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text(
            "浮读",
            fontFamily = FontFamily.Serif,
            fontSize = 32.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "读完就走，来回自由",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            letterSpacing = 2.sp,
        )
    }
}

@Composable
private fun LibrarySearchField(query: String, onQueryChange: (String) -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { innerTextField ->
                    Box {
                        if (query.isEmpty()) {
                            Text(
                                "搜索书库…",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 14.sp,
                            )
                        }
                        innerTextField()
                    }
                },
            )
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "清除搜索",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlayBanner(onOpenOverlaySettings: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "悬浮窗权限未开启",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "开启后可在微信、QQ 上开小窗阅读",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onOpenOverlaySettings) {
                Text("去开启")
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontFamily = FontFamily.Serif,
            fontSize = 20.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.weight(1f))
        Text(
            "$count 个文件",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ContinueCard(
    file: DocFile,
    onOpenFloat: (DocFile) -> Unit,
    onOpenFullscreen: (DocFile) -> Unit,
) {
    val progress = remember(file.progress) { Store.parseProgress(file.progress) }
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TypeBadge(file.ext, 46.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "继续阅读",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.5.sp,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        file.name,
                        fontFamily = FontFamily.Serif,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 24.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    val meta = buildString {
                        if (!progress.label.isNullOrBlank()) {
                            append(progress.label)
                            append(" · ")
                        }
                        append(timeAgo(if (file.lastOpenedAt > 0) file.lastOpenedAt else file.addedAt))
                    }
                    Text(
                        meta,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (progress.fraction != null) {
                Spacer(Modifier.height(14.dp))
                ThinProgress(progress.fraction)
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { onOpenFloat(file) },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    Text("悬浮阅读", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.width(6.dp))
                TextButton(onClick = { onOpenFullscreen(file) }) {
                    Text(
                        "全屏阅读",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun FileRow(
    file: DocFile,
    onClick: () -> Unit,
    onFloat: () -> Unit,
    onFullscreen: () -> Unit,
    onDelete: () -> Unit,
) {
    val progress = remember(file.progress) { Store.parseProgress(file.progress) }
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TypeBadge(file.ext, 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    file.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                val ts = if (file.lastOpenedAt > 0) file.lastOpenedAt else file.addedAt
                Text(
                    listOf(typeLabel(file.ext), formatSize(file.size), timeAgo(ts)).joinToString(" · "),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (progress.fraction != null) {
                    Spacer(Modifier.height(8.dp))
                    ThinProgress(progress.fraction)
                    if (!progress.label.isNullOrBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            progress.label ?: "",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "更多操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    containerColor = MaterialTheme.colorScheme.surface,
                ) {
                    DropdownMenuItem(
                        text = { Text("悬浮阅读") },
                        onClick = {
                            menuOpen = false
                            onFloat()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("全屏阅读") },
                        onClick = {
                            menuOpen = false
                            onFullscreen()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除", color = MaterialTheme.colorScheme.primary) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TypeBadge(ext: String, size: Dp) {
    val color = typeColor(ext)
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            typeLabel(ext),
            color = colorResource(R.color.on_badge),
            fontSize = (size.value * 0.27f).sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
        )
    }
}

@Composable
private fun typeColor(ext: String): Color {
    return when (ext.lowercase()) {
        "pdf" -> colorResource(R.color.type_pdf)
        "doc", "docx", "wps" -> colorResource(R.color.type_doc)
        "xls", "xlsx", "xlsm", "csv", "tsv" -> colorResource(R.color.type_xls)
        "ppt", "pptx", "dps" -> colorResource(R.color.type_ppt)
        "epub" -> colorResource(R.color.type_epub)
        "md", "markdown", "txt", "log", "json", "xml", "yaml", "yml", "ini", "conf", "html", "htm",
        "css", "js", "ts", "jsx", "tsx", "py", "java", "kt", "kts", "c", "cpp", "h", "hpp", "cs",
        "go", "rs", "rb", "php", "sh", "bat", "sql", "toml" -> colorResource(R.color.type_txt)
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico" -> colorResource(R.color.type_img)
        else -> colorResource(R.color.type_other)
    }
}

@Composable
private fun ThinProgress(fraction: Float) {
    val value = fraction.coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(value)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun EmptyState(onImport: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 26.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "浮",
                fontFamily = FontFamily.Serif,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "把文件交给浮读",
            fontFamily = FontFamily.Serif,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "在微信 / QQ 里打开文件后，选择\n「用其他应用打开」→「浮读」",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(18.dp))
        OutlinedButton(
            onClick = onImport,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        ) {
            Text("导入本地文件", fontSize = 13.sp)
        }
    }
}

@Composable
private fun SettingsScreen(
    modifier: Modifier,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    deviceName: String,
    defaultFloat: Boolean,
    onOpenOverlaySettings: () -> Unit,
    onRequestNotification: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onSaveDeviceName: (String) -> Unit,
    onDefaultFloatChange: (Boolean) -> Unit,
) {
    var name by remember(deviceName) { mutableStateOf(deviceName) }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                "设置",
                fontFamily = FontFamily.Serif,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
            )
        }
        item {
            SettingsCard("悬浮窗") {
                SettingRow(
                    title = if (hasOverlayPermission) "已开启" else "未开启",
                    description = "在微信、QQ 等应用上显示小窗所需",
                    titleColor = if (hasOverlayPermission) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.error,
                    actionLabel = if (hasOverlayPermission) "去设置" else "去开启",
                    onAction = onOpenOverlaySettings,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "小米 / Redmi 若悬浮窗不稳定，可在应用信息里再允许「后台弹出界面」，并把省电策略设为「无限制」。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(2.dp))
                TextButton(onClick = onOpenAppSettings) {
                    Text("打开应用信息", fontSize = 13.sp)
                }
            }
        }
        item {
            SettingsCard("通知") {
                SettingRow(
                    title = if (hasNotificationPermission) "通知已允许" else "通知未允许",
                    description = "悬浮阅读时显示常驻通知，可随时关闭",
                    titleColor = if (hasNotificationPermission) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.error,
                    actionLabel = if (hasNotificationPermission) "设置" else "允许",
                    onAction = {
                        if (hasNotificationPermission) onOpenNotificationSettings() else onRequestNotification()
                    },
                )
            }
        }
        item {
            SettingsCard("阅读") {
                Text(
                    "点击文件时默认",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                RadioRow("悬浮小窗", defaultFloat) { onDefaultFloatChange(true) }
                RadioRow("全屏阅读", !defaultFloat) { onDefaultFloatChange(false) }
                Spacer(Modifier.height(4.dp))
                Text(
                    "小窗可以拖动、调整大小、收起为悬浮球；全屏时点右上角「悬浮阅读」也能随时切回小窗。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            SettingsCard("这台设备") {
                Text(
                    "同一 Wi-Fi 下互传、配对时显示的名字",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = TextStyle(fontSize = 14.sp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onSaveDeviceName(name) },
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Text("保存", fontSize = 13.sp)
                    }
                }
            }
        }
        item {
            SettingsCard("关于") {
                Text(
                    "浮读 1.0.0",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "文件只保存在这台设备上，不会上传到服务器。\n支持 PDF、DOCX、XLSX / XLS / CSV、PPTX、EPUB、TXT / Markdown、图片与常见文本文件。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "外观跟随系统浅色 / 深色模式。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text(
                title,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                letterSpacing = 1.sp,
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun SettingRow(
    title: String,
    description: String,
    titleColor: Color,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = titleColor,
            )
            Text(
                description,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = onAction) {
            Text(actionLabel)
        }
    }
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(
                selectedColor = MaterialTheme.colorScheme.primary,
                unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        )
        Text(
            label,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
fun TransferScreen(
    modifier: Modifier,
    deviceName: String,
    files: List<DocFile>,
    onStartLocalSend: (String) -> Unit,
) {
    val peers by SyncManager.peers.collectAsState()
    val pairing by SyncManager.pairing.collectAsState()
    val transfer by SyncManager.transfer.collectAsState()
    var pickerPeer by remember { mutableStateOf<SyncManager.Peer?>(null) }
    var showManual by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                "传输",
                fontFamily = FontFamily.Serif,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
            )
        }
        item {
            SettingsCard("这台设备") {
                Text(
                    deviceName,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "地址 ${SyncManager.localAddressString()}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "在同一 Wi-Fi 下打开电脑端浮读的「传输」页，像文件传输助手一样互传文件。传文件时两端 App 都需要开着。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        pairing?.let { status ->
            item {
                SettingsCard("配对中") {
                    Text(
                        "正在等待「${status.targetName}」确认配对…",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "请让对方在浮读里点「允许」。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        transfer?.let { status ->
            item { TransferStatusCard(status) { SyncManager.clearTransfer() } }
        }
        item { SectionHeader("附近设备", peers.size) }
        if (peers.isEmpty()) {
            item {
                SettingsCard("没有发现设备") {
                    Text(
                        "确保手机和电脑连接同一个 Wi-Fi，并都已打开浮读，然后等几秒。若路由器关闭了广播，可以用下面的手动连接。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        items(peers, key = { it.id }) { peer ->
            PeerCard(
                peer = peer,
                pairingBusy = pairing != null,
                onPair = { SyncManager.requestPairTo(peer.host, peer.port, peer.name) },
                onPickLibrary = { pickerPeer = peer },
                onSendLocal = { onStartLocalSend(peer.id) },
            )
        }
        item {
            TextButton(onClick = { showManual = true }) {
                Text("手动连接（输入 IP 地址）", fontSize = 13.sp)
            }
        }
        item {
            Text(
                "传输时会自动带上这份文件的阅读进度和笔记。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }

    pickerPeer?.let { peer ->
        LibraryPickerDialog(
            files = files,
            peerName = peer.name,
            onDismiss = { pickerPeer = null },
            onSend = { ids ->
                SyncManager.sendFiles(peer.id, ids)
                pickerPeer = null
            },
        )
    }
    if (showManual) {
        ManualConnectDialog(
            onDismiss = { showManual = false },
            onConnect = { hostInput ->
                SyncManager.requestPairTo(hostInput, null, null)
                showManual = false
            },
        )
    }
}

@Composable
private fun TransferStatusCard(status: SyncManager.TransferStatus, onClear: () -> Unit) {
    val receiving = status.direction == "receive"
    val title = when {
        status.error != null -> if (receiving) "接收失败" else "发送失败"
        status.done -> if (receiving) "已接收" else "已发送"
        receiving -> "正在接收"
        else -> "正在发送"
    }
    SettingsCard(if (receiving) "来自 ${status.peerName}" else "发送到 ${status.peerName}") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    status.fileName,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                val subtitle = if (status.error != null) "$title：${status.error}" else title
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = if (status.error != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (status.done) {
                TextButton(onClick = onClear) {
                    Text("关闭", fontSize = 12.sp)
                }
            }
        }
        if (!status.done) {
            Spacer(Modifier.height(8.dp))
            ThinProgress(status.fraction)
        }
    }
}

@Composable
private fun PeerCard(
    peer: SyncManager.Peer,
    pairingBusy: Boolean,
    onPair: () -> Unit,
    onPickLibrary: () -> Unit,
    onSendLocal: () -> Unit,
) {
    val platformText = platformLabel(peer.platform)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        platformText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        peer.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        (if (peer.paired) "已配对" else "未配对") + " · " + (if (peer.online) "在线" else "离线"),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (peer.host.isNotBlank()) {
                        Text(
                            "${peer.host}:${peer.port}",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                if (!peer.paired) {
                    Button(
                        onClick = onPair,
                        enabled = !pairingBusy,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Text("配对", fontSize = 13.sp)
                    }
                }
            }
            if (peer.paired) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onPickLibrary) {
                        Text("从书库发送", fontSize = 13.sp)
                    }
                    TextButton(onClick = onSendLocal) {
                        Text("发送本机文件", fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryPickerDialog(
    files: List<DocFile>,
    peerName: String,
    onDismiss: () -> Unit,
    onSend: (List<String>) -> Unit,
) {
    var selected by remember { mutableStateOf(setOf<String>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                "从书库发送到 $peerName",
                fontFamily = FontFamily.Serif,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            if (files.isEmpty()) {
                Text(
                    "书库还是空的，先在书库或传输页导入一些文件吧。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 340.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(files, key = { it.id }) { doc ->
                        val checked = doc.id in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    selected = if (checked) selected - doc.id else selected + doc.id
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    doc.name,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    typeLabel(doc.ext) + " · " + formatSize(doc.size),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSend(selected.toList()) },
                enabled = selected.isNotEmpty(),
            ) {
                Text(if (selected.isEmpty()) "发送" else "发送 (${selected.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

@Composable
private fun ManualConnectDialog(
    onDismiss: () -> Unit,
    onConnect: (String) -> Unit,
) {
    var host by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                "手动连接",
                fontFamily = FontFamily.Serif,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column {
                Text(
                    "输入对方设备上显示的地址，例如 192.168.1.5 或 192.168.1.5:42800。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text("192.168.1.5:42800", fontSize = 13.sp) },
                    textStyle = TextStyle(fontSize = 14.sp),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConnect(host) },
                enabled = host.isNotBlank(),
            ) {
                Text("连接")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

private fun platformLabel(platform: String): String = when (platform.lowercase()) {
    "windows", "macos", "linux" -> "电脑"
    "android" -> "手机"
    else -> "设备"
}
