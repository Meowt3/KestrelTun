package com.flclash.nativevpn

import android.net.NetworkCapabilities
import com.flclash.nativevpn.core.AutoTestScheduler
import com.flclash.nativevpn.vpn.FlClashVpnService
import com.flclash.nativevpn.core.PingEngine
import com.flclash.nativevpn.model.AppThemeMode
import com.flclash.nativevpn.model.AppThemePalette
import com.flclash.nativevpn.model.AutoPingConfig
import com.flclash.nativevpn.model.PingState
import com.flclash.nativevpn.model.ProxyNode
import com.flclash.nativevpn.model.ThemeConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KestrelCoreTest {

    private fun node(id: String, name: String) = ProxyNode(
        id = id,
        name = name,
        type = "vless",
        server = "1.2.3.4",
        port = 443,
        rawYaml = "{name: \"$name\", type: vless, server: 1.2.3.4, port: 443}"
    )

    @Test
    fun sortNodesByLivePing_ordersSuccessAscThenTestingThenIdleThenTimeout() {
        val nodes = listOf(
            node("1", "Z-Timeout"),
            node("2", "B-Slow"),
            node("3", "A-Fast"),
            node("4", "C-Testing"),
            node("5", "D-Idle"),
            node("6", "E-FastTie")
        )
        val pings = mapOf(
            "1" to PingState.Timeout,
            "2" to PingState.Success(140),
            "3" to PingState.Success(55),
            "4" to PingState.Testing,
            "5" to PingState.Idle,
            "6" to PingState.Success(55)
        )

        val sorted = PingEngine.sortNodesByLivePing(nodes, pings, sortEnabled = true)
        assertEquals(
            listOf("3", "6", "2", "4", "5", "1"),
            sorted.map { it.id }
        )
    }

    @Test
    fun sortNodesByLivePing_preservesOrderWhenDisabled() {
        val nodes = listOf(node("1", "First"), node("2", "Second"), node("3", "Third"))
        val pings = mapOf("1" to PingState.Timeout, "2" to PingState.Success(20), "3" to PingState.Success(50))
        val result = PingEngine.sortNodesByLivePing(nodes, pings, sortEnabled = false)
        assertEquals(listOf("1", "2", "3"), result.map { it.id })
    }

    @Test
    fun themeConfig_supportsAmoledModeWithAllPalettesAndLegacyDeserialization() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString<ThemeConfig>("""{"mode":"DARK","palette":"AMOLED"}""")
        assertEquals(AppThemeMode.DARK, legacy.mode)
        assertEquals(AppThemePalette.AMOLED, legacy.palette)

        val modern = ThemeConfig(mode = AppThemeMode.AMOLED, palette = AppThemePalette.CRIMSON)
        val encoded = json.encodeToString(modern)
        val decoded = json.decodeFromString<ThemeConfig>(encoded)
        assertEquals(AppThemeMode.AMOLED, decoded.mode)
        assertEquals(AppThemePalette.CRIMSON, decoded.palette)
        assertTrue(AppThemePalette.entries.size >= 9)
    }

    @Test
    fun pingEngineConstants_matchSafeFastDefaults() {
        assertEquals(64, PingEngine.SAFE_FAST_CONCURRENCY)
        assertEquals(3000, PingEngine.DEFAULT_TIMEOUT_MS)
        assertEquals("https://www.gstatic.com/generate_204", PingEngine.DEFAULT_TEST_URL)
    }

    @Test
    fun smartQueue_putsPreviouslyAliveNodesFirstAndTimeoutsLast() {
        val nodes = listOf(node("dead", "Dead"), node("new", "New"), node("slow", "Slow"), node("fast", "Fast"))
        val prev = mapOf(
            "dead" to PingState.Timeout,
            "slow" to PingState.Success(220),
            "fast" to PingState.Success(45)
        )
        val ordered = PingEngine.orderNodesForSmartQueue(nodes, prev)
        assertEquals(listOf("fast", "slow", "new", "dead"), ordered.map { it.id })
    }

    @Test
    fun smartWatchdog_detectsOnlyRealTrafficStall() {
        // Idle -> never stalled
        assertFalse(AutoTestScheduler.isTrafficStalled(0L, 0L))
        // Small noise -> never stalled
        assertFalse(AutoTestScheduler.isTrafficStalled(1024L, 0L))
        // Normal bidirectional traffic -> never stalled
        assertFalse(AutoTestScheduler.isTrafficStalled(8192L, 4096L))
        // Outgoing requests without response -> stalled
        assertTrue(AutoTestScheduler.isTrafficStalled(4096L, 0L))
        assertTrue(AutoTestScheduler.isTrafficStalled(2048L, 512L))
    }

    @Test
    fun networkRecovery_ignoresMicroDropsAndEnforcesCooldownAndBackoff() {
        // Micro-drop < 5s without transport change -> ignored
        assertFalse(AutoTestScheduler.shouldTriggerNetworkRecovery(lostDurationMs = 2_000L, transportChanged = false))
        assertFalse(AutoTestScheduler.shouldTriggerNetworkRecovery(lostDurationMs = 4_999L, transportChanged = false))
        // Real outage >= 5s or Wi-Fi <-> LTE switch -> triggers
        assertTrue(AutoTestScheduler.shouldTriggerNetworkRecovery(lostDurationMs = 5_000L, transportChanged = false))
        assertTrue(AutoTestScheduler.shouldTriggerNetworkRecovery(lostDurationMs = 0L, transportChanged = true))

        // Cooldown 120s
        assertFalse(AutoTestScheduler.isRecoveryCooldownActive(lastRecoveryMs = 0L, nowMs = 50_000L))
        assertTrue(AutoTestScheduler.isRecoveryCooldownActive(lastRecoveryMs = 10_000L, nowMs = 90_000L))
        assertFalse(AutoTestScheduler.isRecoveryCooldownActive(lastRecoveryMs = 10_000L, nowMs = 130_000L))

        // Bounded backoff & retry limits
        assertEquals(3, AutoTestScheduler.POST_VERIFY_TOP_CANDIDATES)
        assertEquals(2, AutoTestScheduler.MAX_RECOVERY_RESCANS)
        assertEquals(10_000L, AutoTestScheduler.backoffDelayForRetry(0))
        assertEquals(25_000L, AutoTestScheduler.backoffDelayForRetry(1))
        assertEquals(25_000L, AutoTestScheduler.backoffDelayForRetry(5))
    }

    @Test
    fun autoPingConfig_legacyJsonDefaultsAutoRecoverOnDropTrue() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<AutoPingConfig>("""{"enabled":true,"intervalMinutes":15}""")
        assertTrue(decoded.autoRecoverOnDrop)
    }

    @Test
    fun proxyLogDetector_matchesRealProxyErrorsAndIgnoresDirectOrCanceled() {
        assertTrue(
            AutoTestScheduler.isProxyDialError(
                """level=warning msg="[TCP] dial PROXY (match Match/) 127.0.0.1:55374 --> api.tiktokv.com:443 error: 31.77.3.2:443 connect error: context deadline exceeded""""
            )
        )
        assertTrue(
            AutoTestScheduler.isProxyDialError(
                """level=warning msg="[UDP] dial PROXY (match Match/) error: i/o timeout""""
            )
        )
        // DIRECT errors (RU Bypass) must never trigger proxy failover
        assertFalse(
            AutoTestScheduler.isProxyDialError(
                """level=warning msg="[TCP] dial DIRECT (match DomainSuffix/ru) 127.0.0.1:50196 --> yandex.ru:7 error: dial tcp 77.88.55.88:7: i/o timeout""""
            )
        )
        // Canceled sockets on app close or switch must be ignored
        assertFalse(
            AutoTestScheduler.isProxyDialError(
                """level=warning msg="[TCP] dial PROXY (match Match/) error: context canceled""""
            )
        )

        val window = ArrayDeque<Long>()
        assertFalse(AutoTestScheduler.recordErrorBurst(window, 1_000L))
        assertFalse(AutoTestScheduler.recordErrorBurst(window, 5_000L))
        assertTrue(AutoTestScheduler.recordErrorBurst(window, 10_000L))
        // Cleared after burst trigger; spaced > 15s should not trigger
        assertFalse(AutoTestScheduler.recordErrorBurst(window, 20_000L))
        assertFalse(AutoTestScheduler.recordErrorBurst(window, 40_000L))
        assertFalse(AutoTestScheduler.recordErrorBurst(window, 50_000L))
    }

    @Test
    fun smartWatchdog_enforcesSwitchGracePeriodAndHealthyCheckCooldown() {
        assertFalse(AutoTestScheduler.isWithinSwitchGracePeriod(0L, 10_000L))
        assertTrue(AutoTestScheduler.isWithinSwitchGracePeriod(10_000L, 14_000L))
        assertFalse(AutoTestScheduler.isWithinSwitchGracePeriod(10_000L, 16_000L))

        assertFalse(AutoTestScheduler.isHealthyCheckCooldownActive(0L, 10_000L))
        assertTrue(AutoTestScheduler.isHealthyCheckCooldownActive(10_000L, 40_000L))
        assertFalse(AutoTestScheduler.isHealthyCheckCooldownActive(10_000L, 55_000L))
    }

    @Test
    fun effectiveTransport_prefersWifiOverDualWifiCellularWithoutFlapping() {
        val wifi = NetworkCapabilities.TRANSPORT_WIFI
        val cell = NetworkCapabilities.TRANSPORT_CELLULAR
        assertEquals(wifi, FlClashVpnService.resolveEffectiveTransport(listOf(wifi, cell)))
        assertEquals(wifi, FlClashVpnService.resolveEffectiveTransport(listOf(cell, wifi)))
        assertEquals(cell, FlClashVpnService.resolveEffectiveTransport(listOf(cell)))
        assertEquals(-1, FlClashVpnService.resolveEffectiveTransport(emptyList()))
    }

    @Test
    fun autoSwitchTolerance_preventsFlappingWithinThreshold() {
        // Difference 5ms <= tolerance 10ms -> keep current
        assertFalse(AutoTestScheduler.shouldSwitchWithTolerance("n1", 55, "n2", 50, 10))
        // Difference 10ms <= tolerance 10ms -> keep current
        assertFalse(AutoTestScheduler.shouldSwitchWithTolerance("n1", 60, "n2", 50, 10))
        // Difference 15ms > tolerance 10ms -> switch
        assertTrue(AutoTestScheduler.shouldSwitchWithTolerance("n1", 65, "n2", 50, 10))
        // Current node timed out (null latency) -> switch
        assertTrue(AutoTestScheduler.shouldSwitchWithTolerance("n1", null, "n2", 50, 10))
        // No current node -> switch
        assertTrue(AutoTestScheduler.shouldSwitchWithTolerance(null, null, "n2", 50, 10))
    }

    @Test
    fun subscriptionParser_handlesStandardBase64Ipv6AndUnencodedFragments() {
        val raw = "vless://11111111-1111-1111-1111-111111111111@example.com:443?security=tls&type=tcp#DE | Fast [1]\n" +
            "ss://YWVzLTI1Ni1nY206cGFzc3dvcmQ=@[::1]:8443#IPv6 Node"
        val b64 = java.util.Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
        val parsed = com.flclash.nativevpn.data.SubscriptionParser.parse(b64, "sub1")
        assertEquals(2, parsed.size)
        assertEquals("DE | Fast [1]", parsed[0].name)
        assertEquals("::1", parsed[1].server)
        assertEquals(8443, parsed[1].port)
    }

    @Test
    fun localization_supportsAllSixLanguages() {
        val codes = com.flclash.nativevpn.i18n.AppLanguage.entries.map { it.code }
        assertTrue(codes.containsAll(listOf("en", "ru", "zh", "es", "de", "tr")))
        for (code in codes) {
            val s = com.flclash.nativevpn.i18n.stringsFor(code)
            assertEquals(code, s.languageCode)
            assertTrue(s.onboardingTitle.isNotBlank())
            assertTrue(s.rescanAction.isNotBlank())
        }
    }

    @Test
    fun pingEngine_treatsLatencyAtOrAboveTimeoutAsInvalid() {
        assertTrue(PingEngine.isValidLatency(66, 3000))
        assertTrue(PingEngine.isValidLatency(2999, 3000))
        assertFalse(PingEngine.isValidLatency(3000, 3000))
        assertFalse(PingEngine.isValidLatency(3001, 3000))
        assertFalse(PingEngine.isValidLatency(0, 3000))
        assertFalse(PingEngine.isValidLatency(null, 3000))
    }
}
