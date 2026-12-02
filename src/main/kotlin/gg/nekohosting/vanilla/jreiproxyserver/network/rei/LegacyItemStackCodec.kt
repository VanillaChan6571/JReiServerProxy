package gg.nekohosting.vanilla.jreiproxyserver.network.rei

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.StringTag
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.BlockItemStateProperties
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Item IDs and ViaBackwards stand-ins used by Minecraft protocol 773 (1.21.9 and 1.21.10). */
internal object LegacyItemStackCodec {
    internal data class Decoded(
        val itemName: String,
        val count: Int,
        val blockState: Map<String, String>?,
        val aliasSource: String? = null,
    )

    private val itemNames: List<String> =
        requireNotNull(javaClass.getResourceAsStream("/legacy/items-773.txt")) {
            "Missing protocol 773 item registry"
        }.bufferedReader().useLines { lines ->
            lines.filterNot { it.startsWith('#') || it.isBlank() }
                .map { "minecraft:$it" }.toList()
        }
    private val itemIds: Map<String, Int> = itemNames.withIndex().associate { (id, name) -> name to id }
    private val standIns: Map<String, String> =
        requireNotNull(javaClass.getResourceAsStream("/legacy/item-fallbacks-773.tsv")) {
            "Missing protocol 773 ViaBackwards stand-ins"
        }.bufferedReader().useLines { lines ->
            lines.filterNot { it.startsWith('#') || it.isBlank() }.associate { line ->
                val fields = line.split('\t')
                require(fields.size == 2) { "Invalid protocol 773 stand-in: $line" }
                "minecraft:${fields[0]}" to "minecraft:${fields[1]}"
            }
        }
    private val markerKey = ByteArray(32).also(SecureRandom()::nextBytes)

    fun read(buf: RegistryFriendlyByteBuf): ItemStack = decode(buf)?.let(::toStack) ?: ItemStack.EMPTY

    internal fun toStack(decoded: Decoded): ItemStack {
        val source = decoded.aliasSource ?: decoded.itemName
        val item = BuiltInRegistries.ITEM.getOptional(Identifier.parse(source)).orElseThrow {
            UnsupportedOperationException("1.21.10 item $source is unavailable on this server")
        }
        val stack = ItemStack(item, decoded.count)
        decoded.blockState?.let { stack.set(DataComponents.BLOCK_STATE, BlockItemStateProperties(it)) }
        return stack
    }

    /** Translate a signed stand-in from REI's move-items NBT back to its server ingredient. */
    internal fun restoreDisplayStack(stack: ItemStack): ItemStack {
        val data = stack.get(DataComponents.CUSTOM_DATA)?.copyTag() ?: return stack
        if (!data.contains(MARKER_KEY)) return stack
        val target = BuiltInRegistries.ITEM.getKey(stack.item).toString()
        val source = validateMarker(target, data)
        return toStack(Decoded(target, stack.count, null, source))
    }

    /** Pure wire parser, also used by protocol tests without booting a Minecraft server. */
    internal fun decode(buf: RegistryFriendlyByteBuf): Decoded? {
        val count = buf.readVarInt()
        if (count == 0) return null
        require(count in 1..99) { "Invalid 1.21.10 item count $count" }
        val id = buf.readVarInt()
        val name = itemNames.getOrNull(id) ?: throw UnsupportedOperationException("Unknown 1.21.10 item ID $id")
        val added = buf.readVarInt()
        val removed = buf.readVarInt()
        require(added in 0..32 && removed in 0..32) { "Invalid 1.21.10 component counts" }
        var blockState: Map<String, String>? = null
        var marker: CompoundTag? = null
        var hasCustomName = false
        repeat(added) {
            when (val type = buf.readVarInt()) {
                CUSTOM_DATA_COMPONENT_ID -> {
                    require(marker == null) { "Duplicate custom-data component" }
                    marker = buf.readNbt(net.minecraft.nbt.NbtAccounter.create(8_192)) as? CompoundTag
                        ?: throw IllegalArgumentException("Invalid custom-data component")
                }
                CUSTOM_NAME_COMPONENT_ID -> {
                    require(!hasCustomName) { "Duplicate custom-name component" }
                    val nameTag = buf.readNbt(net.minecraft.nbt.NbtAccounter.create(8_192))
                    require(nameTag is StringTag && nameTag.value.length <= 256) {
                        "Invalid legacy custom name"
                    }
                    hasCustomName = true
                }
                BLOCK_STATE_COMPONENT_ID -> {
                    require(blockState == null) { "Duplicate block-state component" }
                    val size = buf.readVarInt()
                    require(size in 0..32) { "Invalid block-state property count" }
                    val properties = LinkedHashMap<String, String>(size)
                    repeat(size) {
                        val key = buf.readUtf(64)
                        val value = buf.readUtf(64)
                        require(properties.putIfAbsent(key, value) == null) { "Duplicate block-state property" }
                    }
                    blockState = properties
                }
                else -> throw UnsupportedOperationException("Unsupported 1.21.10 item component $type")
            }
        }
        if (removed != 0) throw UnsupportedOperationException("Removed 1.21.10 item components are unsupported")
        val source = marker?.let { validateMarker(name, it) }
        require(!hasCustomName || source != null) { "Unsigned legacy custom name" }
        require(source == null || blockState == null) { "Unexpected block state on stand-in" }
        return Decoded(name, count, blockState, source)
    }

