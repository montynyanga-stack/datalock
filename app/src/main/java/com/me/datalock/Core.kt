package com.me.datalock

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import org.json.JSONArray
import org.json.JSONObject

data class Pack(
    val id: String,
    val name: String,
    val size: Long,
    val start: Long,
    val apps: List<String>,
    val valid: Long // validity in milliseconds, 0 = no time limit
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
                        o.optLong("valid", 0L)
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
            )
        }
        sp(c).edit().putString("packs", a.toString()).apply()
    }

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

    fun finished(c: Context, p: Pack) = expired(p) || Usage.used(c, p) >= p.size

    // packages that must have NO internet
    fun blocked(c: Context): List<String> {
        val allowed = HashSet<String>()
        for (p in Store.load(c)) if (!finished(c, p)) allowed.addAll(p.apps)
        return apps(c).map { it.first }.filter { it !in allowed }
    }
}
