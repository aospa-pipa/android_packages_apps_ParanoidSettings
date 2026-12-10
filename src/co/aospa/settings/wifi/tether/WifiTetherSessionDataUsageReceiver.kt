/*
 * SPDX-FileCopyrightText: Paranoid Android
 * SPDX-License-Identifier: Apache-2.0
 */

package co.aospa.settings.wifi.tether

import android.app.usage.NetworkStats
import android.app.usage.NetworkStats.Bucket.STATE_ALL
import android.app.usage.NetworkStats.Bucket.TAG_NONE
import android.app.usage.NetworkStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.NetworkStats.DEFAULT_NETWORK_YES
import android.net.NetworkStats.METERED_YES
import android.net.NetworkStats.UID_TETHERING
import android.net.NetworkTemplate
import android.net.NetworkTemplate.MATCH_ETHERNET
import android.net.NetworkTemplate.MATCH_MOBILE
import android.net.NetworkTemplate.MATCH_WIFI
import android.util.Log
import java.util.concurrent.Executors

/** Persists hotspot session boundaries even while the hotspot settings page is closed. */
class WifiTetherSessionDataUsageReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_WIFI_HOTSPOT_SESSION_STATE_CHANGED) return
        WifiTetherSessionDataUsageTracker.handleSessionState(
            context,
            intent.getBooleanExtra(EXTRA_WIFI_HOTSPOT_SESSION_ENABLED, false),
            goAsync(),
        )
    }

    private companion object {
        const val ACTION_WIFI_HOTSPOT_SESSION_STATE_CHANGED =
            "com.android.settings.action.WIFI_HOTSPOT_SESSION_STATE_CHANGED"
        const val EXTRA_WIFI_HOTSPOT_SESSION_ENABLED = "wifi_hotspot_session_enabled"
    }
}

internal object WifiTetherSessionDataUsageTracker {
    private const val TAG = "WifiTetherSessionUsage"
    private const val PREFERENCES_NAME = "wifi_tether_session_data_usage"
    private const val KEY_BASELINE_BYTES = "baseline_bytes"
    private const val KEY_SESSION_ACTIVE = "session_active"

    val executor = Executors.newSingleThreadExecutor()

    fun handleSessionState(
        context: Context,
        enabled: Boolean,
        pendingResult: BroadcastReceiver.PendingResult,
    ) {
        executor.execute {
            try {
                updateSessionState(context, enabled, forceNewSession = true)
            } finally {
                pendingResult.finish()
            }
        }
    }

    fun handleSessionState(context: Context, enabled: Boolean) {
        executor.execute { updateSessionState(context, enabled, forceNewSession = false) }
    }

    private fun updateSessionState(context: Context, enabled: Boolean, forceNewSession: Boolean) {
        if (enabled) startSession(context, forceNewSession) else endSession(context)
    }

    fun startSession(context: Context, forceNewSession: Boolean = false) {
        val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        if (!forceNewSession && preferences.getBoolean(KEY_SESSION_ACTIVE, false) &&
            preferences.contains(KEY_BASELINE_BYTES)
        ) {
            return
        }
        val currentBytes = readTotalTetheredBytes(context)
        preferences.edit()
            .putBoolean(KEY_SESSION_ACTIVE, true)
            .apply {
                if (currentBytes != null) putLong(KEY_BASELINE_BYTES, currentBytes)
                else remove(KEY_BASELINE_BYTES)
            }
            .apply()
    }

    fun endSession(context: Context) {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SESSION_ACTIVE, false)
            .remove(KEY_BASELINE_BYTES)
            .apply()
    }

    fun ensureSession(context: Context, currentBytes: Long): Long {
        val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        if (!preferences.getBoolean(KEY_SESSION_ACTIVE, false) ||
            !preferences.contains(KEY_BASELINE_BYTES)
        ) {
            preferences.edit()
                .putBoolean(KEY_SESSION_ACTIVE, true)
                .putLong(KEY_BASELINE_BYTES, currentBytes)
                .apply()
        }
        return (currentBytes - preferences.getLong(KEY_BASELINE_BYTES, currentBytes))
            .coerceAtLeast(0L)
    }

    fun readCurrentTotal(context: Context): Long? = readTotalTetheredBytes(context)

    private fun readTotalTetheredBytes(context: Context): Long? {
        val manager = context.getSystemService(NetworkStatsManager::class.java) ?: return null
        var totalBytes = 0L
        return try {
            for (template in UPSTREAM_TEMPLATES) {
                manager.queryDetailsForUidTagState(
                    template,
                    Long.MIN_VALUE,
                    Long.MAX_VALUE,
                    UID_TETHERING,
                    TAG_NONE,
                    STATE_ALL,
                    NetworkStatsManager.FLAG_POLL_ON_OPEN,
                ).use { stats ->
                    val bucket = NetworkStats.Bucket()
                    while (stats.getNextBucket(bucket)) {
                        totalBytes += bucket.rxBytes + bucket.txBytes
                    }
                }
            }
            totalBytes
        } catch (e: Exception) {
            Log.e(TAG, "Unable to query tethered data usage", e)
            null
        }
    }

    private val UPSTREAM_TEMPLATES = listOf(
        NetworkTemplate.Builder(MATCH_MOBILE).setMeteredness(METERED_YES).build(),
        NetworkTemplate.Builder(MATCH_WIFI)
            .setDefaultNetworkStatus(DEFAULT_NETWORK_YES)
            .build(),
        NetworkTemplate.Builder(MATCH_ETHERNET)
            .setDefaultNetworkStatus(DEFAULT_NETWORK_YES)
            .build(),
    )
}
