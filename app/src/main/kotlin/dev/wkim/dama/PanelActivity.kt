package dev.wkim.dama

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.WindowInsets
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
import dev.wkim.dama.core.Job
import dev.wkim.dama.core.Kind
import dev.wkim.dama.core.Link
import dev.wkim.dama.core.Playlist
import dev.wkim.dama.core.Steps.Step
import dev.wkim.dama.core.Video

/** 앱 화면과 공유 팝업이 함께 쓰는 다운로드 옵션 패널(status.xml, editor.xml). */
abstract class PanelActivity : Activity() {
    private val nameField by lazy { findViewById<EditText>(R.id.name) }
    private val artistField by lazy { findViewById<EditText>(R.id.artist) }
    private val choiceList by lazy { findViewById<LinearLayout>(R.id.choices) }
    private val listener = { render() }
    private var shownIn: Language? = null

    /** 입력칸을 채운 영상. 같은 영상이면 고친 내용을 건드리지 않는다. */
    private var filled: Video? = null
    private var listed: List<Choice>? = null

    protected abstract val layout: Int

    /** 대기열에 넣은 직후. */
    protected open fun onStarted() = Unit

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Language.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shownIn = Language.current(this)
        setContentView(layout)
        keepClearOfBars()
        findViewById<View>(R.id.mp3).setOnClickListener { Session.pick(Kind.MP3) }
        findViewById<View>(R.id.mp4).setOnClickListener { Session.pick(Kind.MP4) }
        findViewById<CheckBox>(R.id.with_cover).setOnCheckedChangeListener { _, on ->
            if (Session.withCover != on) {
                Session.withCover = on
                render()
            }
        }
        findViewById<View>(R.id.folder).setOnClickListener {
            Folders.choose(this, R.string.folder_once, folder(), Session::pick)
        }
        findViewById<View>(R.id.whole_list).setOnClickListener {
            Session.listUrl?.let { Session.load(Link(null, it)) }
        }
        findViewById<View>(R.id.stack).setOnClickListener { chooseEntries() }
        findViewById<View>(R.id.entries).setOnClickListener { chooseEntries() }
        findViewById<View>(R.id.download).setOnClickListener { askThenDownload() }
        render()
    }

    override fun onStart() {
        super.onStart()
        // 안드로이드 12 이하에서 설정에서 언어를 바꾸고 돌아온 경우
        if (Build.VERSION.SDK_INT < 33 && shownIn != Language.current(this)) recreate()
        Session.listeners += listener
        Downloads.listeners += listener
        render()
    }

    override fun onStop() {
        Session.listeners -= listener
        Downloads.listeners -= listener
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == Folders.PICK && resultCode == RESULT_OK) {
            val folder = Folders.picked(this, data)
            if (folder == null) toast(getString(R.string.error_folder)) else Session.pick(folder)
        }
    }

    private fun folder() = Session.folder ?: Folders.default(this)

    /** 재생목록에서 받을 영상을 고른다. */
    private fun chooseEntries() {
        val list = Session.playlist ?: return
        val marks = BooleanArray(list.entries.size) { it in Session.picked }
        val names = list.entries.mapIndexed { i, e ->
            "${i + 1}. ${e.title}" + if (e.seconds > 0) "  ${DateUtils.formatElapsedTime(e.seconds)}" else ""
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.entries_title)
            .setMultiChoiceItems(names.toTypedArray(), marks) { _, i, on -> marks[i] = on }
            .setNeutralButton(R.string.entries_toggle, null)
            .setNegativeButton(R.string.close, null)
            .setPositiveButton(R.string.ok) { _, _ -> Session.pick(marks.indices.filter { marks[it] }.toSet()) }
            .show()
        // 전체 선택/해제는 창을 닫지 않는다.
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val on = marks.any { !it }
            for (i in marks.indices) {
                marks[i] = on
                dialog.listView.setItemChecked(i, on)
            }
        }
    }

    /** 알림 권한을 먼저 묻는다. 거절해도 다운로드는 되고 알림만 안 보인다. */
    private fun askThenDownload() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTICE)
        } else {
            download()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == NOTICE) download()
    }

    private fun download() {
        val choice = Session.choice() ?: return
        val folder = folder()
        if (!Folders.usable(this, folder)) {
            toast(getString(R.string.error_folder))
            return
        }
        val video = Session.video
        val playlist = Session.playlist
        if (video != null) {
            val title = nameField.text.toString().trim().ifEmpty { video.title }
            val job = Job(
                url = video.url, name = title, kind = Session.kind, exact = choice.label, title = title,
                artist = artistField.text.toString().trim(),
                withCover = Session.withCover && Session.cover != null, coverUrl = Session.cover?.url,
                tree = folder.tree?.toString(),
            )
            job.video = video
            add(listOf(job))
        } else if (playlist != null) {
            if (Session.picked.isEmpty()) {
                toast(getString(R.string.entries_none))
                return
            }
            when (SaveMode.current(this)) {
                SaveMode.ASK -> askSaveMode(playlist, choice, folder)
                SaveMode.NEW_FOLDER -> addList(playlist, choice, folder, newFolder = true)
                SaveMode.DIRECT -> addList(playlist, choice, folder, newFolder = false)
            }
        }
    }

    private fun askSaveMode(playlist: Playlist, choice: Choice, folder: Folder) {
        val view = layoutInflater.inflate(R.layout.save_mode, null)
        val place = Folders.label(this, folder)
        val dialog = AlertDialog.Builder(this).setTitle(R.string.save_mode_ask).setView(view)
            .setNegativeButton(R.string.close, null).show()
        fun option(id: Int, path: Int, value: String, mode: SaveMode) {
            view.findViewById<TextView>(path).text = value
            view.findViewById<View>(id).setOnClickListener {
                if (view.findViewById<CheckBox>(R.id.save_mode_keep).isChecked) SaveMode.set(this, mode)
                dialog.dismiss()
                addList(playlist, choice, folder, mode == SaveMode.NEW_FOLDER)
            }
        }
        option(R.id.save_new, R.id.save_new_path, "$place/${FileNames.safe(playlist.title)}", SaveMode.NEW_FOLDER)
        option(R.id.save_direct, R.id.save_direct_path, place, SaveMode.DIRECT)
    }

    private fun addList(playlist: Playlist, choice: Choice, folder: Folder, newFolder: Boolean) {
        add(
            playlist.entries.filterIndexed { i, _ -> i in Session.picked }.map { entry ->
                Job(
                    url = entry.url, name = entry.title, kind = Session.kind, kbps = choice.kbps, side = choice.side,
                    album = playlist.title, withCover = Session.withCover, tree = folder.tree?.toString(),
                    subfolder = if (newFolder) FileNames.safe(playlist.title) else null,
                )
            }
        )
    }

    private fun add(jobs: List<Job>) {
        Downloads.add(this, jobs)
        onStarted()
    }

    // ---- 화면 그리기

    protected open fun render() {
        val busy = Session.busy
        show(R.id.busy, busy != null)
        busy?.let {
            text(R.id.busy_text, getString(it))
            text(
                R.id.busy_step,
                "[ " + getString(
                    if (it == R.string.busy_engine) R.string.step_engine else when (Session.step) {
                        Step.START -> R.string.step_start
                        Step.PAGE -> R.string.step_page
                        Step.PLAYER -> R.string.step_player
                        Step.SOLVE -> R.string.step_solve
                        Step.FORMATS -> R.string.step_formats
                        Step.LIST -> R.string.step_list
                        Step.COVER -> R.string.step_cover
                    }
                ) + " ]",
            )
            findViewById<ProgressBar>(R.id.busy_progress).apply {
                isIndeterminate = it == R.string.busy_engine
                setProgress(Session.step.percent, true)
            }
        }
        val failure = Session.failure
        show(R.id.error, failure != null)
        failure?.let { text(R.id.error, describe(it)) }

        val video = Session.video
        val playlist = Session.playlist
        val loaded = video != null || playlist != null
        show(R.id.editor, loaded)
        show(R.id.download, loaded)
        show(R.id.video_head, video != null)
        show(R.id.video_fields, video != null)
        show(R.id.list_head, playlist != null)
        show(R.id.whole_list, video != null && Session.listUrl != null)
        if (video != null) renderVideo(video)
        if (playlist != null) renderList(playlist)
        if (loaded) renderOptions(video)
        show(R.id.list_warning, playlist != null && Session.picked.size > 1)
    }

    private fun renderVideo(video: Video) {
        if (filled !== video) {
            filled = video
            nameField.setText(video.title)
            artistField.setText(video.artist)
        }
        findViewById<ImageView>(R.id.cover).setImageBitmap(Session.cover?.bitmap)
        show(R.id.duration, video.seconds > 0)
        text(R.id.duration, DateUtils.formatElapsedTime(video.seconds))
        text(R.id.original, video.title)
        text(R.id.channel, video.channel)
    }

    private fun renderList(playlist: Playlist) {
        val picked = Session.picked
        listOf(R.id.stack_1, R.id.stack_2, R.id.stack_3).forEachIndexed { i, id ->
            val image: Bitmap? = Session.stack.getOrNull(i)
            findViewById<ImageView>(id).setImageBitmap(image)
            show(id, i == 0 || i < playlist.entries.size)
        }
        text(R.id.list_title, playlist.title)
        val seconds = playlist.entries.filterIndexed { i, _ -> i in picked }.sumOf { it.seconds }
        text(
            R.id.list_facts,
            listOfNotNull(
                getString(R.string.list_count, playlist.entries.size),
                DateUtils.formatElapsedTime(seconds).takeIf { seconds > 0 },
                getString(R.string.list_hidden, playlist.hidden).takeIf { playlist.hidden > 0 },
            ).joinToString("\n"),
        )
        text(R.id.entries, getString(R.string.entries_button, picked.size))
        text(
            R.id.list_warning,
            listOfNotNull(
                getString(R.string.warn_rest, Playlist.REST.first, Playlist.REST.last, picked.size, Playlist.minutes(picked.size)),
                getString(R.string.warn_many).takeIf { picked.size > Playlist.MANY },
            ).joinToString("\n\n"),
        )
    }

    private fun renderOptions(video: Video?) {
        val cover = Session.cover
        val check = findViewById<CheckBox>(R.id.with_cover)
        check.isEnabled = video == null || cover != null
        check.isChecked = Session.withCover
        text(
            R.id.with_cover,
            when {
                video == null -> getString(R.string.cover_each)
                cover == null -> getString(R.string.cover_none)
                else -> getString(R.string.cover_size, cover.width, cover.height, size(cover.bytes))
            },
        )
        val kind = Session.kind
        select(R.id.mp3, kind == Kind.MP3, video == null || video.audio.isNotEmpty())
        select(R.id.mp4, kind == Kind.MP4, video == null || video.video.isNotEmpty())
        text(R.id.extension, ".${kind.ext}")
        text(R.id.folder_name, Folders.label(this, folder()))

        val note = when {
            kind == Kind.MP3 -> video?.sourceKbps?.let { getString(R.string.source_quality, it) }
            video == null -> getString(R.string.list_estimate)
            else -> null
        }
        show(R.id.quality_note, note != null)
        note?.let { text(R.id.quality_note, it) }
        renderChoices(Session.choices(), all = video == null)
    }

    private fun renderChoices(list: List<Choice>, all: Boolean) {
        if (listed?.map { it.label to it.detail } != list.map { it.label to it.detail }) {
            choiceList.removeAllViews()
            for (choice in list) {
                val row = layoutInflater.inflate(R.layout.choice, choiceList, false)
                row.setOnClickListener { Session.pick(choice) }
                row.findViewById<TextView>(R.id.choice_label).text = choice.label
                row.findViewById<TextView>(R.id.choice_detail).text = choice.detail
                choiceList.addView(row)
            }
        }
        listed = list
        val chosen = Session.choice()
        list.forEachIndexed { i, choice ->
            val row = choiceList.getChildAt(i)
            row.isSelected = choice == chosen
            val value = expected(choice)
            row.findViewById<TextView>(R.id.choice_size).text = if (all) getString(R.string.size_total, value) else value
        }
        val button = findViewById<Button>(R.id.download)
        button.isEnabled = chosen != null
        val count = Session.picked.size
        val action = when {
            !Downloads.queue.view().idle -> getString(R.string.download_queue)
            all -> getString(R.string.download_many, count)
            else -> getString(R.string.download)
        }
        button.text = if (chosen?.resultBytes == null) action else "$action · ${expected(chosen)}"
    }

    /** 고른 표지 크기까지 더한 예상 파일 크기. */
    private fun expected(choice: Choice): String {
        val bytes = choice.resultBytes ?: return getString(R.string.size_unknown)
        val cover = Session.cover?.bytes?.takeIf { Session.withCover } ?: 0
        return getString(R.string.size_about, size(bytes + cover))
    }

    protected fun size(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)

    protected fun describe(failure: Failure) =
        listOfNotNull(getString(failure.message), failure.detail).joinToString("\n\n")

    protected fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }

    protected fun text(id: Int, value: String) {
        val view = findViewById<TextView>(id)
        if (view.text.toString() != value) view.text = value
    }

    private fun select(id: Int, selected: Boolean, enabled: Boolean) {
        val view = findViewById<View>(id)
        view.isSelected = selected
        view.isEnabled = enabled
    }

    protected fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val NOTICE = 1
    }
}

/**
 * 안드로이드 15부터는 화면이 상태 표시줄 뒤까지 그려진다. root를 표시줄과 키보드만큼 밀어 넣는다.
 * 팝업은 아래쪽 여백을 sheet 안에 주어 배경이 화면 끝까지 이어지게 한다.
 */
fun Activity.keepClearOfBars() {
    if (Build.VERSION.SDK_INT < 30) return
    val sheet: View? = findViewById(R.id.sheet)
    val space = sheet?.paddingBottom ?: 0
    findViewById<View>(R.id.root).setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
        )
        view.setPadding(bars.left, bars.top, bars.right, if (sheet == null) bars.bottom else 0)
        sheet?.setPadding(sheet.paddingLeft, sheet.paddingTop, sheet.paddingRight, space + bars.bottom)
        WindowInsets.CONSUMED
    }
}
