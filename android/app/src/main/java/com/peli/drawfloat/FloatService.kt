package com.peli.drawfloat

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader

/**
 * 다른 앱(태블릿오더) 위에 투명한 전체화면 창을 하나 깔고, 그 안에서 그림들이 떠다니게 함.
 * 창은 터치를 받지 않으므로(통과) 손님은 아래 주문 화면을 그대로 쓸 수 있음.
 */
class FloatService : Service() {

    private var wm: WindowManager? = null
    private var web: WebView? = null
    private val ui = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startAsForeground()
        addOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (web == null) addOverlay()
        return START_STICKY
    }

    override fun onDestroy() {
        removeOverlay()
        instance = null
        super.onDestroy()
    }

    fun reload() = ui.post { web?.reload() }

    @Suppress("DEPRECATION")
    private fun startAsForeground() {
        val chId = "draw_float"
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(chId, "그림 플로팅", NotificationManager.IMPORTANCE_MIN))
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, chId) else Notification.Builder(this)
        val n = b.setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("그림 플로팅 켜짐 · 누르면 허브 열기")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(11, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(11, n)
    }

    @Suppress("DEPRECATION")
    @SuppressLint("SetJavaScriptEnabled")
    private fun addOverlay() {
        if (web != null || !Native.canOverlay(this)) return
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // 안드로이드 12+: 터치가 아래 앱으로 통과하려면 창 불투명도가 시스템 한도(보통 0.8) 이하여야 함
            if (Build.VERSION.SDK_INT >= 31) {
                val im = getSystemService(INPUT_SERVICE) as InputManager
                alpha = im.maximumObscuringOpacityForTouch.coerceAtMost(0.8f)
            }
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        val v = WebView(this)
        v.setBackgroundColor(Color.TRANSPARENT)
        v.settings.javaScriptEnabled = true
        v.settings.domStorageEnabled = true
        v.settings.textZoom = 100
        v.isFocusable = false
        v.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)
        }
        v.addJavascriptInterface(Bridge(), "Native")
        try {
            wm?.addView(v, lp)
            web = v
            v.loadUrl("https://appassets.androidplatform.net/assets/hub/float.html")
        } catch (_: Exception) { }
    }

    private fun removeOverlay() {
        web?.let {
            try { wm?.removeView(it) } catch (_: Exception) { }
            it.destroy()
        }
        web = null
    }

    inner class Bridge {
        @JavascriptInterface fun saveImage(dataUrl: String, name: String): Boolean = Native.saveImage(this@FloatService, dataUrl, name)
        @JavascriptInterface fun getItem(k: String): String? = Native.sp(this@FloatService).getString("js_$k", null)
        @JavascriptInterface fun setItem(k: String, v: String) { Native.sp(this@FloatService).edit().putString("js_$k", v).apply() }
        @JavascriptInterface fun isOverlay(): Boolean = true
    }

    companion object {
        @Volatile var instance: FloatService? = null
    }
}
