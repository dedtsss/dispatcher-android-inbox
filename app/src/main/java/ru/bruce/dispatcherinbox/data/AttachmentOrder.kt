package ru.bruce.dispatcherinbox.data

/** Для старых событий сохраняем прежний детерминированный порядок Drive (по id).
 *  У нового события индекс берётся из состава черновика в момент сохранения. */
internal fun List<InboxAttachmentEntity>.inSelectionOrder(): List<InboxAttachmentEntity> =
    sortedWith(compareBy<InboxAttachmentEntity> { it.selectionIndex ?: Int.MAX_VALUE }.thenBy { it.id })
