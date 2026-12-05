/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.ui.modals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.placeholder
import coil3.request.ImageRequest
import coil3.transform.CircleCropTransformation
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.spotify.ImportedTrack
import moe.rukamori.archivetune.spotify.MatchMethod
import moe.rukamori.archivetune.spotify.SpotifyImportViewModel
import moe.rukamori.archivetune.tidal.FlacQuality
import moe.rukamori.archivetune.ui.theme.YumaIcons

@Composable
fun SpotifyImportModal(
    viewModel: SpotifyImportViewModel,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier
                .width(900.dp)
                .height(600.dp)
                .padding(24.dp),
            shape = RoundedCornerShape(16.dp),
            elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 8.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.spotify_import_title),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${state.importedTracks.size} tracks • ${state.importedTracks.count { it.tidalMatch != null }} matched",
                            fontSize = 12.sp,
                            color = Color.Gray,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(YumaIcons.Close, contentDescription = "Close")
                    }
                }

                // Progress/Error
                if (state.isLoading) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.CircularProgressIndicator()
                        androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(12.dp))
                        Text(state.progress ?: "Loading...", fontSize = 14.sp)
                    }
                }
                state.error?.let { error ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(error, fontSize = 14.sp, color = Color.Red)
                    }
                }

                // URL Input (when not loading)
                if (!state.isLoading && state.importedTracks.isEmpty()) {
                    var url by remember { mutableStateOf("") }
                    TextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Spotify Playlist URL") },
                        placeholder = { Text("https://open.spotify.com/playlist/...") },
                        modifier = Modifier.fillMaxWidth(),
                        leadingIcon = { Icon(YumaIcons.Search, contentDescription = "Search") },
                        trailingIcon = {
                            IconButton(onClick = { viewModel.importPlaylist(url) }) {
                                Icon(YumaIcons.Download, contentDescription = "Import")
                            }
                        },
                    )
                }

                // Track List
                if (state.importedTracks.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(state.importedTracks) { index, track ->
                            ImportedTrackItem(
                                track = track,
                                index = index + 1,
                                onSelectionChange = { viewModel.toggleTrackSelection(index) },
                            )
                        }
                    }

                    // Actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(onClick = { viewModel.selectAll() }) {
                                Text("Select All")
                            }
                            Button(onClick = { viewModel.deselectAll() }) {
                                Text("Deselect All")
                            }
                        }
                        Button(
                            onClick = {
                                viewModel.downloadSelected(FlacQuality.HI_RES)
                                onDismiss()
                            },
                            enabled = state.importedTracks.any { it.isSelected && it.tidalMatch != null },
                        ) {
                            Text("Download ${state.importedTracks.count { it.isSelected && it.tidalMatch != null }} Tracks")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImportedTrackItem(
    track: ImportedTrack,
    index: Int,
    onSelectionChange: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = track.isSelected,
                onCheckedChange = { onSelectionChange() },
            )

            AsyncImage(
                model = track.spotifyTrack.album?.images?.firstOrNull()?.url ?: track.tidalMatch?.coverUrl ?: "",
                contentDescription = "Cover",
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Crop,
                placeholder = { Icon(YumaIcons.MusicNote, contentDescription = "Music", modifier = Modifier.size(56.dp).background(Color.Gray)) },
            )

            Column(Modifier.weight(1f)) {
                Text(
                    text = track.spotifyTrack.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.TextOverflow.Ellipsis,
                )
                Text(
                    text = track.spotifyTrack.artists.joinToString(", ") { it.name },
                    fontSize = 12.sp,
                    color = Color.Gray,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.TextOverflow.Ellipsis,
                )
                if (track.tidalMatch != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MatchMethodBadge(method = track.matchMethod)
                        Text(
                            text = "${(track.matchConfidence * 100).toInt()}% match",
                            fontSize = 11.sp,
                            color = when (track.matchMethod) {
                                MatchMethod.ISRC_EXACT -> Color.Green
                                MatchMethod.TITLE_ARTIST_DURATION -> Color.Blue
                                MatchMethod.FUZZY -> Color.Orange
                                else -> Color.Gray
                            },
                        )
                        if (track.tidalMatch!!.isrc != null) {
                            Text(
                                text = "ISRC: ${track.tidalMatch!!.isrc}",
                                fontSize = 11.sp,
                                color = Color.Gray,
                            )
                        }
                    }
                } else {
                    Text(
                        text = "No TIDAL match found",
                        fontSize = 11.sp,
                        color = Color.Red,
                    )
                }
            }

            Text(
                text = index.toString(),
                fontSize = 12.sp,
                color = Color.Gray,
            )
        }
    }
}

@Composable
fun MatchMethodBadge(method: MatchMethod) {
    val (text, color) = when (method) {
        MatchMethod.ISRC_EXACT -> "ISRC ✓" to Color.Green
        MatchMethod.TITLE_ARTIST_DURATION -> "Title/Artist" to Color.Blue
        MatchMethod.FUZZY -> "Fuzzy" to Color.Orange
        MatchMethod.NONE -> "No Match" to Color.Gray
    }
    androidx.compose.material3.Text(
        text = text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = Color.White,
        modifier = Modifier
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .background(color.copy(alpha = 0.8f), RoundedCornerShape(4.dp)),
    )
}