package dev.wkim.dama

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import android.widget.TextView
import android.widget.Toast
import dev.wkim.dama.core.Choice
import dev.wkim.dama.core.FileNames
import dev.wkim.dama.core.Kind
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

    /** 다운로드가 시작된 직후. */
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
        findViewById<View>(R.id.download).setOnClickListener { askThenDownload() }
        render()
    }

    override fun onStart() {
        super.onStart()
        // 안드로이드 12 이하에서 설정에서 언어를 바꾸고 돌아온 경우
        if (Build.VERSION.SDK_INT < 33 && shownIn != Language.current(this)) recreate()
        Session.listeners += listener
        render()
    }

    override fun onStop() {
        Session.listeners -= listener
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
        val video = Session.video ?: return
        val choice = Session.choice() ?: return
        if (Session.download is Download.Running) return
        val folder = folder()
        if (!Folders.usable(this, folder)) {
            toast(getString(R.string.error_folder))
            return
        }
        val title = nameField.text.toString().trim().ifEmpty { video.title }
        Session.begin(
            this,
            Job(
                video, Session.kind, choice, FileNames.safe(title), title,
                artistField.text.toString().trim(),
                Session.cover?.url?.takeIf { Session.withCover },
                folder,
            ),
        )
        onStarted()
    }

    protected open fun render() {
        val busy = Session.busy
        show(R.id.busy, busy != null)
        busy?.let { text(R.id.busy_text, getString(it)) }
        val failure = Session.failure
        show(R.id.error, failure != null)
        failure?.let { text(R.id.error, describe(it)) }

        val video = Session.video
        show(R.id.editor, video != null)
        show(R.id.download, video != null)
        if (video != null) renderEditor(video)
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
        text(R.id.folder_name, Folders.label(this, folder()))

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
