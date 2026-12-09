package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.BlastFurnace
import org.bukkit.block.Smoker
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.FurnaceBurnEvent
import org.bukkit.event.inventory.PrepareItemCraftEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapelessRecipe
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin

/**
 * Glowing Coal: 1 coal (or charcoal) + 1 redstone in a crafting table. In a furnace it burns as long as 64 coal
 * (102400 ticks; the furnace stores the time as an int, so it survives restarts). Blast furnaces and smokers burn
 * twice as fast, as with normal fuel. It is a vanilla coal with custom_model_data "glowing_coal" (glowing_coal_pack.py).
 */
class GlowingCoal(plugin: JavaPlugin) : Listener {
    companion object {
        const val COAL_TICKS = 1600
        const val COUNT = 64
    }

    private val tag = NamespacedKey(plugin, "glowing_coal")
    private val recipeKey = NamespacedKey(plugin, "glowing_coal")

    init {
        val r = ShapelessRecipe(recipeKey, item())
        r.addIngredient(RecipeChoice.MaterialChoice(Material.COAL, Material.CHARCOAL))
        r.addIngredient(Material.REDSTONE)
        Bukkit.removeRecipe(recipeKey)
        Bukkit.addRecipe(r)
        for (p in Pure.players()) p.discoverRecipe(recipeKey)
    }

    fun item(): ItemStack {
        val it = ItemStack(Material.COAL)
        val m = it.itemMeta
        m.displayName(Component.text("Glowing Coal", TextColor.color(0xFF7A1A)).decoration(TextDecoration.ITALIC, false))
        m.lore(listOf(
            Component.text("Burns as long as 64 normal coal", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("Made from 1 coal and 1 redstone", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)))
        m.setEnchantmentGlintOverride(true)
        m.persistentDataContainer.set(tag, PersistentDataType.BYTE, 1.toByte())
        val c = m.customModelDataComponent
        c.strings = listOf("glowing_coal")
        m.setCustomModelDataComponent(c)
        it.itemMeta = m
        return it
    }

    private fun isCoal(it: ItemStack?): Boolean =
        it != null && it.type == Material.COAL && it.hasItemMeta() && it.itemMeta.persistentDataContainer.has(tag, PersistentDataType.BYTE)

    @EventHandler(ignoreCancelled = true)
    fun onBurn(e: FurnaceBurnEvent) {
        if (!isCoal(e.fuel)) return
        var ticks = COAL_TICKS * COUNT
        val state = e.block.state
        if (state is BlastFurnace || state is Smoker) ticks /= 2
        e.burnTime = ticks
    }

    /** Glowing coal is not used up as plain coal in other recipes (torches, coal blocks …). */
    @EventHandler
    fun onCraft(e: PrepareItemCraftEvent) {
        if (e.recipe?.result?.isSimilar(item()) == true) return
        if (e.inventory.matrix.any { isCoal(it) }) e.inventory.result = null
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        e.player.discoverRecipe(recipeKey)
    }

    fun register(r: Commands) {
        r.register("giveglowingcoal", "Gives glowing coal (op only): /giveglowingcoal [amount] [player]", BasicCommand { src, args ->
            val sp = src.sender
            if (sp is Player && !sp.isOp) { sp.sendMessage("Op only. Craft it yourself: 1 coal + 1 redstone."); return@BasicCommand }
            val n = (args.getOrNull(0)?.toIntOrNull() ?: 1).coerceIn(1, 64)
            val t = if (args.size > 1) Bukkit.getPlayerExact(args[1]) else src.executor as? Player
            if (t == null) { src.sender.sendMessage("Usage: giveglowingcoal [amount] <player>"); return@BasicCommand }
            val it = item()
            it.amount = n
            t.inventory.addItem(it)
            t.sendMessage("You got $n glowing coal.")
        })
    }
}
