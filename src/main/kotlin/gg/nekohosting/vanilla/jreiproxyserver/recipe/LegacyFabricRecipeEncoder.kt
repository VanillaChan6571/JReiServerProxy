package gg.nekohosting.vanilla.jreiproxyserver.recipe

import gg.nekohosting.vanilla.jreiproxyserver.network.rei.LegacyItemStackCodec
import gg.nekohosting.vanilla.jreiproxyserver.nms.copyBytes
import gg.nekohosting.vanilla.jreiproxyserver.nms.newBuf
import net.minecraft.core.RegistryAccess
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.resources.Identifier
import net.minecraft.util.context.ContextMap
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.Ingredient
import net.minecraft.world.item.crafting.AbstractCookingRecipe
import net.minecraft.world.item.crafting.BlastingRecipe
import net.minecraft.world.item.crafting.CampfireCookingRecipe
import net.minecraft.world.item.crafting.CustomRecipe
import net.minecraft.world.item.crafting.RecipeHolder
import net.minecraft.world.item.crafting.ShapedRecipe
import net.minecraft.world.item.crafting.ShapelessRecipe
import net.minecraft.world.item.crafting.SmeltingRecipe
import net.minecraft.world.item.crafting.SmokingRecipe
import net.minecraft.world.item.crafting.SmithingTransformRecipe
import net.minecraft.world.item.crafting.StonecutterRecipe
import net.minecraft.world.item.crafting.display.FurnaceRecipeDisplay
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.SmithingRecipeDisplay
import net.minecraft.world.item.crafting.display.StonecutterRecipeDisplay

