package com.me.datalock

import android.content.Intent
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.FileInputStream

class BlockerVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var current: List<String> = emptyList()
    private val h = Handler(Looper.getMainLooper())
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
        h.removeCallbacks(tick)
        h.post(tick)
        return START_STICKY
    }

    private fun applyRules() {
        val blocked = Policy.blocked(this).sorted()
        if (blocked == current && (tun != null || blocked.isEmpty())) return
        if (blocked.isEmpty()) {
            try { tun?.close() } catch (e: Exception) {}
            tun = null
            current = blocked
            return
        }
        val b = Builder().setSession("DataLock")
            .addAddress("10.0.0.2", 32).addRoute("0.0.0.0", 0)
            .addAddress("fd00::2", 128).addRoute("::", 0)
        var n = 0
        blocked.forEach {
            try { b.addAllowedApplication(it); n++ } catch (e: Exception) {}
        }
        if (n == 0) return
        val fd = b.establish() ?: return
        try { tun?.close() } catch (e: Exception) {}
        tun = fd
        current = blocked
        Thread {
            val s = FileInputStream(fd.fileDescriptor)
            val buf = ByteArray(32767)
            try { while (s.read(buf) >= 0) { /* drop packet */ } } catch (e: Exception) {}
        }.start()
    }

    private fun stopVpn() {
        Store.setOn(this, false)
        h.removeCallbacks(tick)
        try { tun?.close() } catch (e: Exception) {}
        tun = null
        current = emptyList()
        stopSelf()
    }

    override fun onRevoke() { stopVpn() }
}
