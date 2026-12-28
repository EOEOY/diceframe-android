package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.LocalCardVaultBridge
import com.diceframe.app.NativeCapabilityModule
import org.json.JSONObject
import java.util.concurrent.ExecutorService

/**
 * Pluggable cross-origin character card vault module.
 *
 * Allows remote/P2P sessions in WebView to browse and save back to the phone's
 * local `character_cards.json` library without origin/CORS barriers.
 */
class LocalCardVaultCapability(
    private val vault: LocalCardVaultBridge,
    private val ioExecutor: ExecutorService,
) : NativeCapabilityModule {

    override val moduleId: String = "local_card_vault"

    override fun capabilityTags(): List<String> = listOf("local_card_vault")

    override fun supportedMethods(): Set<String> = setOf(
        "listLocalCards",
        "saveLocalCard",
        "deleteLocalCard",
    )

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "listLocalCards" -> {
                ioExecutor.execute {
                    vault.listCards()
                        .onSuccess { res ->
                            responder.ok(
                                JSONObject().apply {
                                    put("cards", res.cards)
                                    put("count", res.cards.length())
                                    put("source", res.source)
                                }
                            )
                        }
                        .onFailure { responder.error(it.message ?: "读取本机角色卡库失败") }
                }
            }
            "saveLocalCard" -> {
                val card = params.optJSONObject("card")
                if (card == null) {
                    responder.error("缺少 card 对象")
                    return
                }
                val overwriteId = params.optString("overwrite_id", "").takeIf { it.isNotBlank() }
                ioExecutor.execute {
                    vault.saveCard(card, overwriteId)
                        .onSuccess { saved ->
                            responder.ok(JSONObject().put("card", saved))
                        }
                        .onFailure { responder.error(it.message ?: "保存本机角色卡失败") }
                }
            }
            "deleteLocalCard" -> {
                val cardId = params.optString("card_id", "").trim()
                if (cardId.isEmpty()) {
                    responder.error("缺少 card_id")
                    return
                }
                ioExecutor.execute {
                    vault.deleteCard(cardId)
                        .onSuccess { deleted ->
                            responder.ok(JSONObject().put("deleted", deleted))
                        }
                        .onFailure { responder.error(it.message ?: "删除本机角色卡失败") }
                }
            }
            else -> responder.error("Unhandled local_card_vault method: $method")
        }
    }
}
