package dev.wkim.dama

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.ProgressBar
import dev.wkim.dama.core.Links

class MainActivity : PanelActivity() {
    override val layout = R.layout.main
    private val urlField by lazy { findViewById<EditText>(R.id.url) }
    private val updateListener = { renderDot() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        findViewById<View>(R.id.paste).setOnClickListener { paste() }
        findViewById<View>(R.id.load).setOnClickListener { load(urlField.text.toString()) }
        urlField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) load(urlField.text.toString())
            action == EditorInfo.IME_ACTION_GO
        }
        findViewById<View>(R.id.options).setOnClickListener(::openOptions)
        findViewById<View>(R.id.cancel).setOnClickListener { startService(DownloadService.cancelIntent(this)) }
        findViewById<View>(R.id.open).setOnClickListener { openResult() }
        findViewById<View>(R.id.share).setOnClickListener { shareResult() }
    }

    override fun onStart() {
        super.onStart()
        Updates.listeners += updateListener
        renderDot()
        Updates.checkDaily(this)
    }

    override fun onStop() {
        Updates.listeners -= updateListener
        super.onStop()
    }

    private fun renderDot() {
        show(R.id.update_dot, Updates.waiting)
        findViewById<View>(R.id.options).contentDescription =
            getString(if (Updates.waiting) R.string.options_update else R.string.options)
    }

    private fun openOptions(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, if (Updates.waiting) R.string.settings_update else R.string.settings)
            menu.add(0, 2, 1, R.string.engine_menu)
            setOnMenuItemClickListener { item ->
                if (item.itemId == 1) startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                else askUpdate()
                true
            }
        }.show()
    }

    private fun paste() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        load(text.orEmpty())
    }

    private fun load(text: String) {
        val url = Links.find(text)
        if (url == null) {
            toast(getString(R.string.no_link))
            return
        }
        urlField.setText(url)
        urlField.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(urlField.windowToken, 0)
        Session.load(url)
    }

    private fun askUpdate() {
        AlertDialog.Builder(this)
            .setTitle(R.string.engine_title)
            .setMessage(getString(R.string.engine_message, Session.engine.version ?: getString(R.string.engine_bundled)))
            .setNegativeButton(R.string.close, null)
            .setPositiveButton(R.string.engine_update) { _, _ ->
                toast(getString(R.string.busy_engine))
                Session.updateEngine { failure ->
                    toast(if (failure == null) getString(R.string.engine_done, Session.engine.version) else describe(failure))
                }
            }
            .show()
    }

    private fun openResult() {
        val done = Session.download as? Download.Done ?: return
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(done.uri, done.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.no_player))
        }
    }

    private fun shareResult() {
        val done = Session.download as? Download.Done ?: return
        val send = Intent(Intent.ACTION_SEND).setType(done.mime).putExtra(Intent.EXTRA_STREAM, done.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }

    override fun render() {
        super.render()
        show(R.id.editor_card, Session.video != null)
        show(
            R.id.empty,
            Session.video == null && Session.busy == null && Session.failure == null && Session.download is Download.None,
        )
        renderDownload()
    }

    private fun renderDownload() {
        val state = Session.download
        show(R.id.progress_card, state !is Download.None)
        show(R.id.progress, state is Download.Running)
        show(R.id.cancel, state is Download.Running)
        show(R.id.done_buttons, state is Download.Done)
        when (state) {
            is Download.Running -> {
                val bar = findViewById<ProgressBar>(R.id.progress)
                bar.isIndeterminate = state.percent == null
                state.percent?.let { bar.progress = it }
                text(R.id.progress_title, "${state.job.fileName}.${state.job.kind.ext}")
                text(
                    R.id.progress_text,
                    listOfNotNull(
                        getString(state.stage),
                        state.percent?.let { "$it%" },
                        state.speed?.let { "${size(it)}/s" },
                    ).joinToString(" · "),
                )
            }
            is Download.Done -> {
                text(R.id.progress_title, state.fileName)
                text(R.id.progress_text, getString(R.string.done, state.folder, size(state.bytes)))
            }
            is Download.Failed -> {
                text(R.id.progress_title, getString(R.string.failed))
                text(R.id.progress_text, describe(state.failure))
            }
            Download.None -> Unit
        }
    }
}
