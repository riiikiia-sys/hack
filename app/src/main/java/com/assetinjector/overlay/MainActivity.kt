package com.assetinjector.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_NAME = "injector_3sby_prefs"
        private const val KEY_ASKED_RUNTIME_PERMS = "asked_runtime_perms"
        private const val KEY_ASKED_ALL_FILES = "asked_all_files"
        private const val KEY_ASKED_BATTERY = "asked_battery_opt"
        private const val KEY_ASKED_MIUI_PERMS = "asked_miui_perms"
    }

    private val prefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val runtimePermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            prefs.edit().putBoolean(KEY_ASKED_RUNTIME_PERMS, true).apply()
            continuePermissionChain()
        }

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (Settings.canDrawOverlays(this)) {
                continuePermissionChain()
            } else {
                Toast.makeText(
                    this,
                    getString(R.string.toast_overlay_required),
                    Toast.LENGTH_LONG
                ).show()
                finishSilently()
            }
        }

    private val allFilesPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            prefs.edit().putBoolean(KEY_ASKED_ALL_FILES, true).apply()
            continuePermissionChain()
        }

    private val batteryPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            prefs.edit().putBoolean(KEY_ASKED_BATTERY, true).apply()
            continuePermissionChain()
        }

    private val miuiPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            prefs.edit().putBoolean(KEY_ASKED_MIUI_PERMS, true).apply()
            continuePermissionChain()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        continuePermissionChain()
    }

    @SuppressLint("BatteryLife")
    private fun continuePermissionChain() {
        // 1. Runtime Storage (Android 12 API 31/32) & Notification (API 33+) permissions
        if (!prefs.getBoolean(KEY_ASKED_RUNTIME_PERMS, false)) {
            val missing = getMissingRuntimePermissions()
            if (missing.isNotEmpty()) {
                runtimePermissionsLauncher.launch(missing.toTypedArray())
                return
            }
            prefs.edit().putBoolean(KEY_ASKED_RUNTIME_PERMS, true).apply()
        }

        // 2. Display over other apps (SYSTEM_ALERT_WINDOW) — mandatory
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, getString(R.string.toast_overlay_required), Toast.LENGTH_LONG).show()
            overlayPermissionLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }

        // 3. All Files Access (MANAGE_EXTERNAL_STORAGE) — prompted once if not granted
        if (!Environment.isExternalStorageManager() && !prefs.getBoolean(KEY_ASKED_ALL_FILES, false)) {
            prefs.edit().putBoolean(KEY_ASKED_ALL_FILES, true).apply()
            Toast.makeText(this, getString(R.string.toast_all_files_prompt), Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            try {
                allFilesPermissionLauncher.launch(intent)
                return
            } catch (_: Exception) {
                try {
                    allFilesPermissionLauncher.launch(
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    )
                    return
                } catch (_: Exception) {
                }
            }
        }

        // 4. Ignore Battery Optimizations — prevents MIUI 13 from killing the floating bubble
        val powerManager = getSystemService(PowerManager::class.java)
        val ignoringBattery = powerManager?.isIgnoringBatteryOptimizations(packageName) == true
        if (!ignoringBattery && !prefs.getBoolean(KEY_ASKED_BATTERY, false)) {
            prefs.edit().putBoolean(KEY_ASKED_BATTERY, true).apply()
            try {
                batteryPermissionLauncher.launch(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
                return
            } catch (_: Exception) {
            }
        }

        // 5. Xiaomi / POCO MIUI 13 one-time helper for Background Popups & Autostart
        if (isXiaomiOrPocoDevice() && !prefs.getBoolean(KEY_ASKED_MIUI_PERMS, false)) {
            prefs.edit().putBoolean(KEY_ASKED_MIUI_PERMS, true).apply()
            if (tryOpenMiuiPermissionsEditor()) {
                return
            }
        }

        // All required permissions handled -> launch floating bubble immediately
        launchFloatingBubbleAndClose()
    }

    private fun getMissingRuntimePermissions(): List<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                list.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        return list
    }

    private fun isXiaomiOrPocoDevice(): Boolean {
        return Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
            Build.BRAND.equals("POCO", ignoreCase = true) ||
            Build.BRAND.equals("Redmi", ignoreCase = true)
    }

    private fun tryOpenMiuiPermissionsEditor(): Boolean {
        val miuiIntent = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity"
            )
            putExtra("extra_pkgname", packageName)
        }
        return try {
            Toast.makeText(this, getString(R.string.toast_miui_popup_hint), Toast.LENGTH_LONG).show()
            miuiPermissionLauncher.launch(miuiIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun launchFloatingBubbleAndClose() {
        val serviceIntent = Intent(this, FloatingOverlayService::class.java).apply {
            action = FloatingOverlayService.ACTION_SHOW_BUBBLE
        }
        ContextCompat.startForegroundService(this, serviceIntent)
        finishSilently()
    }

    @Suppress("DEPRECATION")
    private fun finishSilently() {
        finish()
        overridePendingTransition(0, 0)
    }
}
