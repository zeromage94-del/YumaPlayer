/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.tidal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonConfiguration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class TidalApiKeyEntry(
    val id: String,
    val label: String,
    val tokenInfo: TidalTokenInfo,
    val status: KeyStatus = KeyStatus.STANDBY,
    val priority: Int = 0,
    val failureCount: Int = 0,
    val cooldownUntil: Long? = null,
    val lastUsedAt: Long? = null,
    val lastError: String? = null,
) {
    companion object {
        fun create(
            label: String,
            tokenInfo: TidalTokenInfo,
            priority: Int,
            nowSec: Long = System.currentTimeMillis() / 1000,
        ): TidalApiKeyEntry {
            val expiry = checkTokenExpirationRealtime(tokenInfo, nowSec)
            val status = when {
                !tokenInfo.isValid -> KeyStatus.INVALID
                expiry.expired -> KeyStatus.EXPIRED
                else -> KeyStatus.STANDBY
            }
            return TidalApiKeyEntry(
                id = "tkey-${System.currentTimeMillis()}-${(Math.random() * 10000).toInt()}",
                label = label.trim().takeIf { it.isNotEmpty() } ?: "Chave TIDAL #${priority + 1}",
                tokenInfo = tokenInfo,
                status = status,
                priority = priority,
                failureCount = 0,
                lastError = if (expiry.expired) "Token expirado detectado na validação." else null,
            )
        }
    }
}

enum class KeyStatus {
    ACTIVE,
    STANDBY,
    COOLDOWN,
    EXPIRED,
    INVALID,
}

@Serializable
data class TidalFailoverEvent(
    val id: String,
    val timestamp: String,
    val keyLabel: String,
    val action: FailoverAction,
    val reason: String,
    val statusCode: Int? = null,
)

enum class FailoverAction {
    SELECTED,
    EXPIRED_SKIP,
    COOLDOWN_SKIP,
    FAILOVER,
    RECOVERED,
    EXHAUSTED,
}

@Serializable
data class PreflightResult(
    val key: TidalApiKeyEntry?,
    val updatedPool: List<TidalApiKeyEntry>,
    val events: List<TidalFailoverEvent>,
    val switchedFromLabel: String? = null,
    val warning: String? = null,
)

@Serializable
data class FailoverExecutionResult<T>(
    val data: T,
    val usedKey: TidalApiKeyEntry,
    val updatedPool: List<TidalApiKeyEntry>,
    val events: List<TidalFailoverEvent>,
    val attempts: Int,
    val failedOver: Boolean,
)

@Serializable
data class TokenExpiryCheck(
    val expired: Boolean,
    val expiringSoon: Boolean,
    val remainingSec: Long?,
    val needsRenewal: Boolean,
)

class TidalHttpError(
    val statusCode: Int,
    message: String,
) : Exception(message)

object TidalNetworkEngine {
    private const val DEFAULT_EXPIRY_SAFETY_BUFFER_SEC = 300L
    private const val RATE_LIMIT_COOLDOWN_MS = 45_000L
    private const val SERVER_ERROR_COOLDOWN_MS = 15_000L

    fun checkTokenExpirationRealtime(
        info: TidalTokenInfo,
        nowSec: Long = System.currentTimeMillis() / 1000,
        safetyBufferSec: Long = DEFAULT_EXPIRY_SAFETY_BUFFER_SEC,
    ): TokenExpiryCheck {
        if (!info.isValid) {
            return TokenExpiryCheck(true, false, 0, true)
        }
        if (info.expiresAt == null) {
            return TokenExpiryCheck(false, false, null, false)
        }
        val remainingSec = info.expiresAt!! - nowSec
        val expired = remainingSec <= 0
        val expiringSoon = !expired && remainingSec <= safetyBufferSec
        return TokenExpiryCheck(
            expired = expired,
            expiringSoon = expiringSoon,
            remainingSec = remainingSec,
            needsRenewal = expired || expiringSoon,
        )
    }

    fun dedupeAndMergeTidalKey(
        pool: List<TidalApiKeyEntry>,
        incoming: TidalApiKeyEntry,
    ): Pair<List<TidalApiKeyEntry>, Boolean> {
        val existingIdx = pool.indexOfFirst { it.tokenInfo.token == incoming.tokenInfo.token }
        if (existingIdx != -1) {
            val updated = pool.mapIndexed { idx, k ->
                if (idx == existingIdx) {
                    k.copy(
                        label = incoming.label.takeIf { it.isNotBlank() } ?: k.label,
                        tokenInfo = incoming.tokenInfo,
                        status = incoming.status,
                        failureCount = incoming.failureCount,
                        cooldownUntil = incoming.cooldownUntil,
                        lastError = incoming.lastError,
                    )
                } else k
            }
            return updated to true
        }
        val appended = (pool + incoming).mapIndexed { idx, k -> k.copy(priority = idx) }
        return appended to false
    }

