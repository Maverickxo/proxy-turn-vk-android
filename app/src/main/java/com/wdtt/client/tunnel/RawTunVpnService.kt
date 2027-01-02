package com.wdtt.client

import android.content.Intent
import android.content.pm.PackageManager
import android.net.IpPrefix
import android.net.VpnService
import java.net.InetAddress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import java.io.IOException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

internal data class TunInterfaceAddress(val address: String, val prefixLength: Int)

internal fun parseTunInterfaceAddress(value: String): TunInterfaceAddress {
    val trimmed = value.trim()
    require(trimmed.isNotEmpty()) { "VPN address is empty" }
    val address = trimmed.substringBefore('/').trim()
    require(address.isNotEmpty()) { "VPN address is empty" }
    val maxPrefix = if (address.contains(':')) 128 else 32
    val prefix = trimmed.substringAfter('/', "").trim()
        .takeIf { it.isNotEmpty() }
        ?.toIntOrNull()
        ?: maxPrefix
    require(prefix in 0..maxPrefix) { "Invalid VPN prefix: $prefix" }
    return TunInterfaceAddress(address, prefix)
}

/**
 * VpnService для raw-IP режима (без WireGuard): TUN устанавливается сам и
 * отдаётся напрямую в go_client через [TunFdBridge].
 */
