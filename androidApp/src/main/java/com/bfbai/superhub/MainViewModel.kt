// Built with BFB.AI
package com.bfbai.superhub

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bfbai.superhub.utils.HistoryRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SyncItem(val id: String, val text: String, val time: String)

class MainViewModel : ViewModel() {
    private val _history = MutableStateFlow<List<SyncItem>>(emptyList())
    val history: StateFlow<List<SyncItem>> = _history

    init {
        viewModelScope.launch {
            HistoryRepository.items.collect { items ->
                _history.value = items
                    .asSequence()
                    .filter { it.imagePath == null && it.text.isNotBlank() }
                    .map { item ->
                        SyncItem(
                            id = item.timestamp.toString(),
                            text = item.text,
                            time = SimpleDateFormat("hh:mm a", Locale.getDefault())
                                .format(Date(item.timestamp))
                        )
                    }
                    .toList()
            }
        }
    }

    fun addSyncItem(text: String) {
        HistoryRepository.add(text, "SuperHub")
    }
}
