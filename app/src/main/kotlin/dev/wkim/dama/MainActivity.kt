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
        findViewById<View>(R.id.action_main).setOnClickListener { mainAction() }
        findViewById<View>(R.id.action_left).setOnClickListener { leftAction() }
        findViewById<View>(R.id.action_right).setOnClickListener { rightAction() }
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
        val link = Links.parse(text)
        if (link == null) {
            toast(getString(R.string.no_link))
            return
        }
        urlField.setText(link.videoUrl ?: link.listUrl)
        urlField.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(urlField.windowToken, 0)
        Session.load(link)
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

    // ---- 대기열 카드의 버튼. 상태마다 하는 일이 다르다.

    private fun mainAction() {
        val view = Downloads.queue.view()
        when {
            view.idle -> Downloads.retryFailed(this)
            view.total > 1 && Downloads.resting == null -> AlertDialog.Builder(this)
                .setItems(arrayOf(getString(R.string.cancel_one), getString(R.string.cancel_all))) { _, i ->
                    startService(DownloadService.cancelIntent(this, all = i == 1))
                }
                .show()
            else -> startService(DownloadService.cancelIntent(this, all = true))
        }
    }

    private fun leftAction() {
        if (Downloads.queue.view().stopped != null) {
            Downloads.resume(this)
            return
        }
        val done = Downloads.queue.view().last ?: return
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(done.uri, done.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.no_player))
        }
    }

    private fun rightAction() {
        if (Downloads.queue.view().stopped != null) {
            Downloads.discard(this)
            return
        }
        val done = Downloads.queue.view().last ?: return
        val send = Intent(Intent.ACTION_SEND).setType(done.mime).putExtra(Intent.EXTRA_STREAM, done.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }

    override fun render() {
        super.render()
        show(R.id.editor_card, Session.video != null || Session.playlist != null)
        renderQueue()
    }

    private fun renderQueue() {
        val view = Downloads.queue.view()
        val stopped = view.stopped
        val working = !view.idle && stopped == null
        show(R.id.empty, Session.empty && view.total == 0)
        show(R.id.progress_card, view.total > 0)
        show(R.id.progress, working)
        val single = view.idle && view.total == 1 && view.last != null
        show(R.id.action_main, working || (view.idle && view.failed.isNotEmpty()))
        show(R.id.action_pair, stopped != null || single)
        text(R.id.action_main, getString(if (working) R.string.cancel else R.string.retry_failed))
        text(R.id.action_left, getString(if (stopped != null) R.string.resume else R.string.open))
        text(R.id.action_right, getString(if (stopped != null) R.string.discard else R.string.share))
        when {
            stopped != null -> {
                text(R.id.progress_title, getString(R.string.queue_stopped, view.waiting.size))
                text(R.id.progress_text, describe(stopped))
            }
            working -> {
                val percent = Downloads.percent
                findViewById<ProgressBar>(R.id.progress).apply {
                    isIndeterminate = percent == null
                    percent?.let { progress = it }
                }
                val name = (view.current ?: view.waiting.first()).name
                text(R.id.progress_title, if (view.total > 1) "${view.position}/${view.total} · $name" else name)
                text(
                    R.id.progress_text,
                    Downloads.resting?.let { getString(R.string.resting, it) } ?: listOfNotNull(
                        getString(Downloads.stage), percent?.let { "$it%" }, Downloads.speed?.let { "${size(it)}/s" },
                    ).joinToString(" · "),
                )
            }
            view.total == 1 && view.last != null -> {
                text(R.id.progress_title, view.last.fileName)
                text(R.id.progress_text, getString(R.string.done, view.last.place, size(view.last.bytes)))
            }
            view.total == 1 -> {
                text(R.id.progress_title, getString(R.string.failed))
                text(R.id.progress_text, describe(view.failed[0].second))
            }
            view.total > 1 -> {
                text(R.id.progress_title, getString(R.string.queue_done, view.saved, view.failed.size))
                val place = view.last?.let { getString(R.string.done_notice, it.place) }
                val failed = view.failed.take(5).map { (job, why) -> "• ${job.name}: ${getString(why.message)}" }
                val more = (view.failed.size - 5).takeIf { it > 0 }?.let { getString(R.string.and_more, it) }
                text(R.id.progress_text, (listOfNotNull(place) + failed + listOfNotNull(more)).joinToString("\n"))
            }
        }
    }
}
