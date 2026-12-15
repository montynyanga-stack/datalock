package com.me.datalock

import android.content.Intent
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.FileInputStream

class BlockerVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private val h = Handler(Looper.getMainLooper())
    private val autoStop = Runnable { stopVpn() }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == "STOP") { stopVpn(); return START_NOT_STICKY }
        val blocked = i?.getStringArrayListExtra("blocked") ?: arrayListOf()
        try { tun?.close() } catch (e: Exception) {}
        tun = null
        val b = Builder().setSession("DataLock")
            .addAddress("10.0.0.2", 32).addRoute("0.0.0.0", 0)
            .addAddress("fd00::2", 128).addRoute("::", 0)
        var n = 0
        blocked.forEach {
            try { b.addAllowedApplication(it); n++ } catch (e: Exception) {}
        }
        // Safety: with zero apps added, Android would block ALL apps.
        if (n == 0) { stopVpn(); return START_NOT_STICKY }
        val fd = b.establish()
        if (fd == null) { stopVpn(); return START_NOT_STICKY }
        tun = fd
        h.removeCallbacks(autoStop)
        h.postDelayed(autoStop, 10 * 60 * 1000L) // 10 minute test stop
        Thread {
            val s = FileInputStream(fd.fileDescriptor)
            val buf = ByteArray(32767)
            try { while (s.read(buf) >= 0) { /* drop packet */ } } catch (e: Exception) {}
        }.start()
        return START_NOT_STICKY
    }

    private fun stopVpn() {
        h.removeCallbacks(autoStop)
        try { tun?.close() } catch (e: Exception) {}
        tun = null
        stopSelf()
    }

    override fun onRevoke() { stopVpn() }
}
