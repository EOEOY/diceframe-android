package com.diceframe.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class LocalCardListResult(
    val cards: JSONArray,
    val source: String,
)

/**
 * Cross-origin character card vault bridge backed by the exact same
 * `diceframe_data/character_cards.json` store as the embedded DiceFrame Python backend.
 *
 * Single-writer concurrency invariant:
 * - When the embedded local Python engine is running (`READY`), all reads and writes go
 *   through loopback HTTP (`127.0.0.1:<port>/api/character-cards`) with the local owner
 *   token so Python holds its own `library_lock`.
 * - When in remote mode (embedded engine stopped), Kotlin reads directly and writes
 *   atomically via `character_cards.json.tmp` -> `character_cards.json` under a lock.
 */
class LocalCardVaultBridge(
    private val dataDir: File,
    private val localServerUrlProvider: () -> String?,
) {
    private val fileLock = ReentrantLock()

    private val cardsFile: File
        get() = File(dataDir, CARDS_FILENAME)

    private val localOwnerTokenFile: File
        get() = File(dataDir, LOCAL_TOKEN_FILENAME)

    fun listCards(): Result<LocalCardListResult> {
        val localUrl = localServerUrlProvider()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (localUrl != null) {
            return loopbackGetCards(localUrl).map { arr ->
                LocalCardListResult(cards = arr, source = "local_engine")
            }
        }
        return runCatching {
            val arr = fileLock.withLock { readCardsFromFile(cardsFile) }
            LocalCardListResult(cards = arr, source = "host_file")
        }
    }

    fun saveCard(card: JSONObject, overwriteId: String? = null): Result<JSONObject> {
        val clean = sanitizeCardForSave(card, overwriteId)
            ?: return Result.failure(IllegalArgumentException("角色卡缺少有效的角色名称 (character_name)"))
        val serializedBytes = clean.toString().toByteArray(Charsets.UTF_8).size
        if (serializedBytes > MAX_CARD_BYTES) {
            return Result.failure(IllegalArgumentException("单张角色卡体积超过 256 KB 上限"))
        }

        val localUrl = localServerUrlProvider()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (localUrl != null) {
            return loopbackSaveCard(localUrl, clean, overwriteId)
        }
        return runCatching {
            fileLock.withLock { upsertCardInFile(cardsFile, clean, overwriteId) }
        }
    }

    fun deleteCard(cardId: String): Result<Boolean> {
        val cleanId = cardId.trim()
        if (cleanId.isEmpty()) return Result.success(false)

        val localUrl = localServerUrlProvider()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (localUrl != null) {
            return loopbackDeleteCard(localUrl, cleanId)
        }
        return runCatching {
            fileLock.withLock { deleteCardInFile(cardsFile, cleanId) }
        }
    }

    private fun readLocalOwnerToken(): String =
        runCatching { localOwnerTokenFile.readText(Charsets.UTF_8).trim() }.getOrDefault("")

    private fun loopbackGetCards(baseUrl: String): Result<JSONArray> = runCatching {
        val json = loopbackRequest("GET", "$baseUrl/api/character-cards", null)
        json.optJSONArray("cards") ?: JSONArray()
    }

    private fun loopbackSaveCard(baseUrl: String, card: JSONObject, overwriteId: String?): Result<JSONObject> =
        runCatching {
            val targetId = overwriteId?.trim().orEmpty()
            val response = if (targetId.isNotEmpty()) {
                val encodedId = URLEncoder.encode(targetId, "UTF-8")
                loopbackRequest("PUT", "$baseUrl/api/character-cards/$encodedId", card)
            } else {
                loopbackRequest("POST", "$baseUrl/api/character-cards", card)
            }
            response.optJSONObject("card") ?: card
        }

    private fun loopbackDeleteCard(baseUrl: String, cardId: String): Result<Boolean> = runCatching {
        val encodedId = URLEncoder.encode(cardId, "UTF-8")
        val response = loopbackRequest("DELETE", "$baseUrl/api/character-cards/$encodedId", null)
        response.optBoolean("ok", true)
    }

    private fun loopbackRequest(method: String, urlStr: String, body: JSONObject?): JSONObject {
        val token = readLocalOwnerToken()
        val reqBuilder = Request.Builder()
            .url(urlStr)
            .header("Accept", "application/json")
            .header("X-TRPG-Confirm", "true")
        if (token.isNotEmpty()) {
            reqBuilder.header("Authorization", "Bearer $token")
        }
        val reqBody = body?.toString()?.toRequestBody("application/json; charset=utf-8".toMediaType())
        reqBuilder.method(method, reqBody)

        HttpClients.noRedirectClient.newCall(reqBuilder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    json.optString("error", "本地角色卡接口失败 (HTTP ${response.code})")
                )
            }
            return json
        }
    }

    companion object {
        const val CARDS_FILENAME = "character_cards.json"
        const val LOCAL_TOKEN_FILENAME = ".android_local_owner_token"
        const val MAX_CARD_BYTES = 256 * 1024

        /**
         * Pure file reader matching `src/webui/services/character_cards.py::_read_cards`.
         */
        fun readCardsFromFile(file: File): JSONArray {
            if (!file.isFile) return JSONArray()
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty().trim()
            if (text.isEmpty()) return JSONArray()
            val arr = runCatching { JSONArray(text) }.getOrNull() ?: return JSONArray()
            val filtered = JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                filtered.put(obj)
            }
            return filtered
        }

        /**
         * Pure atomic upsert matching `character_cards.py` JSON array format.
         */
        fun upsertCardInFile(file: File, card: JSONObject, overwriteId: String? = null): JSONObject {
            val clean = sanitizeCardForSave(card, overwriteId)
                ?: throw IllegalArgumentException("角色卡缺少有效的角色名称 (character_name)")
            val targetId = clean.getString("id")
            val existing = readCardsFromFile(file)
            val next = JSONArray()
            var replaced = false
            for (i in 0 until existing.length()) {
                val row = existing.optJSONObject(i) ?: continue
                val rowId = cardIdOf(row)
                if (rowId == targetId) {
                    next.put(clean)
                    replaced = true
                } else {
                    next.put(row)
                }
            }
            if (!replaced) {
                next.put(clean)
            }
            writeCardsAtomically(file, next)
            return clean
        }

        fun deleteCardInFile(file: File, cardId: String): Boolean {
            val cleanId = cardId.trim()
            if (cleanId.isEmpty() || !file.isFile) return false
            val existing = readCardsFromFile(file)
            val next = JSONArray()
            var removed = false
            for (i in 0 until existing.length()) {
                val row = existing.optJSONObject(i) ?: continue
                if (cardIdOf(row) == cleanId) {
                    removed = true
                } else {
                    next.put(row)
                }
            }
            if (removed) {
                writeCardsAtomically(file, next)
            }
            return removed
        }

        fun cardIdOf(card: JSONObject): String =
            card.optString("id", "").ifBlank { card.optString("card_id", "") }.trim()

        internal fun sanitizeCardForSave(raw: JSONObject, overwriteId: String?): JSONObject? {
            val copy = JSONObject(raw.toString())
            val name = copy.optString("character_name", "").trim()
                .ifEmpty { copy.optString("name", "").trim() }
            if (name.isEmpty()) return null
            copy.put("character_name", name)

            val resolvedId = overwriteId?.trim()?.takeIf { it.isNotEmpty() }
                ?: cardIdOf(copy).takeIf { it.isNotEmpty() }
                ?: "card_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            copy.put("id", resolvedId)
            copy.put("updated_at", System.currentTimeMillis())
            return copy
        }

        private fun writeCardsAtomically(file: File, cards: JSONArray) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(cards.toString(2), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                // Windows / some Android FS require deleting destination before rename
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }
}
