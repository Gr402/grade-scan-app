package com.gradescan.local

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.gradescan.local.data.IncomingRosterStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Exported trampoline for Excel files opened from other apps.
 *
 * WeChat's chat file viewer ("用其他应用打开 / 更多打开方式") starts ACTION_VIEW with a content
 * URI; file managers and WeCom may also use ACTION_SEND. This activity declares those intent
 * filters in AndroidManifest.xml, copies the granted content URI into app-private cache, then
 * routes to PermissionActivity (first use / camera not yet allowed) or MainActivity. MainActivity
 * asks the user to confirm the roster import, so opening a file never switches tasks silently.
 */
class FileOpenActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Re-creating for a configuration change must not start a second copy/import.
        if (savedInstanceState != null) {
            finish()
            return
        }
        val uri = IncomingRosterStore.extractUri(intent)
        if (uri == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { IncomingRosterStore.cache(applicationContext, uri) }
            }
            result.onSuccess { incoming ->
                val next = Intent(
                    this@FileOpenActivity,
                    if (hasCameraPermission()) MainActivity::class.java else PermissionActivity::class.java,
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                next.putExtra(IncomingRosterStore.EXTRA_PATH, incoming.path)
                next.putExtra(IncomingRosterStore.EXTRA_NAME, incoming.displayName)
                startActivity(next)
                finish()
            }.onFailure { e ->
                Toast.makeText(
                    this@FileOpenActivity,
                    "无法读取该 Excel：${e.message ?: e.javaClass.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
                // Still open the app so the user can pick a roster from the in-app picker instead.
                val next = Intent(
                    this@FileOpenActivity,
                    if (hasCameraPermission()) MainActivity::class.java else PermissionActivity::class.java,
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(next)
                finish()
            }
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
}
