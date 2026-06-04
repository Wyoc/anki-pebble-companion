package com.wyoc.ankipebble

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.rebble.pebblekit2.client.DefaultPebbleSender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First-run preflight + status. Reviewing happens on the watch; this screen just
 * verifies the preconditions (AnkiDroid installed, permission granted, collection
 * non-empty, watch reachable) and shows the live session log.
 */
class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val sender by lazy { DefaultPebbleSender(applicationContext) }
    private val repo by lazy { AnkiRepository(applicationContext) }
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var logScroll: ScrollView
    private val PERM_REQ = 7

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }

        root.addView(TextView(this).apply {
            text = "Anki for Pebble"; textSize = 20f
        })
        status = TextView(this).apply { textSize = 14f; setPadding(0, 16, 0, 16) }
        root.addView(status)

        root.addView(Button(this).apply {
            text = "Grant AnkiDroid permission"
            setOnClickListener { requestPermissions(arrayOf(repo.permission), PERM_REQ) }
        })
        root.addView(Button(this).apply {
            text = "Re-check"; setOnClickListener { refresh() }
        })
        root.addView(Button(this).apply {
            text = "Open Anki on the watch"
            setOnClickListener {
                scope.launch {
                    val r = sender.startAppOnTheWatch(Protocol.APP_UUID)
                    CompanionLog.add("startAppOnTheWatch -> $r")
                }
            }
        })

        log = TextView(this).apply { textSize = 11f; movementMethod = ScrollingMovementMethod(); text = CompanionLog.snapshot() }
        logScroll = ScrollView(this).apply {
            addView(log)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(logScroll)
        setContentView(root)

        CompanionLog.listener = { t -> runOnUiThread { log.text = t; logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) } } }
        refresh()
    }

    private fun refresh() {
        scope.launch {
            val sb = StringBuilder()
            val installed = repo.ankiInstalled()
            sb.append(if (installed) "✓ AnkiDroid installed (${repo.authority})\n" else "✗ AnkiDroid NOT found\n")
            val granted = repo.hasPermission()
            sb.append(if (granted) "✓ Permission granted\n" else "✗ Permission NOT granted — tap the button above\n")
            if (installed && granted) {
                val msg = withContext(Dispatchers.IO) {
                    try {
                        val decks = repo.listDecks()
                        val due = decks.count { it.due > 0 }
                        "✓ Collection OK: ${decks.size} decks, $due with cards due"
                    } catch (e: Exception) {
                        "✗ Collection unavailable: ${e.message} (open AnkiDroid once)"
                    }
                }
                sb.append(msg).append('\n')
            }
            sb.append("\nOpen the Anki app on your watch to start reviewing.")
            status.text = sb.toString()
        }
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        val ok = res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED
        CompanionLog.add("permission ${if (ok) "granted" else "denied"}")
        refresh()
    }

    override fun onDestroy() {
        CompanionLog.listener = null
        sender.close()
        scope.cancel()
        super.onDestroy()
    }
}
