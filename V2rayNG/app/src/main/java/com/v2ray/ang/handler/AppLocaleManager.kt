package com.v2ray.ang.handler

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.LocaleManagerCompat
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat

/**
 * The app is Persian when the phone's language is Persian and English for every other phone.
 *
 * There is no language setting. Android alone would pick Persian for a phone set to, say,
 * German with Persian as its second language, so other phones get an explicit English locale.
 * That also replaces any language chosen in versions that still had a picker.
 */
object AppLocaleManager {

    private const val ENGLISH = "en"
    private const val PERSIAN = "fa"

    /** Applies the language before the first activity or service reads a resource. */
    fun initialize(context: Context) = apply(context)

    /** The phone's language can change while the app stays in memory. */
    fun onActivityStarted(context: Context) = apply(context)

    /** Returns a context suitable for resource access outside AppCompatActivity. */
    fun localizedContext(context: Context): Context {
        // From Android 13 the system applies the app's locale to every context itself.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return context
        val locales = appLocales(context)
        if (locales.isEmpty) return context
        val configuration = Configuration(context.resources.configuration)
        ConfigurationCompat.setLocales(configuration, locales)
        return context.createConfigurationContext(configuration)
    }

    /**
     * Language tag that overrides the phone's first language, or an empty string to follow it.
     * Persian and English phones are followed as they are, which keeps their regional formats.
     */
    internal fun overrideTag(phoneLanguage: String?): String =
        if (phoneLanguage == PERSIAN || phoneLanguage == ENGLISH) "" else ENGLISH

    private fun appLocales(context: Context): LocaleListCompat = LocaleListCompat.forLanguageTags(
        overrideTag(LocaleManagerCompat.getSystemLocales(context).get(0)?.language)
    )

    private fun apply(context: Context) {
        val locales = appLocales(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33.apply(context, locales.toLanguageTags())
        } else {
            AppCompatDelegate.setApplicationLocales(locales)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33 {
        fun apply(context: Context, languageTags: String) {
            val manager = context.getSystemService(LocaleManager::class.java)
            // Setting the same value again would still be a call into the system server.
            if (manager.applicationLocales.toLanguageTags() != languageTags) {
                manager.applicationLocales = LocaleList.forLanguageTags(languageTags)
            }
        }
    }
}
