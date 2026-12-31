package com.hunter.screentranslator.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hunter.screentranslator.R
import com.hunter.screentranslator.databinding.ActivityAboutBinding
import com.hunter.screentranslator.util.AppUpdates
import com.hunter.screentranslator.util.EdgeToEdge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AboutActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val b = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(b.root)
        EdgeToEdge.install(this)
        b.topAppBar.setNavigationOnClickListener { finish() }
        val installed = requireNotNull(packageManager.getPackageInfo(packageName, 0).versionName)
        val preview = packageName.endsWith(".preview") || packageName.endsWith(".videopreview")
        b.versionLabel.text = getString(if (preview) R.string.update_preview
            else R.string.update_version, installed)
        b.btnReleases.setOnClickListener { open(AppUpdates.RELEASES) }
        b.btnCheckUpdate.setOnClickListener {
            lifecycleScope.launch {
                b.btnCheckUpdate.isEnabled = false
                b.updateStatus.setText(R.string.update_checking)
                try {
                    val release = withContext(Dispatchers.IO) { AppUpdates.check() }
                    if (AppUpdates.newer(release.tag, installed)) {
                        val title = getString(R.string.update_available, release.tag)
                        b.updateStatus.text = title
                        val dialog = MaterialAlertDialogBuilder(this@AboutActivity)
                            .setTitle(title)
                            .setMessage(release.notes.ifBlank { getString(R.string.update_details) })
                            .setNegativeButton(android.R.string.cancel, null)
                            .setNeutralButton(R.string.update_details) { _, _ -> open(release.page) }
                        if (release.hasApk) {
                            dialog.setPositiveButton(R.string.update_download) { _, _ -> open(release.apk) }
                        }
                        dialog.show()
                    } else {
                        b.updateStatus.text = getString(R.string.update_current, release.tag)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    b.updateStatus.setText(R.string.update_failed)
                } finally {
                    b.btnCheckUpdate.isEnabled = true
                }
            }
        }
        b.btnShowOnboarding.setOnClickListener {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }
    }

    private fun open(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.update_no_browser))
        }
    }
}
