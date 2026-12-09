package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import com.labteto.dshmobile.desktop.res.DshRes
import com.labteto.dshmobile.desktop.res.LocalDshLocale
import java.util.concurrent.ConcurrentHashMap

/*
 * Desktop replacements for the Android `androidx.compose.ui.res` helpers the app's UI sources use.
 * They resolve the ids declared by the generated `com.labteto.dshmobile.R` against the resource
 * layer generated from `app/src/main/res`, so no screen has to be edited for the port.
 */

private val drawableBitmapCache = ConcurrentHashMap<Int, ImageBitmap>()

@Composable
fun stringResource(id: Int, vararg formatArgs: Any): String =
    DshRes.string(id, LocalDshLocale.current, formatArgs)

@Composable
fun pluralStringResource(id: Int, count: Int, vararg formatArgs: Any): String =
    DshRes.plural(id, count, LocalDshLocale.current, formatArgs)

@Composable
fun painterResource(id: Int): Painter {
    val bitmap = drawableBitmapCache.computeIfAbsent(id) { resId ->
        val path = DshRes.imageFile(resId) ?: error("no desktop bitmap for R.drawable id $resId")
        val stream = DshRes::class.java.getResourceAsStream("/dsh-res/$path")
            ?: error("missing classpath resource /dsh-res/$path")
        stream.use { loadImageBitmap(it) }
    }
    return remember(id, bitmap) { BitmapPainter(bitmap) }
}
