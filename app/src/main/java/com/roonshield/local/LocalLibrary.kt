package com.roonshield.local

import com.roonshield.roon.RoonJson
import com.roonshield.roon.RoonLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the app currently knows about the FLAC albums on the music storage. */
data class LocalLibraryState(
    /** The last complete scan, if there has been one. Kept while a rescan runs or fails. */
    val index: LocalAlbumIndex? = null,
    val scanning: Boolean = false,
    /** Folders found so far in the running scan. */
    val progress: Int = 0,
    /** Why the last scan failed, in words fit for the screen. Null after a good scan. */
    val error: String? = null,
    /** The share being read, for display. */
    val location: String = "",
) {
    val matcher: LocalAlbumMatcher? by lazy { index?.let { LocalAlbumMatcher(it) } }
}

/**
 * Keeps an index of the FLAC albums that really exist on the music storage, by reading the storage
 * itself. This is the app's source of truth for "local": Roon's API cannot say where an album is
 * stored or what format it is in.
 *
 * The index is cached on disk, so it is available at once on later launches and is refreshed in the
 * background when it is older than [STALE_MS].
 */
class LocalLibrary(
    private val cacheFile: File,
    private val scope: CoroutineScope,
    /** The configured storage, or the default for the current Core. Null when neither is known. */
    private val locate: suspend () -> MusicLocation?,
    private val openStorage: (MusicLocation) -> StorageNode = SmbStorage::open,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(LocalLibraryState())
    val state: StateFlow<LocalLibraryState> = _state
    private var job: Job? = null
    private var loaded = false

    /** Loads the cached index and rescans if it is missing, stale, for another share, or [force]d. */
    fun refresh(force: Boolean = false) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            if (!loaded) {
                loaded = true
                readCache()?.let { _state.value = _state.value.copy(index = it, location = it.root) }
            }
            val location = locate()
            if (location == null) {
                _state.value = _state.value.copy(error = "the music storage location isn't known yet")
                return@launch
            }
            val url = location.normalizedUrl
            val current = _state.value.index?.takeIf { it.root == url }
            if (current == null) _state.value = _state.value.copy(index = null)
            val fresh = current != null && now() - current.scannedAt < STALE_MS
            if (fresh && !force) {
                _state.value = _state.value.copy(location = url, error = null)
                return@launch
            }
            scan(location, url, current)
        }
    }

    private suspend fun scan(location: MusicLocation, url: String, previous: LocalAlbumIndex?) {
        _state.value = _state.value.copy(scanning = true, progress = 0, location = url)
        RoonLog.i(AREA, "scanning $url for FLAC albums")
        val result = runCatching {
            val scanner = FlacScanner(
                known = previous?.folders.orEmpty().associateBy { it.path },
                onProgress = { n -> if (n % 10 == 0) _state.value = _state.value.copy(progress = n) },
            )
            LocalAlbumIndex(root = url, scannedAt = now(), folders = scanner.scan(openStorage(location)))
        }
        result.onSuccess { index ->
            RoonLog.i(AREA, "found ${index.albumCount} FLAC albums in ${index.folders.size} folders")
            withContext(Dispatchers.IO) { runCatching { cacheFile.writeText(RoonJson.encodeToString(LocalAlbumIndex.serializer(), index)) } }
            _state.value = LocalLibraryState(index = index, location = url)
        }.onFailure { e ->
            RoonLog.w(AREA, "scan of $url failed: $e")
            _state.value = _state.value.copy(scanning = false, error = describe(e))
        }
    }

    private fun readCache(): LocalAlbumIndex? = runCatching {
        if (cacheFile.exists()) RoonJson.decodeFromString(LocalAlbumIndex.serializer(), cacheFile.readText()) else null
    }.getOrNull()

    private fun describe(e: Throwable): String {
        val text = generateSequence(e) { it.cause }.mapNotNull { it.message }.firstOrNull { it.isNotBlank() } ?: e.javaClass.simpleName
        return when {
            "logon failure" in text.lowercase() || "access is denied" in text.lowercase() || "access denied" in text.lowercase() ->
                "sign-in was refused ($text)"
            else -> text
        }
    }

    companion object {
        private const val AREA = "LocalLib"
        const val STALE_MS = 12 * 60 * 60 * 1000L
    }
}
