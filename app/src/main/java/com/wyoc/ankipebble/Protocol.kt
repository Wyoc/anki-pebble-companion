package com.wyoc.ankipebble

import java.util.UUID

/**
 * AppMessage protocol contract — mirrors watch/src/c/protocol.h.
 * Message-key integers are the watch SDK's auto-assigned MESSAGE_KEY_* values
 * (sequential from 10000 in package.json messageKeys order).
 */
object Protocol {
    val APP_UUID: UUID = UUID.fromString("5b694e8e-c694-4c64-9d2d-052f0382d90c")

    const val MSG_TYPE = 10000
    const val DECK_NAME = 10001
    const val DECK_ID = 10002
    const val DECK_INDEX = 10003
    const val DECK_TOTAL = 10004
    const val DECK_COUNTS = 10005
    const val CARD_TEXT = 10006
    const val CARD_FIELD = 10007
    const val CHUNK_INDEX = 10008
    const val CHUNK_TOTAL = 10009
    const val NOTE_ID = 10010
    const val CARD_ORD = 10011
    const val BUTTON_COUNT = 10012
    const val BTN_LABEL_HARD = 10013
    const val BTN_LABEL_OK = 10014
    const val BTN_LABEL_EASY = 10015
    const val EASE = 10016
    const val SESSION_STATE = 10017
    const val STATE_COUNTS = 10018

    // MSG_TYPE values
    const val MT_REQUEST_DECKS = 1
    const val MT_SELECT_DECK = 2
    const val MT_REQUEST_NEXT = 3
    const val MT_SUBMIT_GRADE = 4
    const val MT_DECK_ITEM = 10
    const val MT_CARD_CHUNK = 11
    const val MT_SESSION_STATE = 12

    const val FIELD_QUESTION = 0
    const val FIELD_ANSWER = 1

    const val SS_LOADING = 0
    const val SS_EMPTY = 2
    const val SS_ERROR = 3

    // grade intents the watch sends in EASE (companion remaps to a real ease)
    const val GRADE_AGAIN = 1
    const val GRADE_HARD = 2
    const val GRADE_OK = 3
    const val GRADE_EASY = 4

    const val CHUNK = 64 // chars per fragment (proven on real Pebble 2 BLE)
}

/** Shared in-memory log so MainActivity can show what the service is doing. */
object CompanionLog {
    private val sb = StringBuilder()
    @Volatile var listener: ((String) -> Unit)? = null
    @Synchronized fun add(line: String) {
        if (sb.length > 8000) sb.delete(0, sb.length - 6000)
        sb.append(line).append('\n')
        listener?.invoke(sb.toString())
        android.util.Log.i("AnkiPebble", line)
    }
    @Synchronized fun snapshot(): String = sb.toString()
}
