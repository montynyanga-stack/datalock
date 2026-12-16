package com.me.datalock

import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.widget.*
import java.util.UUID

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); h.postDelayed(this, 5000L) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
        }
        Notif.show(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 80, 40, 40)
        }
        root.addView(TextView(this).apply { text = "DataLock"; textSize = 24f })
        status = TextView(this).apply { textSize = 15f; setPadding(0, 16, 0, 16) }
        root.addView(status)
        root.addView(btn("Add bundle") { addDialog() })
        root.addView(btn("Start blocker") {
            val p = VpnService.prepare(this)
            if (p != null) startActivityForResult(p, 1) else startBlocker()
        })
        root.addView(btn("Stop blocker") {
            if (Store.anyLocked(this)) {
                Toast.makeText(this, "A bundle is locked. Cannot stop.", Toast.LENGTH_LONG).show()
            } else {
                startService(Intent(this, BlockerVpnService::class.java).setAction("STOP"))
                h.postDelayed({ refresh() }, 500)
            }
        })
        root.addView(btn("Keep running in background") {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName"))
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        })
        root.addView(btn("Give usage access") {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        })
        root.addView(btn("Protect from uninstall") {
            val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminName())
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Makes DataLock harder to uninstall.")
            startActivity(i)
        })
        root.addView(btn("Hide app icon") { hideDialog() })
        root.addView(btn("Show app icon") { setIcon(true) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun adminName() = ComponentName(this, AdminReceiver::class.java)

    private fun btn(t: String, f: () -> Unit) =
        Button(this).apply { text = t; setOnClickListener { f() } }

    private fun setIcon(show: Boolean) {
        packageManager.setComponentEnabledSetting(
            ComponentName(this, "com.me.datalock.LauncherAlias"),
            if (show) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
        Toast.makeText(this, if (show) "Icon shown" else "Icon hidden", Toast.LENGTH_LONG).show()
    }

    private fun hideDialog() {
        AlertDialog.Builder(this).setTitle("Hide app icon?")
            .setMessage("Check first that you see the DataLock notification in your notification shade. " +
                "Tap it to open DataLock. Other way: Settings > Apps > DataLock > Open.")
            .setPositiveButton("Hide") { _, _ -> Notif.show(this); setIcon(false) }
            .setNegativeButton("Cancel", null).show()
    }

    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { super.onPause(); h.removeCallbacks(tick) }

    override fun onActivityResult(r: Int, c: Int, d: Intent?) {
        if (r == 1 && c == RESULT_OK) startBlocker()
    }

    private fun startBlocker() {
        startForegroundService(Intent(this, BlockerVpnService::class.java))
        h.postDelayed({ refresh() }, 500)
    }

    private fun gb(x: Long) = String.format("%.2f", x / 1e9)

    private fun span(ms: Long): String {
        val m = ms / 60000
        val d = m / 1440
        val hr = (m % 1440) / 60
        val mi = m % 60
        return if (d > 0) "${d}d ${hr}h" else "${hr}h ${mi}m"
    }

    private fun timeLeft(p: Pack): String {
        if (p.valid <= 0) return "no time limit"
        val ms = p.start + p.valid - System.currentTimeMillis()
        if (ms <= 0) return "time ended"
        return span(ms) + " left"
    }

    private fun refresh() {
        val access = Usage.hasAccess(this)
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = dpm.isAdminActive(adminName())
        val packs = Store.tickLocks(this)
        status.text = (if (Store.isOn(this)) "Blocker: ON" else "Blocker: OFF") +
            "\nUninstall protection: " + (if (admin) "ON" else "OFF") +
            (if (access) "" else "\nUsage access is missing. Tap 'Give usage access', then pick DataLock.")
        list.removeAllViews()
        for (p in packs) {
            val used = Usage.used(this, p)
            val done = Policy.expired(p) || used >= p.size
            val locked = p.lockLeft > 0L
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 24, 24, 24)
                setBackgroundColor(0xFFEEEEEE.toInt())
            }
            card.addView(TextView(this).apply { text = p.name; textSize = 18f })
            card.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = if (p.size > 0) minOf(1000L, used * 1000L / p.size).toInt() else 0
            })
            card.addView(TextView(this).apply {
                text = "${gb(used)} / ${gb(p.size)} GB  -  " +
                    (if (done) "FINISHED (blocked)" else "active") +
                    "\n${timeLeft(p)}  -  ${p.apps.size} apps" +
                    (if (locked) "\nLOCKED: ${span(p.lockLeft)} left" else "")
            })
            card.setOnLongClickListener {
                if (p.lockLeft > 0L) {
                    Toast.makeText(this, "Locked. Cannot delete.", Toast.LENGTH_LONG).show()
                } else {
                    AlertDialog.Builder(this).setTitle("Delete ${p.name}?")
                        .setPositiveButton("Delete") { _, _ ->
                            Store.save(this, Store.load(this).filter { it.id != p.id })
                            if (Store.isOn(this)) startBlocker() else refresh()
                        }
                        .setNegativeButton("Cancel", null).show()
                }
                true
            }
            val lp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 24 }
            list.addView(card, lp)
        }
    }

    private fun addDialog() {
        val taken = HashMap<String, String>()
        Store.load(this).forEach { p -> p.apps.forEach { taken[it] = p.name } }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 20)
        }
        val dec = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        val name = EditText(this).apply { hint = "Name (e.g. Social bundle)" }
        val size = EditText(this).apply { hint = "Size in GB (e.g. 4.8)"; inputType = dec }
        val hours = EditText(this).apply {
            hint = "Valid for hours (24 = 1 day, 168 = 7 days, 0 = none)"
            inputType = dec
        }
        val lock = EditText(this).apply {
            hint = "Lock minutes (0 = no lock, 10 = test, 10080 = 7 days)"
            inputType = dec
        }
        box.addView(name)
        box.addView(size)
        box.addView(hours)
        box.addView(lock)
        val checks = ArrayList<Pair<String, CheckBox>>()
        for ((pkg, label) in Policy.apps(this)) {
            val cb = CheckBox(this)
            if (taken.containsKey(pkg)) {
                cb.text = "$label  (in ${taken[pkg]})"
                cb.isEnabled = false
            } else {
                cb.text = label
            }
            box.addView(cb)
            checks.add(pkg to cb)
        }
        AlertDialog.Builder(this).setTitle("Add bundle")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                val g = size.text.toString().toDoubleOrNull()
                val hr = hours.text.toString().toDoubleOrNull() ?: 0.0
                val lk = lock.text.toString().toDoubleOrNull() ?: 0.0
                val picked = checks.filter { it.second.isChecked && it.second.isEnabled }.map { it.first }
                if (name.text.isBlank() || g == null || g <= 0 || hr < 0 || lk < 0 || picked.isEmpty()) {
                    Toast.makeText(this, "Need a name, a size and at least one app", Toast.LENGTH_LONG).show()
                } else {
                    val l = Store.load(this)
                    l.add(
                        Pack(
                            UUID.randomUUID().toString(), name.text.toString().trim(),
                            (g * 1e9).toLong(), System.currentTimeMillis(), picked,
                            (hr * 3600000.0).toLong(),
                            (lk * 60000.0).toLong(),
                            SystemClock.elapsedRealtime(),
                            System.currentTimeMillis()
                        )
                    )
                    Store.save(this, l)
                    if (Store.isOn(this)) startBlocker() else refresh()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }
}
