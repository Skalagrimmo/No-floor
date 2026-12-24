package com.example.engine.thermal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Combines Android's platform thermal status and the battery temperature fallback.
 * Feeds live thermal events to FrameRateGovernor for dynamic render pacing.
 */
class ThermalMonitor(private val context: Context? = null) {

    private val _tier = MutableStateFlow(ThermalTier.NORMAL)
    val tier: StateFlow<ThermalTier> = _tier.asStateFlow()

    private val _temperatureCelsius = MutableStateFlow(32.0f)
    val temperatureCelsius: StateFlow<Float> = _temperatureCelsius.asStateFlow()

    private val listeners = mutableListOf<(ThermalTier, Float) -> Unit>()

    // Independent sources. A cooler battery event must never clear a hotter platform state.
    private var platformTier = ThermalTier.NORMAL
    private var batteryTier = ThermalTier.NORMAL
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    private var batteryRegistered = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                val tempRaw = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
                if (tempRaw > 0) {
                    val tempC = tempRaw / 10.0f
                    onBatteryTempChanged(tempC)
                }
            }
        }
    }

    init {
        register()
    }

    @Synchronized
    fun register() {
        val ctx = context ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalListener == null) {
            // Platform status is optional; battery fallback still works if registration fails.
            try {
                val powerManager = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (powerManager != null) {
                    val listener = PowerManager.OnThermalStatusChangedListener { status ->
                        onPlatformStatusChanged(status)
                    }
                    powerManager.addThermalStatusListener(ctx.mainExecutor, listener)
                    thermalListener = listener
                    onPlatformStatusChanged(powerManager.currentThermalStatus)
                }
            } catch (ignored: Exception) {
            }
        }

        if (!batteryRegistered) {
            try {
                val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
                val sticky = ctx.registerReceiver(batteryReceiver, filter)
                batteryRegistered = true
                // The sticky intent provides the initial reading without waiting for a broadcast.
                val tempRaw = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
                if (tempRaw > 0) onBatteryTempChanged(tempRaw / 10.0f)
            } catch (ignored: Exception) {
            }
        }
    }

    @Synchronized
    fun unregister() {
        val ctx = context ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            thermalListener?.let { listener ->
                try {
                    val powerManager = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    powerManager?.removeThermalStatusListener(listener)
                } catch (ignored: Exception) {
                }
                thermalListener = null
            }
        }
        if (batteryRegistered) {
            try {
                ctx.unregisterReceiver(batteryReceiver)
            } catch (ignored: Exception) {
            }
            batteryRegistered = false
        }
    }

    @Synchronized
    fun onPlatformStatusChanged(status: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        platformTier = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> ThermalTier.NORMAL
            PowerManager.THERMAL_STATUS_LIGHT -> ThermalTier.LIGHT
            PowerManager.THERMAL_STATUS_MODERATE -> ThermalTier.MODERATE
            PowerManager.THERMAL_STATUS_SEVERE -> ThermalTier.SEVERE
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalTier.CRITICAL
            else -> return // Unknown platform status cannot clear a known warning.
        }
        publishCombinedState(_temperatureCelsius.value)
    }

    private fun rawBatteryTier(tempC: Float): ThermalTier = when {
        tempC >= 46.0f -> ThermalTier.CRITICAL
        tempC >= 43.0f -> ThermalTier.SEVERE
        tempC >= 40.0f -> ThermalTier.MODERATE
        tempC >= 37.0f -> ThermalTier.LIGHT
        else -> ThermalTier.NORMAL
    }

    private fun entryThreshold(tier: ThermalTier): Float = when (tier) {
        ThermalTier.NORMAL -> Float.NEGATIVE_INFINITY
        ThermalTier.LIGHT -> 37.0f
        ThermalTier.MODERATE -> 40.0f
        ThermalTier.SEVERE -> 43.0f
        ThermalTier.CRITICAL -> 46.0f
    }

    @Synchronized
    fun onBatteryTempChanged(tempC: Float) {
        if (!tempC.isFinite() || tempC <= 0f) return
        val requested = rawBatteryTier(tempC)
        if (requested.ordinal >= batteryTier.ordinal) {
            // Heat escalation is immediate.
            batteryTier = requested
        } else {
            // Cooling must cross a 1°C hysteresis band to avoid repeated render-mode flips.
            // A large temperature drop may safely cross several bands at once.
            while (batteryTier.ordinal > requested.ordinal &&
                tempC <= entryThreshold(batteryTier) - 1.0f) {
                batteryTier = ThermalTier.values()[batteryTier.ordinal - 1]
            }
        }
        publishCombinedState(tempC)
    }

    @Synchronized
    fun setManualStateForTesting(tier: ThermalTier, tempC: Float) {
        platformTier = tier
        batteryTier = rawBatteryTier(tempC)
        publishCombinedState(tempC)
    }

    private fun publishCombinedState(tempC: Float) {
        val combined = if (platformTier.ordinal >= batteryTier.ordinal) platformTier else batteryTier
        updateState(combined, tempC)
    }

    private fun updateState(newTier: ThermalTier, tempC: Float) {
        if (_tier.value == newTier && _temperatureCelsius.value == tempC) return
        _tier.value = newTier
        _temperatureCelsius.value = tempC
        synchronized(listeners) {
            for (listener in listeners) {
                listener(newTier, tempC)
            }
        }
    }

    fun addListener(listener: (ThermalTier, Float) -> Unit) {
        synchronized(listeners) {
            listeners.add(listener)
            listener(_tier.value, _temperatureCelsius.value)
        }
    }

    fun removeListener(listener: (ThermalTier, Float) -> Unit) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }
}
