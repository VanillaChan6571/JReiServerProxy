package gg.nekohosting.vanilla.jreiproxyserver.network.rei

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LegacyReiCheatCodecTest {
    @Test
    fun `REI light level four JSON retains its block state`() {
        val item = LegacyReiCheatCodec.decodeJson(
            """{"id":"minecraft:light","count":1,"components":{"minecraft:block_state":{"level":"4"}}}"""
        )
        assertEquals("minecraft:light", item.itemName)
        assertEquals(1, item.count)
        assertEquals("4", item.blockState?.get("level"))
    }

    @Test
    fun `unknown REI component is rejected instead of losing it`() {
        assertFailsWith<IllegalArgumentException> {
            LegacyReiCheatCodec.decodeJson(
                """{"id":"minecraft:light","components":{"minecraft:custom_data":{}}}"""
            )
        }
    }

    @Test
    fun `REI stand-in cheat requires server signature`() {
        val signed = LegacyItemStackCodec.marker("minecraft:white_cushion", "minecraft:white_carpet")
            .getCompoundOrEmpty("jreiproxyserver")
        val signature = signed.getStringOr("signature", "")
        val json = """{"id":"minecraft:white_carpet","components":{"minecraft:custom_data":{"jreiproxyserver":{"source":"minecraft:white_cushion","signature":"$signature"}},"minecraft:custom_name":"White Cushion"}}"""
        assertEquals("minecraft:white_cushion", LegacyReiCheatCodec.decodeJson(json).aliasSource)
        assertFailsWith<IllegalArgumentException> {
            LegacyReiCheatCodec.decodeJson(json.replace(signature, "0".repeat(64)))
        }
    }
}
