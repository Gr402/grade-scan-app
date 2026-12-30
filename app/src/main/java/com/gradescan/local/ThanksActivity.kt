package com.gradescan.local

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.gradescan.local.databinding.ActivityThanksBinding
import com.gradescan.local.domain.update.GitHubReleaseChecker
import com.gradescan.local.ui.ScanViewModel

/** Donation acknowledgement page. It contains no payment link and collects no payment data. */
class ThanksActivity : AppCompatActivity() {
    private lateinit var binding: ActivityThanksBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityThanksBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        binding.thanksVersion.text = "GradeScan Local ${ScanViewModel.APP_VERSION}"
        binding.thanksBack.setOnClickListener { finish() }
        binding.thanksGithub.setOnClickListener { openGitHubHome() }
    }

    private fun openGitHubHome() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GitHubReleaseChecker.REPO_URL)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "未找到可打开链接的浏览器", Toast.LENGTH_LONG).show()
        }
    }
}
