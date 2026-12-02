package gg.nekohosting.vanilla.jreiproxyserver.network.rei

import io.netty.buffer.Unpooled
import net.minecraft.core.RegistryAccess
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.RegistryFriendlyByteBuf
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReiTransferPayloadTest {
    @Test
    fun `legacy and native move-items bodies decode after split framing`() {
        val raw = RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY)
        val frame = RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY)
        try {
            val data = CompoundTag().apply { putInt("Version", 1) }
            raw.writeUtf("minecraft:plugins/crafting")
            raw.writeBoolean(true)
            raw.writeNbt(data)
            val body = ByteArray(raw.readableBytes()).also { raw.readBytes(it) }
            val native = RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(body), RegistryAccess.EMPTY)
            try {
                assertEquals(ReiTransferPayload.WireRequest(true, data), ReiTransferPayload.read(native, false))
            } finally {
                native.release()
            }

            // Small 21.9 frame: outer byte array, ONLY byte, inner byte array.
            check(body.size < 126)
            frame.writeVarInt(body.size + 2)
            frame.writeByte(3)
            frame.writeVarInt(body.size)
            frame.writeBytes(body)
            val packet = ByteArray(frame.readableBytes()).also { frame.readBytes(it) }
            val assembled = requireNotNull(SplitPacketAssembler().accept(UUID.randomUUID(), "move_items_new", packet))
            val legacy = RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(assembled), RegistryAccess.EMPTY)
            try {
                val decoded = ReiTransferPayload.read(legacy, true)
                assertTrue(decoded.stacked)
                assertEquals(data, decoded.data)
                legacy.readerIndex(0)
                legacy.setByte(0, body.size - 1)
                assertFailsWith<IllegalArgumentException> { ReiTransferPayload.read(legacy, true) }
            } finally {
                legacy.release()
            }
        } finally {
            frame.release()
            raw.release()
        }
    }
}
