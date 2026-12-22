package com.sahad.metacreator

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity(), EngineHost.Controller, Logger.Sink, ResultStore.Listener {

    private lateinit var passwordBox: EditText
    private lateinit var countBox: EditText
    private lateinit var logView: TextView
    private lateinit var logScroll: NoJumpScrollView
    private lateinit var resultView: TextView
    private lateinit var grid: GridLayout
    private lateinit var webTabContainer: LinearLayout
    private lateinit var controlPanel: LinearLayout
    private lateinit var tabs: TabLayout

    private val webViews = mutableListOf<WebView>()
    private val cellBoxes = mutableListOf<LinearLayout>()
    private val engines = mutableListOf<MetaToolEngine>()
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)
    private var previewHost: ViewGroup? = null
    private var zoomedSlot: Int = -1

    private fun boxBg(fill: String, stroke: String, r: Float = 10f): GradientDrawable {
        val dp = resources.displayMetrics.density
        return GradientDrawable().apply {
            setColor(Color.parseColor(fill))
            setStroke((1 * dp).toInt(), Color.parseColor(stroke))
            cornerRadius = r * dp
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        ApiConfigStore.init(applicationContext)
        ResultStore.restore(this)

        passwordBox = findViewById(R.id.passwordBox)
        countBox = findViewById(R.id.countBox)
        logView = findViewById(R.id.logView)
        logScroll = findViewById(R.id.logScroll)
        resultView = findViewById(R.id.resultView)
        grid = findViewById(R.id.grid)
        webTabContainer = findViewById(R.id.webTabContainer)
        controlPanel = findViewById(R.id.controlPanel)
        tabs = findViewById(R.id.tabs)

        findViewById<Button>(R.id.startBtn).setOnClickListener { startFlow() }
        findViewById<Button>(R.id.stopBtn).setOnClickListener { stopFlow() }
        findViewById<Button>(R.id.clearBtn).setOnClickListener { clearWebData() }
        findViewById<Button>(R.id.selfieBtn).setOnClickListener { pickSelfie() }
        findViewById<Button>(R.id.copyBtn).setOnClickListener { copyResults() }

        injectApiSettingsButton()

        findViewById<Button>(R.id.btnSlotAll).setOnClickListener { applyGridMode(-1) }
        findViewById<Button>(R.id.btnSlot1).setOnClickListener { applyGridMode(0) }
        findViewById<Button>(R.id.btnSlot2).setOnClickListener { applyGridMode(1) }
        findViewById<Button>(R.id.btnSlot3).setOnClickListener { applyGridMode(2) }
        findViewById<Button>(R.id.btnSlot4).setOnClickListener { applyGridMode(3) }

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (tab.position == 1) {
                    controlPanel.visibility = View.GONE
                    webTabContainer.bringToFront()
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
        if (!SelfieStore.exists(this)) {
            Logger.log("⚠️ No selfie saved — SELFIE বাটন দিয়ে সেট করুন")
        }
    }

    private fun injectApiSettingsButton() {
        val btnRow = findViewById<Button>(R.id.selfieBtn).parent as? LinearLayout ?: return
        val dp = resources.displayMetrics.density
        val apiBtn = Button(this).apply {
            text = "API"
            textSize = 11f
            setOnClickListener { openEmailApiDialog() }
        }
        btnRow.addView(apiBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply {
            leftMargin = (2 * dp).toInt()
        })
    }

    private fun openEmailApiDialog() {
        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = boxBg("#0E1424", "#2F6BFF", 14f)
            setPadding(d(14), d(14), d(14), d(14))
        }
        box.addView(TextView(this).apply {
            text = "⚙️ Email API Settings"
            textSize = 15f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, d(6))
        })
        box.addView(TextView(this).apply {
            text = "ডিফল্ট tempmailapi.io.vn আছে। চাইলে নতুন Key বা যেকোনো নতুন API URL ({api_key}, {domain}, {email}, {id}) বসাতে পারেন।"
            textSize = 11f; setTextColor(Color.parseColor("#94A3B8")); setPadding(0, 0, 0, d(8))
        })

        fun lbl(t: String) = TextView(this).apply {
            text = t; textSize = 11f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, d(6), 0, d(3))
        }
        fun inp(valStr: String, hintStr: String) = EditText(this).apply {
            setText(valStr); hint = hintStr; textSize = 12f
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#64748B"))
            background = boxBg("#070A14", "#334155", 8f); setPadding(d(10), d(8), d(10), d(8)); isSingleLine = true
        }

        box.addView(lbl("Base URL"))
        val etBase = inp(ApiConfigStore.baseUrl, ApiConfigStore.DEFAULT_BASE_URL)
        box.addView(etBase, LinearLayout.LayoutParams(-1, d(38)))

        box.addView(lbl("API Key"))
        val etKey = inp(ApiConfigStore.apiKey, "tm_...")
        box.addView(etKey, LinearLayout.LayoutParams(-1, d(38)))

        box.addView(lbl("Custom Create URL (Optional)"))
        val etCreate = inp(ApiConfigStore.customCreateUrl, "https://...&api_key={api_key}&domain={domain}")
        box.addView(etCreate, LinearLayout.LayoutParams(-1, d(38)))

        box.addView(lbl("Custom List URL (Optional)"))
        val etList = inp(ApiConfigStore.customListUrl, "https://...&api_key={api_key}&email={email}")
        box.addView(etList, LinearLayout.LayoutParams(-1, d(38)))

        box.addView(lbl("Custom Read URL (Optional)"))
        val etRead = inp(ApiConfigStore.customReadUrl, "https://...&api_key={api_key}&email={email}&id={id}")
        box.addView(etRead, LinearLayout.LayoutParams(-1, d(38)))

        val cbBackup = CheckBox(this).apply {
            text = "Primary API ব্যর্থ হলে ফ্রি Backup API ব্যবহার করবে"
            isChecked = ApiConfigStore.useBackupFallback
            textSize = 11.5f; setTextColor(Color.parseColor("#CBD5E1"))
        }
        box.addView(cbBackup, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(6); bottomMargin = d(10) })

        val scroll = ScrollView(this).apply { addView(box) }
        val dlg = AlertDialog.Builder(this).setView(scroll).create()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Button(this).apply {
            text = "Reset"; isAllCaps = false; setTextColor(Color.WHITE)
            background = boxBg("#991B1B", "#DC2626", 8f)
            layoutParams = LinearLayout.LayoutParams(0, d(38), 1f).apply { marginEnd = d(6) }
            setOnClickListener {
                ApiConfigStore.resetDefaults()
                Toast.makeText(this@MainActivity, "Default API Restored", Toast.LENGTH_SHORT).show()
                dlg.dismiss()
            }
        })
        btnRow.addView(Button(this).apply {
            text = "💾 Save"; isAllCaps = false; setTextColor(Color.WHITE)
            background = boxBg("#059669", "#10B981", 8f)
            layoutParams = LinearLayout.LayoutParams(0, d(38), 1.4f)
            setOnClickListener {
                ApiConfigStore.save(
                    etBase.text.toString(), etKey.text.toString(),
                    etCreate.text.toString(), etList.text.toString(), etRead.text.toString(),
                    cbBackup.isChecked
                )
                Toast.makeText(this@MainActivity, "✅ API Saved!", Toast.LENGTH_SHORT).show()
                dlg.dismiss()
            }
        })
        box.addView(btnRow)
        dlg.show()
    }

    private fun showBatchCompletePopup(lines: List<String>) {
        if (lines.isEmpty()) return
        val copyText = lines.joinToString("\n")
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("meta_accounts", copyText))

        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = boxBg("#0B1120", "#10B981", 14f)
            setPadding(d(14), d(14), d(14), d(14))
        }
        box.addView(TextView(this).apply {
            text = "✅ ${lines.size} Account(s) Ready & Auto-Copied!"
            textSize = 14.5f; setTextColor(Color.parseColor("#34D399")); setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, d(4))
        })
        box.addView(TextView(this).apply {
            text = "Google Sheets-এ পেস্ট করলে সরাসরি ৩ কলামে (Number | Password | 2FA Key) বসে যাবে:"
            textSize = 11f; setTextColor(Color.parseColor("#94A3B8")); setPadding(0, 0, 0, d(8))
        })

        val preview = lines.mapIndexed { idx, l ->
            "${idx + 1}) ${l.replace("\t", "  |  ")}"
        }.joinToString("\n")

        val sv = ScrollView(this).apply {
            background = boxBg("#050811", "#1E293B", 8f)
            setPadding(d(10), d(10), d(10), d(10))
            addView(TextView(this@MainActivity).apply {
                text = preview
                textSize = 11.5f; setTextColor(Color.parseColor("#6EE7B7")); typeface = Typeface.MONOSPACE
            })
        }
        box.addView(sv, LinearLayout.LayoutParams(-1, d(180)).apply { bottomMargin = d(10) })

        val dlg = AlertDialog.Builder(this).setView(box).create()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = "📋 Copy All (3 Cols)"; isAllCaps = false; setTextColor(Color.WHITE)
            background = boxBg("#059669", "#10B981", 9f)
            layoutParams = LinearLayout.LayoutParams(0, d(40), 1.5f).apply { marginEnd = d(6) }
            setOnClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("meta_accounts", copyText))
                Toast.makeText(this@MainActivity, "Copied ${lines.size} accounts!", Toast.LENGTH_SHORT).show()
            }
        })
        row.addView(Button(this).apply {
            text = "Close"; isAllCaps = false; setTextColor(Color.WHITE)
            background = boxBg("#1E293B", "#334155", 9f)
            layoutParams = LinearLayout.LayoutParams(0, d(40), 0.8f)
            setOnClickListener { dlg.dismiss() }
        })
        box.addView(row)
        dlg.show()
    }

    override fun onResume() {
        super.onResume()
        if (Settings.canDrawOverlays(this) && !FloatingToolService.isRunning) {
            startFloatingService()
        }
    }

    override fun onDestroy() {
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
    }

    private fun applyGridMode(focusSlot: Int) {
        if (cellBoxes.isEmpty()) return
        zoomedSlot = if (focusSlot in cellBoxes.indices) focusSlot else -1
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
            val serialResults = arrayOfNulls<String>(total)
            var done = 0
            while (done < total) {
                val batch = minOf(Config.MAX_PARALLEL, total - done)
                if (done > 0) {
                    clearWebData()
                    delay(1500)
                }
                buildWebViews(batch)
                engines.clear()

                val finishedFlags = BooleanArray(batch)
                val jobs = (0 until batch).map { i ->
                    val absIndex = done + i
                    val engine = MetaToolEngine(
                        slotIndex = i,
                        displaySlot = absIndex,
                        web = webViews[i],
                        ctx = applicationContext,
                        password = password,
                        mail = TempMailApi(),
                        onResult = { line ->
                            serialResults[absIndex] = line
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
            val finalLines = serialResults.filterNotNull()
            if (finalLines.isNotEmpty()) {
                showBatchCompletePopup(finalLines)
            }
        }
    }

    override fun stopFlow() {
        engines.forEach { it.stop() }
        job?.cancel()
        job = null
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