    fun preflightSelectTidalKey(
        pool: List<TidalApiKeyEntry>,
        nowMs: Long = System.currentTimeMillis(),
        safetyBufferSec: Long = DEFAULT_EXPIRY_SAFETY_BUFFER_SEC,
    ): PreflightResult {
        val nowSec = nowMs / 1000
        val events = mutableListOf<TidalFailoverEvent>()
        val previousActive = pool.find { it.status == KeyStatus.ACTIVE }

        val sorted = pool.sortedBy { it.priority }.toMutableList()
        var selected: TidalApiKeyEntry? = null
        var switchedFromLabel: String? = null
        var warning: String? = null

        for (entry in sorted) {
            if (!entry.tokenInfo.isValid) {
                entry.status = KeyStatus.INVALID
                continue
            }
            if (entry.status == KeyStatus.EXPIRED) continue

            val expiry = checkTokenExpirationRealtime(entry.tokenInfo, nowSec, safetyBufferSec)
            if (expiry.expired) {
                events.add(makeEvent(
                    entry.label,
                    FailoverAction.EXPIRED_SKIP,
                    "Token expirado detectado na verificação pré-requisição — failover acionado."
                ))
                entry.status = KeyStatus.EXPIRED
                entry.lastError = "Token expirado — renove via DevTools ou auth.json."
                continue
            }

            if (entry.cooldownUntil != null && entry.cooldownUntil!! > nowMs) {
                entry.status = KeyStatus.COOLDOWN
                val waitSec = ((entry.cooldownUntil!! - nowMs + 999) / 1000).coerceAtLeast(1)
                events.add(makeEvent(
                    entry.label,
                    FailoverAction.COOLDOWN_SKIP,
                    "Em cooldown após rate-limit (${waitSec}s restantes) — pulando para chave reserva."
                ))
                continue
            } else if (entry.status == KeyStatus.COOLDOWN &&
                (entry.cooldownUntil == null || entry.cooldownUntil!! <= nowMs)) {
                entry.cooldownUntil = null
                entry.status = KeyStatus.STANDBY
                events.add(makeEvent(entry.label, FailoverAction.RECOVERED, "Cooldown finalizado — chave disponível novamente."))
            }

            if (selected == null) {
                entry.status = KeyStatus.ACTIVE
                selected = entry
                if (expiry.expiringSoon && expiry.remainingSec != null) {
                    warning = "${entry.label} expira em ${kotlin.math.max(1, (expiry.remainingSec!! + 59) / 60)} min — adicione uma chave reserva."
                }
            } else {
                entry.status = KeyStatus.STANDBY
            }
        }

        if (selected != null && previousActive != null && previousActive.id != selected.id) {
            switchedFromLabel = previousActive.label
            events.add(makeEvent(
                selected.label,
                FailoverAction.FAILOVER,
                "Failover automático: ${previousActive.label} → ${selected.label}."
            ))
        } else if (selected == null && sorted.isNotEmpty()) {
            events.add(makeEvent(
                "Pool TIDAL",
                FailoverAction.EXHAUSTED,
                "Nenhuma chave TIDAL válida disponível (todas expiradas ou em cooldown)."
            ))
        }

        return PreflightResult(
            key = selected,
            updatedPool = sorted,
            events = events,
            switchedFromLabel = switchedFromLabel,
            warning = warning,
        )
    }

    private fun makeEvent(
        keyLabel: String,
        action: FailoverAction,
        reason: String,
        statusCode: Int? = null,
    ): TidalFailoverEvent {
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        return TidalFailoverEvent(
            id = "ev-${System.currentTimeMillis()}-${(Math.random() * 10000).toInt()}",
            timestamp = timestamp,
            keyLabel = keyLabel,
            action = action,
            reason = reason,
            statusCode = statusCode,
        )
    }

    fun selectTidalKeyForTier(
        pool: List<TidalApiKeyEntry>,
        tier: Tier,
        nowMs: Long = System.currentTimeMillis(),
        safetyBufferSec: Long = DEFAULT_EXPIRY_SAFETY_BUFFER_SEC,
    ): PreflightResult {
        val preflight = preflightSelectTidalKey(pool, nowMs, safetyBufferSec)
        val healthy = preflight.updatedPool.filter { it.status == KeyStatus.ACTIVE || it.status == KeyStatus.STANDBY }
        if (healthy.size <= 1) return preflight

        val preferred = when (tier) {
            Tier.HI_RES_LOSSLESS -> healthy.find { it.tokenInfo.tierRole == TierRole.HIRES_24BIT } ?: preflight.key
            Tier.LOSSLESS, Tier.SEARCH -> healthy.find {
                it.tokenInfo.tierRole == TierRole.LOSSLESS_PRIMARY && !it.tokenInfo.lossless16Blocked
            } ?: preflight.key
        }

        return preflight.copy(key = preferred)
    }

