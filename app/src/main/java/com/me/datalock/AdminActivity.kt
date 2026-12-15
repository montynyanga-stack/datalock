package com.me.datalock

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.os.Bundle
import android.widget.*

class AdminActivity : Activity() {
    private lateinit var t: TextView
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        t = TextView(this).apply { textSize = 18f }
        box.addView(t)
        box.addView(Button(this).apply {
            text = "Release Device Owner (exit)"
            setOnClickListener {
                val d = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
                try { d.clearDeviceOwnerApp(packageName) } catch (e: Exception) {}
                show()
            }
        })
        setContentView(box)
    }
    override fun onResume() { super.onResume(); show() }
    private fun show() {
        val d = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        t.text = if (d.isDeviceOwnerApp(packageName)) "Device Owner: YES" else "Device Owner: NO"
    }
}
