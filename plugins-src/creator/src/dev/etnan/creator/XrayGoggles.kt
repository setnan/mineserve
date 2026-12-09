package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.Commands
import java.util.UUID
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.block.Block
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Transformation
import org.joml.AxisAngle4f
import org.joml.Vector3f

/**
 * X-Ray Goggles: worn on the head, ores, ancient debris, chests and spawners within 12 blocks get a coloured
 * outline that shows through rock. The outlines are glowing BlockDisplays that only the wearer can see.
 * The item is paper with an equippable component (head slot, own model and a blue screen tint from the pack,
 * xray_pack.py). Recipe: iron, redstone, iron / tinted glass, diamond, tinted glass.
 */
class XrayGoggles(private val plugin: JavaPlugin) : Listener {
    companion object {
        const val RADIUS = 12
        const val MAX = 400
        private val COLORS = HashMap<Material, Color>()

        private fun color(rgb: Int, vararg ms: Material) {
            for (m in ms) COLORS[m] = Color.fromRGB(rgb)
        }

        init {
            color(0x40E0F0, Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE)
            color(0x30E060, Material.EMERALD_ORE, Material.DEEPSLATE_EMERALD_ORE)
            color(0xFFD020, Material.GOLD_ORE, Material.DEEPSLATE_GOLD_ORE, Material.NETHER_GOLD_ORE)
            color(0xE8C8A8, Material.IRON_ORE, Material.DEEPSLATE_IRON_ORE)
            color(0xF07830, Material.COPPER_ORE, Material.DEEPSLATE_COPPER_ORE)
            color(0xFF2020, Material.REDSTONE_ORE, Material.DEEPSLATE_REDSTONE_ORE)
            color(0x3050FF, Material.LAPIS_ORE, Material.DEEPSLATE_LAPIS_ORE)
            color(0x505050, Material.COAL_ORE, Material.DEEPSLATE_COAL_ORE)
            color(0xFFFFFF, Material.NETHER_QUARTZ_ORE)
            color(0xA05030, Material.ANCIENT_DEBRIS)
            color(0xFF9F40, Material.CHEST, Material.TRAPPED_CHEST, Material.BARREL)
            color(0xC040FF, Material.SPAWNER, Material.TRIAL_SPAWNER, Material.VAULT)
        }
    }

    private val tag = NamespacedKey(plugin, "xray_goggles")
    private val recipeKey = NamespacedKey(plugin, "xray_goggles")
    private val shown = HashMap<UUID, MutableMap<Block, BlockDisplay>>()

    init {
        val r = ShapedRecipe(recipeKey, item())
        r.shape("IRI", "TDT")
        r.setIngredient('I', Material.IRON_INGOT)
        r.setIngredient('R', Material.REDSTONE)
        r.setIngredient('T', Material.TINTED_GLASS)
        r.setIngredient('D', Material.DIAMOND)
        Bukkit.removeRecipe(recipeKey)
        Bukkit.addRecipe(r)
        for (p in Pure.players()) p.discoverRecipe(recipeKey)
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 40L, 10L)
    }

    fun item(): ItemStack {
        val it = ItemStack(Material.PAPER)
        val m = it.itemMeta
        m.displayName(Component.text("X-Ray Goggles", TextColor.color(0x60E0FF)).decoration(TextDecoration.ITALIC, false))
        m.lore(listOf(
            Component.text("Wear them: ores, chests and spawners", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("within $RADIUS blocks glow through rock.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("Diamond = cyan, emerald = green, gold = yellow, iron = beige, coal = grey …", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)))
        m.setMaxStackSize(1)
        m.persistentDataContainer.set(tag, PersistentDataType.BYTE, 1.toByte())
        val eq = m.equippable
        eq.setSlot(EquipmentSlot.HEAD)
        eq.setModel(NamespacedKey("supermann", "xray_goggles"))
        eq.setCameraOverlay(NamespacedKey("supermann", "misc/xray"))
        eq.setEquipSound(Sound.ITEM_ARMOR_EQUIP_GENERIC)
        eq.setSwappable(true)
        m.setEquippable(eq)
        val c = m.customModelDataComponent
        c.strings = listOf("xray_goggles")
        m.setCustomModelDataComponent(c)
        it.itemMeta = m
        return it
    }

    private fun wearing(p: Player): Boolean {
        val h = p.inventory.helmet
        return h != null && h.type == Material.PAPER && h.hasItemMeta() && h.itemMeta.persistentDataContainer.has(tag, PersistentDataType.BYTE)
    }

    private fun tick() {
        for (p in Pure.players()) if (wearing(p)) update(p) else clear(p)
    }

    private fun update(p: Player) {
        val mine = shown.computeIfAbsent(p.uniqueId) { HashMap() }
        val c = p.location.block
        // drop outlines that are out of range, mined, or in another world
        val far = (RADIUS + 2) * (RADIUS + 2)
        val i = mine.entries.iterator()
        while (i.hasNext()) {
            val (b, d) = i.next()
            if (b.world != c.world || b.location.distanceSquared(c.location) > far || !COLORS.containsKey(b.type) || !d.isValid) {
                d.remove()
                i.remove()
            }
        }
        val r2 = RADIUS * RADIUS
        for (dx in -RADIUS..RADIUS) for (dy in -RADIUS..RADIUS) for (dz in -RADIUS..RADIUS) {
            if (dx * dx + dy * dy + dz * dz > r2 || mine.size >= MAX) continue
            val b = c.getRelative(dx, dy, dz)
            val col = COLORS[b.type]
            if (col == null || mine.containsKey(b)) continue
            mine[b] = outline(p, b, col)
        }
    }

    private fun outline(p: Player, b: Block, col: Color): BlockDisplay =
        b.world.spawn(b.location, BlockDisplay::class.java) { d ->
            d.block = b.blockData
            d.transformation = Transformation(Vector3f(0.01f, 0.01f, 0.01f), AxisAngle4f(), Vector3f(0.98f, 0.98f, 0.98f), AxisAngle4f())
            d.isGlowing = true
            d.glowColorOverride = col
            d.isPersistent = false
            d.isVisibleByDefault = false
            p.showEntity(plugin, d)
        }

    private fun clear(p: Player) {
        shown.remove(p.uniqueId)?.values?.forEach { it.remove() }
    }

    fun shutdown() {
        for (p in Pure.players()) clear(p)
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) {
        clear(e.player)
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        e.player.discoverRecipe(recipeKey)
    }

    fun register(r: Commands) {
        r.register("givexray", "Gives X-ray goggles (op only): /givexray [player]", BasicCommand { src, args ->
            val sp = src.sender
            if (sp is Player && !sp.isOp) {
                sp.sendMessage("Op only. Craft them: iron, redstone, iron / tinted glass, diamond, tinted glass.")
                return@BasicCommand
            }
            val t = if (args.isNotEmpty()) Bukkit.getPlayerExact(args[0]) else src.executor as? Player
            if (t == null) { src.sender.sendMessage("Usage: givexray <player>"); return@BasicCommand }
            t.inventory.addItem(item())
            t.sendMessage("You got X-ray goggles! Right-click to put them on.")
        })
    }
}
