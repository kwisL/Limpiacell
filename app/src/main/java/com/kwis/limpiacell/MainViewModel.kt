package com.kwis.limpiacell

import android.app.Application
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Application get() = getApplication()

    var storage by mutableStateOf<StorageSummary?>(null); private set

    var photoGroups by mutableStateOf<List<PhotoGroup>?>(null); private set
    var photoBusy by mutableStateOf(false); private set
    var photoProgress by mutableFloatStateOf(0f); private set
    var photoStatus by mutableStateOf(""); private set
    var selectedPhotos by mutableStateOf(setOf<Uri>()); private set

    var videos by mutableStateOf<List<MediaItem>?>(null); private set
    var selectedVideos by mutableStateOf(setOf<Uri>()); private set

    var contactGroups by mutableStateOf<List<ContactGroup>?>(null); private set
    var contactsBusy by mutableStateOf(false); private set

    private var pendingTrash: Set<Uri> = emptySet()

    fun refreshStorage() {
        viewModelScope.launch { storage = Scanner.storage(ctx) }
    }

    fun scanPhotos() {
        if (photoBusy) return
        photoBusy = true
        photoProgress = 0f
        viewModelScope.launch {
            val res = runCatching {
                Scanner.photoGroups(ctx) { p, s ->
                    viewModelScope.launch { photoProgress = p; photoStatus = s }
                }
            }.getOrElse { emptyList() }
            photoGroups = res
            selectedPhotos = res.flatMap { g -> g.photos.filter { !it.best }.map { it.item.uri } }.toSet()
            photoBusy = false
        }
    }

    fun togglePhoto(uri: Uri) {
        selectedPhotos = if (uri in selectedPhotos) selectedPhotos - uri else selectedPhotos + uri
    }

    fun loadVideos() {
        viewModelScope.launch {
            videos = Scanner.videos(ctx)
                .filter { it.size >= 10L * 1024 * 1024 }
                .sortedByDescending { it.size }
            selectedVideos = emptySet()
        }
    }

    fun toggleVideo(uri: Uri) {
        selectedVideos = if (uri in selectedVideos) selectedVideos - uri else selectedVideos + uri
    }

    /** Pide a Android mover los archivos a la papelera (Android muestra su propia confirmación). */
    fun trashRequest(uris: Collection<Uri>): IntentSender? {
        if (uris.isEmpty()) return null
        pendingTrash = uris.toSet()
        return runCatching {
            MediaStore.createTrashRequest(ctx.contentResolver, uris.toList(), true).intentSender
        }.getOrNull()
    }

    fun onTrashResult(ok: Boolean) {
        if (ok) {
            val gone = pendingTrash
            photoGroups = photoGroups
                ?.map { g -> g.copy(photos = g.photos.filter { it.item.uri !in gone }) }
                ?.filter { it.photos.size > 1 }
            videos = videos?.filter { it.uri !in gone }
            selectedPhotos = selectedPhotos - gone
            selectedVideos = selectedVideos - gone
            refreshStorage()
        }
        pendingTrash = emptySet()
    }

    fun scanContacts() {
        if (contactsBusy) return
        contactsBusy = true
        viewModelScope.launch {
            contactGroups = runCatching { Scanner.contactGroups(ctx) }.getOrElse { emptyList() }
            contactsBusy = false
        }
    }

    fun deleteContact(c: ContactInfo) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { Scanner.deleteContact(ctx, c) }
            if (ok) {
                contactGroups = contactGroups
                    ?.map { g -> g.copy(contacts = g.contacts.filter { it.id != c.id }) }
                    ?.filter { it.contacts.size > 1 }
            }
        }
    }
}
