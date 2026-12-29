package gg.nekohosting.vanilla.jreiproxyserver.network.rei

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReiDisplaySyncResultTest {

    @Test
    fun `complete requires an encoded packet and no skipped displays`() {
        assertTrue(result(bytes = byteArrayOf(1), skipped = 0).complete)
        assertFalse(result(bytes = byteArrayOf(), skipped = 0).complete)
        assertFalse(result(bytes = byteArrayOf(1), skipped = 1).complete)
    }

    @Test
    fun `failure summary returns null when empty and keeps single-line format for one error`() {
        val empty = ReiFailureSummary()
        assertNull(
            empty.format(
                singleFormatter = { "Failed to encode REI display ${it.context}: ${it.detail}" },
                summaryPrefix = "Failed to encode",
                summaryNoun = "REI display(s)",
            )
        )

        val single = ReiFailureSummary()
        single.record(
            "minecraft:default/smithing",
            UnsupportedOperationException("1.21.10 component translation unavailable for minecraft:bow"),
        )
        assertEquals(
            "Failed to encode REI display minecraft:default/smithing: " +
                "UnsupportedOperationException: 1.21.10 component translation unavailable for minecraft:bow",
            single.format(
                singleFormatter = { "Failed to encode REI display ${it.context}: ${it.detail}" },
                summaryPrefix = "Failed to encode",
                summaryNoun = "REI display(s)",
            ),
        )
    }

    @Test
    fun `failure summary groups repeated legacy errors and caps sample output`() {
        val summary = ReiFailureSummary(maxSamples = 2)
        summary.record(
            "minecraft:default/smithing",
            UnsupportedOperationException("1.21.10 component translation unavailable for minecraft:bow"),
        )
        summary.record(
            "minecraft:default/crafting/shaped",
            UnsupportedOperationException("1.21.10 component translation unavailable for minecraft:cod_spawn_egg"),
        )
        summary.record(
            "minecraft:default/crafting/shapeless",
            UnsupportedOperationException("1.21.10 component translation unavailable for minecraft:leather_helmet"),
        )
        summary.record(
            "minecraft:default/stone_cutting",
            UnsupportedOperationException("No 1.21.10 item ID for minecraft:example_new_item"),
        )

        val line = assertNotNull(
            summary.format(
                singleFormatter = { "Failed to encode REI display ${it.context}: ${it.detail}" },
                summaryPrefix = "Failed to encode",
                summaryNoun = "REI display(s)",
            )
        )

        assertTrue(
            line.startsWith(
                "Failed to encode 4 REI display(s) [" +
                    "UnsupportedOperationException: 1.21.10 component translation unavailable (3), " +
                    "UnsupportedOperationException: No 1.21.10 item ID (1)]; samples: "
            ),
            line,
        )
        assertTrue(line.contains("minecraft:bow"), line)
        assertTrue(line.contains("minecraft:cod_spawn_egg"), line)
        assertFalse(line.contains("minecraft:leather_helmet"), line)
        assertTrue(line.endsWith(", ... (+2 more)"), line)
    }

    private fun result(bytes: ByteArray, skipped: Int) = ReiDisplaySyncEncoder.Result(
        bytes = bytes,
        displays = 1,
        serializers = 1,
        skippedDisplays = skipped,
        skippedTypes = if (skipped == 0) emptySet() else setOf("UnsupportedDisplay"),
    )
}
