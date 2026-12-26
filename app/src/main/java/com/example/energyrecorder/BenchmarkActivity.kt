package com.example.energyrecorder

import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

class BenchmarkActivity : Activity() {

    private lateinit var rbSingle: RadioButton
    private lateinit var rbMulti: RadioButton
    private lateinit var rb60: RadioButton
    private lateinit var rb30m: RadioButton
    private lateinit var btnStart: Button
    private lateinit var tvBenchStatus: TextView
    private lateinit var tvLivePower: TextView
    private lateinit var tvLiveProgress: TextView
    private lateinit var tvLiveTemp: TextView
    private lateinit var chartView: PowerChartView
    private lateinit var tvResultScore: TextView
    private lateinit var tvResultEfficiency: TextView
    private lateinit var tvResultPower: TextView
    private lateinit var tvResultRetention: TextView
    private lateinit var tvResultNote: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentRun: BenchmarkRun? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_benchmark)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        rbSingle = findViewById(R.id.rbSingle)
        rbMulti = findViewById(R.id.rbMulti)
        rb60 = findViewById(R.id.rb60)
        rb30m = findViewById(R.id.rb30m)
        btnStart = findViewById(R.id.btnStartBenchmark)
        tvBenchStatus = findViewById(R.id.tvBenchStatus)
        tvLivePower = findViewById(R.id.tvLivePower)
        tvLiveProgress = findViewById(R.id.tvLiveProgress)
        tvLiveTemp = findViewById(R.id.tvLiveTemp)
        chartView = findViewById(R.id.chartPower)
        tvResultScore = findViewById(R.id.tvResultScore)
        tvResultEfficiency = findViewById(R.id.tvResultEfficiency)
        tvResultPower = findViewById(R.id.tvResultPower)
        tvResultRetention = findViewById(R.id.tvResultRetention)
        tvResultNote = findViewById(R.id.tvResultNote)

        btnStart.setOnClickListener {
            if (currentRun == null) startBenchmark() else cancelBenchmark("已手动停止")
        }

        applySystemBarInsets(findViewById(R.id.root))
        configureSystemBars()
    }

    override fun onStop() {
        if (currentRun != null) {
            cancelBenchmark("已离开页面，测试已取消")
        }
        super.onStop()
    }

    override fun onDestroy() {
        currentRun?.let { stopRunThreads(it) }
        currentRun = null
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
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

    private fun startBenchmark() {
        if (isOnPowerNow()) {
            Toast.makeText(this, "请先拔掉充电器，充电时功率不能用于能效测试", Toast.LENGTH_LONG).show()
            return
        }
        val level = currentBatteryLevel()
        if (level in 1..14) {
            Toast.makeText(this, "电量低于 15%，先充一点再测", Toast.LENGTH_LONG).show()
            return
        }

        val singleCore = rbSingle.isChecked
        val durationSec = if (rb30m.isChecked) 30 * 60 else 60
        val run = BenchmarkRun(singleCore, durationSec)
        currentRun = run

        setSettingsEnabled(false)
        btnStart.text = "停止测试"
        btnStart.isEnabled = true
        tvBenchStatus.text = "预热并开始采样…"
        chartView.clear()
        resetResultCards()
        tvLivePower.text = "实时功率：—"
        tvLiveProgress.text = "进度：0 / $durationSec 秒"
        tvLiveTemp.text = "电量 $level% · 温度 —"

        run.start()
    }

    private fun cancelBenchmark(message: String) {
        val run = currentRun ?: return
        stopRunThreads(run)
        currentRun = null
        resetControls()
        tvBenchStatus.text = message
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun stopRunThreads(run: BenchmarkRun) {
        run.active = false
        run.stopFlag.set(true)
        run.samplerHandler?.removeCallbacksAndMessages(null)
        run.samplerThread?.quitSafely()
    }

    private fun resetControls() {
        setSettingsEnabled(true)
        btnStart.text = "开始跑分"
        btnStart.isEnabled = true
    }

    private fun setSettingsEnabled(enabled: Boolean) {
        rbSingle.isEnabled = enabled
        rbMulti.isEnabled = enabled
        rb60.isEnabled = enabled
        rb30m.isEnabled = enabled
    }

    private fun resetResultCards() {
        tvResultScore.text = "性能分：—"
        tvResultEfficiency.text = "能效分：—"
        tvResultPower.text = "功率：—"
        tvResultRetention.text = "保持率：—"
        tvResultNote.text = "测试完成后显示结果"
    }

    private inner class BenchmarkRun(
        val singleCore: Boolean,
        val durationSec: Int
    ) {
        val workerCount = if (singleCore) 1 else Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val totalWork = AtomicLong(0L)
        val stopFlag = AtomicBoolean(false)
        val samples = mutableListOf<BenchSample>()
        val workers = mutableListOf<Thread>()
        val startElapsedMs = SystemClock.elapsedRealtime()
        val endElapsedMs = startElapsedMs + durationSec * 1000L
        val startNanos = System.nanoTime()
        val endNanos = startNanos + durationSec * 1_000_000_000L
        var samplerThread: HandlerThread? = null
        var samplerHandler: Handler? = null
        @Volatile
        var active = true

        fun start() {
            val thread = HandlerThread("benchmark-sampler")
            thread.start()
            samplerThread = thread
            samplerHandler = Handler(thread.looper)

            for (i in 0 until workerCount) {
                val worker = Thread({ workerLoop(this) }, "bench-worker-$i")
                workers.add(worker)
                worker.start()
            }

            samplerHandler?.postDelayed(SampleTicker(this), 400L)
            mainHandler.postDelayed(
                {
                    if (active && currentRun === this) finishRunNormally(this)
                },
                (endElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            )
        }
    }

    private inner class SampleTicker(private val run: BenchmarkRun) : Runnable {
        override fun run() {
            if (!run.active) return
            val elapsed = ((SystemClock.elapsedRealtime() - run.startElapsedMs) / 1000L)
                .toInt()
                .coerceIn(0, run.durationSec)
            val sample = readBenchSample(elapsed, run.totalWork.get())
            mainHandler.post {
                if (run.active && currentRun === run) {
                    run.samples.add(sample)
                    updateLiveUi(run, sample)
                    if (sample.onPower) {
                        cancelBenchmark("检测到接电源，测试已取消，请拔电后重测")
                        return@post
                    }
                    if (sample.batteryPct in 1..14) {
                        cancelBenchmark("电量低于 15%，已自动停止")
                    }
                }
            }
            if (run.active && currentRun === run && SystemClock.elapsedRealtime() < run.endElapsedMs) {
                run.samplerHandler?.postDelayed(this, 1000L)
            }
        }
    }

    private fun workerLoop(run: BenchmarkRun) {
        var x = 0x2545F4914F6CDD1DL xor Thread.currentThread().id
        var acc = 0L
        val inner = 4096
        while (!run.stopFlag.get() && System.nanoTime() < run.endNanos) {
            var i = 0
            while (i < inner) {
                x = x * 6364136223846793005L + 1442695040888963407L
                val v = x ushr 33
                acc += v
                val d = (v and 1023L).toDouble() * 1.0000001 + i
                acc += d.toLong()
                i++
            }
            run.totalWork.addAndGet(inner.toLong())
        }
        blackhole = blackhole xor acc xor x
    }

    private fun finishRunNormally(run: BenchmarkRun) {
        if (!run.active || currentRun !== run) return
        run.active = false
        run.stopFlag.set(true)
        run.samplerHandler?.removeCallbacksAndMessages(null)
        btnStart.isEnabled = false
        btnStart.text = "汇总中…"
        tvBenchStatus.text = "正在汇总结果…"
        val snapshot = run.samples.toList()
        val startMs = run.startElapsedMs
        val elapsedActualMs = SystemClock.elapsedRealtime() - startMs
        val workers = run.workers.toList()
        val samplerThread = run.samplerThread
        val totalWorkAfterJoin = run.totalWork

        Thread {
            workers.forEach { it.join(1500L) }
            val total = totalWorkAfterJoin.get()
            mainHandler.post {
                samplerThread?.quitSafely()
                if (currentRun === run) currentRun = null
                onBenchmarkFinished(run, snapshot, total, elapsedActualMs / 1000.0)
            }
        }.start()
    }

    private fun updateLiveUi(run: BenchmarkRun, sample: BenchSample) {
        tvLiveProgress.text = "进度：${sample.elapsedSec} / ${run.durationSec} 秒"
        tvLivePower.text = if (sample.powerWatts != null) {
            "实时功率：${formatPower(sample.powerWatts)}"
        } else {
            "实时功率：不支持"
        }
        val levelText = if (sample.batteryPct >= 0) "${sample.batteryPct}%" else "—"
        val tempText = sample.tempC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "—"
        tvLiveTemp.text = "电量 $levelText · 温度 $tempText"
        val series = run.samples.mapNotNull { s ->
            if (s.onPower) null else s.powerWatts?.let { abs(it).toFloat() }
        }
        chartView.setData(series)
    }

    private fun onBenchmarkFinished(
        run: BenchmarkRun,
        samples: List<BenchSample>,
        totalWork: Long,
        elapsedActualSec: Double
    ) {
        resetControls()
        btnStart.text = "重新跑分"
        tvBenchStatus.text = "测试完成"

        if (samples.isEmpty()) {
            tvResultNote.text = "没有采样到数据，请重试"
            return
        }
        val validPowers = samples.filter { !it.onPower }.mapNotNull { s ->
            s.powerWatts?.let { abs(it) }?.takeIf { it > 0.0005 }
        }
        if (validPowers.isEmpty()) {
            tvResultNote.text = "没有有效的放电功率数据，请拔掉充电器重试"
            return
        }

        val duration = elapsedActualSec.coerceAtLeast(1.0)
        val perfScore = totalWork / duration / 1_000_000.0
        val avgPower = validPowers.average()
        val efficiency = if (avgPower > 0.0) perfScore / avgPower else 0.0

        val n = samples.size
        val segSize = maxOf(1, n / 5)
        val firstSeg = samples.take(segSize)
        val lastSeg = samples.takeLast(segSize)
        val firstPower = averageAbsPower(firstSeg) ?: avgPower
        val steadyPower = averageAbsPower(lastSeg) ?: avgPower
        val firstRate = throughputOf(firstSeg)
        val lastRate = throughputOf(lastSeg)
        val retention = if (firstRate > 0.0 && lastRate > 0.0) {
            lastRate / firstRate * 100.0
        } else {
            0.0
        }

        val firstTemp = samples.firstNotNullOfOrNull { it.tempC }
        val lastTemp = samples.lastOrNull { it.tempC != null }?.tempC
        val tempDeltaText = if (firstTemp != null && lastTemp != null) {
            String.format(Locale.US, " · 电池温升：%+.1f°C", lastTemp - firstTemp)
        } else {
            ""
        }

        tvResultScore.text = String.format(
            Locale.US,
            "性能分：%.1f 分（百万次/秒）",
            perfScore
        )
        tvResultEfficiency.text = String.format(
            Locale.US,
            "能效分：%.1f 分/W",
            efficiency
        )
        tvResultPower.text = String.format(
            Locale.US,
            "平均功率：%.3f W（起始 %.3f W / 稳态 %.3f W）",
            avgPower,
            firstPower,
            steadyPower
        )
        tvResultRetention.text = String.format(
            Locale.US,
            "性能保持率：%.1f%%%s",
            retention,
            tempDeltaText
        )
        val firstLevel = samples.firstOrNull { it.batteryPct >= 0 }?.batteryPct ?: -1
        val lastLevel = samples.lastOrNull { it.batteryPct >= 0 }?.batteryPct ?: -1
        tvResultNote.text = String.format(
            Locale.US,
            "%s · %d 线程 · %d 秒 · 电量 %d%%→%d%% · 电池侧功率，仅支持同 app 横向对比",
            if (run.singleCore) "单核" else "多核",
            run.workerCount,
            run.durationSec,
            firstLevel,
            lastLevel
        )
    }

    private fun averageAbsPower(samples: List<BenchSample>): Double? {
        val values = samples.filter { !it.onPower }.mapNotNull { s ->
            s.powerWatts?.let { abs(it) }?.takeIf { it > 0.0005 }
        }
        return if (values.isEmpty()) null else values.average()
    }

    private fun throughputOf(segment: List<BenchSample>): Double {
        if (segment.size < 2) return 0.0
        val first = segment.first()
        val last = segment.last()
        val seconds = (last.elapsedSec - first.elapsedSec).coerceAtLeast(1)
        return (last.cumulativeWork - first.cumulativeWork).toDouble() / seconds
    }

    private fun readBenchSample(elapsedSec: Int, cumulativeWork: Long): BenchSample {
        val rawCurrent = runCatching {
            getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrDefault(Integer.MIN_VALUE)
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
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val tempTenths = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE)
            ?: Integer.MIN_VALUE
        val tempC = if (tempTenths != Integer.MIN_VALUE && tempTenths > -1000) {
            tempTenths / 10.0
        } else {
            null
        }

        val powerWatts = if (currentMicroAmps != null && voltageMilliVolts != Integer.MIN_VALUE) {
            currentMicroAmps.toDouble() * voltageMilliVolts.toDouble() / 1_000_000_000.0
        } else {
            null
        }
        return BenchSample(
            elapsedSec = elapsedSec,
            powerWatts = powerWatts,
            batteryPct = level,
            tempC = tempC,
            onPower = onPower,
            cumulativeWork = cumulativeWork
        )
    }

    private fun isOnPowerNow(): Boolean {
        val intent = runCatching {
            registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return false
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING
    }

    private fun currentBatteryLevel(): Int {
        val intent = runCatching {
            registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return -1
        return intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    }

    private fun isColorOsDevice(): Boolean {
        return listOf(Build.MANUFACTURER, Build.BRAND).any { name ->
            val normalized = name.orEmpty().lowercase(Locale.US)
            normalized == "realme" || normalized == "oppo" || normalized == "oneplus"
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

    private data class BenchSample(
        val elapsedSec: Int,
        val powerWatts: Double?,
        val batteryPct: Int,
        val tempC: Double?,
        val onPower: Boolean,
        val cumulativeWork: Long
    )

    companion object {
        @Volatile
        private var blackhole: Long = 0L
    }
}