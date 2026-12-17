package com.example.chesshelper

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

@Suppress("DEPRECATION")
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        root.addView(TextView(this).apply {
            text = "مساعد الشطرنج\n\n1) افتح لعبة الشطرنج\n2) اضغط «ابدأ» ووافق على التقاط الشاشة\n" +
                "3) اضبط الإطار على الرقعة ثم «معايرة» والرقعة في وضع البداية\n4) اضغط «تثبيت» وابدأ اللعب"
            textSize = 16f
        })
        root.addView(Button(this).apply {
            text = "ابدأ"
            setOnClickListener { start() }
        })
        setContentView(root)
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) {
            startActivityForResult(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")), 1
            )
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), 3)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when {
            requestCode == 1 -> if (Settings.canDrawOverlays(this)) start()
            requestCode == 3 && resultCode == RESULT_OK && data != null -> {
                startForegroundService(
                    Intent(this, CaptureService::class.java)
                        .putExtra("code", resultCode)
                        .putExtra("data", data)
                )
                moveTaskToBack(true)
            }
        }
    }
}
