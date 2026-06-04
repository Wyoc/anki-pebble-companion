package com.wyoc.ankipebble

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.text.HtmlCompat
import org.json.JSONArray

/**
 * All AnkiDroid integration via the FlashCardsContract ContentProvider.
 * Constants verified against FlashCardsContract.kt and proven on-device (Spike B:
 * 26/26 answers accepted). No `com.ichi2.anki:api` dependency (not on Maven Central).
 */
class AnkiRepository(private val ctx: Context) {

    val authority: String
    val permission: String

    init {
        val pm = ctx.packageManager
        fun has(p: String) = try { pm.getPackageInfo(p, 0); true } catch (e: Exception) { false }
        when {
            has(PKG_RELEASE) -> { authority = "$PKG_RELEASE.flashcards"; permission = "$PKG_RELEASE.permission.READ_WRITE_DATABASE" }
            has(PKG_DEBUG)   -> { authority = "$PKG_DEBUG.flashcards";   permission = "$PKG_DEBUG.permission.READ_WRITE_DATABASE" }
            else             -> { authority = "$PKG_RELEASE.flashcards"; permission = "$PKG_RELEASE.permission.READ_WRITE_DATABASE" }
        }
    }

    private val cr get() = ctx.contentResolver
    private val decksUri get() = Uri.parse("content://$authority/decks")
    private val selectedDeckUri get() = Uri.parse("content://$authority/selected_deck")
    private val scheduleUri get() = Uri.parse("content://$authority/schedule")
    private fun cardUri(noteId: Long, ord: Int) = Uri.parse("content://$authority/notes/$noteId/cards/$ord")

    fun ankiInstalled(): Boolean = try { ctx.packageManager.getPackageInfo(authority.substringBeforeLast(".flashcards"), 0); true } catch (e: Exception) { false }
    fun hasPermission(): Boolean = ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    data class DeckInfo(val id: Long, val name: String, val counts: String, val due: Int)

    /** @throws IllegalStateException if AnkiDroid/collection is unavailable (null cursor). */
    fun listDecks(): List<DeckInfo> {
        val c = cr.query(decksUri, null, null, null, null)
            ?: throw IllegalStateException("decks cursor null — AnkiDroid not set up / permission")
        val out = ArrayList<DeckInfo>()
        c.use {
            val iId = it.getColumnIndex("deck_id")
            val iName = it.getColumnIndex("deck_name")
            val iCnt = it.getColumnIndex("deck_count")
            while (it.moveToNext()) {
                val id = it.getLong(iId)
                val name = it.getString(iName) ?: "?"
                var learn = 0; var review = 0; var new = 0
                if (iCnt >= 0) try {
                    val a = JSONArray(it.getString(iCnt)); learn = a.optInt(0); review = a.optInt(1); new = a.optInt(2)
                } catch (e: Exception) { }
                out.add(DeckInfo(id, name, "${new}n ${learn}l ${review}d", learn + review + new))
            }
        }
        return out
    }

    fun selectDeck(id: Long) {
        cr.update(selectedDeckUri, ContentValues().apply { put("deck_id", id) }, null, null)
    }

    data class CardInfo(
        val noteId: Long, val ord: Int, val buttonCount: Int,
        val lblHard: String, val lblOk: String, val lblEasy: String,
        val question: String, val answer: String,
    )

    /**
     * @return the next scheduled card, or null if the deck is empty/exhausted.
     * @throws IllegalStateException on a null cursor (permission/collection problem).
     */
    fun getNextCard(deckId: Long): CardInfo? {
        selectDeck(deckId)
        val c = cr.query(scheduleUri, null, "limit=?, deckID=?", arrayOf("1", deckId.toString()), null)
            ?: throw IllegalStateException("schedule cursor null")
        c.use {
            if (!it.moveToFirst()) return null
            val note = it.getLong(it.getColumnIndex("note_id"))
            val ord = it.getInt(it.getColumnIndex("ord"))
            val bc = it.getInt(it.getColumnIndex("button_count"))
            val labels = parseLabels(it.getColumnIndex("next_review_times").let { i -> if (i >= 0) it.getString(i) else null })
            val (q, a) = fetchText(note, ord)
            // map interval labels onto the watch's Hard/OK/Easy slots
            val (lh, lo, le) = when {
                bc >= 4 -> Triple(labels.getOrElse(1) { "" }, labels.getOrElse(2) { "" }, labels.getOrElse(3) { "" })
                bc == 3 -> Triple("", labels.getOrElse(1) { "" }, labels.getOrElse(2) { "" })
                else -> Triple("", labels.getOrElse(1) { "" }, "")
            }
            return CardInfo(note, ord, bc, lh, lo, le, strip(q), strip(a))
        }
    }

    private fun fetchText(noteId: Long, ord: Int): Pair<String, String> {
        val c = cr.query(cardUri(noteId, ord), arrayOf("question_simple", "answer_pure"), null, null, null)
            ?: return "" to ""
        c.use {
            if (!it.moveToFirst()) return "" to ""
            return (it.getString(it.getColumnIndex("question_simple")) ?: "") to
                   (it.getString(it.getColumnIndex("answer_pure")) ?: "")
        }
    }

    /** @throws Exception (incl. BackendInvalidInputException) if AnkiDroid rejects the answer. */
    fun answerCard(noteId: Long, ord: Int, ease: Int, timeTaken: Long) {
        val v = ContentValues().apply {
            put("note_id", noteId); put("ord", ord); put("answer_ease", ease); put("time_taken", timeTaken)
        }
        cr.update(scheduleUri, v, null, null)
    }

    /** Map the watch's grade intent (1-4) onto a real ease, clamped to button_count. */
    fun mapEase(intent: Int, bc: Int): Int {
        val e = when (intent) {
            Protocol.GRADE_AGAIN -> 1
            Protocol.GRADE_HARD -> 2
            Protocol.GRADE_OK -> if (bc >= 4) 3 else 2
            Protocol.GRADE_EASY -> bc
            else -> minOf(3, bc)
        }
        return e.coerceIn(1, bc)
    }

    private fun parseLabels(json: String?): List<String> {
        if (json.isNullOrEmpty()) return emptyList()
        return try {
            val a = JSONArray(json)
            (0 until a.length()).map { stripMarks(a.optString(it)) }
        } catch (e: Exception) { emptyList() }
    }

    /** AnkiDroid HTML -> plain text for a 1-bit watch. */
    fun strip(html: String): String {
        var s = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
        s = s.replace(Regex("\\[sound:[^]]+]"), "[sound]")
        s = s.replace(Regex("\\[\\[type:.*?]]"), "")
        s = stripMarks(s)
        s = s.replace(Regex("[ \\t]+\\n"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
        return s
    }

    /** Strip Unicode directional isolates (AnkiDroid wraps numbers in U+2066..2069). */
    private fun stripMarks(s: String): String = s.replace(Regex("[\\u2066-\\u2069]"), "")

    companion object {
        const val PKG_RELEASE = "com.ichi2.anki"
        const val PKG_DEBUG = "com.ichi2.anki.debug"
    }
}
