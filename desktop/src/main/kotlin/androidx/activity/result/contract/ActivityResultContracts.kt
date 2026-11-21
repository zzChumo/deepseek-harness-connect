package androidx.activity.result.contract

import android.net.Uri
import androidx.activity.result.ActivityResultContract

/**
 * The contracts the app registers. On Windows these are file dialogs (AWT) or an instant grant —
 * there is no Activity result pipeline to round-trip through.
 */
object ActivityResultContracts {
    class RequestPermission : ActivityResultContract<String, Boolean>()

    class GetMultipleContents : ActivityResultContract<String, List<Uri>>()

    class OpenDocument : ActivityResultContract<Array<String>, Uri?>()

    class CreateDocument(val mimeType: String) : ActivityResultContract<String, Uri?>()

    class StartActivityForResult : ActivityResultContract<android.content.Intent, Any?>()
}
