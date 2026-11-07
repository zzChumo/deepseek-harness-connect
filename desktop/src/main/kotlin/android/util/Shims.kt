package android.util

import java.util.Base64 as JavaBase64

/** `android.util.Base64`'s two-flag surface, mapped onto java.util.Base64. */
object Base64 {
    const val DEFAULT: Int = 0
    const val NO_WRAP: Int = 2
    const val NO_PADDING: Int = 1

    @JvmStatic
    fun encodeToString(input: ByteArray, flags: Int): String = JavaBase64.getEncoder().encodeToString(input)

    @JvmStatic
    fun decode(str: String, flags: Int): ByteArray = JavaBase64.getDecoder().decode(str)
}

/** Android's Log; desktop builds write to stderr, which is where a double-clicked app's parent has none. */
object Log {
    @JvmStatic fun d(tag: String, msg: String): Int = println("D/$tag: $msg").let { 0 }
    @JvmStatic fun i(tag: String, msg: String): Int = println("I/$tag: $msg").let { 0 }
    @JvmStatic fun w(tag: String, msg: String): Int = System.err.println("W/$tag: $msg").let { 0 }
    @JvmStatic fun w(tag: String, msg: String, tr: Throwable): Int =
        System.err.println("W/$tag: $msg (${tr.message})").let { 0 }
    @JvmStatic fun e(tag: String, msg: String): Int = System.err.println("E/$tag: $msg").let { 0 }
    @JvmStatic fun e(tag: String, msg: String, tr: Throwable): Int =
        System.err.println("E/$tag: $msg (${tr.message})").let { 0 }
}
