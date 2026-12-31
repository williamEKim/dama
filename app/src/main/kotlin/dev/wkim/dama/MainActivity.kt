package dev.wkim.dama

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import dev.wkim.dama.core.Choice
import dev.wkim.dama.core.FileNames
import dev.wkim.dama.core.Kind
import dev.wkim.dama.core.Links
import dev.wkim.dama.core.Video

class MainActivity : Activity() {
    private val urlField by lazy { findViewById<EditText>(R.id.url) }
    private val nameField by lazy { findViewById<EditText>(R.id.name) }
    private val artistField by lazy { findViewById<EditText>(R.id.artist) }
    private val choiceList by lazy { findViewById<LinearLayout>(R.id.choices) }

    /** 입력칸을 채운 영상. 같은 영상이면 고친 내용을 건드리지 않는다. */
    private var filled: Video? = null
    private var listed: List<Choice>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.main)
        keepClearOfBars()

        findViewById<View>(R.id.paste).setOnClickListener { paste() }
        findViewById<View>(R.id.load).setOnClickListener { load(urlField.text.toString()) }
        urlField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) load(urlField.text.toString())
            action == EditorInfo.IME_ACTION_GO
        }
        findViewById<View>(R.id.engine).setOnClickListener { askUpdate() }
        findViewById<View>(R.id.mp3).setOnClickListener { Session.pick(Kind.MP3) }
        findViewById<View>(R.id.mp4).setOnClickListener { Session.pick(Kind.MP4) }
        findViewById<CheckBox>(R.id.with_cover).setOnCheckedChangeListener { _, on ->
            if (Session.withCover != on) {
                Session.withCover = on
                render()
            }
        }
        findViewById<View>(R.id.download).setOnClickListener { download() }
        findViewById<View>(R.id.cancel).setOnClickListener { startService(DownloadService.cancelIntent(this)) }
        findViewById<View>(R.id.open).setOnClickListener { openResult() }
        findViewById<View>(R.id.share).setOnClickListener { shareResult() }

        render()
        if (savedInstanceState == null) receive(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onStart() {
        super.onStart()
        Session.onChange = ::render
        render()
    }

    override fun onStop() {
        Session.onChange = null
        super.onStop()
    }

    private fun receive(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT)?.let(::load)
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

    private fun download() {
        val video = Session.video ?: return
        val choice = Session.choice() ?: return
        if (Session.download is Download.Running) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // 거절해도 다운로드는 된다. 알림만 안 보인다.
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val title = nameField.text.toString().trim().ifEmpty { video.title }
        Session.begin(
            this,
            Job(
                video, Session.kind, choice, FileNames.safe(title), title,
                artistField.text.toString().trim(),
                Session.cover?.url?.takeIf { Session.withCover },
            ),
        )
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

    // ---- 화면 그리기

    private fun render() {
        val busy = Session.busy
        show(R.id.busy, busy != null)
        busy?.let { text(R.id.busy_text, getString(it)) }
        val failure = Session.failure
        show(R.id.error, failure != null)
        failure?.let { text(R.id.error, describe(it)) }

        val video = Session.video
        show(R.id.editor, video != null)
        show(R.id.empty, video == null && busy == null && failure == null && Session.download is Download.None)
        if (video != null) renderEditor(video)
        renderDownload()
    }

    private fun renderEditor(video: Video) {
        if (filled !== video) {
            filled = video
            listed = null
            nameField.setText(video.title)
            artistField.setText(video.artist)
        }
        val cover = Session.cover
        findViewById<ImageView>(R.id.cover).setImageBitmap(cover?.bitmap)
        show(R.id.duration, video.seconds > 0)
        text(R.id.duration, DateUtils.formatElapsedTime(video.seconds))
        text(R.id.original, video.title)
        text(R.id.channel, video.channel)
        val check = findViewById<CheckBox>(R.id.with_cover)
        check.isEnabled = cover != null
        check.isChecked = Session.withCover
        text(
            R.id.with_cover,
            if (cover == null) getString(R.string.cover_none)
            else getString(R.string.cover_size, cover.width, cover.height, size(cover.bytes)),
        )

        val kind = Session.kind
        select(R.id.mp3, kind == Kind.MP3, video.audio.isNotEmpty())
        select(R.id.mp4, kind == Kind.MP4, video.video.isNotEmpty())
        text(R.id.extension, ".${kind.ext}")

        val note = video.sourceKbps.takeIf { kind == Kind.MP3 }
        show(R.id.quality_note, note != null)
        note?.let { text(R.id.quality_note, getString(R.string.source_quality, it)) }
        renderChoices(video.choices(kind))
    }

    private fun renderChoices(list: List<Choice>) {
        if (listed !== list) {
            listed = list
            choiceList.removeAllViews()
            for (choice in list) {
                val row = layoutInflater.inflate(R.layout.choice, choiceList, false)
                row.setOnClickListener { Session.pick(choice) }
                row.findViewById<TextView>(R.id.choice_label).text = choice.label
                row.findViewById<TextView>(R.id.choice_detail).text = choice.detail
                choiceList.addView(row)
            }
        }
        val chosen = Session.choice()
        list.forEachIndexed { i, choice ->
            val row = choiceList.getChildAt(i)
            row.isSelected = choice == chosen
            row.findViewById<TextView>(R.id.choice_size).text = expected(choice)
        }
        val button = findViewById<Button>(R.id.download)
        val running = Session.download is Download.Running
        button.isEnabled = chosen != null && !running
        button.text = when {
            running -> getString(R.string.download_wait)
            chosen?.resultBytes == null -> getString(R.string.download)
            else -> getString(R.string.download_size, expected(chosen))
        }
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
                text(R.id.progress_text, getString(R.string.done, size(state.bytes)))
            }
            is Download.Failed -> {
                text(R.id.progress_title, getString(R.string.failed))
                text(R.id.progress_text, describe(state.failure))
            }
            Download.None -> Unit
        }
    }

    /** 고른 표지 크기까지 더한 예상 파일 크기. */
    private fun expected(choice: Choice): String {
        val bytes = choice.resultBytes ?: return getString(R.string.size_unknown)
        val cover = Session.cover?.bytes?.takeIf { Session.withCover } ?: 0
        return getString(R.string.size_about, size(bytes + cover))
    }

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)

    private fun describe(failure: Failure) =
        listOfNotNull(getString(failure.message), failure.detail).joinToString("\n\n")

    private fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun text(id: Int, value: String) {
        val view = findViewById<TextView>(id)
        if (view.text.toString() != value) view.text = value
    }

    private fun select(id: Int, selected: Boolean, enabled: Boolean) {
        val view = findViewById<View>(id)
        view.isSelected = selected
        view.isEnabled = enabled
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    /** 안드로이드 15부터는 화면이 상태 표시줄 뒤까지 그려진다. */
    private fun keepClearOfBars() {
        if (Build.VERSION.SDK_INT < 30) return
        findViewById<View>(R.id.root).setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
    }
}
