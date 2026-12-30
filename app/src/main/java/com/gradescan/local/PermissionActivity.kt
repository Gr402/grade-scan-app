package com.gradescan.local

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.gradescan.local.data.IncomingRosterStore
import com.gradescan.local.databinding.ActivityPermissionBinding

/**
 * First-launch camera-permission rationale screen (launcher entry).
 *
 * Normal use needs CAMERA for scanning; INTERNET is used only for the user-initiated GitHub
 * Release check or GitHub links. Excel import uses the system OpenDocument picker and ZIP export
 * uses CreateDocument, both through SAF per-URI grants, so no storage/file-management permission
 * is needed or requested. This screen explains that, opens the system runtime permission dialog,
 * and falls back to the app-details settings page (where the camera switch lives) when the system
 * dialog is unavailable/permanently denied. Returning from Settings with the permission granted
 * enters MainActivity automatically.
 */
class PermissionActivity : AppCompatActivity() {
    private lateinit var binding: ActivityPermissionBinding
    private val prefs get() = (application as GradeScanApp).container.prefs
    private var enteringMain = false

    private val requestCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            enterMain()
        } else {
            prefs.cameraPermissionRequested = true
            updateHint()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (hasCameraPermission()) {
            enterMain()
            return
        }
        binding = ActivityPermissionBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(dp(28), bars.top + dp(20), dp(28), bars.bottom + dp(20))
            WindowInsetsCompat.CONSUMED
        }
        binding.permissionPrimaryButton.setOnClickListener { onPrimaryClick() }
        binding.permissionSettingsButton.setOnClickListener { openAppSettings() }
        updateHint()
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized && hasCameraPermission()) enterMain()
    }

    private fun onPrimaryClick() {
        if (hasCameraPermission()) {
            enterMain()
            return
        }
        val canShowSystemDialog = !prefs.cameraPermissionRequested ||
            shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        if (canShowSystemDialog) {
            prefs.cameraPermissionRequested = true
            requestCamera.launch(Manifest.permission.CAMERA)
        } else {
            openAppSettings()
        }
    }

    private fun updateHint() {
        val mustUseSettings = prefs.cameraPermissionRequested &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        binding.permissionPrimaryButton.text =
            if (mustUseSettings) "前往系统设置开启相机权限" else "开启相机权限"
        binding.permissionHint.text = if (mustUseSettings) {
            "系统没有弹出授权窗口：请点上方按钮进入应用设置，在「权限 → 相机」中打开开关；返回本页后会自动进入扫描页。"
        } else {
            "点按上方按钮后，请在系统弹窗中选择“允许”；若未弹出，请进入应用设置，在「权限 → 相机」中打开开关，返回后会自动进入扫描页。"
        }
    }

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }.onFailure {
            // Fallback for unusual ROMs: open the system Settings list where the user can find the app.
            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun enterMain() {
        if (enteringMain || isFinishing) return
        enteringMain = true
        val next = Intent(this, MainActivity::class.java)
        // Preserve a roster opened from WeChat while the user grants camera permission.
        IncomingRosterStore.forwardPending(intent, next)
        startActivity(next)
        finish()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
