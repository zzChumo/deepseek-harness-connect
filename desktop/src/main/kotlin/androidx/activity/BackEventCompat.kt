package androidx.activity

/**
 * The Android predictive-back event (progress, edge, touch point). The desktop has no back gesture,
 * so this exists only so code that reads the stream's event fields compiles; the handler that would
 * emit it is a no-op.
 */
class BackEventCompat(
    val touchX: Float = 0f,
    val touchY: Float = 0f,
    val progress: Float = 0f,
    val swipeEdge: Int = 0,
)
