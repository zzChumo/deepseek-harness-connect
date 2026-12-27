package com.labteto.dshmobile.data

import com.labteto.dshmobile.core.wire.dto.ContentBlock
import com.labteto.dshmobile.core.wire.dto.FileAttachmentRef
import com.labteto.dshmobile.core.wire.dto.ImageAttachmentRef
import com.labteto.dshmobile.core.wire.dto.MessageData
import com.labteto.dshmobile.core.wire.dto.MessageSource
import com.labteto.dshmobile.core.wire.dto.QueuedInboxItem
import com.labteto.dshmobile.testing.assertEquals
import kotlin.test.Test

class QueuedInboxItemTest {
    private fun queued(vararg blocks: ContentBlock) = QueuedInboxItem(
        id = "q1",
        placement = "queued",
        message = MessageData(
            id = "m1",
            role = "user",
            content = blocks.toList(),
            source = MessageSource(kind = "user"),
        ),
    )

    @Test
    fun `file-only queued prompt previews its filenames`() {
        val item = queued(
            ContentBlock.File(FileAttachmentRef(attachmentId = "a1", name = "spec.pdf", bytes = 1024)),
            ContentBlock.File(FileAttachmentRef(attachmentId = "a2", name = "notes.md", bytes = 512)),
        )
        assertEquals("spec.pdf, notes.md", queuedInboxItemToQueueItem(item).previewText)
    }

    @Test
    fun `queued prompt prefers non-blank text over attachment names`() {
        val item = queued(
            ContentBlock.Text("   "),
            ContentBlock.File(FileAttachmentRef(attachmentId = "a1", name = "spec.pdf", bytes = 1024)),
        )
        assertEquals("spec.pdf", queuedInboxItemToQueueItem(item).previewText)

        val withText = queued(
            ContentBlock.Text("review this"),
            ContentBlock.File(FileAttachmentRef(attachmentId = "a1", name = "spec.pdf", bytes = 1024)),
        )
        assertEquals("review this", queuedInboxItemToQueueItem(withText).previewText)
    }

    @Test
    fun `image-only queued prompt previews its filename when present`() {
        val item = queued(
            ContentBlock.Image(
                ImageAttachmentRef(
                    attachmentId = "img1",
                    mediaType = "image/png",
                    bytes = 4096,
                    width = 100,
                    height = 100,
                    name = "screenshot.png",
                ),
            ),
        )
        assertEquals("screenshot.png", queuedInboxItemToQueueItem(item).previewText)
    }
}