/** Fabric recipe-sync data encoded for the 1.21.10 Minecraft serializers (protocol 773). */
internal class LegacyFabricRecipeEncoder(
    private val registries: RegistryAccess,
    private val slotContext: ContextMap,
) {
    data class Result(
        val payload: RecipeCache.Payload,
        val neoForgePayload: RecipeCache.Payload,
        val skipped: Int,
    )

    fun encode(holders: List<RecipeHolder<*>>): Result {
        val groups = linkedMapOf<String, MutableList<Pair<RecipeHolder<*>, ByteArray>>>()
        var skipped = 0

        for (holder in holders) {
            val recipe = holder.value()
            val serializer = when (recipe) {
                is ShapedRecipe -> "minecraft:crafting_shaped"
                is ShapelessRecipe -> "minecraft:crafting_shapeless"
                is SmeltingRecipe -> "minecraft:smelting"
                is BlastingRecipe -> "minecraft:blasting"
                is SmokingRecipe -> "minecraft:smoking"
                is CampfireCookingRecipe -> "minecraft:campfire_cooking"
                is StonecutterRecipe -> "minecraft:stonecutting"
                is SmithingTransformRecipe -> "minecraft:smithing_transform"
                is CustomRecipe -> BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.serializer)
                    ?.toString()?.takeIf(LEGACY_CUSTOM_SERIALIZERS::containsKey) ?: continue
                else -> continue
            }
            val content = registries.newBuf()
            try {
                when (recipe) {
                    is ShapedRecipe -> writeShaped(content, recipe)
                    is ShapelessRecipe -> writeShapeless(content, recipe)
                    is AbstractCookingRecipe -> writeCooking(content, recipe)
                    is StonecutterRecipe -> writeStonecutting(content, recipe)
                    is SmithingTransformRecipe -> writeSmithingTransform(content, recipe)
                    is CustomRecipe -> content.writeVarInt(recipe.category().ordinal)
                }
                groups.getOrPut(serializer, ::ArrayList).add(holder to content.copyBytes())
            } catch (_: UnsupportedOperationException) {
                skipped++
            } finally {
                content.release()
            }
        }

        val packet = registries.newBuf()
        try {
            packet.writeVarInt(groups.size)
            for ((serializer, recipes) in groups) {
                packet.writeIdentifier(Identifier.parse(serializer))
                packet.writeVarInt(recipes.size)
                for ((holder, content) in recipes) {
                    packet.writeResourceKey(holder.id())
                    packet.writeBytes(content)
                }
            }
            val count = groups.values.sumOf { it.size }
            return Result(
                RecipeCache.Payload(packet.copyBytes(), count, groups.size),
                encodeNeoForge(groups, count),
                skipped,
            )
        } finally {
            packet.release()
        }
    }

    private fun encodeNeoForge(
        groups: Map<String, List<Pair<RecipeHolder<*>, ByteArray>>>,
        count: Int,
    ): RecipeCache.Payload {
        val packet = registries.newBuf()
        try {
            // NeoForge 21.10.64 sends recipe types, then RecipeHolder.STREAM_CODEC entries.
            // Recipe type and serializer IDs follow the 1.21.10 registries.
            val typesBySerializer = mapOf(
                "minecraft:crafting_shaped" to 0,
                "minecraft:crafting_shapeless" to 0,
                "minecraft:smelting" to 1,
                "minecraft:blasting" to 2,
                "minecraft:smoking" to 3,
                "minecraft:campfire_cooking" to 4,
                "minecraft:stonecutting" to 5,
                "minecraft:smithing_transform" to 6,
            )
            val types = groups.asSequence()
                .filter { it.value.isNotEmpty() }
                .map { (serializer, _) -> typesBySerializer[serializer] ?: 0 }
                .distinct().sorted().toList()
            packet.writeVarInt(types.size)
            types.forEach(packet::writeVarInt)
            packet.writeVarInt(count)
            for ((serializer, recipes) in groups) {
                val serializerId = when (serializer) {
                    "minecraft:crafting_shaped" -> 0
                    "minecraft:crafting_shapeless" -> 1
                    "minecraft:smelting" -> 14
                    "minecraft:blasting" -> 15
                    "minecraft:smoking" -> 16
                    "minecraft:campfire_cooking" -> 17
                    "minecraft:stonecutting" -> 18
                    "minecraft:smithing_transform" -> 19
                    else -> LEGACY_CUSTOM_SERIALIZERS[serializer]
                        ?: error("Unexpected legacy recipe serializer $serializer")
                }
                for ((holder, body) in recipes) {
                    packet.writeResourceKey(holder.id())
                    packet.writeVarInt(serializerId)
                    packet.writeBytes(body)
                }
            }
            return RecipeCache.Payload(packet.copyBytes(), count, types.size)
        } finally {
            packet.release()
        }
    }

    private fun writeShaped(buf: RegistryFriendlyByteBuf, recipe: ShapedRecipe) {
        val display = recipe.display().filterIsInstance<ShapedCraftingRecipeDisplay>().singleOrNull()
            ?: throw UnsupportedOperationException("Shaped recipe has no single display")
        val output = singleOutput(display.result().resolveForStacks(slotContext))

        buf.writeUtf(recipe.group())
        buf.writeVarInt(recipe.category().ordinal)
        buf.writeVarInt(recipe.width)
        buf.writeVarInt(recipe.height)
        buf.writeVarInt(recipe.ingredients.size)
        for (slot in recipe.ingredients) {
            writeIngredient(buf, slot.orElse(null))
        }
        LegacyItemStackCodec.write(buf, output)
        buf.writeBoolean(recipe.showNotification())
    }

    private fun writeShapeless(buf: RegistryFriendlyByteBuf, recipe: ShapelessRecipe) {
        val display = recipe.display().filterIsInstance<ShapelessCraftingRecipeDisplay>().singleOrNull()
            ?: throw UnsupportedOperationException("Shapeless recipe has no single display")
        val output = singleOutput(display.result().resolveForStacks(slotContext))
        val ingredients = recipe.placementInfo().ingredients()
        if (ingredients.isEmpty()) throw UnsupportedOperationException("Empty shapeless recipe")

        buf.writeUtf(recipe.group())
        buf.writeVarInt(recipe.category().ordinal)
        LegacyItemStackCodec.write(buf, output)
        buf.writeVarInt(ingredients.size)
        for (ingredient in ingredients) {
            writeIngredient(buf, ingredient)
        }
    }

    private fun writeIngredient(buf: RegistryFriendlyByteBuf, ingredient: Ingredient?) {
        if (ingredient == null) {
            buf.writeVarInt(1) // Explicit empty holder set, read as Optional.empty.
            return
        }
        // A 26.3 tag can include items that did not exist in 1.21.10. Retain every
        // representable alternative instead of dropping the whole recipe.
        val ids = ingredient.items().toList().mapNotNull { holder ->
            val key = BuiltInRegistries.ITEM.getKey(holder.value()).toString()
            LegacyItemStackCodec.idFor(key)
        }.distinct().toList()
        if (ids.isEmpty()) throw UnsupportedOperationException("No 1.21.10 ingredient alternatives")
        buf.writeVarInt(ids.size + 1) // HolderSet list discriminator is count + 1.
        ids.forEach(buf::writeVarInt)
    }

    private fun writeCooking(buf: RegistryFriendlyByteBuf, recipe: AbstractCookingRecipe) {
        val display = recipe.display().filterIsInstance<FurnaceRecipeDisplay>().singleOrNull()
            ?: throw UnsupportedOperationException("Cooking recipe has no single display")
        val output = singleOutput(display.result().resolveForStacks(slotContext))

        buf.writeUtf(recipe.group())
        buf.writeVarInt(recipe.category().ordinal)
        writeIngredient(buf, recipe.input())
        LegacyItemStackCodec.write(buf, output)
        buf.writeFloat(recipe.experience())
        buf.writeInt(recipe.cookingTime())
    }

    private fun writeStonecutting(buf: RegistryFriendlyByteBuf, recipe: StonecutterRecipe) {
        val display = recipe.display().filterIsInstance<StonecutterRecipeDisplay>().singleOrNull()
            ?: throw UnsupportedOperationException("Stonecutting recipe has no single display")
        val output = singleOutput(display.result().resolveForStacks(slotContext))

        buf.writeUtf(recipe.group())
        writeIngredient(buf, recipe.input())
        LegacyItemStackCodec.write(buf, output)
    }

    private fun writeSmithingTransform(buf: RegistryFriendlyByteBuf, recipe: SmithingTransformRecipe) {
        val display = recipe.display().filterIsInstance<SmithingRecipeDisplay>().singleOrNull()
            ?: throw UnsupportedOperationException("Smithing recipe has no single display")
        val output = singleOutput(display.result().resolveForStacks(slotContext))
        if (!output.componentsPatch.isEmpty) {
            throw UnsupportedOperationException("1.21.10 smithing result components are unsupported")
        }
        val outputKey = BuiltInRegistries.ITEM.getKey(output.item).toString()
        val outputId = LegacyItemStackCodec.idFor(outputKey)
            ?: throw UnsupportedOperationException("No 1.21.10 item ID for $outputKey")

        // The 1.21.10 serializer reads three ingredient holder sets followed by a
        // TransmuteResult: output item ID, count, and its component patch.
        writeIngredient(buf, recipe.templateIngredient().orElse(null))
        writeIngredient(buf, recipe.baseIngredient())
        writeIngredient(buf, recipe.additionIngredient().orElse(null))
        buf.writeVarInt(outputId)
        buf.writeVarInt(output.count)
        LegacyItemStackCodec.writeResultPatch(buf, output)
    }

    private fun singleOutput(stacks: List<ItemStack>): ItemStack =
        stacks.singleOrNull() ?: throw UnsupportedOperationException("Recipe output is not a single stack")

    private companion object {
        // These special recipes have the same serializer name and category-only
        // body in both versions. New 26.3 special serializers are excluded.
        val LEGACY_CUSTOM_SERIALIZERS = mapOf(
            "minecraft:crafting_special_bookcloning" to 3,
            "minecraft:crafting_special_mapextending" to 5,
            "minecraft:crafting_special_firework_rocket" to 6,
            "minecraft:crafting_special_firework_star" to 7,
            "minecraft:crafting_special_firework_star_fade" to 8,
            "minecraft:crafting_special_bannerduplicate" to 10,
            "minecraft:crafting_special_shielddecoration" to 11,
            "minecraft:crafting_special_repairitem" to 13,
        )
    }
}
