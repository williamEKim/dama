package dev.wkim.dama

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.settings)
        keepClearOfBars()
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.default_folder).setOnClickListener {
            Folders.choose(this, R.string.folder_default, Folders.default(this), ::setFolder)
        }
        findViewById<View>(R.id.source).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.source_url))))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, R.string.source_url, Toast.LENGTH_LONG).show()
            }
        }
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        findViewById<TextView>(R.id.version).text = getString(R.string.version, version)
        render()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != Folders.PICK || resultCode != RESULT_OK) return
        val folder = Folders.picked(this, data)
        if (folder == null) Toast.makeText(this, R.string.error_folder, Toast.LENGTH_LONG).show() else setFolder(folder)
    }

    private fun setFolder(folder: Folder) {
        Folders.setDefault(this, folder)
        render()
    }

    private fun render() {
        findViewById<TextView>(R.id.default_folder_name).text = Folders.label(this, Folders.default(this))
    }
}
