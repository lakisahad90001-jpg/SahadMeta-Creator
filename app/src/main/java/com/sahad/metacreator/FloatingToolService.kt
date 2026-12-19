package com.sahad.metacreator

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatButton

class FloatingToolService : Service(), Logger.Sink, ResultStore.Listener {

    companion object {
        @Volatile var isRunning = false
        @Volatile var appInForeground = false
        private var instance: FloatingToolService? = null

        fun setAppVisible(visible: Boolean) {
            appInForeground = visible
            instance?.let { s ->
                s.mainHandler.post {
                    if (visible && !s.panelVisible) {
                        s.ball?.visibility = View.GONE
                    } else if (!visible && !s.panelVisible) {
                        s.ball?.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var ball: View? = null
    private var panel: View? = null
    private var panelVisible = false

    private var fLog: TextView? = null
    private var fLogScroll: NoJumpScrollView? = null
    private var fMonitorLog: TextView? = null
    private var fMonitorLogScroll: NoJumpScrollView? = null
    private var fResult: TextView? = null
    private var fWebHost: FrameLayout? = null
    private var fControlContainer: LinearLayout? = null
    private var fMonitorContainer: LinearLayout? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForegroundSafe()
        addBall()
        Logger.addSink(this)
        ResultStore.addListener(this)
    }

    override fun onDestroy() {
        isRunning = false
        if (instance === this) instance = null
        EngineHost.controller?.attachPreview(null)
        Logger.removeSink(this)
        ResultStore.removeListener(this)
        ball?.let { runCatching { wm.removeView(it) } }
        panel?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    private fun overlayType() =
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    @SuppressLint("ClickableViewAccessibility")
    private fun addBall() {
        val dm = resources.displayMetrics
        val container = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_ball)
            val icon = ImageView(this@FloatingToolService).apply {
                setImageResource(R.drawable.ic_ball)
                layoutParams = FrameLayout.LayoutParams(22.dp, 22.dp, Gravity.CENTER)
            }
            addView(icon)
            visibility = if (appInForeground) View.GONE else View.VISIBLE
        }
        val p = WindowManager.LayoutParams(
            46.dp, 46.dp, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dm.widthPixels - 58.dp
            y = 420
        }
        ball = container

        var downX = 0f; var downY = 0f
        var startX = 0; var startY = 0
        var dragged = false

        container.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = p.x; startY = p.y
                    dragged = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (kotlin.math.abs(dx) > 10 || kotlin.math.abs(dy) > 10) dragged = true
                    p.x = (startX + dx.toInt()).coerceIn(0, dm.widthPixels - 46.dp)
                    p.y = (startY + dy.toInt()).coerceIn(0, dm.heightPixels - 46.dp)
                    runCatching { wm.updateViewLayout(container, p) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) togglePanel()
                    true
                }
                else -> false
            }
        }
        runCatching { wm.addView(container, p) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun togglePanel() {
        if (panelVisible) { hidePanel(); return }
        ball?.visibility = View.GONE
        val themed = ContextThemeWrapper(this, R.style.Theme_SahadMetaCreator)
        val v = LayoutInflater.from(themed).inflate(R.layout.floating_overlay, null)

        val header = v.findViewById<TextView>(R.id.headerTitle)
        val fPassword = v.findViewById<EditText>(R.id.fPassword)
        val fCount = v.findViewById<EditText>(R.id.fCount)
        val fTabControl = v.findViewById<AppCompatButton>(R.id.fTabControl)
        val fTabMonitor = v.findViewById<AppCompatButton>(R.id.fTabMonitor)
        val fSubLog = v.findViewById<AppCompatButton>(R.id.fSubLog)
        val fSubWeb = v.findViewById<AppCompatButton>(R.id.fSubWeb)

        fControlContainer = v.findViewById(R.id.fControlContainer)
        fMonitorContainer = v.findViewById(R.id.fMonitorContainer)
        fLog = v.findViewById(R.id.fLog)
        fLogScroll = v.findViewById(R.id.fLogScroll)
        fMonitorLog = v.findViewById(R.id.fMonitorLog)
        fMonitorLogScroll = v.findViewById(R.id.fMonitorLogScroll)
        fResult = v.findViewById(R.id.fResult)
        fWebHost = v.findViewById(R.id.fWebHost)

        EngineHost.controller?.let { ctrl ->
            fPassword.setText(ctrl.getPassword())
            fCount.setText(ctrl.getCount().toString())
            header.text = if (ctrl.isRunning()) "Sahad ● RUNNING" else "Sahad ● READY"
        }

        Logger.history().forEach { line ->
            fLog?.append(line + "\n")
            fMonitorLog?.append(line + "\n")
        }
        fLogScroll?.jumpToBottom()
        fMonitorLogScroll?.jumpToBottom()
        renderResults()

        v.findViewById<TextView>(R.id.btnMin).setOnClickListener { hidePanel() }
        v.findViewById<TextView>(R.id.btnClose).setOnClickListener {
            hidePanel()
            stopSelf()
        }

        fTabControl.setOnClickListener {
            fControlContainer?.visibility = View.VISIBLE
            fMonitorContainer?.visibility = View.GONE
            fTabControl.setBackgroundResource(R.drawable.btn_primary); fTabControl.setTextColor(Color.WHITE)
            fTabMonitor.setBackgroundResource(R.drawable.btn_slate); fTabMonitor.setTextColor(Color.parseColor("#CBD5E1"))
            EngineHost.controller?.attachPreview(null)
        }
        fTabMonitor.setOnClickListener {
            fControlContainer?.visibility = View.GONE
            fMonitorContainer?.visibility = View.VISIBLE
            fTabMonitor.setBackgroundResource(R.drawable.btn_primary); fTabMonitor.setTextColor(Color.WHITE)
            fTabControl.setBackgroundResource(R.drawable.btn_slate); fTabControl.setTextColor(Color.parseColor("#CBD5E1"))
        }
        fSubLog.setOnClickListener {
            fMonitorLogScroll?.visibility = View.VISIBLE
            fWebHost?.visibility = View.GONE
            fSubLog.setBackgroundResource(R.drawable.btn_primary); fSubLog.setTextColor(Color.WHITE)
            fSubWeb.setBackgroundResource(R.drawable.btn_slate); fSubWeb.setTextColor(Color.parseColor("#CBD5E1"))
            EngineHost.controller?.attachPreview(null)
        }
        fSubWeb.setOnClickListener {
            fMonitorLogScroll?.visibility = View.GONE
            fWebHost?.visibility = View.VISIBLE
            fSubWeb.setBackgroundResource(R.drawable.btn_primary); fSubWeb.setTextColor(Color.WHITE)
            fSubLog.setBackgroundResource(R.drawable.btn_slate); fSubLog.setTextColor(Color.parseColor("#CBD5E1"))
            EngineHost.controller?.attachPreview(fWebHost)
        }

        v.findViewById<AppCompatButton>(R.id.fStart).setOnClickListener {
            val ctrl = EngineHost.controller
            if (ctrl == null) {
                Toast.makeText(this, "প্রথমে অ্যাপটি ওপেন করুন", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } else {
                val pwd = fPassword.text.toString().ifBlank { null }
                val cnt = fCount.text.toString().toIntOrNull()
                header.text = "Sahad ● RUNNING"
                ctrl.startFlow(pwd, cnt)
            }
        }
        v.findViewById<AppCompatButton>(R.id.fStop).setOnClickListener {
            EngineHost.controller?.stopFlow()
            header.text = "Sahad ● READY"
        }
        v.findViewById<AppCompatButton>(R.id.fClear).setOnClickListener {
            EngineHost.controller?.clearWebData()
        }
        v.findViewById<AppCompatButton>(R.id.fCopy).setOnClickListener {
            val text = ResultStore.all().joinToString("\n")
            if (text.isBlank()) {
                Toast.makeText(this, "কিছু নেই", Toast.LENGTH_SHORT).show()
            } else {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("results", text))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }
        }

        val p = WindowManager.LayoutParams(
            304.dp, WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 16; y = 260
        }

        var downX = 0f; var downY = 0f
        var startX = 0; var startY = 0
        header.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = p.x; startY = p.y; true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = startX + (e.rawX - downX).toInt()
                    p.y = startY + (e.rawY - downY).toInt()
                    runCatching { wm.updateViewLayout(v, p) }
                    true
                }
                else -> false
            }
        }

