package com.wyoc.ankipebble

import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Bridges Pebble AppMessage <-> AnkiDroid. The watch is a thin UI; this service
 * holds the session and does all AnkiDroid work. All handling runs on a single
 * worker thread (serialized: AppMessage is one-in-flight and ContentResolver is
 * blocking). The watch's request is ACKed immediately; responses stream after.
 */
class AnkiPebbleListenerService : BasePebbleListenerService() {

    private val sender by lazy { DefaultPebbleSender(applicationContext) }
    private val repo by lazy { AnkiRepository(applicationContext) }
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)

    // current card in flight (to match grades and measure time_taken)
    @Volatile private var curNote = -1L
    @Volatile private var curOrd = 0
    @Volatile private var curBc = 4
    @Volatile private var cardStart = 0L

    // ---- tolerant readers (PebbleKit delivers a uint as any int width) ----
    private fun asInt(item: PebbleDictionaryItem?): Int? = when (item) {
        is PebbleDictionaryItem.UInt8 -> item.value.toInt()
        is PebbleDictionaryItem.Int8 -> item.value.toInt()
        is PebbleDictionaryItem.UInt16 -> item.value.toInt()
        is PebbleDictionaryItem.Int16 -> item.value.toInt()
        is PebbleDictionaryItem.UInt32 -> item.value.toInt()
        is PebbleDictionaryItem.Int32 -> item.value
        is PebbleDictionaryItem.Text -> item.value.toIntOrNull()
        else -> null
    }
    private fun asText(item: PebbleDictionaryItem?): String? = when (item) {
        is PebbleDictionaryItem.Text -> item.value
        else -> asInt(item)?.toString()
    }

    override suspend fun onMessageReceived(
        watchappUUID: UUID, data: PebbleDictionary, watch: WatchIdentifier,
    ): ReceiveResult {
        val type = asInt(data[Protocol.MSG_TYPE.toUInt()])
        val deckId = asText(data[Protocol.DECK_ID.toUInt()])?.toLongOrNull()
        val ease = asInt(data[Protocol.EASE.toUInt()])
        CompanionLog.add("recv type=$type deck=$deckId")
        // handle asynchronously so the watch's request is ACKed promptly
        scope.launch {
            try {
                when (type) {
                    Protocol.MT_REQUEST_DECKS -> sendDecks()
                    Protocol.MT_SELECT_DECK -> {}           // folded into REQUEST_NEXT
                    Protocol.MT_REQUEST_NEXT -> if (deckId != null) sendNextCard(deckId)
                    Protocol.MT_SUBMIT_GRADE -> if (deckId != null) grade(ease ?: 0, deckId)
                    else -> CompanionLog.add("  (ignored)")
                }
            } catch (e: Exception) {
                CompanionLog.add("handler error: ${e.javaClass.simpleName}: ${e.message}")
                sendState(Protocol.SS_ERROR)
            }
        }
        return ReceiveResult.Ack
    }

    private suspend fun sendDecks() {
        val decks = try {
            repo.listDecks()
        } catch (e: Exception) {
            CompanionLog.add("listDecks failed: ${e.message}")
            sendState(Protocol.SS_ERROR); return
        }
        // Send all decks (full hierarchy) so the watch can browse the tree;
        // the watch shows folders collapsed and drills in on demand.
        val list = decks.take(80)   // watch MAX_DECKS
        CompanionLog.add("sending ${list.size} decks (${decks.size} total)")
        list.forEachIndexed { i, d ->
            send(
                mapOf(
                    Protocol.MSG_TYPE.toUInt() to u8(Protocol.MT_DECK_ITEM),
                    Protocol.DECK_NAME.toUInt() to txt(d.name.take(63)),
                    Protocol.DECK_ID.toUInt() to txt(d.id.toString()),
                    Protocol.DECK_INDEX.toUInt() to u16(i),
                    Protocol.DECK_TOTAL.toUInt() to u16(list.size),
                    Protocol.DECK_COUNTS.toUInt() to txt(d.counts),
                )
            )
        }
    }

    private suspend fun sendNextCard(deckId: Long) {
        val card = try {
            repo.getNextCard(deckId)
        } catch (e: Exception) {
            CompanionLog.add("getNextCard failed: ${e.message}")
            sendState(Protocol.SS_ERROR); return
        }
        if (card == null) { sendState(Protocol.SS_EMPTY); return }
        curNote = card.noteId; curOrd = card.ord; curBc = card.buttonCount
        cardStart = System.currentTimeMillis()
        CompanionLog.add("card note=${card.noteId} ord=${card.ord} bc=${card.buttonCount} q=${card.question.take(30)}")
        sendField(Protocol.FIELD_QUESTION, card.question, card)
        sendField(Protocol.FIELD_ANSWER, card.answer, null)
    }

    private suspend fun grade(intent: Int, deckId: Long) {
        if (curNote < 0) { sendNextCard(deckId); return }
        val ease = repo.mapEase(intent, curBc)
        val tt = (System.currentTimeMillis() - cardStart).coerceAtLeast(1)
        try {
            repo.answerCard(curNote, curOrd, ease, tt)
            CompanionLog.add("answered ease=$ease (intent=$intent bc=$curBc) note=$curNote")
            curNote = -1
        } catch (e: Exception) {
            // The v3-scheduler rejection path. Don't advance; re-query so the
            // watch shows whatever the scheduler now considers current.
            CompanionLog.add("ANSWER FAILED: ${e.javaClass.simpleName}: ${e.message}")
        }
        sendNextCard(deckId)
    }

    // ---- senders ----
    private fun u8(v: Int) = PebbleDictionaryItem.UInt8(v)
    private fun u16(v: Int) = PebbleDictionaryItem.UInt16(v)
    private fun txt(v: String) = PebbleDictionaryItem.Text(v)

    private suspend fun send(map: Map<UInt, PebbleDictionaryItem>) {
        val r = sender.sendDataToPebble(Protocol.APP_UUID, map)
        if (r.toString() != "Success") CompanionLog.add("  send -> $r")
    }

    private suspend fun sendState(state: Int) = send(
        mapOf(
            Protocol.MSG_TYPE.toUInt() to u8(Protocol.MT_SESSION_STATE),
            Protocol.SESSION_STATE.toUInt() to u8(state),
            Protocol.STATE_COUNTS.toUInt() to txt(""),
        )
    )

    private suspend fun sendField(field: Int, text: String, meta: AnkiRepository.CardInfo?) {
        val t = if (text.isEmpty()) " " else text
        val n = max(1, ceil(t.length / Protocol.CHUNK.toDouble()).toInt())
        for (i in 0 until n) {
            val part = t.substring(i * Protocol.CHUNK, min((i + 1) * Protocol.CHUNK, t.length))
            val m = LinkedHashMap<UInt, PebbleDictionaryItem>()
            m[Protocol.MSG_TYPE.toUInt()] = u8(Protocol.MT_CARD_CHUNK)
            m[Protocol.CARD_FIELD.toUInt()] = u8(field)
            m[Protocol.CHUNK_INDEX.toUInt()] = u16(i)
            m[Protocol.CHUNK_TOTAL.toUInt()] = u16(n)
            m[Protocol.CARD_TEXT.toUInt()] = txt(part)
            if (field == Protocol.FIELD_QUESTION && i == 0 && meta != null) {
                m[Protocol.NOTE_ID.toUInt()] = txt(meta.noteId.toString())
                m[Protocol.CARD_ORD.toUInt()] = u8(meta.ord)
                m[Protocol.BUTTON_COUNT.toUInt()] = u8(meta.buttonCount)
                m[Protocol.BTN_LABEL_HARD.toUInt()] = txt(meta.lblHard.take(23))
                m[Protocol.BTN_LABEL_OK.toUInt()] = txt(meta.lblOk.take(23))
                m[Protocol.BTN_LABEL_EASY.toUInt()] = txt(meta.lblEasy.take(23))
            }
            send(m)
        }
    }

    override fun onAppOpened(watchappUUID: UUID, watch: WatchIdentifier) {
        CompanionLog.add("watchapp opened on $watch")
    }
    override fun onAppClosed(watchappUUID: UUID, watch: WatchIdentifier) {
        CompanionLog.add("watchapp closed")
        curNote = -1
    }
}
