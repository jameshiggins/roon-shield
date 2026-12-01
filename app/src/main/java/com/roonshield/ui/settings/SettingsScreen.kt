package com.roonshield.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.Dialog
import com.roonshield.local.LocalLibraryState
import com.roonshield.ui.theme.RoonSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roonshield.roon.BrowsePage
import com.roonshield.roon.model.BrowseItem
import com.roonshield.ui.RoonViewModel
import com.roonshield.ui.components.RoonListItem
import com.roonshield.ui.components.RoonLogo
import com.roonshield.ui.theme.RoonAccent
import com.roonshield.ui.theme.RoonTextPrimary
import com.roonshield.ui.theme.RoonTextSecondary
import kotlinx.coroutines.launch

/**
 * Settings. Renders the Roon "settings" browse hierarchy as a native-style list; opening an item
 * drills in or invokes it (e.g. profile switching, toggles). Below the list sits an About area with
 * the Roon wordmark and the app version. Back walks up the hierarchy; the first row auto-focuses.
 */
@Composable
fun SettingsScreen(
    viewModel: RoonViewModel,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val session = remember { viewModel.browseSession("settings", "settings") }
    val stack = remember { mutableStateListOf<BrowsePage>() }
    var loading by remember { mutableStateOf(true) }
    val firstFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        loading = true
        stack.add(session.home())
        loading = false
    }

    BackHandler(enabled = stack.size > 1) {
        scope.launch {
            loading = true
            val parent = session.back()
            if (stack.size > 1) {
                stack.removeAt(stack.lastIndex)
                stack[stack.lastIndex] = parent
            }
            loading = false
        }
    }

    fun open(item: BrowseItem) {
        val key = item.itemKey ?: return
        scope.launch {
            loading = true
            val next = session.open(key)
            // Toggles / profile switches often return a message-only page — invoke without pushing.
            if (item.hint != "action" && (next.items.isNotEmpty() || next.message == null)) {
                stack.add(next)
            }
            loading = false
        }
    }

    val page = stack.lastOrNull()
    val isRoot = stack.size <= 1
    val local by viewModel.localLibrary.collectAsState()
    var editingStorage by remember { mutableStateOf(false) }
    val storageFocus = remember { FocusRequester() }
    LaunchedEffect(page, loading) {
        if (!loading && isRoot && page?.items.isNullOrEmpty()) runCatching { storageFocus.requestFocus() }
    }
    if (editingStorage) {
        MusicStorageDialog(viewModel, onClose = { editingStorage = false })
    }

    LaunchedEffect(page, loading) {
        if (!loading && page != null && page.items.isNotEmpty()) {
            runCatching { firstFocus.requestFocus() }
        }
    }

    Column(modifier = modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = page?.title?.ifEmpty { "Settings" } ?: "Settings",
                color = RoonTextPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!isRoot) {
                Spacer(Modifier.width(12.dp))
                Text("· Back goes up", color = RoonTextSecondary, fontSize = 12.sp)
            }
            if (loading) {
                Spacer(Modifier.width(12.dp))
                CircularProgressIndicator(color = RoonAccent, modifier = Modifier.size(18.dp))
            }
        }

        Spacer(Modifier.height(12.dp))

        val items = page?.items ?: emptyList()
        if (items.isEmpty()) {
            page?.message?.let { Text(it, color = RoonTextSecondary, fontSize = 14.sp) }
        }

        // The scrolling settings list takes the remaining space; About stays pinned below it.
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            itemsIndexed(items, key = { _, it -> it.itemKey ?: it.title.orEmpty() }) { index, item ->
                RoonListItem(
                    title = item.title ?: "—",
                    subtitle = item.subtitle,
                    imageKey = item.imageKey,
                    fetchArt = viewModel::loadArt,
                    modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = { open(item) },
                )
            }
            // App settings sit under Roon's own, on the top level only.
            if (isRoot) {
                item(key = "music-storage-rescan") {
                    RoonListItem(
                        title = "Music storage",
                        subtitle = storageSummary(local),
                        // Keep a focus anchor even when Roon's own settings list is empty.
                        modifier = if (items.isEmpty()) Modifier.focusRequester(storageFocus) else Modifier,
                        onClick = { viewModel.rescanLocalLibrary() },
                    )
                }
                item(key = "music-storage-edit") {
                    RoonListItem(
                        title = "Change music storage location",
                        subtitle = "Where your FLAC files live, e.g. smb://nas/music",
                        onClick = { editingStorage = true },
                    )
                }
            }
        }

        AboutArea()
    }
}

/** One line describing the storage index: where it reads, what it found, and how fresh it is. */
private fun storageSummary(state: LocalLibraryState): String {
    val where = state.location.ifEmpty { "not set" }
    val index = state.index
    return when {
        state.scanning -> "$where · scanning, ${state.progress} folders so far"
        state.error != null && index == null -> "$where · can't read it: ${state.error}"
        index == null -> "$where · not scanned yet"
        else -> {
            val hours = ((System.currentTimeMillis() - index.scannedAt) / 3_600_000L).coerceAtLeast(0)
            val age = if (hours < 1) "just now" else if (hours < 48) "$hours h ago" else "${hours / 24} days ago"
            val failed = if (state.error != null) " · last rescan failed: ${state.error}" else ""
            "$where · ${index.albumCount} FLAC albums · scanned $age · select to rescan$failed"
        }
    }
}

/** Edit where the music files live. Leaving the address empty goes back to the Core's own storage. */
@Composable
private fun MusicStorageDialog(viewModel: RoonViewModel, onClose: () -> Unit) {
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        viewModel.musicLocation()?.let { url = it.url; user = it.user; password = it.password }
        runCatching { first.requestFocus() }
    }
    Dialog(onDismissRequest = onClose) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(RoonSurface).padding(24.dp).width(520.dp),
        ) {
            Text("Music storage", color = RoonTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                "The network share that holds your FLAC files. Leave the user name empty for a share that needs no sign-in.",
                color = RoonTextSecondary, fontSize = 13.sp,
            )
            OutlinedTextField(url, { url = it }, label = { Text("Address (smb://host/share/folder)") }, singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(first))
            OutlinedTextField(user, { user = it }, label = { Text("User name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                password, { password = it }, label = { Text("Password (optional)") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            )
            RoonListItem(title = "Save and scan", subtitle = null, onClick = { viewModel.setMusicLocation(url, user, password); onClose() })
            RoonListItem(title = "Cancel", subtitle = null, onClick = onClose)
        }
    }
}

/** Roon wordmark + app version, shown beneath the settings list. */
@Composable
private fun AboutArea() {
    Spacer(Modifier.height(16.dp))
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        RoonLogo(height = 28.dp, tint = RoonTextPrimary)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Roon Shield 0.1.0",
            color = RoonTextSecondary,
            fontSize = 13.sp,
        )
    }
}
