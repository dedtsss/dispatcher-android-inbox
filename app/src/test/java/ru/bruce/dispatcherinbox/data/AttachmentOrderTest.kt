package ru.bruce.dispatcherinbox.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AttachmentOrderTest {
    private fun part(id: String, index: Int?) =
        InboxAttachmentEntity(id, "record", "/fixture", "image/jpeg", "фото.jpg", 1, null, index)

    @Test fun newAttachmentsUsePickerOrderEvenWhenRelationIsShuffled() {
        val unordered = listOf(part("a", 2), part("b", 1), part("z", 0))
        assertEquals(listOf("z", "b", "a"), unordered.inSelectionOrder().map { it.id })
    }
    @Test fun legacyPartialAndRetriedUploadsKeepOriginalPartNumbers() {
        val old = listOf(part("b", null), part("a", null), part("c", null))
        assertEquals(listOf("a", "b", "c"), old.inSelectionOrder().map { it.id })
    }
}
