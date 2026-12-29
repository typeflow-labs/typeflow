// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Lightweight transparent helper activity so the user can grant screenshot/photo access
 * (`READ_MEDIA_IMAGES` / `READ_MEDIA_VISUAL_USER_SELECTED`) with 1 tap right from the Clipboard panel.
 */
class ClipboardPermissionActivity : Activity() {

    private var hadPartialBeforeRequest = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (hasFullMediaImagesPermission(this)) {
            finish()
            return
        }
        hadPartialBeforeRequest = hasPartialOnlyMediaPermission(this)
        val perms = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES
            )
            else -> arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE
            )
        }
        ActivityCompat.requestPermissions(this, perms, REQ_CODE_MEDIA)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!hasFullMediaImagesPermission(this) && hadPartialBeforeRequest) {
            runCatching {
                android.widget.Toast.makeText(
                    applicationContext,
                    "Выберите «Разрешить всегда» в разделе «Фото и видео» для автозахвата скриншотов",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                val settingsIntent = Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null)
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(settingsIntent)
            }
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val REQ_CODE_MEDIA = 4317

        @JvmStatic
        fun hasFullMediaImagesPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
        }

        @JvmStatic
        fun hasPartialOnlyMediaPermission(context: Context): Boolean {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        }

        @JvmStatic
        fun hasMediaImagesPermission(context: Context): Boolean {
            return hasFullMediaImagesPermission(context) || hasPartialOnlyMediaPermission(context)
        }

        @JvmStatic
        fun launch(context: Context) {
            runCatching {
                val intent = Intent(context, ClipboardPermissionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                context.startActivity(intent)
            }
        }
    }
}