class RawTunVpnService : VpnService() {
    @Volatile
    private var tunFd: ParcelFileDescriptor? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Управляет TunnelManager; сервис — просто держатель VpnService.
        return START_STICKY
    }

    override fun onRevoke() {
        Log.w(TAG, "Raw VPN revoked")
        TunnelManager.onRawTunRevoked()
        stopSelf()
    }

    override fun onDestroy() {
        val unexpectedlyLost = RawTunEngine.running
        closeTun()
        instance = null
        super.onDestroy()
        if (unexpectedlyLost) {
            Log.e(TAG, "Raw VPN service destroyed while tunnel was active")
            TunnelManager.onRawTunServiceLost()
        }
    }

    /** Поднимает TUN с параметрами из RAWCONF. */
    fun establish(ip: String, dnsCsv: String, mtu: Int, sharedCore: Boolean): ParcelFileDescriptor {
        diag("establish() start: ip=$ip mtu=$mtu dnsCsv=$dnsCsv")
        diag("Android: SDK=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} manufacturer=${Build.MANUFACTURER} model=${Build.MODEL}")

        val prepareResult = prepare(this)
        if (prepareResult != null) {
            diag("VpnService.prepare() returned non-null intent — VPN permission NOT granted: $prepareResult", isError = true)
            error("android: missing vpn permission")
        }
        diag("VpnService.prepare() OK — permission already granted")

        val store = SettingsStore(applicationContext)
        val (raw, russian) = runBlocking(Dispatchers.IO) {
            store.bypassRoutes.first() to store.russianSitesDirect.first()
        }
        val dns = dnsCsv.split(',').map(String::trim).filter(String::isNotBlank)
        val locked = lockdown() || FORCE_FULL_TUNNEL
        val plan = BypassRoutes.prepare(
            if (locked) "" else raw, applicationContext, !locked && russian,
            dns + ip.substringBefore('/'), dynamic = sharedCore,
        )
        val live = sharedCore && russian && !locked
        // Only the shared engine can both add and withdraw subnets without
        // replacing the platform VPN. Manual rules and seeds stay independent.
        val result = plan.platformRoutes(native = Build.VERSION.SDK_INT >= 33, live = live)
        if (plan.unresolved.isNotEmpty()) diag("Не удалось применить правил: ${plan.unresolved.size}", true)
        val pfd = install(parseTunInterfaceAddress(ip), mtu, dns, result)
        synchronized(this) {
            closeTun()
            tunFd = pfd
            // A live Builder.establish() can temporarily lose Android's default
            // VPN route. Freeze all platform routes and app filters at start.
            if (plan.suffixes.isNotEmpty() && !locked) {
                policy = JSONObject()
                    .put("MTU", mtu)
                    .put("Suffixes", JSONArray(plan.suffixes))
                    .put("Protected", JSONArray(plan.protected.map { it.toString().substringBefore('/') }))
            }
            protectedIps = plan.protected.map { it.toString().substringBefore('/') }
            staticCount = result.excludeCount
            routeState.value = RouteStatus(!locked && russian, staticCount, 0, result.truncated, locked)
            diag("VPN routes: ru=${!locked && russian} static=$staticCount live=$live truncated=${result.truncated} lockdown=$locked")
        }
        return pfd
    }

    private fun lockdown() = Build.VERSION.SDK_INT >= 29 && isLockdownEnabled

    private var policy: JSONObject? = null
    private var protectedIps: List<String> = emptyList()
    private var staticCount = 0
    private var updates: Job? = null
    private var channel: RouteUpdateChannel? = null

    @Synchronized
    internal fun policyFor(initial: ParcelFileDescriptor): TunPolicy? {
        check(initial === tunFd)
        val cfg = policy?.takeUnless { lockdown() } ?: return null
        val live = routeState.value?.russian == true
        if (live) cfg.put("Routes", JSONArray(RussianBypassRouteStore.snapshot(applicationContext, protectedIps)))
        return TunPolicy(cfg.toString().toByteArray(), live)
    }

    @Synchronized
    internal fun stopUpdates() {
        updates?.cancel()
        updates = null
        runCatching { channel?.close() }
        channel = null
    }

    @Synchronized
    internal fun onHandoff(fd: ParcelFileDescriptor, next: RouteUpdateChannel?) {
        if (fd !== tunFd || routeState.value?.russian != true || lockdown()) {
            runCatching { next?.close() }
            return
        }
        stopUpdates()
        channel = next
        routeState.value = routeState.value?.copy(learned = 0, appliedRemote = null, pendingUpdate = false)
        val protected = protectedIps
        updates = TunnelManager.scope.launch(Dispatchers.IO) {
            try {
                // A failed control channel must not disable GitHub checks or
                // restart a working VPN. Keep saving validated updates to disk.
                var writable = next != null
                if (next != null) {
                    try {
                        recordSnapshot(next, next.awaitReady())
                    } catch (_: IOException) {
                        writable = false
                    }
                }
                RussianBypassRouteStore.monitor(applicationContext) {
                    if (!isActive || lockdown()) return@monitor
                    if (next != null && writable) {
                        val routes = RussianBypassRouteStore.snapshot(applicationContext, protected)
                        try {
                            if (next.replace(routes)) {
                                recordSnapshot(next, routes.size)
                                return@monitor
                            }
                        } catch (_: IOException) {
                            writable = false
                        }
                    }
                    if (isActive) synchronized(this@RawTunVpnService) {
                        if (updates?.isActive == true && channel === next && fd === tunFd) {
                            routeState.value = routeState.value?.copy(pendingUpdate = true)
                            diag("RU: новый список сохранён до следующего подключения")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive) diag("RU: обновление маршрутов отложено до следующего подключения", true)
            } finally {
                runCatching { next?.close() }
            }
        }
    }

    @Synchronized
    private fun recordSnapshot(source: RouteUpdateChannel, count: Int) {
        if (source !== channel || count !in 0..RussianBypassRouteStore.MAXIMUM_ROUTES) return
        val status = routeState.value ?: return
        routeState.value = status.copy(count = staticCount + count, appliedRemote = count, pendingUpdate = false)
        diag("RU: применено сетей из списка Amnezia: $count")
    }

    @Synchronized
    internal fun learned(count: Int) {
        if (count !in 0..256 || policy == null) return
        val status = routeState.value ?: return
        routeState.value = status.copy(learned = count)
    }

    private fun install(ip: TunInterfaceAddress, mtu: Int, dns: List<String>, routes: BypassRoutes.BuildResult): ParcelFileDescriptor {
        val builder = Builder().setSession("Shadow Link").setMtu(mtu)
            .addAddress(ip.address, ip.prefixLength)
        dns.forEach { builder.addDnsServer(it) }
        applyAppFilters(builder)
        // Do not call allowBypass. A default VPN route plus explicit exclusions
        // avoids expanding thousands of RU prefixes into tens of thousands of routes.
        if (lockdown() || FORCE_FULL_TUNNEL) {
            builder.addRoute("0.0.0.0", 0)
        } else if (Build.VERSION.SDK_INT >= 33) {
            builder.addRoute("0.0.0.0", 0)
            for (route in routes.direct) {
                val address = InetAddress.getByAddress(ByteArray(4) { (route.network shr (24 - it * 8)).toByte() })
                builder.excludeRoute(IpPrefix(address, route.prefixLen))
            }
        } else {
            routes.allowedIps.split(", ").forEach {
                builder.addRoute(it.substringBefore('/'), it.substringAfter('/').toInt())
            }
        }
        return checkNotNull(builder.establish()) { "Не удалось создать VPN-интерфейс" }
    }

    private fun diag(message: String, isError: Boolean = false) {
        Log.i(TAG, message)
        runCatching { TunnelManager.addRawDiagLog(message, isError) }
    }

    private fun applyAppFilters(builder: Builder) {
        val store = SettingsStore(applicationContext)
        val (packages, isWhitelist) = runBlocking(Dispatchers.IO) {
            store.migrateLegacyWhitelistMode()
            store.migrateWhitelistToBypassOnlyMode()
            val saved = store.excludedApps.first()
            val white = store.isWhitelist.first()
            saved to white
        }
        val userSelected = if (lockdown() || FORCE_FULL_TUNNEL) emptySet()
            else packages.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
        val transport = setOf(
            packageName,
            "com.vkontakte.android",
            "com.vk.calls",
        )
        if (isWhitelist) {
            val installed = userSelected.filter { it !in transport && isInstalled(it) }
            diag("Whitelist mode: installed selected apps = $installed")
            if (installed.isEmpty()) {
                Log.w(TAG, "whitelist empty — excluding only transport packages")
                diag("Whitelist empty — excluding only transport packages (fail-open: full traffic will tunnel)", isError = true)
                for (pkg in transport) {
                    if (isInstalled(pkg)) {
                        val r = runCatching { builder.addDisallowedApplication(pkg) }
                        if (r.isFailure) diag("addDisallowedApplication($pkg) FAILED: ${r.exceptionOrNull()}", isError = true)
                    }
                }
            } else {
                for (pkg in installed) {
                    val r = runCatching { builder.addAllowedApplication(pkg) }
                    if (r.isFailure) diag("addAllowedApplication($pkg) FAILED: ${r.exceptionOrNull()}", isError = true)
                }
            }
        } else {
            for (pkg in transport + userSelected) {
                if (isInstalled(pkg)) {
                    val r = runCatching { builder.addDisallowedApplication(pkg) }
                    if (r.isFailure) diag("addDisallowedApplication($pkg) FAILED: ${r.exceptionOrNull()}", isError = true)
                }
            }
        }
    }

    private fun isInstalled(pkg: String): Boolean = try {
        packageManager.getApplicationInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    @Synchronized
    fun closeTun() {
        stopUpdates()
        policy = null
        protectedIps = emptyList()
        routeState.value = null
        runCatching { tunFd?.close() }
        tunFd = null
    }

    fun currentTunFd(): ParcelFileDescriptor? = tunFd

    data class RouteStatus(
        val russian: Boolean,
        val count: Int,
        val learned: Int,
        val truncated: Boolean,
        val lockdown: Boolean,
        val appliedRemote: Int? = null,
        val pendingUpdate: Boolean = false,
    )

    companion object {
        private val routeState = MutableStateFlow<RouteStatus?>(null)
        val routes = routeState.asStateFlow()
        private const val TAG = "RawTunVpnService"

        @Volatile
        var instance: RawTunVpnService? = null
            private set
    }
}
