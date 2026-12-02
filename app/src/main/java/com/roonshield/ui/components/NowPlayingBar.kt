package com.roonshield.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.shadow
import com.roonshield.ui.theme.RoonSurfaceVariant
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roonshield.roon.model.Zone
import com.roonshield.ui.theme.RoonAccent
import com.roonshield.ui.theme.RoonSurface
import com.roonshield.ui.theme.RoonTextPrimary
import com.roonshield.ui.theme.RoonTextSecondary

/** What is playing, shown across the main tabs as a floating pill at the foot of the screen, the
 *  way Android shows a toast: as wide as its words need, clear of the edges, over the page. */
@Composable
fun NowPlayingBar(
    zone: Zone?,
    fetchArt: suspend (String, Int, Int) -> ByteArray?,
    onOpenNowPlaying: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpenZones: () -> Unit,
    modifier: Modifier = Modifier,
    /** Shown in place of Roon's artist line, which lists every credit on the track. */
    artist: String? = null,
) {
    val np = zone?.nowPlaying
    val lines = np?.twoLine ?: np?.oneLine
    val artistLine = artist ?: lines?.line2
    val pill = RoundedCornerShape(32.dp)
    Box(contentAlignment = Alignment.Center, modifier = modifier.fillMaxWidth().padding(top = 2.dp, bottom = 14.dp)) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .widthIn(min = 340.dp, max = 640.dp)
            .shadow(18.dp, pill)
            .clip(pill)
            .background(RoonSurfaceVariant)
            .border(1.dp, Color.White.copy(alpha = 0.10f), pill)
            .height(60.dp)
            .padding(horizontal = 8.dp),
    ) {
        // Art and titles are one target (OK opens Now Playing), lit when focused: as two bare
        // clickables they took focus twice over with nothing to show where it had gone.
        var trackFocused by remember { mutableStateOf(false) }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = 10.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(if (trackFocused) RoonAccent else Color.Transparent)
                .onFocusState { trackFocused = it }
                .clickable(onClick = onOpenNowPlaying)
                .padding(2.dp),
        ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(22.dp)),
        ) {
            AlbumArt(imageKey = np?.imageKey, sizePx = 128, fetch = fetchArt, modifier = Modifier)
        }
        Column(
            modifier = Modifier
                .padding(start = 12.dp, end = 16.dp)
                .weight(1f, fill = false),
        ) {
            Text(
                text = lines?.line1 ?: "Nothing playing",
                color = RoonTextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!artistLine.isNullOrEmpty()) {
                Text(
                    text = artistLine,
                    color = if (trackFocused) Color.White else RoonTextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BarButton(Icons.Filled.Speaker, "Zones", onOpenZones)
            BarButton(
                icon = if (zone?.isPlaying == true) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                label = "Play/Pause",
                onClick = onPlayPause,
                accent = true,
            )
            BarButton(Icons.Filled.SkipNext, "Next", onNext)
        }
    }
    }
}

@Composable
private fun BarButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    accent: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> RoonAccent
        accent -> Color.White.copy(alpha = 0.10f)
        else -> Color.Transparent
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .onFocusState { focused = it }
            .clickable(onClick = onClick),
    ) {
        androidx.compose.material3.Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (focused) Color.White else RoonTextPrimary,
            modifier = Modifier.size(22.dp),
        )
    }
}
