package com.galaxy.swipe3shizuku

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var toggleButton: Button

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { updateUi() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener { updateUi() }
    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult -> updateUi() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        statusText = findViewById(R.id.statusText)
        toggleButton = findViewById(R.id.toggleButton)
        toggleButton.setOnClickListener {
            if (GeteventService.isRunning) {
                stopService(Intent(this, GeteventService::class.java))
                updateUi()
            } else {
                startDetection()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        updateUi()
    }

    override fun onStop() {
        super.onStop()
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
    }

    private fun startDetection() {
        if (!Shizuku.pingBinder()) {
            toast(getString(R.string.status_shizuku_missing))
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(0)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        startForegroundService(Intent(this, GeteventService::class.java))
        updateUi()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(Intent(this, GeteventService::class.java))
            updateUi()
        }
    }

    private fun updateUi() {
        when {
            !Shizuku.pingBinder() -> {
                statusText.text = getString(R.string.status_shizuku_missing)
                toggleButton.text = getString(R.string.start)
            }
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> {
                statusText.text = getString(R.string.status_need_permission)
                toggleButton.text = getString(R.string.start)
            }
            GeteventService.isRunning -> {
                statusText.text = getString(R.string.status_running)
                toggleButton.text = getString(R.string.stop)
            }
            else -> {
                statusText.text = getString(R.string.status_ready)
                toggleButton.text = getString(R.string.start)
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
