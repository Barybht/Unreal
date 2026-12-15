// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.picker

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.barybht.unreel.core.DispatcherProvider
import io.github.barybht.unreel.storage.DeviceVideoItem
import io.github.barybht.unreel.storage.VideoFolder
import io.github.barybht.unreel.storage.VideoLibraryAccess
import io.github.barybht.unreel.storage.VideoLibraryRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VideoPickerState(
    val isOpen: Boolean = false,
    val isLoading: Boolean = false,
    val access: VideoLibraryAccess = VideoLibraryAccess.FULL,
    val videos: List<DeviceVideoItem> = emptyList(),
    val folders: List<VideoFolder> = emptyList(),
    val selectedBucketId: String? = null,
) {
    val visibleVideos: List<DeviceVideoItem>
        get() = if (selectedBucketId == null) {
            videos
        } else {
            videos.filter { it.bucketId == selectedBucketId }
        }
}

/**
 * Coordinates the in-app MediaStore video gallery sheet without holding an Android Context.
 */
class VideoPickerViewModel(
    private val repository: VideoLibraryRepository,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val mutableState = MutableStateFlow(VideoPickerState())
    val state: StateFlow<VideoPickerState> = mutableState.asStateFlow()

    private var loadJob: Job? = null

    fun currentAccess(): VideoLibraryAccess = repository.currentAccess()

    fun open() {
        mutableState.update { current ->
            current.copy(isOpen = true, isLoading = true)
        }
        refreshLibrary()
    }

    fun refresh() {
        if (!mutableState.value.isOpen) return
        refreshLibrary()
    }

    fun close() {
        loadJob?.cancel()
        loadJob = null
        mutableState.update { current ->
            current.copy(isOpen = false, isLoading = false)
        }
    }

    fun selectFolder(bucketId: String?) {
        mutableState.update { current ->
            current.copy(selectedBucketId = bucketId)
        }
    }

    suspend fun loadThumbnail(videoId: Long, uriString: String): Bitmap? = repository.loadThumbnail(videoId, uriString)

    override fun onCleared() {
        loadJob?.cancel()
        loadJob = null
    }

    private fun refreshLibrary() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch(dispatchers.main) {
            val snapshot = repository.loadVideos()
            mutableState.update { current ->
                val validBucket = current.selectedBucketId?.takeIf { bucket ->
                    snapshot.folders.any { it.bucketId == bucket }
                }
                current.copy(
                    isLoading = false,
                    access = snapshot.access,
                    videos = snapshot.videos,
                    folders = snapshot.folders,
                    selectedBucketId = validBucket,
                )
            }
        }
    }

    class Factory(private val creator: () -> VideoPickerViewModel) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = creator() as T
    }
}