    fun write(buf: RegistryFriendlyByteBuf, stack: ItemStack) {
        if (stack.isEmpty) {
            buf.writeVarInt(0)
            return
        }
        val source = BuiltInRegistries.ITEM.getKey(stack.item).toString()
        val target = standIns[source] ?: source
        val id = itemIds[target] ?: throw UnsupportedOperationException("No 1.21.10 item ID for $source")
        if (!stack.componentsPatch.isEmpty) {
            throw UnsupportedOperationException("1.21.10 component translation unavailable for $source")
        }
        buf.writeVarInt(stack.count)
        buf.writeVarInt(id)
        writeResultPatch(buf, stack)
    }

    /** The same component patch is used by old ItemStack and smithing TransmuteResult codecs. */
    internal fun writeResultPatch(buf: RegistryFriendlyByteBuf, stack: ItemStack) {
        val source = BuiltInRegistries.ITEM.getKey(stack.item).toString()
        val target = standIns[source] ?: source
        if (!stack.componentsPatch.isEmpty) {
            throw UnsupportedOperationException("1.21.10 component translation unavailable for $source")
        }
        if (source == target) {
            buf.writeVarInt(0)
            buf.writeVarInt(0)
            return
        }
        // Opaque plugin payloads bypass ViaBackwards' item rewriter. The authenticated
        // marker restores the server item on JEI/REI cheat requests; plain carpet stays carpet.
        buf.writeVarInt(2)
        buf.writeVarInt(0)
        buf.writeVarInt(CUSTOM_DATA_COMPONENT_ID)
        buf.writeNbt(marker(source, target))
        buf.writeVarInt(CUSTOM_NAME_COMPONENT_ID)
        buf.writeNbt(StringTag.valueOf(stack.hoverName.string))
    }

    internal fun idFor(key: String): Int? = itemIds[standIns[key] ?: key]
    internal fun standInFor(key: String): String? = standIns[key]

    internal fun validateMarker(target: String, data: CompoundTag): String {
        require(data.keySet() == setOf(MARKER_KEY)) { "Unexpected custom-data fields" }
        val marker = data.getCompoundOrEmpty(MARKER_KEY)
        require(marker.keySet() == setOf("source", "signature")) { "Invalid stand-in marker" }
        val source = marker.getStringOr("source", "")
        val signature = marker.getStringOr("signature", "")
        require(standIns[source] == target && signature.matches(Regex("[0-9a-f]{64}"))) {
            "Unknown stand-in marker"
        }
        require(MessageDigest.isEqual(sign(source, target).toByteArray(), signature.toByteArray())) {
            "Invalid stand-in signature"
        }
        return source
    }

    internal fun marker(source: String, target: String) = CompoundTag().apply {
        put(MARKER_KEY, CompoundTag().apply {
            putString("source", source)
            putString("signature", sign(source, target))
        })
    }

    private fun sign(source: String, target: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(markerKey, "HmacSHA256"))
        return mac.doFinal("$source\n$target".toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private const val MARKER_KEY = "jreiproxyserver"
    private const val CUSTOM_DATA_COMPONENT_ID = 0
    private const val CUSTOM_NAME_COMPONENT_ID = 5
    private const val BLOCK_STATE_COMPONENT_ID = 67
}