        panel = v
        panelVisible = true
        runCatching { wm.addView(v, p) }
    }

    private fun hidePanel() {
        EngineHost.controller?.attachPreview(null)
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        fLog = null
        fLogScroll = null
        fMonitorLog = null
        fMonitorLogScroll = null
        fResult = null
        fWebHost = null
        panelVisible = false
        ball?.visibility = if (appInForeground) View.GONE else View.VISIBLE
    }

    override fun onLog(line: String) {
        if (panelVisible) {
            fLog?.append(line + "\n")
            fLogScroll?.autoFollow()
            fMonitorLog?.append(line + "\n")
            fMonitorLogScroll?.autoFollow()
        }
    }

    override fun onResultsChanged() {
        if (panelVisible) renderResults()
    }

    private fun renderResults() {
        fResult?.text = ResultStore.all().joinToString("\n")
    }

    private fun startForegroundSafe() {
        val channel = "smc"
        if (Build.VERSION.SDK_INT >= 26) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.createNotificationChannel(
                NotificationChannel(channel, "Sahad Meta Creator", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(this, channel)
        else @Suppress("DEPRECATION") android.app.Notification.Builder(this)

        val notif = n.setContentTitle("Sahad Meta Creator")
            .setContentText("Floating tool active")
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(pi)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                1, notif,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else startForeground(1, notif)
    }

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()
}
