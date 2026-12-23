package com.dmamontov.tvoshome

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.ResultReceiver

/** Only hosts the Android consent dialog. Also works when the panel belongs to PowerService. */
class AudioAccessActivity : Activity() {

    protected override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state != null) return
        try {
            if (getIntent().getBooleanExtra("enable", false)) {
                startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQUEST)
            } else {
                val permissions = if (Build.VERSION.SDK_INT >= 31)
                    arrayOf<String>(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
                else
                    arrayOf<String>(Manifest.permission.ACCESS_FINE_LOCATION)
                requestPermissions(permissions, REQUEST)
            }
        } catch (unavailable: RuntimeException) {
            done()
        }
    }

    public override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == REQUEST) done()
    }

    protected override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == REQUEST) done()
    }

    private fun done() {
        val callback = getIntent().getParcelableExtra<ResultReceiver>("callback")
        if (callback != null) callback.send(0, null)
        finish()
    }

    companion object {
        private const val REQUEST: Int = 1
        fun canConnect(c: Context): Boolean {
            return (Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
        }

        fun canScan(c: Context): Boolean {
            return (
                c.checkSelfPermission(
                    if (Build.VERSION.SDK_INT >= 31)
                        Manifest.permission.BLUETOOTH_SCAN
                    else
                        Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                )
        }

        fun ask(c: Context, enable: Boolean, callback: ResultReceiver) {
            val intent = Intent(c, AudioAccessActivity::class.java)
                .putExtra("enable", enable).putExtra("callback", callback)
            if (!(c is Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            c.startActivity(intent)
        }
    }
}
