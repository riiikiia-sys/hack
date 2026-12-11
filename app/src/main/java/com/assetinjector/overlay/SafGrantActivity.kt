package com.assetinjector.overlay

import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class SafGrantActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INJECTION_MODE = "extra_injection_mode"
    }

    private var pendingMode: FileInjector.InjectionMode = FileInjector.InjectionMode.ACTIVATE

    private val openTreeLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode == RESULT_OK && uri != null) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                try {
                    contentResolver.takePersistableUriPermission(uri, flags)
                } catch (_: SecurityException) {
                }

                FileInjector.saveSafTreeUri(applicationContext, uri)

                // Immediately trigger the exact injection mode (Activate or Deactivate)
                val serviceIntent = Intent(this, FloatingOverlayService::class.java).apply {
                    action = FloatingOverlayService.ACTION_RUN_INJECT
                    putExtra(FloatingOverlayService.EXTRA_INJECTION_MODE, pendingMode.name)
                }
                ContextCompat.startForegroundService(this, serviceIntent)
            } else {
                Toast.makeText(
                    this,
                    getString(R.string.toast_saf_cancelled),
                    Toast.LENGTH_LONG
                ).show()
            }
            finishSilently()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val modeName = intent?.getStringExtra(EXTRA_INJECTION_MODE)
        pendingMode = modeName?.let {
            runCatching { FileInjector.InjectionMode.valueOf(it) }.getOrNull()
        } ?: FileInjector.InjectionMode.ACTIVATE

        Toast.makeText(this, getString(R.string.toast_saf_pick_folder), Toast.LENGTH_LONG).show()

        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, FileInjector.getInitialSafUri())
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
        }

        try {
            openTreeLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.toast_saf_cancelled), Toast.LENGTH_LONG).show()
            finishSilently()
        }
    }

    @Suppress("DEPRECATION")
    private fun finishSilently() {
        finish()
        overridePendingTransition(0, 0)
    }
}
