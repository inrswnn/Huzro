package id.huzro.shared

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Compact app log (for the Home screen, Telegram /logs and the VPS dashboard). */
object AppLog {
    private const val MAX = 400
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    /** Increments on every new line; the UI only needs to observe this number. */
    val version = MutableStateFlow(0)

    fun i(msg: String) = add("•", msg)
    fun w(msg: String) = add("!", msg)
    fun e(msg: String, t: Throwable? = null) = add("✕", msg + (t?.let { " — ${it.javaClass.simpleName}: ${it.message}" } ?: ""))

    @Synchronized
    private fun add(tag: String, msg: String) {
        Log.d("Huzro", msg)
        lines.addLast("${fmt.format(Date())} $tag $msg")
        while (lines.size > MAX) lines.removeFirst()
        version.value = version.value + 1
    }

    @Synchronized fun text(last: Int = MAX): String = lines.toList().takeLast(last).joinToString("\n")
    @Synchronized fun recent(n: Int): List<String> = lines.toList().takeLast(n)
}
