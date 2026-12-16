package com.me.datalock

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

data class Pack(
    val id: String,
    val name: String,
    val size: Long,
    val start: Long,
    val apps: List<String>,
    val valid: Long,
    val lockLeft: Long = 0L,
    val lockElapsed: Long = 0L,
    val lockWall: Long = 0L
)

object Store {
    private fun sp(c: Context) = c.getSharedPreferences("dl", Context.MODE_PRIVATE)

    fun load(c: Context): MutableList<Pack> {
        val out = mutableListOf<Pack>()
        try {
            val a = JSONArray(sp(c).getString("packs", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val ap = o.getJSONArray("apps")
                out.add(
                    Pack(
                        o.getString("id"), o.getString("name"),
                        o.getLong("size"), o.getLong("start"),
                        List(ap.length()) { ap.getString(it) },
                        o.optLong("valid", 0L),
                        o.optLong("lockLeft", 0L),
                        o.optLong("lockElapsed", 0L),
                        o.optLong("lockWall", 0L)
                    )
                )
            }
        } catch (e: Exception) {}
        return out
    }

    fun save(c: Context, l: List<Pack>) {
        val a = JSONArray()
        l.forEach { p ->
            a.put(
                JSONObject().put("id", p.id).put("name", p.name)
                    .put("size", p.size).put("start", p.start)
                    .put("apps", JSONArray(p.apps))
                    .put("valid", p.valid)
                    .put("lockLeft", p.lockLeft)
                    .put("lockElapsed", p.lockElapsed)
                    .put("lockWall", p.lockWall)
            )
        }
        sp(c).edit().putString("packs", a.toString()).apply()
    }

    // Lock time runs on the phone's own uptime clock, so changing the date does not help.
    fun tickLocks(c: Context): MutableList<Pack> {
        val l = load(c)
        val e = SystemClock.elapsedRealtime()
        val w = System.currentTimeMillis()
        var changed = false
        val out = l.map { p ->
            if (p.lockLeft <= 0L) p else {
                val d = if (e >= p.lockElapsed) e - p.lockElapsed
                        else maxOf(0L, w - p.lockWall)
                changed = true
                p.copy(lockLeft = maxOf(0L, p.lockLeft - d), lockElapsed = e, lockWall = w)
            }
        }
        if (changed) save(c, out)
        return out.toMutableList()
    }

    fun anyLocked(c: Context) = tickLocks(c).any { it.lockLeft > 0L }

    fun isOn(c: Context) = sp(c).getBoolean("on", false)
    fun setOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("on", v).apply()
}

object Usage {
    fun hasAccess(c: Context): Boolean {
        val ops = c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val m = ops.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(), c.packageName
        )
        return m == AppOpsManager.MODE_ALLOWED
    }

    fun used(c: Context, p: Pack): Long {
        val nsm = c.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val end = System.currentTimeMillis()
        var total = 0L
        for (pkg in p.apps) {
            try {
                val uid = c.packageManager.getApplicationInfo(pkg, 0).uid
                val st = nsm.queryDetailsForUid(
                    ConnectivityManager.TYPE_MOBILE, null, p.start, end, uid
                )
                val b = NetworkStats.Bucket()
                while (st.getNextBucket(b)) total += b.rxBytes + b.txBytes
                st.close()
            } catch (e: Exception) {}
        }
        return total
    }
}

object Policy {
    fun apps(c: Context): List<Pair<String, String>> {
        val pm = c.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != c.packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }

    fun expired(p: Pack) =
        p.valid > 0 && System.currentTimeMillis() >= p.start + p.valid

    // Uninstall is allowed only when every bundle's time has run out and no lock is left.
    fun uninstallAllowed(c: Context): Boolean {
        val l = Store.tickLocks(c)
        return l.all { expired(it) && it.lockLeft <= 0L }
    }

    // Works fully only when DataLock is Device Owner (set once from a computer).
    // As a plain Device Admin, Android cannot block uninstall, only make it harder.
    fun syncUninstall(c: Context) {
        try {
            val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager
            if (dpm.isDeviceOwnerApp(c.packageName)) {
                dpm.setUninstallBlocked(
                    android.content.ComponentName(c, AdminReceiver::class.java),
                    c.packageName, !uninstallAllowed(c)
                )
            }
        } catch (e: Exception) {}
    }

    fun finished(c: Context, p: Pack) = expired(p) || Usage.used(c, p) >= p.size

    // Apps that are never blocked. Facebook can be free on Airtel, and the phone
    // cannot tell free from paid, so we leave the Facebook apps alone.
    // Messenger (com.facebook.orca) is NOT in this list, so it stays blocked.
    val NEVER_BLOCK = setOf("com.facebook.katana", "com.facebook.lite")

    fun blocked(c: Context): List<String> {
        val allowed = HashSet<String>()
        for (p in Store.load(c)) if (!finished(c, p)) allowed.addAll(p.apps)
        return apps(c).map { it.first }.filter { it !in allowed && it !in NEVER_BLOCK }
    }
}
object Notif {
    fun build(c: Context): Notification {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("dl", "DataLock", NotificationManager.IMPORTANCE_LOW)
        )
        val pi = PendingIntent.getActivity(
            c, 0,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(c, "dl")
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("DataLock")
            .setContentText("Tap to open")
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    fun show(c: Context) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(1, build(c))
        } catch (e: Exception) {}
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Notif.show(c)
        Policy.syncUninstall(c)
        if (Store.isOn(c)) {
            try { c.startForegroundService(Intent(c, BlockerVpnService::class.java)) } catch (e: Exception) {}
        }
    }
}
