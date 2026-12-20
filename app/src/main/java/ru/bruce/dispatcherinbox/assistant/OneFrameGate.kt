package ru.bruce.dispatcherinbox.assistant

internal class OneFrameGate<T>(private val dispose: (T) -> Unit) {
    var id: String? = null
        private set
    private var allowed: (() -> Boolean)? = null
    private var callback: ((T?, String?) -> Unit)? = null
    fun open(token: String, live: () -> Boolean, done: (T?, String?) -> Unit) {
        check(id == null)
        id = token; allowed = live; callback = done
    }
    fun live(token: String) = id == token && allowed?.invoke() == true
    fun finish(token: String, bitmap: T?, error: String?) {
        if (id != token) { bitmap?.let(dispose); return }
        val accept = bitmap == null || live(token)
        val done = callback
        id = null; allowed = null; callback = null
        if (accept) done?.invoke(bitmap, error)
        else { bitmap?.let(dispose); done?.invoke(null, "Съёмка остановлена") }
    }
}
