package com.diceframe.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalCardVaultBridgeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roundTripsUpsertUpdateAndDeleteInBackendArrayFormat() {
        val cardsFile = File(tempFolder.root, LocalCardVaultBridge.CARDS_FILENAME)
        assertEquals(0, LocalCardVaultBridge.readCardsFromFile(cardsFile).length())

        val created = LocalCardVaultBridge.upsertCardInFile(
            cardsFile,
            JSONObject().apply {
                put("character_name", "艾琳")
                put("rule_id", "coc7e")
                put("class", "私家侦探")
            },
        )
        val createdId = created.getString("id")
        assertTrue(createdId.startsWith("card_"))

        val afterCreate = LocalCardVaultBridge.readCardsFromFile(cardsFile)
        assertEquals(1, afterCreate.length())
        assertEquals("艾琳", afterCreate.getJSONObject(0).getString("character_name"))

        // Update existing card by overwriteId
        LocalCardVaultBridge.upsertCardInFile(
            cardsFile,
            JSONObject().apply {
                put("character_name", "艾琳（成长后）")
                put("rule_id", "coc7e")
            },
            overwriteId = createdId,
        )
        val afterUpdate = LocalCardVaultBridge.readCardsFromFile(cardsFile)
        assertEquals(1, afterUpdate.length())
        assertEquals("艾琳（成长后）", afterUpdate.getJSONObject(0).getString("character_name"))

        // Delete
        assertTrue(LocalCardVaultBridge.deleteCardInFile(cardsFile, createdId))
        assertFalse(LocalCardVaultBridge.deleteCardInFile(cardsFile, createdId))
        assertEquals(0, LocalCardVaultBridge.readCardsFromFile(cardsFile).length())
    }

    @Test
    fun bridgeUsesDirectHostFileWhenLocalServerIsStopped() {
        val dataDir = tempFolder.newFolder("diceframe_data")
        val bridge = LocalCardVaultBridge(dataDir = dataDir, localServerUrlProvider = { null })

        val saveRes = bridge.saveCard(
            JSONObject().apply {
                put("name", "林默")
                put("rule_id", "dnd2024")
            }
        )
        assertTrue(saveRes.isSuccess)
        val cardId = saveRes.getOrThrow().getString("id")

        val listRes = bridge.listCards().getOrThrow()
        assertEquals("host_file", listRes.source)
        assertEquals(1, listRes.cards.length())
        assertEquals("林默", listRes.cards.getJSONObject(0).getString("character_name"))

        assertTrue(bridge.deleteCard(cardId).getOrThrow())
        assertEquals(0, bridge.listCards().getOrThrow().cards.length())
    }

    @Test
    fun rejectsUnnamedCardOrCorruptJsonGracefully() {
        val dataDir = tempFolder.newFolder("bad_data")
        val cardsFile = File(dataDir, LocalCardVaultBridge.CARDS_FILENAME)
        cardsFile.writeText("{not-an-array", Charsets.UTF_8)
        assertEquals(0, LocalCardVaultBridge.readCardsFromFile(cardsFile).length())

        val bridge = LocalCardVaultBridge(dataDir = dataDir, localServerUrlProvider = { null })
        assertTrue(bridge.saveCard(JSONObject().put("class", "战士")).isFailure)
    }
}
