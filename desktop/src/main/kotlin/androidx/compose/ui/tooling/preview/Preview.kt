package androidx.compose.ui.tooling.preview

/** The Android `@Preview` marker; on the desktop it only documents which composables are previews. */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class Preview(
    val name: String = "",
    val showBackground: Boolean = false,
    val backgroundColor: Long = 0L,
    val widthDp: Int = -1,
    val heightDp: Int = -1,
    val locale: String = "",
    val group: String = "",
    val apiLevel: Int = -1,
)

@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.SOURCE)
annotation class PreviewParameter(val provider: kotlin.reflect.KClass<*>)
