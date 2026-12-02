package com.flclash.nativevpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.core.content.pm.ShortcutManagerCompat
import com.flclash.nativevpn.model.CoreEngineMode
import com.flclash.nativevpn.vpn.FlClashVpnService

/**
 * Transparent, pass-through Activity modeled after FlClashX QuickActionActivity.
 * Uses standard launchMode (no separate taskAffinity) + alpha=0f + FLAG_NOT_TOUCHABLE
 * and holds briefly until the foreground service starts so the active app stays in focus.
 */
class QuickActionActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val finishRunnable = Runnable { finishWithoutAnimation() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.attributes = window.attributes.apply { alpha = 0f }
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        if (savedInstanceState == null) {
            handleIntent(intent)
        }
        mainHandler.postDelayed(finishRunnable, 150L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(finishRunnable)
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            ACTION_START, "${packageName}.action.START" -> {
                runCatching { ShortcutManagerCompat.reportShortcutUsed(this, SHORTCUT_ID_TOGGLE) }
                startVpnInBackground(this)
            }
            ACTION_STOP, "${packageName}.action.STOP" -> {
                runCatching { ShortcutManagerCompat.reportShortcutUsed(this, SHORTCUT_ID_TOGGLE) }
                stopVpnInBackground(this)
            }
            ACTION_TOGGLE, "${packageName}.action.TOGGLE" -> {
                runCatching { ShortcutManagerCompat.reportShortcutUsed(this, SHORTCUT_ID_TOGGLE) }
                toggleVpnInBackground(this)
            }
        }
    }

    private fun finishWithoutAnimation() {
        if (isFinishing || isDestroyed) return
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val SHORTCUT_ID_TOGGLE = "toggle_vpn"
        const val ACTION_START = "com.kestreltun.vpn.action.START"
        const val ACTION_STOP = "com.kestreltun.vpn.action.STOP"
        const val ACTION_TOGGLE = "com.kestreltun.vpn.action.TOGGLE"

        fun startVpnInBackground(context: Context) {
            val prepareIntent = VpnService.prepare(context)
            if (prepareIntent != null) {
                val mainIntent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                context.startActivity(mainIntent)
            } else {
                val startIntent = Intent(context, FlClashVpnService::class.java).apply {
                    action = FlClashVpnService.ACTION_START
                }
                context.startForegroundService(startIntent)
            }
        }

        fun stopVpnInBackground(context: Context) {
            val stopIntent = Intent(context, FlClashVpnService::class.java).apply {
                action = FlClashVpnService.ACTION_STOP
            }
            runCatching { context.startService(stopIntent) }
        }

        fun toggleVpnInBackground(context: Context) {
            val state = FlClashVpnService.runtimeState.value
            val isRunningOrStarting = state.isConnected || state.engineMode == CoreEngineMode.STARTING
            if (isRunningOrStarting) {
                stopVpnInBackground(context)
            } else {
                startVpnInBackground(context)
            }
        }
    }
}
