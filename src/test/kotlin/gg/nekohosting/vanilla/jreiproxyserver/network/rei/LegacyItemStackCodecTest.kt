package gg.nekohosting.vanilla.jreiproxyserver.network.rei

import io.netty.buffer.Unpooled
import net.minecraft.nbt.StringTag
import net.minecraft.core.RegistryAccess
import net.minecraft.network.RegistryFriendlyByteBuf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class LegacyItemStackCodecTest {
    @Test
    fun `protocol 773 item registry keeps known old ids and excludes new items`() {
        assertEquals(36, LegacyItemStackCodec.idFor("minecraft:oak_planks"))
        assertEquals(503, LegacyItemStackCodec.idFor("minecraft:light"))
        assertEquals(505, LegacyItemStackCodec.idFor("minecraft:white_cushion"))
        assertEquals(505, LegacyItemStackCodec.idFor("minecraft:white_carpet"))
        assertEquals("minecraft:white_carpet", LegacyItemStackCodec.standInFor("minecraft:white_cushion"))
        assertNull(LegacyItemStackCodec.idFor("minecraft:unknown_future_item"))
    }

    @Test
    fun `stand-in marker binds the newer item to its expected old item`() {
        val marker = LegacyItemStackCodec.marker("minecraft:white_cushion", "minecraft:white_carpet")
        assertEquals(
            "minecraft:white_cushion",
            LegacyItemStackCodec.validateMarker("minecraft:white_carpet", marker),
        )
        assertFailsWith<IllegalArgumentException> {
            LegacyItemStackCodec.validateMarker("minecraft:red_carpet", marker)
        }
        marker.getCompoundOrEmpty("jreiproxyserver").putString("source", "minecraft:white_carpet")
        assertFailsWith<IllegalArgumentException> {
            LegacyItemStackCodec.validateMarker("minecraft:white_carpet", marker)
        }
    }

    @Test
    fun `legacy cheat stack restores signed cushion but leaves unsigned carpet alone`() {
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY)
        try {
            buf.writeVarInt(1)
            buf.writeVarInt(505)
            buf.writeVarInt(2)
            buf.writeVarInt(0)
            buf.writeVarInt(0)
            buf.writeNbt(LegacyItemStackCodec.marker("minecraft:white_cushion", "minecraft:white_carpet"))
            buf.writeVarInt(5)
            buf.writeNbt(StringTag.valueOf("White Cushion"))
            assertEquals("minecraft:white_cushion", LegacyItemStackCodec.decode(buf)?.aliasSource)
            assertEquals(0, buf.readableBytes())

            buf.clear()
            buf.writeVarInt(1)
            buf.writeVarInt(505)
            buf.writeVarInt(0)
            buf.writeVarInt(0)
            val plain = LegacyItemStackCodec.decode(buf)
            assertEquals("minecraft:white_carpet", plain?.itemName)
            assertNull(plain?.aliasSource)
        } finally {
            buf.release()
        }
    }

    @Test
    fun `protocol 773 light block keeps its level four component`() {
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY)
        try {
            buf.writeVarInt(1) // count
            buf.writeVarInt(503) // light item id in protocol 773
            buf.writeVarInt(1) // added components
            buf.writeVarInt(0) // removed components
            buf.writeVarInt(67) // block_state component in protocol 773
            buf.writeVarInt(1)
            buf.writeUtf("level")
            buf.writeUtf("4")

            val stack = LegacyItemStackCodec.decode(buf)
            assertEquals("minecraft:light", stack?.itemName)
            assertEquals("4", stack?.blockState?.get("level"))
            assertEquals(0, buf.readableBytes())
        } finally {
            buf.release()
        }
    }

    @Test
    fun `unsupported older components fail before an item can be given`() {
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY)
        try {
            buf.writeVarInt(1)
            buf.writeVarInt(503)
            buf.writeVarInt(1)
            buf.writeVarInt(0)
            buf.writeVarInt(95) // another component with an unrelated wire format
            assertFailsWith<UnsupportedOperationException> { LegacyItemStackCodec.decode(buf) }
        } finally {
            buf.release()
        }
    }
}