    suspend fun <T> executeTidalRequestWithFailover(
        initialPool: List<TidalApiKeyEntry>,
        requestFn: suspend (TidalApiKeyEntry) -> T,
        nowMs: Long = System.currentTimeMillis(),
        safetyBufferSec: Long = DEFAULT_EXPIRY_SAFETY_BUFFER_SEC,
    ): FailoverExecutionResult<T> {
        var currentPool = initialPool.map { it.copy() }
        val allEvents = mutableListOf<TidalFailoverEvent>()
        val attemptedIds = mutableSetOf<String>()
        var attempts = 0
        var failedOver = false

        while (true) {
            val preflight = preflightSelectTidalKey(
                currentPool.filter { !attemptedIds.contains(it.id) },
                nowMs,
                safetyBufferSec,
            )
            allEvents.addAll(preflight.events)
            if (preflight.switchedFromLabel != null) {
                failedOver = true
            }

            val byId = preflight.updatedPool.associateBy { it.id }
            currentPool = currentPool.map { byId[it.id] ?: it }

            val candidate = preflight.key
            if (candidate == null || attemptedIds.contains(candidate.id)) {
                allEvents.add(makeEvent(
                    "Pool TIDAL",
                    FailoverAction.EXHAUSTED,
                    "Todas as chaves TIDAL falharam, expiraram ou estão em cooldown."
                ))
                throw TidalHttpError(
                    401,
                    "Todas as chaves TIDAL expiraram ou falharam. Adicione um novo token no modal ou use o modo Spotify 320 kbps."
                )
            }

            attemptedIds.add(candidate.id)
            attempts++

            try {
                val data = requestFn(candidate)
                currentPool = currentPool.map { k ->
                    if (k.id == candidate.id) {
                        k.copy(
                            status = KeyStatus.ACTIVE,
                            lastUsedAt = nowMs,
                            lastError = null,
                        )
                    } else if (k.status == KeyStatus.ACTIVE) {
                        k.copy(status = KeyStatus.STANDBY)
                    } else k
                }
                allEvents.add(makeEvent(candidate.label, FailoverAction.SELECTED, "Requisição concluída com ${candidate.label}."))
                return FailoverExecutionResult(
                    data = data,
                    usedKey = currentPool.find { it.id == candidate.id } ?: candidate,
                    updatedPool = currentPool,
                    events = allEvents,
                    attempts = attempts,
                    failedOver = failedOver || attempts > 1,
                )
            } catch (err: Exception) {
                val statusCode = when (err) {
                    is TidalHttpError -> err.statusCode
                    else -> 500
                }
                val errMsg = err.message ?: "Erro de rede TIDAL"

                val isAuthFailure = statusCode == 401 || statusCode == 403
                val isRateLimit = statusCode == 429
                val isTransientServer = statusCode in 500..599

                if (isAuthFailure || isRateLimit || isTransientServer) {
                    failedOver = true
                    currentPool = currentPool.map { k ->
                        if (k.id != candidate.id) return@map k
                        if (isAuthFailure) {
                            k.copy(
                                status = KeyStatus.EXPIRED,
                                failureCount = k.failureCount + 1,
                                lastError = "HTTP $statusCode: Token recusado/expirado pelo TIDAL.",
                            )
                        } else {
                            val cooldownMs = if (isRateLimit) RATE_LIMIT_COOLDOWN_MS else SERVER_ERROR_COOLDOWN_MS
                            k.copy(
                                status = KeyStatus.COOLDOWN,
                                failureCount = k.failureCount + 1,
                                cooldownUntil = nowMs + cooldownMs,
                                lastError = if (isRateLimit) {
                                    "HTTP 429: Limite de requisições — em cooldown (${cooldownMs / 1000}s)."
                                } else {
                                    "HTTP $statusCode: Instabilidade temporária do servidor TIDAL."
                                },
                            )
                        }
                    }
                    allEvents.add(makeEvent(
                        candidate.label,
                        FailoverAction.FAILOVER,
                        "Falha HTTP $statusCode ($errMsg) — alternando para próxima chave do pool.",
                        statusCode
                    ))
                    continue
                }
                throw err
            }
        }
    }
}

enum class Tier {
    HI_RES_LOSSLESS,
    LOSSLESS,
    SEARCH,
}