package com.akhil.dailywalls

import android.content.Context

data class Theme(val name: String, val query: String)

object Themes {
    // One per line:  Name | Pinterest search words
    val DEFAULT = """
        Nature and landscapes | nature landscape
        Minimal and abstract | minimal abstract
        Space and night sky | space galaxy
        Cars | cars
        Cities and architecture | city architecture night
        Anime | anime scenery
        Superheroes | superhero
        3D paper art | 3d paper art
        Mountains and forests | mountains forest
        Ocean and beaches | ocean beach
        Cyberpunk and neon | cyberpunk neon
        Dark AMOLED | amoled dark
        Animals and wildlife | wildlife animals
        Retro and vintage | retro vintage aesthetic
        Gaming | gaming
        Flowers | flowers aesthetic
    """.trimIndent()

    fun parse(text: String): List<Theme> = text.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map {
            val parts = it.split("|", limit = 2)
            if (parts.size == 2 && parts[1].isNotBlank()) Theme(parts[0].trim(), parts[1].trim())
            else Theme(parts[0].trim(), parts[0].trim())
        }

    data class Row(val name: String, val query: String, val enabled: Boolean)

    /** All themes including switched-off ones (stored as lines starting with "#"). */
    fun rows(ctx: Context): List<Row> {
        val text = Prefs.sp(ctx).getString("themes", DEFAULT) ?: DEFAULT
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() && it != "#" }.map { line ->
            val on = !line.startsWith("#")
            val body = line.removePrefix("#").trim()
            val parts = body.split("|", limit = 2)
            val name = parts[0].trim()
            Row(name, if (parts.size == 2 && parts[1].isNotBlank()) parts[1].trim() else name, on)
        }
    }

    fun saveRows(ctx: Context, rows: List<Row>) {
        val text = rows.joinToString("\n") { (if (it.enabled) "" else "# ") + it.name + " | " + it.query }
        Prefs.sp(ctx).edit().putString("themes", text).apply()
    }

    fun load(ctx: Context): List<Theme> {
        val list = parse(Prefs.sp(ctx).getString("themes", DEFAULT) ?: DEFAULT)
        return list.ifEmpty { parse(DEFAULT) }
    }
}

object ContentFilter {
    private val religious = Regex(
        "\\b(god|gods|goddess|lord|krishna|shiva|shiv|mahadev|ganesh|ganesha|ganpati|hanuman|rama|ram|sita|" +
            "vishnu|durga|kali|lakshmi|saraswati|radha|bhagwan|bhakti|devotional|mandir|temple|buddha|" +
            "jesus|christ|christian|bible|church|cross|crucifix|allah|islam|islamic|quran|muslim|mosque|mecca|" +
            "madina|sikh|waheguru|guru|om|aum|religion|religious|spiritual|holy|divine|deity|prayer|faith|" +
            "saint|angel|amen|hindu|jai shri|shri|shree|mata|bismillah)\\b",
        RegexOption.IGNORE_CASE
    )

    fun blocked(text: String): Boolean = religious.containsMatchIn(text)
}
