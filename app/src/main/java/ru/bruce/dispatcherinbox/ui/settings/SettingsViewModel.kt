package ru.bruce.dispatcherinbox.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.bruce.dispatcherinbox.data.AppSettings
import ru.bruce.dispatcherinbox.data.SettingsRepository

class SettingsViewModel(private val repository: SettingsRepository) : ViewModel() {
    val settings: StateFlow<AppSettings> = repository.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        AppSettings(),
    )

    fun setAssistantOpenMode(value: String) = viewModelScope.launch { repository.setAssistantOpenMode(value) }
    fun setAutoStartAssistantRecording(value: Boolean) = viewModelScope.launch { repository.setAutoStartAssistantRecording(value) }
    fun setAutoSync(value: Boolean) = viewModelScope.launch { repository.setAutoSync(value) }
    fun setLocalCopyPolicy(value: String) = viewModelScope.launch { repository.setLocalCopyPolicy(value) }
    fun setWifiOnly(value: Boolean) = viewModelScope.launch { repository.setWifiOnly(value) }
    fun setDefaultOpenMode(value: String) = viewModelScope.launch { repository.setDefaultOpenMode(value) }
    fun setCloseAfterSave(value: Boolean) = viewModelScope.launch { repository.setCloseAfterSave(value) }
    fun setTranscriptionProvider(value: String) = viewModelScope.launch { repository.setTranscriptionProvider(value) }
    fun setTranscriptionApiKey(provider: String, value: String) = viewModelScope.launch { repository.setTranscriptionApiKey(provider, value) }

    class Factory(private val repository: SettingsRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SettingsViewModel(repository) as T
    }
}
