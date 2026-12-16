package com.me.datalock

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.FileInputStream

class BlockerVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var current: List<String> = emptyList()
    private val h = Handler(Looper.getMainLooper())

    // Networks we can see right now. Only touched on the main thread.
    private val cellNets = HashSet<Network>()   // mobile data networks with internet
    private val wifiNets = HashSet<Network>()   // Wi-Fi networks that really have internet
    private var cellCb: ConnectivityManager.NetworkCallback? = null
    private var wifiCb: ConnectivityManager.NetworkCallback? = null

    // Facebook in front of the screen right now? Then the blocker steps aside.
    private var fgPkg: String? = null
    private var lastEvt = 0L
    private var fbFront = false

    private val fgTick = object : Runnable {
        override fun run() {
            val now = fbOnTop()
            if (now != fbFront) { fbFront = now; applyRules() }
            h.postDelayed(this, 1000L)
        }
    }

    private fun fbOnTop(): Boolean {
        try {
            val um = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val start = if (lastEvt == 0L) end - 3600000L else lastEvt
            val ev = um.queryEvents(start, end)
            val e = UsageEvents.Event()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                lastEvt = maxOf(lastEvt, e.timeStamp + 1)
                if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) fgPkg = e.packageName
                else if (e.eventType == UsageEvents.Event.ACTIVITY_PAUSED && e.packageName == fgPkg) fgPkg = null
            }
        } catch (ex: Exception) {}
        return fgPkg in Policy.NEVER_BLOCK
    }

    private val tick = object : Runnable {
        override fun run() {
            Store.tickLocks(this@BlockerVpnService)
            Policy.syncUninstall(this@BlockerVpnService)
            applyRules()
            h.postDelayed(this, 30000L)
        }
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == "STOP") {
            // A locked bundle cannot be stopped.
            if (Store.anyLocked(this)) return START_STICKY
            stopVpn()
            return START_NOT_STICKY
        }
        Store.setOn(this, true)
        goForeground()
        watchNetworks()
        h.removeCallbacks(tick)
        h.post(tick)
        h.removeCallbacks(fgTick)
        h.post(fgTick)
        return START_STICKY
    }

    // Runs as a foreground service so Android does not kill it in the background.
    private fun goForeground() {
        try {
            val n = Notif.build(this)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(1, n)
            }
        } catch (e: Exception) {
            Notif.show(this)
        }
    }

    // Wakes the blocker up by itself when mobile data comes on, and calms it down on Wi-Fi.
    private fun watchNetworks() {
        if (cellCb != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        cellCb = netCallback(cellNets)
        wifiCb = netCallback(wifiNets)
        try {
            cm.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                cellCb!!
            )
            cm.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .build(),
                wifiCb!!
            )
        } catch (e: Exception) {}
    }

    private fun unwatchNetworks() {
        val cm = getSystemService(ConnectivityManager::class.java)
        try { cellCb?.let { cm?.unregisterNetworkCallback(it) } } catch (e: Exception) {}
        try { wifiCb?.let { cm?.unregisterNetworkCallback(it) } } catch (e: Exception) {}
        cellCb = null
        wifiCb = null
        cellNets.clear()
        wifiNets.clear()
    }

    private fun netCallback(set: HashSet<Network>) = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { h.post { set.add(network); applyRules() } }
        override fun onLost(network: Network) { h.post { set.remove(network); applyRules() } }
    }

    private fun applyRules() {
        // Mobile data is "in use" when it is up and there is no working Wi-Fi.
        val mobileInUse = cellNets.isNotEmpty() && wifiNets.isEmpty()
        val blocked = if (mobileInUse && !fbFront) Policy.blocked(this).sorted() else emptyList()
        // Wi-Fi or mobile data off: close the tunnel completely, so the VPN key disappears.
        // The service stays alive in the background (foreground notification) and
        // opens the tunnel again the moment mobile data comes on.
        if (blocked.isEmpty()) {
            try { tun?.close() } catch (e: Exception) {}
            tun = null
            current = emptyList()
            return
        }
        val wanted = blocked
        if (wanted == current && tun != null) return
        val b = Builder().setSession("DataLock")
            .addAddress("10.0.0.2", 32).addRoute("0.0.0.0", 0)
            .addAddress("fd00::2", 128).addRoute("::", 0)
        var n = 0
        wanted.forEach {
            try { b.addAllowedApplication(it); n++ } catch (e: Exception) {}
        }
        if (n == 0) return
        val fd = b.establish() ?: return
        try { tun?.close() } catch (e: Exception) {}
        tun = fd
        current = wanted
        Thread {
            val s = FileInputStream(fd.fileDescriptor)
            val buf = ByteArray(32767)
            try { while (s.read(buf) >= 0) { /* drop packet */ } } catch (e: Exception) {}
        }.start()
    }

    private fun stopVpn() {
        Store.setOn(this, false)
        h.removeCallbacks(tick)
        h.removeCallbacks(fgTick)
        unwatchNetworks()
        try { tun?.close() } catch (e: Exception) {}
        tun = null
        current = emptyList()
        stopSelf()
    }

    override fun onDestroy() {
        unwatchNetworks()
        super.onDestroy()
    }

    override fun onRevoke() { stopVpn() }
}
