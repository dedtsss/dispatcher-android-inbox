package ru.bruce.dispatcherinbox.ui.queue

internal enum class DeliverySection { PENDING, SENT, UNVERIFIED, HIDDEN }

// Старый флаг «скрыто» не доказывает доставку и не должен возвращать архив в очередь.
// Но запись, которую ещё обрабатывает отправщик, не скрываем даже при повреждённой метке.
internal fun deliverySection(status: String, hidden: Boolean, confirmed: Boolean): DeliverySection = when {
    status != "synced" -> DeliverySection.PENDING
    hidden -> DeliverySection.HIDDEN
    confirmed -> DeliverySection.SENT
    else -> DeliverySection.UNVERIFIED
}
