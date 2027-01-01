package dev.wkim.dama

import android.content.Context

/** 재생목록을 저장하는 방식. */
enum class SaveMode(val label: Int) {
    ASK(R.string.save_mode_always_ask), NEW_FOLDER(R.string.save_new), DIRECT(R.string.save_direct);

    companion object {
        private const val KEY = "saveMode"
        private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

        fun current(context: Context): SaveMode =
            entries.firstOrNull { it.name == prefs(context).getString(KEY, null) } ?: ASK

        fun set(context: Context, mode: SaveMode) = prefs(context).edit().putString(KEY, mode.name).apply()
    }
}
