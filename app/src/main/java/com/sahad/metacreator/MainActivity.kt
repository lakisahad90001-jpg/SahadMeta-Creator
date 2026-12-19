package com.sahad.metacreator

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), EngineHost.Controller, Logger.Sink, ResultStore.Listener {

    private lateinit var passwordBox: EditText
    private lateinit var countBox: EditText
    private lateinit var logView: TextView
    private lateinit var logScroll: NoJumpScrollView
    private lateinit var resultView: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvSelfieBadge: TextView
    private lateinit var grid: GridLayout
    private lateinit var webTabContainer: LinearLayout
    private lateinit var controlPanel: LinearLayout
    private lateinit var tabs: TabLayout
    private lateinit var slotBtns: List<AppCompatButton>

    private val webViews = mutableListOf<WebView>()
    private val cellBoxes = mutableListOf<LinearLayout>()
    private val engines = mutableListOf<MetaToolEngine>()
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)
    private var previewHost: ViewGroup? = null
    private var zoomedSlot: Int = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ResultStore.restore(this)

        passwordBox = findViewById(R.id.passwordBox)
        countBox = findViewById(R.id.countBox)
        logView = findViewById(R.id.logView)
        logScroll = findViewById(R.id.logScroll)
        resultView = findViewById(R.id.resultView)
        tvStatus = findViewById(R.id.tvStatus)
        tvSelfieBadge = findViewById(R.id.tvSelfieBadge)
        grid = findViewById(R.id.grid)
        webTabContainer = findViewById(R.id.webTabContainer)
        controlPanel = findViewById(R.id.controlPanel)
        tabs = findViewById(R.id.tabs)

        findViewById<AppCompatButton>(R.id.startBtn).setOnClickListener { startFlow() }
        findViewById<AppCompatButton>(R.id.stopBtn).setOnClickListener { stopFlow() }
        findViewById<AppCompatButton>(R.id.clearBtn).setOnClickListener { clearWebData() }
        findViewById<AppCompatButton>(R.id.selfieBtn).setOnClickListener { pickSelfie() }
        findViewById<AppCompatButton>(R.id.copyBtn).setOnClickListener { copyResults() }

        slotBtns = listOf(
            findViewById(R.id.btnSlotAll),
            findViewById(R.id.btnSlot1),
            findViewById(R.id.btnSlot2),
            findViewById(R.id.btnSlot3),
            findViewById(R.id.btnSlot4)
        )
        slotBtns[0].setOnClickListener { applyGridMode(-1) }
        slotBtns[1].setOnClickListener { applyGridMode(0) }
        slotBtns[2].setOnClickListener { applyGridMode(1) }
        slotBtns[3].setOnClickListener { applyGridMode(2) }
        slotBtns[4].setOnClickListener { applyGridMode(3) }

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (tab.position == 1) {
                    controlPanel.visibility = View.GONE
                    webTabContainer.bringToFront()
                    webViews.forEach { wv -> wv.post { WebViewFactory.applyResponsiveFit(wv) } }
                } else {
                    controlPanel.visibility = View.VISIBLE
                    controlPanel.bringToFront()
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        tabs.getTabAt(0)?.select()
        controlPanel.bringToFront()

        ensurePermissionsAndService()
        EngineHost.controller = this
        Logger.addSink(this)
        ResultStore.addListener(this)
        renderResults()
        updateBadges()
        if (!SelfieStore.exists(this)) {
            Logger.log("⚠️ No selfie saved — SELFIE বাটন দিয়ে সেট করুন")
        }
    }

    override fun onResume() {
        super.onResume()
        FloatingToolService.setAppVisible(true)
        if (Settings.canDrawOverlays(this) && !FloatingToolService.isRunning) {
            startFloatingService()
        }
        updateBadges()
    }

    override fun onPause() {
        FloatingToolService.setAppVisible(false)
        super.onPause()
    }

    override fun onDestroy() {
        FloatingToolService.setAppVisible(false)
        attachPreview(null)
        engines.forEach { it.stop() }
        job?.cancel()
        destroyWebViews()
        EngineHost.controller = null
        Logger.removeSink(this)
        ResultStore.removeListener(this)
        scope.cancel()
        super.onDestroy()
    }

    private fun updateBadges() {
        if (SelfieStore.exists(this)) {
            tvSelfieBadge.text = "📷 Selfie OK"
            tvSelfieBadge.setTextColor(Color.parseColor("#34D399"))
        } else {
            tvSelfieBadge.text = "⚠ No Selfie"
            tvSelfieBadge.setTextColor(Color.parseColor("#FBBF24"))
        }
        if (isRunning()) {
            tvStatus.text = "● RUNNING"
            tvStatus.setTextColor(Color.parseColor("#34D399"))
        } else {
            tvStatus.text = "● READY"
            tvStatus.setTextColor(Color.parseColor("#38BDF8"))
        }
    }

    override fun onLog(line: String) {
        logView.append(line + "\n")
        logScroll.autoFollow()
    }

    override fun onResultsChanged() = renderResults()
    override fun getPassword(): String = passwordBox.text.toString().ifBlank { "Sahad@123" }
    override fun getCount(): Int = countBox.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1
    override fun isRunning(): Boolean = job?.isActive == true

    override fun attachPreview(target: ViewGroup?) {
        previewHost = target
        val wv = webViews.firstOrNull() ?: return
        val cell0 = cellBoxes.firstOrNull() ?: return
        (wv.parent as? ViewGroup)?.removeView(wv)
        if (target != null) {
            target.removeAllViews()
            target.addView(wv, ViewGroup.LayoutParams(-1, -1))
        } else {
            cell0.addView(wv, LinearLayout.LayoutParams(-1, -1))
        }
        wv.post { WebViewFactory.applyResponsiveFit(wv) }
    }

    private fun destroyWebViews() {
        webViews.forEach { wv ->
            runCatching {
                wv.stopLoading()
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
        }
        webViews.clear()
        cellBoxes.clear()
        grid.removeAllViews()
    }

    private fun buildWebViews(n: Int) {
        destroyWebViews()
        zoomedSlot = -1
        updateSlotButtons(-1)
        grid.columnCount = if (n <= 1) 1 else 2
        grid.rowCount = if (n <= 2) 1 else 2
        for (i in 0 until n) {
            val cell = LinearLayout(this).apply {
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0; height = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    rowSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                }
                setPadding(2, 2, 2, 2)
            }
            val wv = WebViewFactory.create(this)
            cell.addView(wv, LinearLayout.LayoutParams(-1, -1))
            grid.addView(cell)
            cellBoxes.add(cell)
            webViews.add(wv)
        }
        previewHost?.let { attachPreview(it) }
        webViews.forEach { wv -> wv.post { WebViewFactory.applyResponsiveFit(wv) } }
    }

    private fun updateSlotButtons(active: Int) {
        val selectedIdx = if (active < 0) 0 else active + 1
        slotBtns.forEachIndexed { idx, btn ->
            if (idx == selectedIdx) {
                btn.setBackgroundResource(R.drawable.btn_primary)
                btn.setTextColor(Color.WHITE)
            } else {
                btn.setBackgroundResource(R.drawable.btn_slate)
                btn.setTextColor(Color.parseColor("#CBD5E1"))
            }
        }
    }

    private fun applyGridMode(focusSlot: Int) {
        if (cellBoxes.isEmpty()) return
        zoomedSlot = if (focusSlot in cellBoxes.indices) focusSlot else -1
        updateSlotButtons(zoomedSlot)
        if (zoomedSlot >= 0) {
            grid.columnCount = 1
            grid.rowCount = 1
            cellBoxes.forEachIndexed { i, cell ->
                cell.visibility = if (i == zoomedSlot) View.VISIBLE else View.GONE
            }
        } else {
            val n = cellBoxes.size
            grid.columnCount = if (n <= 1) 1 else 2
            grid.rowCount = if (n <= 2) 1 else 2
            cellBoxes.forEach { it.visibility = View.VISIBLE }
        }
        webViews.forEach { wv -> wv.post { WebViewFactory.applyResponsiveFit(wv) } }
    }

    override fun startFlow(passwordOverride: String?, countOverride: Int?) {
        if (job?.isActive == true) {
            Logger.log("⚠️ Already running")
            return
        }
        if (!passwordOverride.isNullOrBlank()) passwordBox.setText(passwordOverride)
        if (countOverride != null && countOverride >= 1) countBox.setText(countOverride.toString())

        val password = getPassword()
        val total = getCount()
        Logger.log("🚀 Start: $total account(s)")

        job = scope.launch {
            updateBadges()
            try {
                var done = 0
                while (done < total) {
                    val batch = minOf(Config.MAX_PARALLEL, total - done)
                    if (done > 0) {
                        clearWebData()
                        delay(1500)
                    }
                    buildWebViews(batch)
                    engines.clear()

                    val gate = ClearGate(batch)
                    val finishedFlags = BooleanArray(batch)
                    val jobs = (0 until batch).map { i ->
                        val engine = MetaToolEngine(
                            slotIndex = i,
                            displaySlot = done + i,
                            web = webViews[i],
                            ctx = applicationContext,
                            password = password,
                            mail = TempMailApi(),
                            clearGate = gate,
                            onClearAllCookies = {
                                withContext(Dispatchers.Main) {
                                    webViews.forEach { WebViewFactory.clearData(it) }
                                }
                            },
                            onResult = { line ->
                                ResultStore.add(line)
                                ResultStore.persist(applicationContext)
                            },
                            onFinished = { ok -> finishedFlags[i] = ok }
                        )
                        engines.add(engine)
                        launch { engine.run() }
                    }
                    jobs.forEach { it.join() }
                    done += batch
                    if (finishedFlags.any { it } && done < total) delay(2000)
                }
                Logger.log("🏁 Batch loop finished")
            } finally {
                job = null
                updateBadges()
            }
        }
        updateBadges()
    }

    override fun stopFlow() {
        engines.forEach { it.stop() }
        job?.cancel()
        job = null
        updateBadges()
        Logger.log("⏹ Stopped")
    }

    override fun clearWebData() {
        if (webViews.isEmpty()) WebViewFactory.clearData(null)
        else webViews.forEach { WebViewFactory.clearData(it) }
        Logger.log("🧹 WebView data cleared")
    }

    private fun renderResults() {
        resultView.text = ""
        ResultStore.all().forEach { resultView.append("$it\n") }
    }

    private fun copyResults() {
        val text = ResultStore.all().joinToString("\n")
        if (text.isBlank()) {
            Toast.makeText(this, "কিছু নেই", Toast.LENGTH_SHORT).show()
            return
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("results", text))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun pickSelfie() {
        val getIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        val pickIntent = Intent(
            Intent.ACTION_PICK,
            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        )
        val chooser = Intent.createChooser(getIntent, "Select Selfie").apply {
            putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(pickIntent))
        }
        @Suppress("DEPRECATION")
        startActivityForResult(chooser, REQ_SELFIE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SELFIE && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            val ok = runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    SelfieStore.file(this).outputStream().use { out -> input.copyTo(out) }
                } != null
            }.getOrDefault(false)
            if (ok) Logger.log("🖼️ Selfie saved")
            else Logger.log("❌ Selfie save failed")
            updateBadges()
        }
    }

    private fun ensurePermissionsAndService() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 77)
            }
        }
        if (Settings.canDrawOverlays(this) && !FloatingToolService.isRunning) {
            startFloatingService()
        }
    }

    private fun startFloatingService() {
        runCatching {
            val intent = Intent(this, FloatingToolService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent)
            else startService(intent)
        }
    }

    companion object { const val REQ_SELFIE = 501 }
}
