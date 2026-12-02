package gg.nekohosting.vanilla.jreiproxyserver.network.rei

import com.google.gson.JsonParser
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.world.item.ItemStack

/** REI 21.9 sends an Architectury byte array containing a UTF-encoded item JSON object. */
internal object LegacyReiCheatCodec {
    fun read(buf: RegistryFriendlyByteBuf): ItemStack {
        val size = buf.readVarInt()
        require(size in 1..32_768 && size == buf.readableBytes()) { "Invalid REI item envelope" }
        val json = buf.readUtf(32_768)
        return LegacyItemStackCodec.toStack(decodeJson(json))
    }

    internal fun decodeJson(text: String): LegacyItemStackCodec.Decoded {
        val root = JsonParser.parseString(text).asJsonObject
        require(root.keySet().all { it == "id" || it == "count" || it == "components" }) {
            "Unknown REI item fields"
        }
        val name = root.get("id")?.asString ?: throw IllegalArgumentException("Missing REI item id")
        require(LegacyItemStackCodec.idFor(name) != null) { "Item unavailable in 1.21.10: $name" }
        val count = root.get("count")?.asInt ?: 1
        require(count in 1..99) { "Invalid REI item count" }

        val components = root.getAsJsonObject("components")
        require(components == null || components.keySet().all {
            it == "minecraft:block_state" || it == "minecraft:custom_data" || it == "minecraft:custom_name"
        }) {
            "Unsupported 1.21.10 REI item components"
        }
        val customData = components?.getAsJsonObject("minecraft:custom_data")
        val aliasSource = customData?.let { data ->
            require(data.keySet() == setOf("jreiproxyserver")) { "Invalid REI stand-in custom data" }
            val marker = data.getAsJsonObject("jreiproxyserver")
            require(marker.keySet() == setOf("source", "signature")) { "Invalid REI stand-in marker" }
            val tag = CompoundTag()
            tag.put("jreiproxyserver", CompoundTag().apply {
                putString("source", marker.get("source").asString)
                putString("signature", marker.get("signature").asString)
            })
            LegacyItemStackCodec.validateMarker(name, tag)
        }
        require(components?.has("minecraft:custom_name") != true || aliasSource != null) {
            "Unsigned REI custom name"
        }
        val state = components?.getAsJsonObject("minecraft:block_state")?.let { blockState ->
            require(blockState.size() <= 32) { "Too many REI block-state properties" }
            blockState.entrySet().associate { (key, value) ->
                require(key.length <= 64 && value.isJsonPrimitive && value.asString.length <= 64) {
                    "Invalid REI block-state property"
                }
                key to value.asString
            }
        }
        require(aliasSource == null || state == null) { "Unexpected block state on stand-in" }
        return LegacyItemStackCodec.Decoded(name, count, state, aliasSource)
    }
}
