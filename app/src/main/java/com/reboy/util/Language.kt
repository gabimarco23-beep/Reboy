package com.reboy.util

import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.reboy.R

/** Langues de ReBoy. SYSTEM = langue du téléphone. */
enum class AppLanguage(val tag: String, @StringRes val label: Int) {
    SYSTEM("", R.string.lang_system),
    FR("fr", R.string.lang_fr),
    EN("en", R.string.lang_en),
    ES("es", R.string.lang_es);

    companion object {
        fun current(): AppLanguage {
            val tag = AppCompatDelegate.getApplicationLocales().get(0)?.language ?: return SYSTEM
            return entries.firstOrNull { it.tag == tag } ?: SYSTEM
        }

        /** Change la langue de l'appli (l'écran est recréé automatiquement). */
        fun apply(language: AppLanguage) {
            AppCompatDelegate.setApplicationLocales(
                if (language == SYSTEM) LocaleListCompat.getEmptyLocaleList()
                else LocaleListCompat.forLanguageTags(language.tag),
            )
        }
    }
}
