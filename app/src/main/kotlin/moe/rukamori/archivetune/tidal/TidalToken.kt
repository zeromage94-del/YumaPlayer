/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.tidal

import android.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonConfiguration
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonParser
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.TimeUnit

@Serializable
data class TidalTokenInfo(
    val token: String = "",
    val refreshToken: String? = null,
    val tierRole: TierRole? = null,
    val uid: String? = null,
    val countryCode: String? = null,
    val expiresAt: Long? = null,
    val clientId: Int? = null,
    val lossless16Blocked: Boolean = false,
    val isValid: Boolean = false,
    val sourceFormat: SourceFormat = SourceFormat.RAW,
) {
    companion object {
        private val json = Json(JsonConfiguration.Stable.copy(isLenient = true, ignoreUnknownKeys = true))

        fun parseTidalTokenBundle(rawInput: String): List<ParsedTidalBundleItem> {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return emptyList()

            val obj = extractEmbeddedJson(trimmed)
            if (obj != null) {
                val nestedAuth = (obj["auth"]?.jsonPrimitive?.content
                    ?.let { json.parseFromString(JsonObject.serializer(), it) }
                    ?: obj) as JsonObject

                val uid = (nestedAuth["user_id"] ?: nestedAuth["uid"])?.jsonPrimitive?.content
                    ?.toString()
                val countryCode = (nestedAuth["country_code"] ?: nestedAuth["cc"])?.jsonPrimitive?.content
                    ?.toString()?.uppercase()
                val primaryExpires = (nestedAuth["expires_at"] ?: nestedAuth["expires"])?.jsonPrimitive?.content
                    ?.toLongOrNull()
                val primaryRefresh = nestedAuth["refresh_token"]?.jsonPrimitive?.content
                    ?.takeIf { it.length > 10 }

                val results = mutableListOf<ParsedTidalBundleItem>()

                val candidatePrimary = (nestedAuth["token"] ?: nestedAuth["access_token"] ?: nestedAuth["accessToken"]
                    ?: obj["token"] ?: obj["access_token"])?.jsonPrimitive?.content
                if (candidatePrimary != null && candidatePrimary.length > 10) {
                    val info = enrichTokenInfo(candidatePrimary, mapOf(
                        "sourceFormat" to "json",
                        "refreshToken" to primaryRefresh,
                        "tierRole" to "lossless_primary",
                        "uid" to uid,
                        "countryCode" to countryCode,
                        "expiresAt" to primaryExpires,
                    ))
                    if (info.isValid) {
                        results.add(ParsedTidalBundleItem(
                            suggestedLabel = if (info.clientId == 13319)
                                "Chave Hi-Res 24-bit (cid 13319)"
                            else "Chave Principal LOSSLESS${info.clientId?.let { " (cid $it)" } ?: ""}",
                            info = info,
                        ))
                    }
                }

                val candidateHiRes = (nestedAuth["hires_token"] ?: obj["hires_token"])?.jsonPrimitive?.content
                if (candidateHiRes != null && candidateHiRes.length > 10) {
                    val hiresExpires = (nestedAuth["hires_expires"] ?: obj["hires_expires"])?.jsonPrimitive?.content?.toLongOrNull()
                        ?: primaryExpires
                    val hiresRefresh = (nestedAuth["hires_refresh_token"] ?: obj["hires_refresh_token"])?.jsonPrimitive?.content
                        ?.takeIf { it.length > 10 }

                    val hiresInfo = enrichTokenInfo(candidateHiRes, mapOf(
                        "sourceFormat" to "json",
                        "refreshToken" to hiresRefresh,
                        "tierRole" to "hires_24bit",
                        "uid" to uid,
                        "countryCode" to countryCode,
                        "expiresAt" to hiresExpires,
                    ))
                    if (hiresInfo.isValid) {
                        results.add(ParsedTidalBundleItem(
                            suggestedLabel = "Chave Hi-Res 24-bit${hiresInfo.clientId?.let { " (cid $it)" } ?: ""}",
                            info = hiresInfo,
                        ))
                    }
                }

                if (results.isNotEmpty()) return results
            }

            // Fallback: raw Bearer JWT or first JWT token found in text
            val jwtMatch = """eyJ[A-Za-z0-9_-]+\.eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""".toRegex().find(trimmed)
            val candidateRaw = jwtMatch?.value ?: trimmed
            val single = enrichTokenInfo(candidateRaw, mapOf("sourceFormat" to "raw"))
            if (!single.isValid) return emptyList()
            return listOf(ParsedTidalBundleItem(
                suggestedLabel = if (single.clientId == 13319)
                    "Chave Hi-Res 24-bit (cid 13319)"
                else "Chave Principal${single.clientId?.let { " (cid $it)" } ?: ""}",
                info = single,
            ))
        }

        private fun extractEmbeddedJson(raw: String): JsonObject? {
            val firstBrace = raw.indexOf('{')
            val lastBrace = raw.lastIndexOf('}')
            if (firstBrace == -1 || lastBrace <= firstBrace) return null
            val candidate = raw.substring(firstBrace, lastBrace + 1)
            return try {
                val parsed = JsonParser.parseString(candidate)
                if (parsed is JsonObject) parsed else null
            } catch (e: Exception) {
                null
            }
        }

        private fun enrichTokenInfo(
            rawToken: String,
            meta: Map<String, Any?>
        ): TidalTokenInfo {
            val token = rawToken.trim()
                .replace(Regex("^Bearer\\s+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\.+$"), "")
            var sourceFormat = SourceFormat.valueOf(meta["sourceFormat"] as? String ?: "RAW")
            var uid = meta["uid"] as? String
            var countryCode = meta["countryCode"] as? String
            var expiresAt = meta["expiresAt"] as? Long
            var clientId: Int? = null

            val parts = token.split(".")
            if (parts.size == 3 && parts[1].length >= 8) {
                val payload = decodeBase64UrlJson(parts[1])
                if (payload != null) {
                    if (sourceFormat == SourceFormat.RAW) sourceFormat = SourceFormat.JWT
                    payload["uid"]?.jsonPrimitive?.content?.let { uid = it.toString() }
                    payload["cc"]?.jsonPrimitive?.content?.let { countryCode = it.toString().uppercase() }
                    payload["exp"]?.jsonPrimitive?.content?.let { expiresAt = it.toLong() }
                    payload["cid"]?.jsonPrimitive?.content?.let { clientId = it.toIntOrNull() }
                }
            }

            val isValid = token.length >= 20 && !Regex("\\s").containsMatchIn(token)
            val lossless16Blocked = clientId == 13319
            val tierRole = when {
                meta["tierRole"] == "hires_24bit" -> TierRole.HIRES_24BIT
                clientId == 13319 -> TierRole.HIRES_24BIT
                else -> TierRole.LOSSLESS_PRIMARY
            }

            return TidalTokenInfo(
                token = token,
                refreshToken = meta["refreshToken"] as? String,
                tierRole = tierRole,
                uid = uid,
                countryCode = countryCode,
                expiresAt = expiresAt,
                clientId = clientId,
                lossless16Blocked = lossless16Blocked,
                isValid = isValid,
                sourceFormat = sourceFormat,
            )
        }

        private fun decodeBase64UrlJson(segment: String): JsonObject? {
            return try {
                val base64 = segment.replace('-', '+').replace('_', '/')
                val pad = if (base64.length % 4 == 0) "" else "=".repeat(4 - (base64.length % 4))
                val decoded = String(Base64.decode(base64 + pad, Base64.URL_SAFE or Base64.NO_WRAP))
                val parsed = JsonParser.parseString(decoded)
                if (parsed is JsonObject) parsed else null
            } catch (e: Exception) {
                null
            }
        }

        fun parseTidalTokenPayload(rawInput: String): TidalTokenInfo {
            val bundle = parseTidalTokenBundle(rawInput)
            return if (bundle.isNotEmpty()) bundle[0].info else TidalTokenInfo(
                isValid = false,
                sourceFormat = if (rawInput.trim().startsWith("{")) SourceFormat.JSON else SourceFormat.RAW,
            )
        }

        fun tokenExpirySummary(info: TidalTokenInfo, nowSec: Long = System.currentTimeMillis() / 1000): String {
            if (!info.isValid) return "Token inválido"
            if (info.expiresAt == null) return "Sessão ativa (validade não informada)"
            val remaining = info.expiresAt!! - nowSec
            if (remaining <= 0) return "Token expirado — renove o login TIDAL"
            val hours = remaining / 3600
            val mins = (remaining % 3600) / 60
            return if (hours >= 24) {
                val days = hours / 24
                "Expira em ${days}d ${hours % 24}h"
            } else {
                "Expira em ${hours}h ${mins}m"
            }
        }
    }
}

@Serializable
data class ParsedTidalBundleItem(
    val suggestedLabel: String,
    val info: TidalTokenInfo,
)

enum class TierRole {
    LOSSLESS_PRIMARY,
    HIRES_24BIT,
}

enum class SourceFormat {
    JWT,
    JSON,
    RAW,
}