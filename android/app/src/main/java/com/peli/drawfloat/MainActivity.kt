package com.peli.drawfloat

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.webkit.WebViewAssetLoader

/** 허브(관리) 화면: 로그인·설정·응모 내역·추첨·QR 만들기·플로팅 켜기/끄기 */
class MainActivity : Activity() {

    private lateinit var web: WebView
    private val ui = Handler(Looper.getMainLooper())
    private var waitingPermission = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        web = WebView(this)
        setContentView(web)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            textZoom = 100
        }
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)
        }
        web.webChromeClient = WebChromeClient()   // confirm() 대화상자 표시
        web.addJavascriptInterface(Bridge(), "Native")
        web.loadUrl("https://appassets.androidplatform.net/assets/hub/" + (if (BuildConfig.IS_TABLE) "table.html" else "index.html"))

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        if (BuildConfig.IS_TABLE && Native.floatOn(this)) Native.startFloat(this)
    }

    override fun onResume() {
        super.onResume()
        if (waitingPermission) {
            waitingPermission = false
            if (Native.canOverlay(this)) {
                Native.setFloatOn(this, true)
                Native.startFloat(this)
            } else {
                Toast.makeText(this, "'다른 앱 위에 표시' 권한이 있어야 그림이 떠다녀요", Toast.LENGTH_LONG).show()
            }
        }
        if (::web.isInitialized) web.evaluateJavascript("window.onNativeResume&&window.onNativeResume()", null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.onBack?window.onBack():false") { r ->
            if (r != "true") moveTaskToBack(true)
        }
    }

    inner class Bridge {
        private val c get() = this@MainActivity

        @JavascriptInterface fun getItem(k: String): String? = Native.sp(c).getString("js_$k", null)
        @JavascriptInterface fun setItem(k: String, v: String) { Native.sp(c).edit().putString("js_$k", v).apply() }

        @JavascriptInterface fun isFloating(): Boolean = Native.floatOn(c) && FloatService.instance != null
        @JavascriptInterface fun canOverlay(): Boolean = Native.canOverlay(c)

        @JavascriptInterface fun setFloating(on: Boolean) = ui.post {
            if (on) {
                if (!Native.canOverlay(c)) {
                    waitingPermission = true
                    Toast.makeText(c, "'다른 앱 위에 표시'를 허용해 주세요", Toast.LENGTH_LONG).show()
                    try { startActivity(Native.overlayPermissionIntent(c)) } catch (_: Exception) {
                        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                    }
                } else {
                    Native.setFloatOn(c, true)
                    Native.startFloat(c)
                }
            } else {
                Native.setFloatOn(c, false)
                Native.stopFloat(c)
            }
        }

        /** 설정을 바꾼 뒤 플로팅 화면 새로고침 */
        @JavascriptInterface fun reloadFloat() { FloatService.instance?.reload() }

        @JavascriptInterface fun saveImage(dataUrl: String, name: String): Boolean = Native.saveImage(c, dataUrl, name)
        @JavascriptInterface fun saveText(name: String, text: String, mime: String): Boolean = Native.saveText(c, name, text, mime)

        @JavascriptInterface fun appVer(): String = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (_: Exception) { "" }

        @JavascriptInterface fun isTable(): Boolean = BuildConfig.IS_TABLE

        @JavascriptInterface fun toast(msg: String) = ui.post { Toast.makeText(c, msg, Toast.LENGTH_SHORT).show() }

        /** 플로팅을 켠 채로 허브 화면만 뒤로 (태블릿오더 앱이 다시 보이게) */
        @JavascriptInterface fun goBackground() = ui.post { moveTaskToBack(true) }
    }
}
