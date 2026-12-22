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
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.*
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

class MainActivity : AppCompatActivity(), EngineHost.Controller, Logger.Sink, ResultStore.Listener {

    private lateinit var passwordBox: EditText
    private lateinit var countBox: EditText
    private lateinit var logView: TextView
    private lateinit var logScroll: NoJumpScrollView
    private lateinit var resultView: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvSelfieBadge: TextView
    private lateinit var btnToggleBall: AppCompatButton
    private lateinit var grid: GridLayout
    private lateinit var webTabContainer: LinearLayout
    private lateinit var controlPanel: LinearLayout
    private lateinit var tabs: TabLayout
    private lateinit var slotBtns: List<AppCompatButton>

    private var manualEmailBox: EditText? = null
    private var manualCodeBox: EditText? = null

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
        tvStatus = findViewById(R.id.tvStatus)
        tvSelfieBadge = findViewById(R.id.tvSelfieBadge)
        btnToggleBall = findViewById(R.id.btnToggleBall)
        grid = findViewById(R.id.grid)
        webTabContainer = findViewById(R.id.webTabContainer)
        controlPanel = findViewById(R.id.controlPanel)
        tabs = findViewById(R.id.tabs)

        btnToggleBall.setOnClickListener { toggleFloatingBall() }
        findViewById<Button>(R.id.startBtn).setOnClickListener { startFlow() }
        findViewById<Button>(R.id.stopBtn).setOnClickListener { stopFlow() }
        findViewById<Button>(R.id.clearBtn).setOnClickListener { clearWebData() }
        findViewById<Button>(R.id.selfieBtn).setOnClickListener { pickSelfie() }
        findViewById<Button>(R.id.copyBtn).setOnClickListener { copyResults() }

        injectManualAndApiRow()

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

