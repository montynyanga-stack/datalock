package com.me.datalock

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.*

class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        box.addView(TextView(this).apply {
            text = "DataLock step 1\nTest: blocks Chrome for 10 minutes, then stops by itself."
            textSize = 18f
        })
        box.addView(Button(this).apply {
            text = "Block test apps"
            setOnClickListener {
                val p = VpnService.prepare(this@MainActivity)
                if (p != null) startActivityForResult(p, 1) else startBlock()
            }
        })
        box.addView(Button(this).apply {
            text = "Stop now"
            setOnClickListener {
                startService(Intent(this@MainActivity, BlockerVpnService::class.java).setAction("STOP"))
            }
        })
        setContentView(box)
    }

    override fun onActivityResult(r: Int, c: Int, d: Intent?) {
        if (r == 1 && c == RESULT_OK) startBlock()
    }

    private fun startBlock() {
        startService(
            Intent(this, BlockerVpnService::class.java)
                .putStringArrayListExtra("blocked", arrayListOf("com.android.chrome"))
        )
    }
}
