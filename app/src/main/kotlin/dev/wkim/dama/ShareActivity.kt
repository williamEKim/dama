package dev.wkim.dama

import android.content.Intent
import android.os.Bundle
import android.view.View
import dev.wkim.dama.core.Links

/** 다른 앱의 공유 메뉴에서 뜨는 팝업. 보던 화면 위에 옵션만 띄우고, 받기 시작하면 닫힌다. */
class ShareActivity : PanelActivity() {
    override val layout = R.layout.sheet

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        findViewById<View>(R.id.root).setOnClickListener { finish() }
        findViewById<View>(R.id.close).setOnClickListener { finish() }
        findViewById<View>(R.id.open_app).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
        // 화면을 돌린 것이면 그대로 두고, 앱이 정리됐다 돌아온 것이면 다시 읽는다.
        val lost = Session.video == null && Session.busy == null && Session.failure == null
        if (savedInstanceState == null || lost) receive()
    }

    private fun receive() {
        val url = Links.find(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
        if (url == null) {
            toast(getString(R.string.no_link))
            finish()
        } else {
            Session.load(url)
        }
    }

    override fun onStarted() {
        toast(getString(R.string.started))
        finish()
    }
}
