package androidx.core.text

class BidiFormatter private constructor() {
    fun unicodeWrap(str: String): String = str

    companion object {
        private val INSTANCE = BidiFormatter()
        fun getInstance(): BidiFormatter = INSTANCE
    }
}
