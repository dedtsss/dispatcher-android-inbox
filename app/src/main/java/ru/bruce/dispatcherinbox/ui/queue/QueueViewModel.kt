package ru.bruce.dispatcherinbox.ui.queue

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.bruce.dispatcherinbox.data.DeliveryEntry
import ru.bruce.dispatcherinbox.data.InboxRepository

class QueueViewModel(private val repository: InboxRepository, settingsRepository: ru.bruce.dispatcherinbox.data.SettingsRepository) : ViewModel() {
    val settings = settingsRepository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ru.bruce.dispatcherinbox.data.AppSettings())
    val items: StateFlow<List<DeliveryEntry>> = repository.delivery.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        emptyList(),
    )

    fun retry(id: String) = viewModelScope.launch { repository.retry(id) }
    fun delete(id: String) = viewModelScope.launch { repository.delete(id) }
    fun clearDelivered(ids: List<String>) = viewModelScope.launch { repository.clearDelivered(ids) }
    fun expireDelivered() = viewModelScope.launch { repository.expireDelivered() }

    class Factory(private val repository: InboxRepository, private val settingsRepository: ru.bruce.dispatcherinbox.data.SettingsRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = QueueViewModel(repository, settingsRepository) as T
    }
}
