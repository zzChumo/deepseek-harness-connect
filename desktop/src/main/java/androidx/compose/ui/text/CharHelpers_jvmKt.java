package androidx.compose.ui.text;

/**
 * Desktop runtime override for Compose Multiplatform 1.11.1's {@code CharHelpers_jvmKt}.
 *
 * <p>Upstream {@code ui-text-desktop-1.11.1.jar} delegates {@code Character.getDirectionality(int)}
 * to {@code kotlin.text.CharDirectionality.Companion.valueOf(int)}, which only defines values
 * {@code -1..18} and throws {@code IllegalArgumentException: Directionality #19..#22 is not defined}
 * on JDK 9+ Unicode Bidi Isolate controls ({@code U+2066} LRI, {@code U+2067} RLI, {@code U+2068}
 * FSI, {@code U+2069} PDI). Clicking or selecting text wrapped by {@code technicalDisplay()} or
 * {@code ReferenceTransformation} (e.g. {@code @mention} chips) hits {@code SkiaParagraph.getOffsetForPosition}
 * and crashes the desktop app.
 *
 * <p>This override preserves the exact JVM ABI and return semantics of {@code CharHelpers_jvmKt}
 * while querying {@link Character#getDirectionality(int)} directly.
 */
public final class CharHelpers_jvmKt {

    // StrongDirectionType value class constants from CharHelpers.skiko.kt:
    // None = 0, Ltr = 1, Rtl = 2.
    private static final int STRONG_NONE = 0;
    private static final int STRONG_LTR = 1;
    private static final int STRONG_RTL = 2;

    private CharHelpers_jvmKt() {
    }

    public static final int strongDirectionType(int codePoint) {
        switch (Character.getDirectionality(codePoint)) {
            case Character.DIRECTIONALITY_LEFT_TO_RIGHT:
                return STRONG_LTR;
            case Character.DIRECTIONALITY_RIGHT_TO_LEFT:
            case Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC:
                return STRONG_RTL;
            default:
                return STRONG_NONE;
        }
    }

    public static final boolean isNeutralDirection(int codePoint) {
        switch (Character.getDirectionality(codePoint)) {
            case Character.DIRECTIONALITY_OTHER_NEUTRALS:
            case Character.DIRECTIONALITY_WHITESPACE:
            case Character.DIRECTIONALITY_BOUNDARY_NEUTRAL:
                return true;
            default:
                return false;
        }
    }

    public static final boolean isNonSpacingMark(int codePoint) {
        return Character.getDirectionality(codePoint) == Character.DIRECTIONALITY_NONSPACING_MARK;
    }
}
