package com.peli.drawfloat

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import java.io.File

/** 허브 화면·플로팅 화면이 함께 쓰는 기능 (설정 저장, 그림/CSV 파일 저장, 플로팅 켜고 끄기) */
object Native {
    private const val FILE = "drawfloat"
    fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun floatOn(c: Context) = sp(c).getBoolean("floatOn", false)
    fun setFloatOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("floatOn", v).apply()

    fun canOverlay(c: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c)

    fun overlayPermissionIntent(c: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun startFloat(c: Context) {
        if (!canOverlay(c)) return
        val i = Intent(c, FloatService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        } catch (_: Exception) { }
    }

    fun stopFloat(c: Context) {
        c.stopService(Intent(c, FloatService::class.java))
    }

    /** data:image/...;base64,... → 갤러리 Pictures/DrawFloat 폴더 */
    fun saveImage(c: Context, dataUrl: String, name: String): Boolean = try {
        val comma = dataUrl.indexOf(',')
        val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
        val mime = when {
            dataUrl.startsWith("data:image/webp") -> "image/webp"
            dataUrl.startsWith("data:image/jpeg") -> "image/jpeg"
            else -> "image/png"
        }
        val ext = mime.substringAfter('/')
        val safe = name.replace(Regex("[^0-9A-Za-z가-힣_#.-]"), "_") + "." + ext
        writeMedia(c, safe, mime, bytes, Environment.DIRECTORY_PICTURES)
    } catch (_: Exception) { false }

    /** CSV 등 텍스트 → Download/DrawFloat 폴더 */
    fun saveText(c: Context, name: String, text: String, mime: String): Boolean = try {
        val bom = if (mime.contains("csv")) "﻿" else ""
        writeMedia(c, name, mime, (bom + text).toByteArray(Charsets.UTF_8), Environment.DIRECTORY_DOWNLOADS)
    } catch (_: Exception) { false }

    private fun writeMedia(c: Context, name: String, mime: String, bytes: ByteArray, dir: String): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/DrawFloat")
            }
            val coll = if (dir == Environment.DIRECTORY_PICTURES)
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val uri = c.contentResolver.insert(coll, cv) ?: return false
            c.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
            return true
        }
        // 안드로이드 9 이하: 앱 전용 폴더
        val f = File(c.getExternalFilesDir(dir) ?: c.filesDir, "DrawFloat").apply { mkdirs() }
        File(f, name).writeBytes(bytes)
        return true
    }
}
