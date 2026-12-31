package dev.wkim.dama

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/** 앱 언어. 안드로이드 13부터는 시스템의 앱별 언어 설정을 그대로 쓴다. */
enum class Language(val tag: String) {
    SYSTEM(""), KOREAN("ko"), ENGLISH("en");

    companion object {
        private const val KEY = "language"
        private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

        fun current(context: Context): Language {
            val tag = if (Build.VERSION.SDK_INT >= 33) {
                val list = context.getSystemService(LocaleManager::class.java).applicationLocales
                if (list.isEmpty) "" else list[0].language
            } else {
                prefs(context).getString(KEY, "").orEmpty()
            }
            return entries.firstOrNull { it.tag == tag } ?: SYSTEM
        }

        fun set(context: Context, language: Language) {
            if (Build.VERSION.SDK_INT >= 33) {
                context.getSystemService(LocaleManager::class.java).applicationLocales =
                    LocaleList.forLanguageTags(language.tag)
            } else {
                prefs(context).edit().putString(KEY, language.tag).apply()
            }
        }

        /** 안드로이드 12 이하에서 고른 언어를 입힌다. 화면과 서비스의 attachBaseContext에서 부른다. */
        fun wrap(base: Context): Context {
            if (Build.VERSION.SDK_INT >= 33) return base
            val tag = prefs(base).getString(KEY, "").orEmpty()
            if (tag.isEmpty()) return base
            val config = Configuration(base.resources.configuration)
            config.setLocale(Locale.forLanguageTag(tag))
            return base.createConfigurationContext(config)
        }

        fun isKorean(context: Context) = context.resources.configuration.locales[0].language == "ko"
    }
}
