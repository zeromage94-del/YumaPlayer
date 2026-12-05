/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.spotify

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.constants.DownloadLocationUriKey
import moe.rukamori.archivetune.tidal.TidalApiClient
import moe.rukamori.archivetune.tidal.TidalAuthManager
import moe.rukamori.archivetune.tidal.TidalDeviceAuthSession
import moe.rukamori.archivetune.tidal.TidalDevicePollResponse
import moe.rukamori.archivetune.tidal.TidalNetworkEngine
import moe.rukamori.archivetune.tidal.TidalTokenInfo
import moe.rukamori.archivetune.utils.dataStore
import moe.rukamori.archivetune.utils.getAsync
import javax.inject.Inject

@Immutable
data class SpotifyImportState(
    val isLoading: Boolean = false,
    val importedTracks: List<ImportedTrack> = emptyList(),
    val error: String? = null,
    val progress: String? = null,
)

@Immutable
data class ImportedTrack(
    val spotifyTrack: SpotifyTrack,
    val tidalMatch: moe.rukamori.archivetune.tidal.TidalTrack? = null,
    val matchConfidence: Double = 0.0,
    val matchMethod: MatchMethod = MatchMethod.NONE,
    val isSelected: Boolean = true,
)

enum class MatchMethod {
    ISRC_EXACT,
    TITLE_ARTIST_DURATION,
    FUZZY,
    NONE,
}

@Immutable
data class TidalTokenState(
    val tokens: List<TidalTokenInfo> = emptyList(),
    val hasValidToken: Boolean = false,
    val hasHiResToken: Boolean = false,
)

