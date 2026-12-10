/*
 * SPDX-FileCopyrightText: Paranoid Android
 * SPDX-License-Identifier: Apache-2.0
 */

package co.aospa.settings.wifi.tether

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import com.android.settings.R
import com.android.settings.core.BasePreferenceController
import java.text.NumberFormat

/** Shows the total tethered data used during the current Wi-Fi hotspot session. */
class WifiTetherSessionDataUsagePreferenceController(
    context: Context,
    preferenceKey: String,
) : BasePreferenceController(context, preferenceKey), DefaultLifecycleObserver {
    private val wifiManager by lazy { mContext.getSystemService(WifiManager::class.java) }

    private var preference: Preference? = null
    private var handlerThread: HandlerThread? = null
    private var statsHandler: Handler? = null
    @Volatile
    private var hotspotEnabled = false

    private val softApCallback = object : WifiManager.SoftApCallback {
        override fun onStateChanged(state: Int, failureReason: Int) {
            when (state) {
                WifiManager.WIFI_AP_STATE_ENABLED -> {
                    WifiTetherSessionDataUsageTracker.handleSessionState(mContext, true)
                    startPolling()
                }
                WifiManager.WIFI_AP_STATE_DISABLED,
                WifiManager.WIFI_AP_STATE_FAILED -> {
                    WifiTetherSessionDataUsageTracker.handleSessionState(mContext, false)
                    stopPolling()
                }
            }
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!hotspotEnabled) return
            refreshUsage()
            statsHandler?.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    override fun getAvailabilityStatus(): Int =
        if (wifiManager != null) AVAILABLE else UNSUPPORTED_ON_DEVICE

    override fun displayPreference(screen: PreferenceScreen) {
        super.displayPreference(screen)
        preference = screen.findPreference(preferenceKey)
        showOffSummary()
    }

    override fun onStart(owner: LifecycleOwner) {
        val thread = HandlerThread(TAG).apply { start() }
        handlerThread = thread
        statsHandler = Handler(thread.looper)

        hotspotEnabled = wifiManager?.wifiApState == WifiManager.WIFI_AP_STATE_ENABLED
        wifiManager?.registerSoftApCallback(mContext.mainExecutor, softApCallback)
        if (hotspotEnabled) {
            statsHandler?.post(poll)
        } else {
            showOffSummary()
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        wifiManager?.unregisterSoftApCallback(softApCallback)
        statsHandler?.removeCallbacksAndMessages(null)
        handlerThread?.quitSafely()
        handlerThread = null
        statsHandler = null
    }

    private fun startPolling() {
        hotspotEnabled = true
        statsHandler?.removeCallbacks(poll)
        statsHandler?.post(poll)
    }

    private fun stopPolling() {
        hotspotEnabled = false
        statsHandler?.removeCallbacks(poll)
        showOffSummary()
    }

    private fun refreshUsage() {
        if (wifiManager?.wifiApState != WifiManager.WIFI_AP_STATE_ENABLED) return
        val currentBytes = WifiTetherSessionDataUsageTracker.readCurrentTotal(mContext) ?: return
        val sessionBytes = WifiTetherSessionDataUsageTracker.ensureSession(mContext, currentBytes)
        val summary = mContext.getString(
            R.string.wifi_tether_session_data_usage_summary,
            formatDataUsage(sessionBytes),
        )
        mContext.mainExecutor.execute {
            if (wifiManager?.wifiApState == WifiManager.WIFI_AP_STATE_ENABLED) {
                preference?.summary = summary
            } else {
                showOffSummary()
            }
        }
    }

    private fun formatDataUsage(bytes: Long): String {
        val numberFormat =
            NumberFormat.getNumberInstance(mContext.resources.configuration.locales[0]).apply {
                isGroupingUsed = false
                minimumFractionDigits = 0
                maximumFractionDigits = 2
            }
        val kilobyte = 1024.0
        val megabyte = kilobyte * 1024
        val gigabyte = megabyte * 1024
        return when {
            bytes < megabyte -> "${numberFormat.format(bytes / kilobyte)} KB"
            bytes < gigabyte -> "${numberFormat.format(bytes / megabyte)} MB"
            else ->
                "${numberFormat.apply { minimumFractionDigits = 2 }.format(bytes / gigabyte)} GB"
        }
    }

    private fun showOffSummary() {
        preference?.summary = mContext.getString(R.string.wifi_tether_session_data_usage_off)
    }

    private companion object {
        const val TAG = "WifiTetherSessionUsagePoll"
        const val REFRESH_INTERVAL_MS = 10_000L
    }
}
