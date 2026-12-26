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
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {

    private lateinit var tvCurrentValue: TextView
    private lateinit var tvPowerValue: TextView
    private lateinit var tvVoltageValue: TextView
    private lateinit var tvBrightnessValue: TextView
    private lateinit var tvModelValue: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var samplerSession: SamplerSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvCurrentValue = findViewById(R.id.tvCurrentValue)
        tvPowerValue = findViewById(R.id.tvPowerValue)
        tvVoltageValue = findViewById(R.id.tvVoltageValue)
        tvBrightnessValue = findViewById(R.id.tvBrightnessValue)
        tvModelValue = findViewById(R.id.tvModelValue)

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

        val voltageMilliVolts = runCatching {
            registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Integer.MIN_VALUE)
                ?: Integer.MIN_VALUE
        }.getOrDefault(Integer.MIN_VALUE)

        val brightness = runCatching {
            Settings.System.getInt(
                contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                Integer.MIN_VALUE
            )
        }.getOrDefault(Integer.MIN_VALUE)

        return Sample(
            currentMicroAmps = currentMicroAmps,
            voltageMilliVolts = voltageMilliVolts,
            brightness = brightness,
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

    private fun render(sample: Sample) {
        val currentSupported = sample.currentMicroAmps != null
        val voltageSupported = sample.voltageMilliVolts != Integer.MIN_VALUE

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

        tvPowerValue.text = if (sample.currentMicroAmps != null && voltageSupported) {
            // P(W) = I(µA) × U(mV) / 1_000_000_000
            val powerWatts = sample.currentMicroAmps.toDouble() *
                sample.voltageMilliVolts.toDouble() / 1_000_000_000.0
            val direction = when {
                abs(powerWatts) < 0.0005 -> "待机/平衡"
                powerWatts > 0 -> "放电"
                else -> "充电"
            }
            "实时功率：${String.format(Locale.US, "%.3f W", abs(powerWatts))}（$direction）"
        } else {
            "实时功率：$UNSUPPORTED_TEXT"
        }

        tvBrightnessValue.text = if (sample.brightness != Integer.MIN_VALUE) {
            sample.brightness.toString()
        } else {
            UNSUPPORTED_TEXT
        }

        tvModelValue.text = sample.model.ifBlank { UNSUPPORTED_TEXT }
    }

    private data class Sample(
        val currentMicroAmps: Long?,
        val voltageMilliVolts: Int,
        val brightness: Int,
        val model: String
    )

    companion object {
        private const val SAMPLE_INTERVAL_MS = 1000L
        private const val UNSUPPORTED_TEXT = "不支持"
    }
}