@HiltViewModel
class SpotifyImportViewModel @Inject constructor(
    private val playlistImporter: SpotifyPlaylistImporter,
    private val secureVault: moe.rukamori.archivetune.security.SecureVault,
    private val tidalAuthManager: TidalAuthManager,
) : ViewModel() {

    private val _state = MutableStateFlow(SpotifyImportState())
    val state: StateFlow<SpotifyImportState> = _state.asStateFlow()

    private val _tidalTokens = MutableStateFlow<TidalTokenState>(TidalTokenState())
    val tidalTokens: StateFlow<TidalTokenState> = _tidalTokens.asStateFlow()

    private var importJob: Job? = null

    init {
        loadTidalTokens()
    }

    private fun loadTidalTokens() {
        viewModelScope.launch {
            val tokens = mutableListOf<TidalTokenInfo>()
            var hasValid = false
            var hasHiRes = false

            // Load primary token
            val primaryToken = dataStore.getAsync("tidal_primary_token", "").await()
            if (primaryToken.isNotBlank()) {
                val decrypted = secureVault.decryptSecret(primaryToken).await()
                if (decrypted.isNotBlank()) {
                    val tokenInfo = moe.rukamori.archivetune.tidal.TidalToken.parseTidalTokenPayload(decrypted)
                    tokens.add(tokenInfo)
                    if (tokenInfo.isValid) hasValid = true
                    if (tokenInfo.tierRole == moe.rukamori.archivetune.tidal.TierRole.HIRES_24BIT) hasHiRes = true
                }
            }

            // Load hires token
            val hiresToken = dataStore.getAsync("tidal_hires_token", "").await()
            if (hiresToken.isNotBlank()) {
                val decrypted = secureVault.decryptSecret(hiresToken).await()
                if (decrypted.isNotBlank()) {
                    val tokenInfo = moe.rukamori.archivetune.tidal.TidalToken.parseTidalTokenPayload(decrypted)
                    tokens.add(tokenInfo)
                    if (tokenInfo.isValid) hasValid = true
                    if (tokenInfo.tierRole == moe.rukamori.archivetune.tidal.TierRole.HIRES_24BIT) hasHiRes = true
                }
            }

            _tidalTokens.value = TidalTokenState(
                tokens = tokens,
                hasValidToken = hasValid,
                hasHiResToken = hasHiRes,
            )
        }
    }

    fun saveTidalToken(tokenInput: String, isHiRes: Boolean) {
        viewModelScope.launch {
            val tokenInfo = moe.rukamori.archivetune.tidal.TidalToken.parseTidalTokenPayload(tokenInput)
            if (!tokenInfo.isValid) {
                _state.value = _state.value.copy(error = "Token inválido")
                return@launch
            }

            val encrypted = secureVault.encryptSecret(tokenInput).await()
            val key = if (isHiRes) "tidal_hires_token" else "tidal_primary_token"
            dataStore.editAsync { prefs ->
                prefs[key] = encrypted
            }.await()

            loadTidalTokens()
            _state.value = _state.value.copy(error = null)
        }
    }

    fun importPlaylist(playlistUrl: String) {
        importJob?.cancel()
        importJob = viewModelScope.launch {
            _state.value = _state.value.copy(isLoading = true, error = null, progress = "Buscando playlist...")

            val tidalToken = dataStore.getAsync("tidal_primary_token", "").await()
            val hiresToken = dataStore.getAsync("tidal_hires_token", "").await()
            val primaryToken = if (tidalToken.isNotBlank()) secureVault.decryptSecret(tidalToken).await() else ""
            val hiresDecrypted = if (hiresToken.isNotBlank()) secureVault.decryptSecret(hiresToken).await() else ""

            val tidalClient = if (primaryToken.isNotBlank()) TidalApiClient(primaryToken, "BR") else null

            val importer = if (tidalClient != null) {
                SpotifyPlaylistImporter("", tidalClient)
            } else {
                playlistImporter
            }

            _state.value = _state.value.copy(progress = "Importando faixas...")
            val tracks = importer.importPlaylist(playlistUrl)

            _state.value = _state.value.copy(
                isLoading = false,
                importedTracks = tracks,
                progress = "${tracks.size} faixas importadas",
            )
        }
    }

    fun toggleTrackSelection(index: Int) {
        _state.value = _state.value.copy(
            importedTracks = _state.value.importedTracks.mapIndexed { i, track ->
                if (i == index) track.copy(isSelected = !track.isSelected) else track
            }
        )
    }

    fun selectAll() {
        _state.value = _state.value.copy(
            importedTracks = _state.value.importedTracks.map { it.copy(isSelected = true) }
        )
    }

    fun deselectAll() {
        _state.value = _state.value.copy(
            importedTracks = _state.value.importedTracks.map { it.copy(isSelected = false) }
        )
    }

    fun downloadSelected(quality: FlacQuality = FlacQuality.HI_RES) {
        val selectedTracks = _state.value.importedTracks.filter { it.isSelected && it.tidalMatch != null }
        if (selectedTracks.isEmpty()) return

        _state.value = _state.value.copy(progress = "Iniciando downloads...")

        val tidalToken = dataStore.getAsync("tidal_primary_token", "").await()
        val hiresToken = dataStore.getAsync("tidal_hires_token", "").await()
        val primaryToken = if (tidalToken.isNotBlank()) secureVault.decryptSecret(tidalToken).await() else ""
        val hiresDecrypted = if (hiresToken.isNotBlank()) secureVault.decryptSecret(hiresToken).await() else ""

        if (primaryToken.isBlank()) {
            _state.value = _state.value.copy(error = "Nenhum token TIDAL configurado")
            return
        }

        for (track in selectedTracks) {
            val tidalTrack = track.tidalMatch!!
            val workData = androidx.work.Data.Builder()
                .putString("tidalId", tidalTrack.id)
                .putString("title", tidalTrack.title)
                .putString("artist", tidalTrack.artist)
                .putString("album", tidalTrack.album)
                .putString("quality", quality.name)
                .putString("tidalToken", primaryToken)
                .putString("coverUrl", tidalTrack.coverUrl ?: "")
                .putString("isrc", tidalTrack.isrc ?: "")
                .putInt("trackNumber", 0)
                .putInt("year", 0)
                .build()

            if (hiresDecrypted.isNotBlank() && quality == FlacQuality.HI_RES) {
                workData.putString("hiresToken", hiresDecrypted)
            }

            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                .build()

            val request = androidx.work.OneTimeWorkRequestBuilder<TidalDownloadWorker>()
                .setConstraints(constraints)
                .setInputData(workData)
                .build()

            androidx.work.WorkManager.getInstance(context).enqueueUniqueWork(
                "tidal_download_${tidalTrack.id}",
                androidx.work.ExistingWorkPolicy.KEEP,
                request
            )
        }

        _state.value = _state.value.copy(progress = "${selectedTracks.size} downloads enfileirados")
    }

    // TIDAL 5-letter code login flow
    private var deviceAuthJob: Job? = null

    fun startTidalDeviceAuth(profile: String = "lossless_primary") {
        deviceAuthJob?.cancel()
        _state.value = _state.value.copy(progress = "Gerando código TIDAL...")
        deviceAuthJob = viewModelScope.launch {
            try {
                val session = tidalAuthManager.startDeviceAuth(profile)
                _state.value = _state.value.copy(
                    progress = "Código gerado! Abra ${session.verificationUriComplete} e insira: ${session.userCode}"
                )
                pollTidalDeviceAuth(session)
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = "Falha ao gerar código: ${e.message}")
            }
        }
    }

    private fun pollTidalDeviceAuth(session: TidalDeviceAuthSession) {
        viewModelScope.launch {
            var remaining = session.expiresIn
            while (remaining > 0) {
                _state.value = _state.value.copy(
                    progress = "Aguardando autorização... (${remaining / 60}:${"%02d".format(remaining % 60)})"
                )
                val result = tidalAuthManager.pollDeviceAuth(session.deviceCode, session.clientProfile)
                when (result.status) {
                    "authorized" -> {
                        if (result.access_token != null) {
                            val payload = jsonEncodeTokenResponse(result, session.clientProfile)
                            saveTidalToken(payload, session.clientProfile == "hires_24bit")
                            _state.value = _state.value.copy(
                                progress = if (session.clientProfile == "hires_24bit")
                                    "Sessão Hi-Res 24-bit conectada!"
                                else "Conta TIDAL conectada com sucesso!"
                            )
                        }
                        return@launch
                    }
                    "expired", "error" -> {
                        _state.value = _state.value.copy(
                            error = result.error ?: "Autorização cancelada ou expirada"
                        )
                        return@launch
                    }
                }
                kotlinx.coroutines.delay(1000)
                remaining -= 1
            }
            _state.value = _state.value.copy(error = "O código expirou antes da confirmação. Gere um novo código.")
        }
    }

    private fun jsonEncodeTokenResponse(
        result: TidalDevicePollResponse,
        clientProfile: String
    ): String {
        val tierRole = if (clientProfile == "hires_24bit") "hires_24bit" else "lossless_primary"
        return kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.json.JsonObject(
                mapOf(
                    "token" to kotlinx.serialization.json.JsonPrimitive(result.access_token!!),
                    "refresh_token" to kotlinx.serialization.json.JsonPrimitive(result.refresh_token ?: ""),
                    "expires_at" to kotlinx.serialization.json.JsonPrimitive(result.expires_at!!),
                    "user_id" to kotlinx.serialization.json.JsonPrimitive(result.user_id ?: ""),
                    "country_code" to kotlinx.serialization.json.JsonPrimitive(result.country_code ?: "BR"),
                    "tierRole" to kotlinx.serialization.json.JsonPrimitive(tierRole),
                )
            )
        )
    }

    fun cancelTidalDeviceAuth() {
        deviceAuthJob?.cancel()
        _state.value = _state.value.copy(progress = null)
    }
}