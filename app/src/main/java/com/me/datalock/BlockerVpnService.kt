package com.me.datalock

import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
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

    private val tick = object : Runnable {
        override fun run() {
            Store.tickLocks(this@BlockerVpnService)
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
        Notif.show(this)
        watchNetworks()
        h.removeCallbacks(tick)
        h.post(tick)
        return START_STICKY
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
        val blocked = if (mobileInUse) Policy.blocked(this).sorted() else emptyList()
        // Nothing to block (Wi-Fi, mobile data off, or every app is in a bundle):
        // keep the tunnel open for DataLock itself only. Other apps are not touched,
        // and the service stays alive so it can wake up when mobile data comes on.
        val wanted = if (blocked.isEmpty()) listOf(packageName) else blocked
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
