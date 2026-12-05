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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.spotify.SpotifyImportViewModel
import moe.rukamori.archivetune.tidal.TidalTokenInfo
import moe.rukamori.archivetune.ui.theme.YumaIcons

@Composable
fun TidalTokenModal(
    viewModel: SpotifyImportViewModel,
    onDismiss: () -> Unit,
) {
    val state by viewModel.tidalTokens.collectAsStateWithLifecycle()
    var inputText by remember { mutableStateOf("") }
    var labelText by remember { mutableStateOf("") }
    var isHiRes by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    var previewToken: TidalTokenInfo? by remember { mutableStateOf(null) }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier
                .width(800.dp)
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
                            text = stringResource(R.string.tidal_token_title),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${state.tokens.size} tokens • ${if (state.hasValidToken) "Active" else "None Active"} • Hi-Res: ${if (state.hasHiResToken) "Yes" else "No"}",
                            fontSize = 12.sp,
                            color = Color.Gray,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(YumaIcons.Close, contentDescription = "Close")
                    }
                }

                // Token List
                if (state.tokens.isNotEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        elevation = 0.dp,
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            items(state.tokens) { token ->
                                TokenListItem(
                                    token = token,
                                    onRemove = {
                                        // TODO: Implement token removal
                                    },
                                )
                            }
                        }
                    }
                }

                // Add Token Section
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.tidal_token_add_instruction),
                        fontSize = 14.sp,
                        color = Color.Gray,
                    )

                    TextField(
                        value = labelText,
                        onValueChange = { labelText = it },
                        label = { Text("Session Name (optional)") },
                        placeholder = { Text("My TIDAL Account") },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(8.dp))

                    TextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        label = { Text("Bearer Token or JSON") },
                        placeholder = { Text("Paste Bearer eyJ... or full JSON") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 5,
                    )

                    androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = isHiRes,
                            onCheckedChange = { isHiRes = it },
                        )
                        Text(
                            text = "Hi-Res 24-bit token (cid 13319)",
                            fontSize = 12.sp,
                        )
                    }

                    if (inputText.isNotBlank()) {
                        previewToken = moe.rukamori.archivetune.tidal.TidalToken.parseTidalTokenPayload(inputText)
                        val info = previewToken!!
                        val expiry = moe.rukamori.archivetune.tidal.TidalToken.tokenExpirySummary(info)

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = androidx.compose.material3.CardDefaults.cardColors(
                                containerColor = if (!info.isValid) Color.Red.copy(alpha = 0.1f)
                                else if (info.expiresAt != null && (info.expiresAt!! - System.currentTimeMillis() / 1000) <= 300) Color.Orange.copy(alpha = 0.1f)
                                else Color.Green.copy(alpha = 0.1f),
                            ),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                            ) {
                                Text(
                                    text = if (!info.isValid) "Invalid Token"
                                    else "${info.sourceFormat.name} • $expiry • ${info.countryCode ?: "BR"}",
                                    fontSize = 12.sp,
                                    color = if (!info.isValid) Color.Red
                                    else if (info.expiresAt != null && (info.expiresAt!! - System.currentTimeMillis() / 1000) <= 300) Color.Orange
                                    else Color.Green,
                                )
                                if (info.tierRole == moe.rukamori.archivetune.tidal.TierRole.HIRES_24BIT) {
                                    Text(
                                        text = "Hi-Res 24-bit token detected",
                                        fontSize = 11.sp,
                                        color = Color.Green,
                                    )
                                }
                                if (info.refreshToken != null) {
                                    Text(
                                        text = "Refresh token detected - will auto-renew",
                                        fontSize = 11.sp,
                                        color = Color.Green,
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            viewModel.saveTidalToken(inputText, isHiRes)
                            inputText = ""
                            labelText = ""
                        },
                        enabled = inputText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Add to Pool")
                    }
                }

                // Footer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (state.tokens.isNotEmpty()) {
                        Button(onClick = {
                            // TODO: Clear all tokens
                        }) {
                            Text("Disconnect All")
                        }
                    }
                    Button(onClick = onDismiss) {
                        Text("Done")
                    }
                }
            }
        }
    }
}

@Composable
fun TokenListItem(
    token: TidalTokenInfo,
    onRemove: () -> Unit,
) {
    val expiry = moe.rukamori.archivetune.tidal.TidalToken.tokenExpirySummary(token)

    Card(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = if (!token.isValid) Color.Red.copy(alpha = 0.05f)
            else if (token.expiresAt != null && (token.expiresAt!! - System.currentTimeMillis() / 1000) <= 300) Color.Orange.copy(alpha = 0.05f)
            else Color.Transparent,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = token.sourceFormat.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "$expiry • ${token.countryCode ?: "BR"}",
                    fontSize = 11.sp,
                    color = Color.Gray,
                )
                if (token.tierRole == moe.rukamori.archivetune.tidal.TierRole.HIRES_24BIT) {
                    Text(
                        text = "Hi-Res 24-bit",
                        fontSize = 11.sp,
                        color = Color.Green,
                    )
                }
                if (token.refreshToken != null) {
                    Text(
                        text = "Auto-renew enabled",
                        fontSize = 11.sp,
                        color = Color.Green,
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (token.expiresAt != null && (token.expiresAt!! - System.currentTimeMillis() / 1000) <= 300) {
                    androidx.compose.material3.Icon(
                        androidx.compose.material.icons.Icons.Default.Warning,
                        contentDescription = "Expiring soon",
                        tint = Color.Orange,
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(androidx.compose.material.icons.Icons.Default.Delete, contentDescription = "Remove")
                }
            }
        }
    }
}