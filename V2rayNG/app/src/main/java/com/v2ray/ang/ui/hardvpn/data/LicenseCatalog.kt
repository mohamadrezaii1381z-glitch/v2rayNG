package com.v2ray.ang.ui.hardvpn.data

import android.content.Context
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.Utils

/** Sections of the licences list, in display order. The names are the `group` values of the index. */
enum class LicenseGroup { base, engine, data, library }

/**
 * One third-party work shipped in the APK, as listed in `assets/licenses/index.json`.
 * [texts] are the asset files holding its notices and licence texts, in reading order.
 */
data class LicenseEntry(
    val id: String = "",
    val group: LicenseGroup? = null,
    val name: String = "",
    val license: String = "",
    val copyright: String = "",
    val url: String = "",
    val texts: List<String> = emptyList(),
)

/** Reads the licence notices bundled with the app. Blocking: call it off the main thread. */
object LicenseCatalog {
    const val DIRECTORY = "licenses"
    const val INDEX = "index.json"

    fun load(context: Context): List<LicenseEntry> =
        parse(Utils.readTextFromAssets(context, "$DIRECTORY/$INDEX"))

    fun parse(json: String): List<LicenseEntry> =
        JsonUtil.fromJsonSafe(json, Array<LicenseEntry>::class.java).orEmpty()
            .filter { it.group != null && it.id.isNotBlank() }

    /** The full text of [entry] in paragraphs, so a long licence can be laid out lazily. */
    fun paragraphs(context: Context, entry: LicenseEntry): List<String> =
        entry.texts.flatMap { splitParagraphs(Utils.readTextFromAssets(context, "$DIRECTORY/$it")) }

    internal fun splitParagraphs(text: String): List<String> =
        text.replace("\r\n", "\n").split(Regex("\n(?:[ \t]*\n)+")).map { it.trimEnd() }.filter { it.isNotBlank() }
}
