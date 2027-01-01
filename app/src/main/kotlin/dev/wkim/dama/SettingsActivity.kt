package dev.wkim.dama

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import dev.wkim.dama.Updates.Step

class SettingsActivity : Activity() {
    private val listener = { render() }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Language.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.settings)
        keepClearOfBars()
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.default_folder).setOnClickListener {
            Folders.choose(this, R.string.folder_default, Folders.default(this), ::setFolder)
        }
        findViewById<View>(R.id.save_mode).setOnClickListener { chooseSaveMode() }
        findViewById<View>(R.id.language).setOnClickListener { chooseLanguage() }
        findViewById<View>(R.id.update_button).setOnClickListener { update() }
        findViewById<CheckBox>(R.id.update_auto).apply {
            isChecked = Updates.auto(context)
            setOnCheckedChangeListener { _, on -> Updates.setAuto(context, on) }
        }
        findViewById<View>(R.id.source).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.source_url))))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, R.string.source_url, Toast.LENGTH_LONG).show()
            }
        }
        render()
    }

    override fun onStart() {
        super.onStart()
        Updates.listeners += listener
        Updates.recheckSaved(this)
        render()
    }

    override fun onStop() {
        Updates.listeners -= listener
        super.onStop()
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

    private fun chooseSaveMode() {
        val all = SaveMode.entries
        AlertDialog.Builder(this)
            .setTitle(R.string.save_mode)
            .setSingleChoiceItems(all.map { getString(it.label) }.toTypedArray(), all.indexOf(SaveMode.current(this))) { dialog, i ->
                dialog.dismiss()
                SaveMode.set(this, all[i])
                render()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun languageName(language: Language) = when (language) {
        Language.SYSTEM -> getString(R.string.language_system)
        Language.KOREAN -> "한국어"
        Language.ENGLISH -> "English"
    }

    private fun chooseLanguage() {
        val all = Language.entries
        AlertDialog.Builder(this)
            .setTitle(R.string.language)
            .setSingleChoiceItems(all.map(::languageName).toTypedArray(), all.indexOf(Language.current(this))) { dialog, i ->
                dialog.dismiss()
                Language.set(this, all[i])
                // 안드로이드 13부터는 시스템이 화면을 다시 만든다.
                if (Build.VERSION.SDK_INT < 33) recreate()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun update() {
        when (Updates.step) {
            Step.IDLE, Step.LATEST -> Updates.check(this)
            Step.AVAILABLE -> Updates.beginDownload(this)
            Step.DOWNLOADING -> startService(UpdateService.cancelIntent(this))
            Step.READY -> openDownloads()
            Step.CHECKING -> Unit
        }
    }

    private fun openDownloads() {
        try {
            startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_files_app, Toast.LENGTH_LONG).show()
        }
    }

    private fun render() {
        text(R.id.default_folder_name, Folders.label(this, Folders.default(this)))
        text(R.id.save_mode_name, getString(SaveMode.current(this).label))
        text(R.id.language_name, languageName(Language.current(this)))

        val version = Updates.version(this)
        val release = Updates.release
        val step = Updates.step
        text(
            R.id.update_status,
            when (step) {
                Step.IDLE -> getString(R.string.update_current, version)
                Step.CHECKING -> getString(R.string.update_checking)
                Step.LATEST -> getString(R.string.update_latest, version)
                Step.DOWNLOADING -> getString(R.string.update_progress, Updates.percent)
                Step.AVAILABLE -> getString(
                    R.string.update_available, version, release?.version,
                    Formatter.formatShortFileSize(this, release?.bytes ?: 0),
                )
                Step.READY -> getString(R.string.update_ready, release?.let(Updates::fileName))
            },
        )
        val notes = release?.notes(Language.isKorean(this)).orEmpty()
            .replace(Regex("(?m)^[-*] "), "• ").replace("**", "").replace("`", "")
        show(R.id.update_notes, notes.isNotEmpty())
        text(R.id.update_notes, notes)
        show(R.id.update_progress, step == Step.DOWNLOADING)
        findViewById<ProgressBar>(R.id.update_progress).progress = Updates.percent
        show(R.id.update_error, Updates.failure != null)
        Updates.failure?.let { text(R.id.update_error, listOfNotNull(getString(it.message), it.detail).joinToString("\n")) }
        findViewById<Button>(R.id.update_button).apply {
            isEnabled = step != Step.CHECKING
            setText(
                when (step) {
                    Step.IDLE, Step.LATEST, Step.CHECKING -> R.string.update_check
                    Step.AVAILABLE -> R.string.update_download
                    Step.DOWNLOADING -> R.string.cancel
                    Step.READY -> R.string.update_open
                }
            )
        }
    }

    private fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun text(id: Int, value: String) {
        val view = findViewById<TextView>(id)
        if (view.text.toString() != value) view.text = value
    }
}
