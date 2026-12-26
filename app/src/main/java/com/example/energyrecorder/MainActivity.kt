package com.example.energyrecorder

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {

    private lateinit var tvSubtitle: TextView
    private lateinit var tvCurrentValue: TextView
    private lateinit var tvPowerValue: TextView
    private lateinit var tvAverageValue: TextView
    private lateinit var tvVoltageValue: TextView
    private lateinit var tvBrightnessValue: TextView
    private lateinit var tvModelValue: TextView
    private lateinit var tvBaselineValue: TextView
    private lateinit var tvDeltaValue: TextView
    private lateinit var btnSetBaseline: Button
    private lateinit var btnClearBaseline: Button
    private lateinit var tvRecordStatus: TextView
    private lateinit var btnRecordToggle: Button
    private lateinit var btnViewRecords: Button
    private lateinit var btnExportCsv: Button

    private val mainHandler = Handler(Looper.getMainLooper())
    private var samplerSession: SamplerSession? = null

    private val rollingCurrents = ArrayDeque<Long>()
    private val rollingPowers = ArrayDeque<Double>()
    private var rollingDirection = 0
    private var baselinePowerWatts: Double? = null

    private var isRecording = false
    private val recordedRows = mutableListOf<String>()
    private val displayRows = mutableListOf<String>()
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val fileNameFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        tvSubtitle = findViewById(R.id.tvSubtitle)
        tvCurrentValue = findViewById(R.id.tvCurrentValue)
        tvPowerValue = findViewById(R.id.tvPowerValue)
        tvAverageValue = findViewById(R.id.tvAverageValue)
        tvVoltageValue = findViewById(R.id.tvVoltageValue)
        tvBrightnessValue = findViewById(R.id.tvBrightnessValue)
        tvModelValue = findViewById(R.id.tvModelValue)
        tvBaselineValue = findViewById(R.id.tvBaselineValue)
        tvDeltaValue = findViewById(R.id.tvDeltaValue)
        btnSetBaseline = findViewById(R.id.btnSetBaseline)
        btnClearBaseline = findViewById(R.id.btnClearBaseline)
        tvRecordStatus = findViewById(R.id.tvRecordStatus)
        btnRecordToggle = findViewById(R.id.btnRecordToggle)
        btnViewRecords = findViewById(R.id.btnViewRecords)
        btnExportCsv = findViewById(R.id.btnExportCsv)

        btnSetBaseline.setOnClickListener { setBaselineFromAverage() }
        btnClearBaseline.setOnClickListener {
            baselinePowerWatts = null
            updateBaselineUi(averagePowerWatts())
            Toast.makeText(this, "基线已清除", Toast.LENGTH_SHORT).show()
        }
        btnRecordToggle.setOnClickListener { toggleRecording() }
        btnViewRecords.setOnClickListener { showRecordsDialog() }
        btnExportCsv.setOnClickListener { exportCsv() }

        updateBaselineUi(null)
        updateRecordUi()

        applySystemBarInsets(findViewById(R.id.root))
        configureSystemBars()
    }

    override fun onStart() {
        super.onStart()
        startSampling()
    }

    override fun onStop() {
        stopSampling()
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Activity result API without AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT_CSV) return
        if (resultCode != RESULT_OK || data?.data == null) return

        try {
            contentResolver.openOutputStream(data.data!!)?.use { out ->
                OutputStreamWriter(out, Charsets.UTF_8).use { writer ->
                    writer.write("\uFEFF")
                    writer.write(CSV_HEADER)
                    writer.write("\n")
                    recordedRows.forEach { row ->
                        writer.write(row)
                        writer.write("\n")
                    }
                }
            } ?: throw IllegalStateException("无法打开输出文件")
            Toast.makeText(this, "CSV 已导出：${recordedRows.size} 条", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "导出失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun applySystemBarInsets(root: View) {
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
            }
            insets
        }
    }

    private fun configureSystemBars() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val backgroundColor = Color.parseColor("#F4F6F8")
            @Suppress("DEPRECATION")
            window.statusBarColor = backgroundColor
            @Suppress("DEPRECATION")
            window.navigationBarColor = backgroundColor
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(lightBars, lightBars)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                    View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    private fun startSampling() {
        if (samplerSession != null) return
        samplerSession = SamplerSession().also { it.start() }
    }

    private fun stopSampling() {
        samplerSession?.stop()
        samplerSession = null
    }

    private inner class SamplerSession : Runnable {
        private val thread = HandlerThread("energy-sampler")
        private val handler: Handler

        @Volatile
        private var active = true

        init {
            thread.start()
            handler = Handler(thread.looper)
        }

        fun start() {
            handler.post(this)
        }

        override fun run() {
            if (!active) return

            val sample = readSample()
            mainHandler.post {
                if (active) render(sample)
            }

            if (active) {
                handler.postDelayed(this, SAMPLE_INTERVAL_MS)
            }
        }

        fun stop() {
            active = false
            handler.removeCallbacksAndMessages(null)
            thread.quitSafely()
        }
    }

    private fun readSample(): Sample {
        val rawCurrent = runCatching {
            getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrDefault(Integer.MIN_VALUE)

        // 统一成：正数 = 放电（耗电），负数 = 充电。
        // 真我/OPPO/一加（ColorOS）实测返回 mA，且放电为正、充电为负；
        // 标准 Android 接口返回 µA，充电为正、放电为负。
        val currentMicroAmps: Long? = if (rawCurrent == Integer.MIN_VALUE) {
            null
        } else if (isColorOsDevice()) {
            rawCurrent.toLong() * 1000L
        } else {
            -rawCurrent.toLong()
        }

        val batteryIntent = runCatching {
            registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val voltageMilliVolts = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Integer.MIN_VALUE)
            ?: Integer.MIN_VALUE
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val onPower = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING

        val brightness = runCatching {
            Settings.System.getInt(
                contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                Integer.MIN_VALUE
            )
        }.getOrDefault(Integer.MIN_VALUE)

        return Sample(
            timestampMs = System.currentTimeMillis(),
            currentMicroAmps = currentMicroAmps,
            voltageMilliVolts = voltageMilliVolts,
            brightness = brightness,
            onPower = onPower,
            model = Build.MODEL.orEmpty()
        )
    }

    private fun isColorOsDevice(): Boolean {
        return listOf(Build.MANUFACTURER, Build.BRAND).any { name ->
            val normalized = name.orEmpty().lowercase(Locale.US)
            normalized == "realme" || normalized == "oppo" || normalized == "oneplus"
        }
    }

    private fun formatCurrent(currentMicroAmps: Long): String {
        return if (abs(currentMicroAmps) >= 1_000_000L) {
            String.format(Locale.US, "%.3f A", currentMicroAmps / 1_000_000.0)
        } else {
            String.format(Locale.US, "%.1f mA", currentMicroAmps / 1000.0)
        }
    }

    private fun directionLabel(powerWatts: Double): String {
        return when {
            abs(powerWatts) < 0.0005 -> "待机/平衡"
            powerWatts > 0 -> "放电"
            else -> "充电"
        }
    }

    private fun formatPower(powerWatts: Double): String {
        return String.format(
            Locale.US,
            "%.3f W（%s）",
            abs(powerWatts),
            directionLabel(powerWatts)
        )
    }

    private fun addToRolling(sample: Sample, powerWatts: Double?) {
        val direction = when {
            powerWatts == null -> 0
            abs(powerWatts) < 0.0005 -> 0
            powerWatts > 0 -> 1
            else -> -1
        }
        if (direction != 0 && rollingDirection != 0 && direction != rollingDirection) {
            rollingCurrents.clear()
            rollingPowers.clear()
        }
        if (direction != 0) rollingDirection = direction

        sample.currentMicroAmps?.let {
            rollingCurrents.addLast(it)
            while (rollingCurrents.size > ROLLING_WINDOW) rollingCurrents.removeFirst()
        }
        powerWatts?.let {
            rollingPowers.addLast(it)
            while (rollingPowers.size > ROLLING_WINDOW) rollingPowers.removeFirst()
        }
    }

    private fun averageCurrentMicroAmps(): Long? {
        if (rollingCurrents.isEmpty()) return null
        var sum = 0L
        rollingCurrents.forEach { sum += it }
        return sum / rollingCurrents.size
    }

    private fun averagePowerWatts(): Double? {
        if (rollingPowers.isEmpty()) return null
        var sum = 0.0
        rollingPowers.forEach { sum += it }
        return sum / rollingPowers.size
    }

    private fun setBaselineFromAverage() {
        val power = averagePowerWatts()
        if (power == null) {
            Toast.makeText(this, "还没有采样数据，稍等一秒", Toast.LENGTH_SHORT).show()
            return
        }
        baselinePowerWatts = power
        updateBaselineUi(power)
        Toast.makeText(this, "已记录当前平均功率为基线", Toast.LENGTH_SHORT).show()
    }

    private fun updateBaselineUi(currentPowerWatts: Double?) {
        val baseline = baselinePowerWatts
        if (baseline == null) {
            tvBaselineValue.text = "未设置基线"
            tvDeltaValue.text = "较基线：—"
            return
        }
        tvBaselineValue.text = "基线：${formatPower(baseline)}"
        if (currentPowerWatts == null) {
            tvDeltaValue.text = "较基线：—"
        } else {
            val delta = currentPowerWatts - baseline
            tvDeltaValue.text = String.format(Locale.US, "较基线：%+.3f W", delta)
        }
    }

    private fun toggleRecording() {
        if (!isRecording) {
            recordedRows.clear()
            displayRows.clear()
            isRecording = true
            Toast.makeText(this, "开始记录，每秒 1 条", Toast.LENGTH_SHORT).show()
        } else {
            isRecording = false
            Toast.makeText(this, "已停止，共 ${recordedRows.size} 条", Toast.LENGTH_SHORT).show()
        }
        updateRecordUi()
    }

    private fun updateRecordUi() {
        btnRecordToggle.text = if (isRecording) "停止记录" else "开始记录"
        tvRecordStatus.text = when {
            isRecording -> "记录中：${recordedRows.size} 条（每秒 1 条）"
            recordedRows.isEmpty() -> "未开始记录"
            else -> "已停止，共 ${recordedRows.size} 条，可在 app 内查看或导出 CSV"
        }
        btnViewRecords.isEnabled = recordedRows.isNotEmpty()
        btnExportCsv.isEnabled = recordedRows.isNotEmpty()
    }

    private fun showRecordsDialog() {
        if (displayRows.isEmpty()) {
            Toast.makeText(this, "还没有记录，先点“开始记录”", Toast.LENGTH_SHORT).show()
            return
        }
        val recent = displayRows.takeLast(300)
        val body = buildString {
            append("共 ${recordedRows.size} 条")
            if (recordedRows.size > recent.size) append("，下面显示最后 ${recent.size} 条")
            append("\n\n")
            append(recent.joinToString("\n"))
        }
        val padding = (16 * resources.displayMetrics.density).toInt()
        val content = TextView(this).apply {
            text = body
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#111827"))
            setPadding(padding, padding / 2, padding, padding / 2)
            setTextIsSelectable(true)
        }
        val scrollView = ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("记录预览")
            .setView(scrollView)
            .setNegativeButton("关闭", null)
            .setPositiveButton("复制 CSV", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val csv = CSV_HEADER + "\n" + recordedRows.joinToString("\n")
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText("Powerbench CSV", csv))
                Toast.makeText(
                    this,
                    "已复制 ${recordedRows.size} 条 CSV 到剪贴板",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        dialog.show()
    }

    private fun appendRecord(sample: Sample, powerWatts: Double?) {
        if (!isRecording) return
        if (recordedRows.size >= MAX_RECORD_ROWS) {
            isRecording = false
            Toast.makeText(this, "已达到 ${MAX_RECORD_ROWS} 条上限，自动停止记录", Toast.LENGTH_LONG).show()
            updateRecordUi()
            return
        }

        val currentMa = sample.currentMicroAmps?.let {
            String.format(Locale.US, "%.3f", it / 1000.0)
        }.orEmpty()
        val voltageMv = if (sample.voltageMilliVolts != Integer.MIN_VALUE) {
            sample.voltageMilliVolts.toString()
        } else {
            ""
        }
        val power = powerWatts?.let {
            String.format(Locale.US, "%.3f", it)
        }.orEmpty()
        val direction = powerWatts?.let { directionLabel(it) }.orEmpty()
        val brightnessRaw = if (sample.brightness != Integer.MIN_VALUE) {
            sample.brightness.toString()
        } else {
            ""
        }
        val brightnessPct = if (sample.brightness != Integer.MIN_VALUE) {
            (sample.brightness * 100f / 255f).toInt().coerceIn(0, 100).toString()
        } else {
            ""
        }

        val fields = listOf(
            timeFormat.format(Date(sample.timestampMs)),
            sample.timestampMs.toString(),
            currentMa,
            voltageMv,
            power,
            direction,
            brightnessRaw,
            brightnessPct,
            if (sample.onPower) "1" else "0",
            csvEscape(sample.model)
        )
        recordedRows.add(fields.joinToString(","))

        val timeShort = timeFormat.format(Date(sample.timestampMs)).substring(11)
        val currentText = sample.currentMicroAmps?.let { formatCurrent(it) } ?: "—"
        val voltageText = if (voltageMv.isNotEmpty()) "$voltageMv mV" else "—"
        val powerText = powerWatts?.let { formatPower(it) } ?: "—"
        val brightnessText = if (brightnessRaw.isNotEmpty()) {
            "$brightnessRaw（$brightnessPct%）"
        } else {
            "—"
        }
        val powerState = if (sample.onPower) "接电源" else "电池"
        displayRows.add(
            "$timeShort | $currentText | $voltageText | $powerText | 亮度 $brightnessText | $powerState"
        )
        updateRecordUi()
    }

    private fun csvEscape(value: String): String {
        if (value.contains(',') || value.contains('"') || value.contains('\n')) {
            return "\"${value.replace("\"", "\"\"")}\""
        }
        return value
    }

    private fun exportCsv() {
        if (recordedRows.isEmpty()) {
            Toast.makeText(this, "还没有记录，先点“开始记录”", Toast.LENGTH_SHORT).show()
            return
        }
        val fileName = "powerbench_${fileNameFormat.format(Date())}.csv"
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        try {
            startActivityForResult(intent, REQUEST_EXPORT_CSV)
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开导出页面：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun render(sample: Sample) {
        val currentSupported = sample.currentMicroAmps != null
        val voltageSupported = sample.voltageMilliVolts != Integer.MIN_VALUE

        val powerWatts = if (currentSupported && voltageSupported) {
            // P(W) = I(µA) × U(mV) / 1_000_000_000
            sample.currentMicroAmps!!.toDouble() *
                sample.voltageMilliVolts.toDouble() / 1_000_000_000.0
        } else {
            null
        }

        addToRolling(sample, powerWatts)

        tvSubtitle.text = "v0.3.1 · 每 1000 ms 采样一次 · " +
            if (sample.onPower) "已接电源" else "使用电池"

        tvCurrentValue.text = if (sample.currentMicroAmps != null) {
            formatCurrent(sample.currentMicroAmps)
        } else {
            UNSUPPORTED_TEXT
        }

        tvVoltageValue.text = if (voltageSupported) {
            "${sample.voltageMilliVolts} mV"
        } else {
            UNSUPPORTED_TEXT
        }

        tvPowerValue.text = if (powerWatts != null) {
            "实时功率：${formatPower(powerWatts)}"
        } else {
            "实时功率：$UNSUPPORTED_TEXT"
        }

        val avgCurrent = averageCurrentMicroAmps()
        val avgPower = averagePowerWatts()
        when {
            avgCurrent != null && avgPower != null -> {
                val seconds = minOf(rollingCurrents.size, rollingPowers.size)
                tvAverageValue.text = "最近 ${seconds} 秒平均：${formatCurrent(avgCurrent)} · ${formatPower(avgPower)}"
            }
            avgCurrent != null -> {
                tvAverageValue.text = "最近 ${rollingCurrents.size} 秒平均：${formatCurrent(avgCurrent)}"
            }
            avgPower != null -> {
                tvAverageValue.text = "最近 ${rollingPowers.size} 秒平均：${formatPower(avgPower)}"
            }
            else -> tvAverageValue.text = "最近平均：采样中…"
        }

        tvBrightnessValue.text = if (sample.brightness != Integer.MIN_VALUE) {
            val pct = (sample.brightness * 100f / 255f).toInt().coerceIn(0, 100)
            "${sample.brightness}（${pct}%）"
        } else {
            UNSUPPORTED_TEXT
        }

        tvModelValue.text = sample.model.ifBlank { UNSUPPORTED_TEXT }

        updateBaselineUi(avgPower ?: powerWatts)
        appendRecord(sample, powerWatts)
    }

    private data class Sample(
        val timestampMs: Long,
        val currentMicroAmps: Long?,
        val voltageMilliVolts: Int,
        val brightness: Int,
        val onPower: Boolean,
        val model: String
    )

    companion object {
        private const val SAMPLE_INTERVAL_MS = 1000L
        private const val ROLLING_WINDOW = 10
        private const val MAX_RECORD_ROWS = 3600
        private const val REQUEST_EXPORT_CSV = 1001
        private const val UNSUPPORTED_TEXT = "不支持"
        private const val CSV_HEADER =
            "time,epoch_ms,current_mA,voltage_mV,power_W,direction,brightness_raw,brightness_pct,on_power,model"
    }
}