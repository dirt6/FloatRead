package com.floatread.reader

import android.net.Uri
import org.json.JSONObject

object ReaderUrls {
    const val BASE = "https://appassets.androidplatform.net"
    const val ASSET_PREFIX = "$BASE/assets/reader/"
    const val FILE_PREFIX = "$BASE/files/"

    fun fileUrl(file: DocFile): String = FILE_PREFIX + Uri.encode(file.storedName)

    fun readerUrl(file: DocFile, compact: Boolean, dark: Boolean): String {
        val isPdf = file.ext.equals("pdf", ignoreCase = true)
        val builder = StringBuilder(if (isPdf) "${ASSET_PREFIX}pdf.html" else "${ASSET_PREFIX}viewer.html")
        builder.append("?file=").append(Uri.encode(fileUrl(file)))
        builder.append("&ext=").append(Uri.encode(file.ext))
        builder.append("&theme=").append(if (dark) "dark" else "light")
        builder.append("&compact=").append(if (compact) "1" else "0")
        val progress = file.progress
        if (!progress.isNullOrBlank()) {
            try {
                val jo = JSONObject(progress)
                if (isPdf) {
                    val page = jo.optInt("page", 0)
                    if (page > 1) builder.append("#page=").append(page)
                } else {
                    val ratio = jo.optDouble("ratio", 0.0)
                    val sheet = jo.optInt("sheet", 0)
                    if (ratio > 0.0 || sheet > 0) {
                        builder.append("#p=").append(ratio).append("&sheet=").append(sheet)
                    }
                }
            } catch (_: Exception) {
            }
        }
        return builder.toString()
    }
}
