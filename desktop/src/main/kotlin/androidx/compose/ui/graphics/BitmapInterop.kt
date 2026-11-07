package androidx.compose.ui.graphics

import android.graphics.Bitmap

/** The desktop `Bitmap` is already decoded; this is the same call the app's attachment code makes. */
fun Bitmap.asImageBitmap(): ImageBitmap = image