        requestNotificationPermIfNeeded()
        EngineHost.controller = this
        FloatingToolService.onStateChanged = { runOnUiThread { updateBadges() } }
        Logger.addSink(this)
        ResultStore.addListener(this)
        renderResults()
        updateBadges()
        if (!SelfieStore.exists(this)) {
            Logger.log("⚠️ No selfie saved — SELFIE বাটন দিয়ে সেট করুন")
        }
    }

    private fun injectManualAndApiRow() {
        val btnRow = findViewById<Button>(R.id.selfieBtn).parent as? LinearLayout ?: return
        val card = btnRow.parent as? LinearLayout ?: return
        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        // বাটন সারিতে API বাটন যোগ
        val apiBtn = AppCompatButton(this).apply {
            text = "API"; isAllCaps = false; textSize = 11f; setTextColor(Color.parseColor("#38BDF8"))
            setBackgroundResource(R.drawable.btn_slate); setPadding(0, 0, 0, 0); isSingleLine = true
            setOnClickListener { openEmailApiDialog() }
        }
        btnRow.addView(apiBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.75f).apply {
            leftMargin = d(6)
        })

        // নিচে Manual Email + Manual Code + Submit সারি যোগ
        val manualRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, d(8), 0, 0)
        }
        manualEmailBox = EditText(this).apply {
            hint = "Manual Email (ফাঁকা=Auto)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            textSize = 11.5f; setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#64748B"))
            background = boxBg("#111827", "#334155", 9f)
            setPadding(d(8), 0, d(8), 0); isSingleLine = true
        }
        manualCodeBox = EditText(this).apply {
            hint = "Code"
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 12f; setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#64748B"))
            background = boxBg("#111827", "#334155", 9f)
            setPadding(d(8), 0, d(8), 0); isSingleLine = true
        }
        val submitBtn = AppCompatButton(this).apply {
            text = "SUBMIT"; isAllCaps = false; textSize = 10.5f; setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD); setBackgroundResource(R.drawable.btn_emerald)
            setPadding(0, 0, 0, 0); isSingleLine = true
            setOnClickListener { submitManualCode() }
        }
        manualRow.addView(manualEmailBox, LinearLayout.LayoutParams(0, d(38), 1.65f).apply { marginEnd = d(5) })
        manualRow.addView(manualCodeBox, LinearLayout.LayoutParams(0, d(38), 0.9f).apply { marginEnd = d(5) })
        manualRow.addView(submitBtn, LinearLayout.LayoutParams(0, d(38), 0.85f))
        card.addView(manualRow)
    }

    private fun submitManualCode() {
        val code = manualCodeBox?.text?.toString()?.trim() ?: ""
        if (code.isEmpty()) {
            Toast.makeText(this, "আগে Code লিখুন!", Toast.LENGTH_SHORT).show()
            return
        }
        val idx = if (zoomedSlot in engines.indices) zoomedSlot else 0
        val eng = engines.getOrNull(idx)
        if (eng != null) {
            eng.offerManualCode(code)
            scope.launch { eng.submitCodeDirectToWebView(code) }
            manualCodeBox?.setText("")
            Toast.makeText(this, "Code sent to W${idx + 1}", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "কোনো WebView চালু নেই", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleFloatingBall() {
        if (FloatingToolService.isRunning) {
            stopService(Intent(this, FloatingToolService::class.java))
            Toast.makeText(this, "Ball OFF", Toast.LENGTH_SHORT).show()
        } else {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
                Toast.makeText(this, "Overlay permission দিয়ে আবার Ball চাপুন", Toast.LENGTH_SHORT).show()
                return
            }
            val intent = Intent(this, FloatingToolService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent)
            else startService(intent)
            Toast.makeText(this, "Ball ON", Toast.LENGTH_SHORT).show()
        }
        btnToggleBall.postDelayed({ updateBadges() }, 200)
    }

    private fun updateBadges() {
        if (FloatingToolService.isRunning) {
            btnToggleBall.text = "⚡ Ball ON"
            btnToggleBall.setBackgroundResource(R.drawable.btn_primary)
            btnToggleBall.setTextColor(Color.WHITE)
        } else {
            btnToggleBall.text = "⚡ Ball"
            btnToggleBall.setBackgroundResource(R.drawable.btn_slate)
            btnToggleBall.setTextColor(Color.parseColor("#CBD5E1"))
        }
        if (SelfieStore.exists(this)) {
            tvSelfieBadge.text = "📷 Selfie OK"
            tvSelfieBadge.setTextColor(Color.parseColor("#34D399"))
        } else {
            tvSelfieBadge.text = "⚠ No Selfie"
            tvSelfieBadge.setTextColor(Color.parseColor("#FBBF24"))
        }
        if (isRunning()) {
            tvStatus.text = "● RUN"
            tvStatus.setTextColor(Color.parseColor("#34D399"))
        } else {
            tvStatus.text = "● READY"
            tvStatus.setTextColor(Color.parseColor("#38BDF8"))
        }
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
        updateBadges()
    }

    override fun onDestroy() {
        FloatingToolService.onStateChanged = null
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

    override fun onCleared() {
        logView.text = ""
        logScroll.jumpToBottom()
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
    }

    override fun startFlow(passwordOverride: String?, countOverride: Int?) {
        if (job?.isActive == true) {
            Logger.log("⚠️ Already running")
            return
        }
        Logger.clear()
        if (!passwordOverride.isNullOrBlank()) passwordBox.setText(passwordOverride)
        if (countOverride != null && countOverride >= 1) countBox.setText(countOverride.toString())

        val manualMail = manualEmailBox?.text?.toString()?.trim() ?: ""
        val password = getPassword()
        val total = if (manualMail.isNotBlank()) 1 else getCount()
        Logger.log("🚀 Start: $total account(s)")

        job = scope.launch {
            updateBadges()
            try {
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
                            manualEmail = if (absIndex == 0) manualMail else "",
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

    private fun requestNotificationPermIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 77)
            }
        }
    }

    companion object { const val REQ_SELFIE = 501 }
}
