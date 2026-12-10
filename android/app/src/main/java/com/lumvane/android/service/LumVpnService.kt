package com.lumvane.android.service

import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.util.Log
import androidx.core.app.ServiceCompat
import com.lumvane.android.R
import com.lumvane.android.ui.AppGraph
import com.lumvane.android.ui.UiWiring
import com.lumvane.lumcore.StartOptions
import com.lumvane.lumcore.Lumcore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

class LumVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = Mutex()
    private var latestStartId = 0
    private var statsJob: Job? = null
    private var platform: BoxPlatform? = null
    private val recordLock = Mutex()
    private var observedUp = 0L
    private var observedDown = 0L
    private val pendingProfiles = mutableMapOf<Long, Pair<Long, Long>>()
    private val appTraffic = AppTrafficAccumulator()
    private var connectionsPolledAt = 0L
    private var statsProfileId = -1L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val incoming = intent?.getLongExtra(EXTRA_REQUEST, 0L) ?: 0L
        val request = if (incoming > 0L) {
            vpnRequests.adopt(incoming)
            incoming
        } else {
            if (intent?.action != ACTION_STOP) VpnPrefs(this).wantRunning = true
            vpnRequests.next()
        }
        if (!vpnRequests.isCurrent(request)) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_STOP -> {
                VpnPrefs(this).wantRunning = false
                enterForeground(getString(R.string.vpn_stopping))
                scope.launch { shutdown(request, startId) }
            }
            else -> {
                enterForeground(getString(R.string.vpn_connecting))
                val fresh = intent?.getBooleanExtra(EXTRA_FRESH, false) == true
                scope.launch { restart(fresh, request, startId) }
            }
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(text: String) {
        val n = Notifications.build(this, text)
        if (Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(this, Notifications.NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifications.NOTIFICATION_ID, n)
        }
    }

    private suspend fun rebuildLast() {
        val prefs = VpnPrefs(this)
        val id = prefs.profileId
        if (id < 0) return
        UiWiring.install(this)
        AppGraph.configProvider.buildForProfile(id)
            .onSuccess { prefs.saveLast(it.configJson, it.options) }
            .onFailure { VpnController.appLog("Config rebuild failed, using the saved one: " + it.message.orEmpty()) }
    }

    private suspend fun restart(fresh: Boolean, request: Long, startId: Int): Unit = lifecycle.withLock {
        if (!canStart(request)) return@withLock
        if (!fresh) rebuildLast()
        if (!canStart(request)) return@withLock
        val saved = VpnPrefs(this).loadLast()
        stopStats()
        recordTraffic()
        stopCore()
        if (saved == null) {
            VpnController.setState(VpnState.Error("No saved profile"))
            finish(startId)
            return@withLock
        }
        VpnController.setState(VpnState.Starting)
        try {
            val prefs = VpnPrefs(this)
            val p = BoxPlatform(this, VpnSettings(allowBypass = prefs.allowBypass), ::onUnderlying, ::onNetworkChanged)
            platform = p
            Lumcore.init(filesDir.absolutePath, cacheDir.absolutePath, p, VpnController.logListener)
            val (config, opts) = saved
            val so = StartOptions().apply {
                coreConfig = config
                xrayConfig = opts.xrayConfig
                xrayLazyStart = opts.xrayLazyStart
                xrayIdleSeconds = opts.xrayIdleSeconds
                xrayFullConfigsJSON = opts.xrayFullConfigsJson
                xrayFullIdleSeconds = opts.xrayFullIdleSeconds
                xrayOutboundDNSAddress = opts.xrayOutboundDnsAddress
                xrayOutboundDNSStrategy = opts.xrayOutboundDnsStrategy
            }
            if (!canStart(request)) return@withLock
            Lumcore.start(so)
            if (!canStart(request)) {
                stopCore()
                return@withLock
            }
            VpnController.setTraffic(TrafficStats())
            recordLock.withLock {
                observedUp = 0
                observedDown = 0
                synchronized(appTraffic) {
                    appTraffic.resetConnections()
                    connectionsPolledAt = 0
                }
                statsProfileId = prefs.profileId
            }
            VpnController.setAutoRunning(hasUrlTestGroup(config))
            VpnController.setState(VpnState.Started)
            startStats()
        } catch (t: Throwable) {
            runCatching { Lumcore.stop() }
            platform?.closeDefaultInterfaceMonitor()
            platform?.closeTun()
            platform = null
            if (vpnRequests.isCurrent(request)) {
                VpnController.setState(VpnState.Error(t.message ?: t.javaClass.simpleName))
                finish(startId)
            }
        }
    }

    private fun canStart(request: Long): Boolean =
        vpnRequests.isCurrent(request) && VpnPrefs(this).wantRunning

    private suspend fun shutdown(request: Long, startId: Int): Unit = lifecycle.withLock {
        if (!vpnRequests.isCurrent(request)) return@withLock
        stopStats()
        recordTraffic()
        if (VpnController.state.value !is VpnState.Error) VpnController.setState(VpnState.Stopping)
        stopCore()
        if (VpnController.state.value !is VpnState.Error) VpnController.setState(VpnState.Stopped)
        if (vpnRequests.isCurrent(request)) finish(startId)
    }

    private suspend fun stopStats() {
        statsJob?.cancelAndJoin()
        statsJob = null
    }

    private fun stopCore() {
        statsJob?.cancel()
        statsJob = null
        VpnController.setAutoStatus(null)
        VpnController.setAutoRunning(false)
        lastAutoNow = ""
        runCatching { Lumcore.stop() }
        platform?.closeDefaultInterfaceMonitor()
        platform?.closeTun()
        platform = null
    }

    private fun finish(startId: Int) {
        if (stopSelfResult(startId)) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun onNetworkChanged() {
        if (VpnController.autoStatus.value == null) return
        scope.launch {
            delay(1500)
            VpnController.appLog("Auto: network changed, re-checking profiles")
            VpnController.recheckAuto()
            delay(4000)
            pollAuto()
        }
    }

    private val profileNames = HashMap<Int, String>()
    private var lastAutoNow = ""

    private val autoLock = Mutex()

    private suspend fun refreshNames() {
        runCatching {
            AppGraph.repos(this).profiles.observeAll().first().forEach { profileNames[it.id.toInt()] = it.name.ifEmpty { it.displayAddress } }
        }
    }

    private suspend fun pollAuto(): Unit = autoLock.withLock {
        val raw = runCatching { Lumcore.queryUrlTestGroups() }.getOrNull()
        if (raw == null || raw == "[]") { VpnController.setAutoStatus(null); return@withLock }
        var st = AutoStatusParser.parse(raw) { profileNames[it] }
        if (st != null && st.members.any { it.profileId != null && it.profileId !in profileNames }) {
            refreshNames()
            st = AutoStatusParser.parse(raw) { profileNames[it] }
        }
        if (st != null && st.nowTag.isNotEmpty() && st.nowTag != lastAutoNow) {
            val ms = if (st.nowDelayMs >= 0) " (${st.nowDelayMs} ms)" else ""
            VpnController.appLog(if (lastAutoNow.isEmpty()) "Auto: active profile ${st.nowName}$ms" else "Auto: switched to ${st.nowName}$ms")
            autoSwitchAlert(st, lastAutoNow)?.let { Notifications.notifyAutoSwitch(this, it) }
            lastAutoNow = st.nowTag
        }
        VpnController.setAutoStatus(st)
    }

    private fun autoSwitchAlert(st: AutoStatus, prevTag: String): String? {
        val main = st.members.firstOrNull { it.profileId != null && it.profileId.toLong() == statsProfileId } ?: return null
        return when {
            st.nowTag == main.tag -> if (prevTag.isEmpty()) null else getString(R.string.auto_alert_back, main.name)
            prevTag.isEmpty() || prevTag == main.tag -> getString(R.string.auto_alert_left, main.name, st.nowName)
            else -> getString(R.string.auto_alert_switched, st.nowName)
        }
    }

    private fun onUnderlying(n: Network?) {
        setUnderlyingNetworks(n?.let { arrayOf(it) })
    }

    private fun pollConnections() = synchronized(appTraffic) {
        val since = if (connectionsPolledAt == 0L) 0L else connectionsPolledAt - CONNECTIONS_SLACK_MS
        connectionsPolledAt = System.currentTimeMillis()
        val raw = runCatching { Lumcore.queryConnections(since) }.getOrNull() ?: return@synchronized
        ConnectionsParser.parse(raw)?.let { appTraffic.add(it) }
    }

    private suspend fun recordTraffic(): Unit = recordLock.withLock {
        if (VpnController.state.value !is VpnState.Started) return@withLock
        pollConnections()
        collectProfileTraffic()
        val apps = synchronized(appTraffic) { appTraffic.snapshotPending() }
        if (apps.isEmpty() && pendingProfiles.isEmpty()) return@withLock
        val repos = AppGraph.repos(this)
        try {
            withContext(NonCancellable) {
                val at = System.currentTimeMillis() / 1000
                repos.transaction {
                    for ((owner, bytes) in apps) {
                        repos.traffic.touchAppMeta(owner, "", at)
                        repos.traffic.addAppTraffic(owner, bytes.first, bytes.second, at)
                    }
                    for ((id, bytes) in pendingProfiles) {
                        repos.profiles.get(id)?.let { profile ->
                            val groupName = repos.groups.get(profile.groupId)?.name.orEmpty()
                            repos.traffic.touchConfigMeta(profile, groupName, at)
                        }
                        repos.traffic.addConfigTraffic(id, bytes.first, bytes.second, at)
                    }
                }
                synchronized(appTraffic) { appTraffic.acknowledge(apps) }
                pendingProfiles.clear()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LumVpnService", "Could not record traffic: ${e.javaClass.simpleName}")
            return@withLock
        }
        try {
            repos.traffic.maintain(repos.settings.get().trafficStatsRetentionDays)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LumVpnService", "Could not roll up traffic: ${e.javaClass.simpleName}")
        }
    }

    private fun collectProfileTraffic() {
        val id = statsProfileId
        if (id < 0) return
        val (up, down) = runCatching { Lumcore.totalUp() to Lumcore.totalDown() }.getOrNull() ?: return
        val deltaUp = (up - observedUp).coerceAtLeast(0)
        val deltaDown = (down - observedDown).coerceAtLeast(0)
        observedUp = up
        observedDown = down
        if (deltaUp == 0L && deltaDown == 0L) return
        val (pendingUp, pendingDown) = pendingProfiles[id] ?: (0L to 0L)
        pendingProfiles[id] = (pendingUp + deltaUp) to (pendingDown + deltaDown)
    }

    private fun startStats() {
        statsJob = scope.launch {
            var lastUp = Lumcore.totalUp()
            var lastDown = Lumcore.totalDown()
            val nm = getSystemService(NotificationManager::class.java)
            var lastRecord = System.currentTimeMillis()
            var tick = 0
            while (isActive) {
                delay(1000)
                if (tick % 3 == 0) pollAuto()
                if (tick % CONNECTIONS_POLL_TICKS == 0) pollConnections()
                tick++
                val up = Lumcore.totalUp()
                val down = Lumcore.totalDown()
                val t = TrafficStats(up, down, (up - lastUp).coerceAtLeast(0), (down - lastDown).coerceAtLeast(0))
                lastUp = up
                lastDown = down
                VpnController.setTraffic(t)
                if (System.currentTimeMillis() - lastRecord >= RECORD_INTERVAL_MS) {
                    lastRecord = System.currentTimeMillis()
                    recordTraffic()
                }
                val speeds = "↑ ${formatSpeed(t.upSpeed)}  ↓ ${formatSpeed(t.downSpeed)}"
                val text = VpnController.autoStatus.value?.nowName?.takeIf { it.isNotEmpty() }?.let { "$it  $speeds" } ?: speeds
                runCatching { nm.notify(Notifications.NOTIFICATION_ID, Notifications.build(this@LumVpnService, text)) }
            }
        }
    }

    override fun onRevoke() {
        VpnPrefs(this).wantRunning = false
        val request = vpnRequests.next()
        scope.launch { shutdown(request, latestStartId) }
    }

    override fun onDestroy() {
        statsJob?.cancel()
        runCatching { Lumcore.stop() }
        platform?.closeDefaultInterfaceMonitor()
        platform?.closeTun()
        val s = VpnController.state.value
        if (s !is VpnState.Error) VpnController.setState(VpnState.Stopped)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_REQUEST = "vpn_request"
        private const val RECORD_INTERVAL_MS = 60_000L

        private const val CONNECTIONS_POLL_TICKS = 5
        private const val CONNECTIONS_SLACK_MS = 2_000L
        const val ACTION_START = "com.lumvane.android.action.START"
        const val ACTION_STOP = "com.lumvane.android.action.STOP"
        const val ACTION_RECONNECT = "com.lumvane.android.action.RECONNECT"

        const val EXTRA_FRESH = "com.lumvane.android.extra.FRESH"
    }
}

internal fun hasUrlTestGroup(config: String): Boolean = runCatching {
    val obs = Json.parseToJsonElement(config).jsonObject["outbounds"] as? JsonArray ?: return false
    obs.any { ((it as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull == "urltest" }
}.getOrDefault(false)
