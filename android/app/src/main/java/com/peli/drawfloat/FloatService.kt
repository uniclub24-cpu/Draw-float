package com.peli.drawfloat

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import java.io.ByteArrayOutputStream
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 손님 그림을 태블릿 화면(다른 앱 위)에 띄우는 서비스.
 * 그림마다 작은 창을 하나씩 띄우므로, 그림이 없는 곳은 아래 주문 화면을 그대로 터치할 수 있고
 * 그림을 터치하면 그림이 톡 밀려납니다.
 *  - 떠다니며 천천히 회전 (춤 없음)
 *  - 화면 끝을 넘어가면 살짝 밖으로 나갔다가 다시 돌아옴
 *  - Hi / 안녕 / 고마워 말풍선이 작게 잠깐 떴다 사라짐
 *  - 응모 그림 아래에 「🎁 12/21 추첨」 표시
 */
class FloatService : Service() {

    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val sprites = LinkedHashMap<Long, Sprite>()
    private var running = false
    private var lastFrame = 0L
    private var scrW = 1080
    private var scrH = 1920
    private var density = 1f

    // 서버 설정
    private var bubbles: List<String> = listOf("Hi", "안녕", "고마워")
    private var sizeKey = "normal"
    private var drawDate: String? = null
    private var pollWait = 3000L
    private var paused = false
    private var lastOk = 0L
    private var lastSnap = ""

    // 실행 확인 아이콘 (테이블 태블릿: 작고 불투명한 동그라미, 끌어서 옮기기 가능)
    private var statusView: FrameLayout? = null
    private var statusDot: View? = null
    private var statusLp: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        density = resources.displayMetrics.density
        measureScreen()
        startAsForeground()
        running = true
        addStatusIcon()
        lastFrame = System.nanoTime()
        Choreographer.getInstance().postFrameCallback(frame)
        ui.post(poll)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        ui.removeCallbacksAndMessages(null)
        sprites.values.toList().forEach { removeNow(it) }
        sprites.clear()
        statusView?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        statusView = null
        io.shutdownNow()
        instance = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        measureScreen()
    }

    /** 허브에서 설정을 바꾸면 호출: 그림을 다시 받아옴 */
    fun reload() = ui.post {
        sprites.values.toList().forEach { removeNow(it) }
        sprites.clear()
        pollWait = 500
        ui.removeCallbacks(poll)
        ui.postDelayed(poll, 300)
    }

    @Suppress("DEPRECATION")
    private fun measureScreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            scrW = b.width(); scrH = b.height()
        } else {
            val dm = android.util.DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            scrW = dm.widthPixels; scrH = dm.heightPixels
        }
    }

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

    // =====================================================================
    //  서버 폴링 (3초마다): 지금 떠 있어야 할 그림 목록
    // =====================================================================
    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            val conn = readConn()
            if (conn == null) { ui.postDelayed(this, 10000); return }
            val have = sprites.values.filter { !it.dying }.map { it.id }
            io.execute {
                var next = 3000L
                try {
                    val body = JSONObject().put("p_store", conn.store).put("p_have", JSONArray(have))
                    if (conn.table.isNotEmpty()) body.put("p_table", conn.table)
                    val res = rpc(conn, "draw_feed", body)
                    ui.post { applyFeed(res) }
                } catch (_: Exception) {
                    next = min(20000L, (pollWait * 1.6).toLong())
                    ui.post { updateStatus() }
                }
                pollWait = next
                ui.postDelayed(this, next)
            }
        }
    }

    private data class Conn(val url: String, val key: String, val store: String, val table: String)

    private fun readConn(): Conn? {
        val raw = Native.sp(this).getString("js_conn", null) ?: return null
        return try {
            val j = JSONObject(raw)
            val url = j.optString("url", "").ifEmpty { DEF_URL }.trim().trimEnd('/').removeSuffix("/rest/v1")
            val key = j.optString("key", "").trim()
            val store = j.optString("store", "").trim().lowercase()
            val table = j.optString("table", "").trim()
            if (key.isEmpty() || store.isEmpty()) null else Conn(url, key, store, table)
        } catch (_: Exception) { null }
    }

    private fun rpc(c: Conn, fn: String, body: JSONObject): JSONObject {
        val h = URL("${c.url}/rest/v1/rpc/$fn").openConnection() as HttpURLConnection
        try {
            h.requestMethod = "POST"
            h.connectTimeout = 8000; h.readTimeout = 15000
            h.doOutput = true
            h.setRequestProperty("apikey", c.key)
            if (!c.key.startsWith("sb_")) h.setRequestProperty("Authorization", "Bearer ${c.key}")
            h.setRequestProperty("Content-Type", "application/json")
            h.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = h.responseCode
            val txt = (if (code in 200..299) h.inputStream else h.errorStream).bufferedReader().use { it.readText() }
            if (code !in 200..299) throw RuntimeException("HTTP $code $txt")
            return JSONObject(txt)
        } finally { h.disconnect() }
    }

    private fun applyFeed(j: JSONObject) {
        j.optJSONObject("cfg")?.let { c ->
            c.optJSONArray("bubbles")?.let { a ->
                val l = (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                if (l.isNotEmpty()) bubbles = l
            }
            sizeKey = c.optString("size", "normal")
            drawDate = c.optString("draw_date", "").ifEmpty { null }
        }
        paused = j.optBoolean("paused", false)
        lastOk = System.currentTimeMillis()
        updateStatus()
        val snap = j.optString("snap", "")
        if (snap.isNotEmpty() && snap != lastSnap) { lastSnap = snap; captureAndUpload() }
        val serverNow = parseTime(j.optString("now")) ?: System.currentTimeMillis()
        val skew = System.currentTimeMillis() - serverNow
        val active = HashSet<Long>()
        j.optJSONArray("active")?.let { a -> for (i in 0 until a.length()) active.add(a.optLong(i)) }
        sprites.values.toList().forEach { if (!active.contains(it.id)) fadeOut(it) }
        val items = j.optJSONArray("items") ?: return
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val id = it.optLong("id")
            if (sprites.containsKey(id)) continue
            val until = (parseTime(it.optString("float_until")) ?: (serverNow + 20 * 60000)) + skew
            val img = it.optString("image")
            val kind = it.optString("kind")
            io.execute {
                val bmp = decode(img) ?: return@execute
                ui.post { if (running && !sprites.containsKey(id)) addSprite(id, bmp, kind == "entry", until) }
            }
        }
    }

    /** 관리자 로그인한 태블릿(카운터용)만 응모 그림을 갤러리에 저장 */
    private fun isStaffTablet(): Boolean = (Native.sp(this).getString("js_sess", null) ?: "").contains("token")

    private fun decode(dataUrl: String): Bitmap? = try {
        val b = Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(b, 0, b.size)
    } catch (_: Exception) { null }

    private fun saveEntry(id: Long, img: String, table: String, created: String) {
        val sp = Native.sp(this)
        val saved = sp.getString("saved_ids", "") ?: ""
        if (saved.split(',').contains(id.toString())) return
        val t = parseTime(created) ?: System.currentTimeMillis()
        val name = SimpleDateFormat("yyyyMMdd_HHmm", Locale.KOREA).format(t) +
            "_T" + (table.ifEmpty { "-" }) + "_#" + id
        if (Native.saveImage(this, img, name)) {
            val list = (saved.split(',').filter { it.isNotEmpty() } + id.toString()).takeLast(500)
            sp.edit().putString("saved_ids", list.joinToString(",")).apply()
        }
    }

    private fun parseTime(s: String?): Long? {
        if (s.isNullOrEmpty()) return null
        return try {
            // 2026-12-08T02:01:40.123456+00:00 → 밀리초까지만
            val m = Regex("""^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}:\d{2})(\.\d+)?(Z|[+-]\d{2}:?\d{2})?$""").find(s.trim()) ?: return null
            val (d, tm, frac, tz) = m.destructured
            val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            f.timeZone = TimeZone.getTimeZone(
                when {
                    tz.isEmpty() || tz == "Z" -> "UTC"
                    else -> "GMT" + (if (tz.contains(':')) tz else tz.substring(0, 3) + ":" + tz.substring(3))
                }
            )
            val base = f.parse("$d $tm")!!.time
            val ms = if (frac.length > 1) (frac.substring(1) + "000").substring(0, 3).toLong() else 0L
            base + ms
        } catch (_: Exception) { null }
    }

    // =====================================================================
    //  그림 하나 = 작은 창 하나
    // =====================================================================
    private inner class Sprite(val id: Long, val until: Long) {
        lateinit var root: FrameLayout
        lateinit var img: ImageView
        lateinit var bubble: TextView
        var tag: TextView? = null
        lateinit var lp: WindowManager.LayoutParams
        var w = 0; var h = 0           // 창 크기
        var x = 0f; var y = 0f         // 창 왼쪽 위
        var vx = 0f; var vy = 0f       // 현재 속도 (px/s)
        var cruise = 0f                // 평소 속도
        var heading = 0f               // 평소 방향 (천천히 변함)
        var angle = 0f; var spin = 0f  // 회전(도), 회전 속도
        var spinBoost = 0f
        var phase = Random.nextFloat() * 6.28f
        var born = System.currentTimeMillis()
        var nextBubble = born + 1500 + Random.nextLong(2500)
        var bubbleOff = 0L
        var dying = false
        var attached = false
    }

    private fun dp(v: Float) = v * density

    @SuppressLint("ClickableViewAccessibility")
    @Suppress("DEPRECATION")
    private fun addSprite(id: Long, bmp: Bitmap, entry: Boolean, until: Long) {
        val s = Sprite(id, until)
        val frac = when (sizeKey) { "small" -> 0.13f; "large" -> 0.22f; else -> 0.17f }
        val base = min(scrW, scrH) * frac
        val k = base / max(bmp.width, bmp.height)
        val iw = (bmp.width * k).toInt().coerceAtLeast(8)
        val ih = (bmp.height * k).toInt().coerceAtLeast(8)
        val diag = sqrt((iw * iw + ih * ih).toFloat()).toInt()
        val topSpace = dp(26f).toInt()
        val botSpace = if (entry) dp(24f).toInt() else dp(6f).toInt()
        s.w = max(diag, dp(90f).toInt())
        s.h = diag + topSpace + botSpace

        val root = FrameLayout(this)
        root.clipChildren = false
        val img = ImageView(this)
        img.setImageBitmap(bmp)
        img.scaleType = ImageView.ScaleType.FIT_CENTER
        val ilp = FrameLayout.LayoutParams(iw, ih, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        ilp.topMargin = topSpace + (diag - ih) / 2
        root.addView(img, ilp)
        img.elevation = dp(4f)

        val bub = TextView(this)
        bub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        bub.setTypeface(Typeface.DEFAULT_BOLD)
        bub.setTextColor(Color.parseColor("#333333"))
        bub.background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(10f) }
        bub.setPadding(dp(8f).toInt(), dp(2f).toInt(), dp(8f).toInt(), dp(3f).toInt())
        bub.elevation = dp(3f)
        bub.alpha = 0f
        val blp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        blp.topMargin = max(0, topSpace + (diag - ih) / 2 - dp(22f).toInt())
        root.addView(bub, blp)

        if (entry && drawDate != null) {
            val t = TextView(this)
            t.text = "🎁 " + shortDate(drawDate!!) + " 추첨"
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            t.setTypeface(Typeface.DEFAULT_BOLD)
            t.setTextColor(Color.WHITE)
            t.background = GradientDrawable().apply { setColor(Color.parseColor("#F2FF7A59")); cornerRadius = dp(99f) }
            t.setPadding(dp(8f).toInt(), dp(2f).toInt(), dp(8f).toInt(), dp(2f).toInt())
            t.elevation = dp(3f)
            val tlp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            tlp.bottomMargin = 0
            root.addView(t, tlp)
            s.tag = t
        }

        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            s.w, s.h, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

        // 처음 위치·속도
        s.x = Random.nextFloat() * max(1, scrW - s.w)
        s.y = Random.nextFloat() * max(1, scrH - s.h)
        val unit = min(scrW, scrH) / 800f
        s.cruise = (38f + Random.nextFloat() * 24f) * unit
        s.heading = Random.nextFloat() * 6.283f
        s.vx = cos(s.heading) * s.cruise; s.vy = sin(s.heading) * s.cruise
        s.angle = Random.nextFloat() * 40f - 20f
        s.spin = (10f + Random.nextFloat() * 12f) * (if (Random.nextBoolean()) 1 else -1)
        lp.x = s.x.toInt(); lp.y = s.y.toInt()

        // 터치하면 손가락 반대쪽으로 톡 밀려남 (끌면 끈 방향으로 날아감)
        var downX = 0f; var downY = 0f; var downT = 0L
        root.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; downT = System.currentTimeMillis()
                    val cx = s.x + s.w / 2f; val cy = s.y + s.h / 2f
                    var dx = cx - e.rawX; var dy = cy - e.rawY
                    val d = hypot(dx, dy).coerceAtLeast(1f)
                    dx /= d; dy /= d
                    val push = 520f * unit
                    s.vx += dx * push; s.vy += dy * push
                    s.spinBoost += (if (Random.nextBoolean()) 1 else -1) * 220f
                    showBubble(s, if (Random.nextInt(3) == 0) "앗!" else null)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dt = (System.currentTimeMillis() - downT).coerceAtLeast(16) / 1000f
                    val fx = (e.rawX - downX) / dt; val fy = (e.rawY - downY) / dt
                    if (hypot(e.rawX - downX, e.rawY - downY) > dp(24f)) {   // 휙 밀기
                        s.vx += (fx * 0.6f).coerceIn(-1600f * unit, 1600f * unit)
                        s.vy += (fy * 0.6f).coerceIn(-1600f * unit, 1600f * unit)
                    }
                    true
                }
                else -> true
            }
        }

        s.root = root; s.img = img; s.bubble = bub; s.lp = lp
        root.alpha = 0f
        root.scaleX = 0.4f; root.scaleY = 0.4f
        try {
            wm.addView(root, lp)
            s.attached = true
            sprites[id] = s
            root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(650)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
        } catch (_: Exception) { }
        // 너무 많으면 가장 오래된 것부터 내림
        val live = sprites.values.filter { !it.dying }
        if (live.size > MAX_SPRITES) live.take(live.size - MAX_SPRITES).forEach { fadeOut(it) }
    }

    private fun shortDate(s: String): String = try {
        val p = s.split("-"); "${p[1].toInt()}/${p[2].toInt()}"
    } catch (_: Exception) { s }

    private fun showBubble(s: Sprite, text: String?) {
        if (s.dying) return
        s.bubble.text = text ?: bubbles[Random.nextInt(bubbles.size)]
        s.bubble.animate().cancel()
        s.bubble.translationY = dp(6f); s.bubble.scaleX = 0.6f; s.bubble.scaleY = 0.6f
        s.bubble.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(320)
            .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
        s.bubbleOff = System.currentTimeMillis() + 2200
    }

    private fun fadeOut(s: Sprite) {
        if (s.dying) return
        s.dying = true
        s.root.animate().cancel()
        s.root.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(1100).withEndAction { removeNow(s) }.start()
    }

    private fun removeNow(s: Sprite) {
        if (s.attached) { try { wm.removeView(s.root) } catch (_: Exception) { } ; s.attached = false }
        sprites.remove(s.id)
    }

    // =====================================================================
    //  실행 확인 아이콘
    //   초록 점 = 정상 연결 · 회색 점 = 관제에서 숨김 · 빨간 점 = 서버 연결 안 됨
    //   탭: 상태 안내 · 2초 길게 누르기: 설정 화면 열기 (손님이 실수로 못 열게)
    // =====================================================================
    @SuppressLint("ClickableViewAccessibility")
    @Suppress("DEPRECATION")
    private fun addStatusIcon() {
        if (!BuildConfig.IS_TABLE || statusView != null) return
        val size = dp(40f).toInt()
        val box = FrameLayout(this)
        val icon = ImageView(this)
        icon.setImageResource(R.mipmap.ic_launcher)
        box.addView(icon, FrameLayout.LayoutParams(size, size))
        val dot = View(this)
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.GRAY); setStroke(dp(2f).toInt(), Color.WHITE) }
        val d = dp(13f).toInt()
        box.addView(dot, FrameLayout.LayoutParams(d, d, Gravity.BOTTOM or Gravity.END))
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(size, size, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        val sp = Native.sp(this)
        lp.x = sp.getInt("iconX", scrW - size - dp(10f).toInt())
        lp.y = sp.getInt("iconY", dp(10f).toInt())
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        val longPress = Runnable {
            if (!moved) {
                try {
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) { }
            }
        }
        box.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY; moved = false; ui.postDelayed(longPress, 2000) }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx; val dy = e.rawY - ty
                    if (abs(dx) > 12 || abs(dy) > 12) { moved = true; ui.removeCallbacks(longPress) }
                    if (moved) { lp.x = sx + dx.toInt(); lp.y = sy + dy.toInt(); try { wm.updateViewLayout(box, lp) } catch (_: Exception) { } }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ui.removeCallbacks(longPress)
                    if (moved) sp.edit().putInt("iconX", lp.x).putInt("iconY", lp.y).apply()
                    else if (e.eventTime - e.downTime < 600) android.widget.Toast.makeText(this, statusText(), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            true
        }
        try { wm.addView(box, lp); statusView = box; statusDot = dot; statusLp = lp } catch (_: Exception) { }
        updateStatus()
    }

    private fun connected() = lastOk > 0 && System.currentTimeMillis() - lastOk < 30000

    private fun statusText(): String {
        val t = readConn()?.table?.ifEmpty { "전체" } ?: "미설정"
        return when {
            readConn() == null -> "그림 플로팅: 설정이 필요해요 (아이콘 2초 누르기)"
            !connected() -> "그림 플로팅: 서버 연결 안 됨 · 테이블 $t"
            paused -> "그림 플로팅: 관제에서 숨김 · 테이블 $t"
            else -> "그림 플로팅 실행 중 · 테이블 $t · 그림 ${sprites.values.count { !it.dying }}개"
        }
    }

    private fun updateStatus() {
        val dot = statusDot ?: return
        val c = when {
            readConn() == null || !connected() -> Color.parseColor("#E5484D")
            paused -> Color.parseColor("#9E9E9E")
            else -> Color.parseColor("#22A861")
        }
        (dot.background as? GradientDrawable)?.setColor(c)
    }

    // =====================================================================
    //  매 프레임 움직임
    // =====================================================================
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!running) return
            val dt = ((now - lastFrame) / 1e9f).coerceIn(0f, 0.05f)
            lastFrame = now
            step(dt)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun step(dt: Float) {
        if (sprites.isEmpty()) return
        val t = System.currentTimeMillis()
        val list = sprites.values.toList()
        val unit = min(scrW, scrH) / 800f

        // 서로 너무 겹치면 살짝 밀어냄
        for (i in list.indices) for (j in i + 1 until list.size) {
            val a = list[i]; val b = list[j]
            val dx = (b.x + b.w / 2f) - (a.x + a.w / 2f); val dy = (b.y + b.h / 2f) - (a.y + a.h / 2f)
            val d = hypot(dx, dy).coerceAtLeast(1f); val m = (a.w + b.w) * 0.36f
            if (d < m) {
                val f = (m - d) / m * 90f * unit * dt * 4f
                a.vx -= dx / d * f; a.vy -= dy / d * f; b.vx += dx / d * f; b.vy += dy / d * f
            }
        }

        for (s in list) {
            if (!s.attached) continue
            // 평소 방향은 천천히 바뀜
            s.heading += sin(t / 2600f + s.phase * 3f) * 0.35f * dt
            val tx = cos(s.heading) * s.cruise; val ty = sin(s.heading) * s.cruise
            // 밀려난 속도는 서서히 평소 속도로 돌아옴
            val ease = min(1f, dt * 1.6f)
            s.vx += (tx - s.vx) * ease; s.vy += (ty - s.vy) * ease

            // 화면 끝: 그림 절반쯤 밖으로 나갔다가 스프링처럼 다시 돌아옴
            val cx = s.x + s.w / 2f; val cy = s.y + s.h / 2f
            val k = 6f
            if (cx < 0) { s.vx += -cx * k * dt; if (s.heading in 1.571f..4.712f || cos(s.heading) < 0) s.heading = 3.1416f - s.heading }
            if (cx > scrW) { s.vx -= (cx - scrW) * k * dt; if (cos(s.heading) > 0) s.heading = 3.1416f - s.heading }
            if (cy < 0) { s.vy += -cy * k * dt; if (sin(s.heading) < 0) s.heading = -s.heading }
            if (cy > scrH) { s.vy -= (cy - scrH) * k * dt; if (sin(s.heading) > 0) s.heading = -s.heading }
            // 아주 멀리 날아가면 붙잡기 (그림 한 개 크기 이상 밖)
            s.x = s.x.coerceIn(-s.w * 1.0f, scrW.toFloat())
            s.y = s.y.coerceIn(-s.h * 1.0f, scrH.toFloat())

            s.x += s.vx * dt; s.y += s.vy * dt
            val bob = sin(t / 900f + s.phase) * dp(5f)

            // 회전
            s.spinBoost *= (1f - min(1f, dt * 1.5f))
            s.angle = (s.angle + (s.spin + s.spinBoost) * dt) % 360f
            s.img.rotation = s.angle

            // 말풍선
            if (!s.dying && t > s.nextBubble) { showBubble(s, null); s.nextBubble = t + 7000 + Random.nextLong(7000) }
            if (s.bubbleOff in 1..t) { s.bubble.animate().alpha(0f).setDuration(350).start(); s.bubbleOff = 0 }

            if (!s.dying && t > s.until) fadeOut(s)

            val nx = s.x.toInt(); val ny = (s.y + bob).toInt()
            if (nx != s.lp.x || ny != s.lp.y) {
                s.lp.x = nx; s.lp.y = ny
                try { wm.updateViewLayout(s.root, s.lp) } catch (_: Exception) { }
            }
        }
    }

    // 관제가 요청하면 '지금 떠 있는 그림 레이어'를 하나의 이미지로 합쳐 올림.
    // 전체 OS 화면/다른 앱은 담기지 않음(그건 시스템 캡처 표시가 떠서 숨길 수 없음).
    private fun captureAndUpload() {
        val conn = readConn() ?: return
        try {
            val bmp = Bitmap.createBitmap(scrW, scrH, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.parseColor("#FFF8F0"))
            for (s in sprites.values.toList()) {
                if (!s.attached || s.dying) continue
                c.save(); c.translate(s.lp.x.toFloat(), s.lp.y.toFloat()); s.root.draw(c); c.restore()
            }
            io.execute {
                try {
                    val maxW = 900
                    val out = if (bmp.width > maxW) {
                        val k = maxW.toFloat() / bmp.width
                        Bitmap.createScaledBitmap(bmp, maxW, (bmp.height * k).toInt(), true)
                    } else bmp
                    val bos = ByteArrayOutputStream()
                    out.compress(Bitmap.CompressFormat.WEBP, 80, bos)
                    val url = "data:image/webp;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                    val sp = getSharedPreferences("drawfloat", MODE_PRIVATE)
                    var did = sp.getString("dev", null)
                    if (did == null) { did = "AND-" + (1000..9999).random(); sp.edit().putString("dev", did).apply() }
                    val body = JSONObject().put("p_store", conn.store).put("p_table", conn.table).put("p_image", url).put("p_device", did)
                    rpc(conn, "draw_snap_put", body)
                } catch (_: Exception) { }
            }
        } catch (_: Exception) { }
    }

    companion object {
        @Volatile var instance: FloatService? = null
        const val DEF_URL = "https://zxehyxjjiruxgqkthotn.supabase.co"
        const val MAX_SPRITES = 14
    }
}
