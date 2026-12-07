package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.inventory.meta.LeatherArmorMeta
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID

/**
 * Invisibility Cloak: a dark purple leather tunic. While you wear it, no mob picks you as a target, and mobs that
 * were already after you lose you within half a second. Other players see you as always.
 *
 *  - When you hurt a mob (by hand, bow, trident …) you are seen for [REVEAL_MS] ms; then you are hidden again.
 *  - It lasts for ever (unbreakable).
 *  - It does nothing in the pure worlds and the round games (rising lava, winter).
 *  - Bosses are not fooled: Warden (it listens, it does not look), Wither, Ender Dragon, Elder Guardian and the Lion of Haven.
 *
 * Recipe: phantom membrane, _, phantom membrane / phantom membrane, eye of ender, phantom membrane / phantom membrane x3.
 * /givecloak [player] (op only).
 */
class InvisibilityCloak(private val plugin: JavaPlugin) : Listener {

    companion object {
        const val REVEAL_MS = 5000L
        private val BOSSES = setOf(EntityType.WARDEN, EntityType.WITHER, EntityType.ENDER_DRAGON, EntityType.ELDER_GUARDIAN)
    }

    private val tag = NamespacedKey(plugin, "invisibility_cloak")
    private val recipeKey = NamespacedKey(plugin, "invisibility_cloak")
    private val lionKey = NamespacedKey(plugin, "the_lion")
    private val seenUntil = mutableMapOf<UUID, Long>()

    init {
        val r = ShapedRecipe(recipeKey, item())
        r.shape("P P", "PEP", "PPP")
        r.setIngredient('P', Material.PHANTOM_MEMBRANE)
        r.setIngredient('E', Material.ENDER_EYE)
        Bukkit.removeRecipe(recipeKey)
        Bukkit.addRecipe(r)
        Pure.players().forEach { it.discoverRecipe(recipeKey) }
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 20L, 10L)
    }

    fun item(): ItemStack {
        val it = ItemStack(Material.LEATHER_CHESTPLATE)
        val m = it.itemMeta as LeatherArmorMeta
        m.displayName(Component.text("Invisibility Cloak", TextColor.color(0xB070FF)).decoration(TextDecoration.ITALIC, false))
        m.lore(listOf(
            Component.text("Wear it: mobs do not see you.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("Hit a mob and you are seen for 5 s.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("Bosses and the Warden are not fooled.", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)))
        m.setColor(Color.fromRGB(0x3A1F5C))
        m.isUnbreakable = true
        m.setEnchantmentGlintOverride(true)
        m.persistentDataContainer.set(tag, PersistentDataType.BYTE, 1)
        it.itemMeta = m
        return it
    }

    private fun wearing(p: Player): Boolean {
        val c = p.inventory.chestplate ?: return false
        return c.type == Material.LEATHER_CHESTPLATE && c.hasItemMeta() && c.itemMeta.persistentDataContainer.has(tag, PersistentDataType.BYTE)
    }

    private fun allowedIn(p: Player) = !Pure.isPure(p.world) && !LavaRise.isLava(p.world) && !WinterGame.isWinter(p.world)

    /** Is the player hidden from mobs right now? */
    private fun hidden(p: Player) = wearing(p) && allowedIn(p) && (seenUntil[p.uniqueId] ?: 0L) < System.currentTimeMillis()

    private fun fooled(e: Entity) = e.type !in BOSSES && !e.persistentDataContainer.has(lionKey)

    @EventHandler(ignoreCancelled = true)
    fun onTarget(e: EntityTargetEvent) {
        val p = e.target as? Player ?: return
        if (fooled(e.entity) && hidden(p)) e.isCancelled = true
    }

    /** Hurting a mob gives you away for a while. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onHit(e: EntityDamageByEntityEvent) {
        if (e.entity is Player) return
        val p = e.damager as? Player ?: (e.damager as? Projectile)?.shooter as? Player ?: return
        if (!wearing(p) || !allowedIn(p)) return
        val wasHidden = hidden(p)
        seenUntil[p.uniqueId] = System.currentTimeMillis() + REVEAL_MS
        if (wasHidden) p.sendActionBar(Component.text("Seen! Hidden again in 5 s", NamedTextColor.LIGHT_PURPLE))
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) { e.player.discoverRecipe(recipeKey) }

    /** Mobs that were after a hidden player lose them; a player whose time as seen is over is told. */
    private fun tick() {
        val now = System.currentTimeMillis()
        for (p in Pure.players()) {
            val until = seenUntil[p.uniqueId]
            if (until != null && until < now) {
                seenUntil.remove(p.uniqueId)
                if (wearing(p) && allowedIn(p)) {
                    p.sendActionBar(Component.text("Hidden again", NamedTextColor.LIGHT_PURPLE))
                    p.world.spawnParticle(Particle.WITCH, p.location.add(0.0, 1.0, 0.0), 15, 0.3, 0.6, 0.3, 0.0)
                }
            }
            if (!hidden(p)) continue
            for (e in p.getNearbyEntities(48.0, 32.0, 48.0)) {
                if (e is Mob && e.target == p && fooled(e)) e.target = null
            }
        }
    }

    fun register(r: Commands) {
        r.register("givecloak", "Gives you (or a player) an Invisibility Cloak (op only)", BasicCommand { src, args ->
            val s = src.sender
            if (s is Player && !s.isOp) { s.sendMessage("Only ops can give cloaks. Craft one: phantom membranes around an eye of ender (chestplate shape)."); return@BasicCommand }
            val t = if (args.isNotEmpty()) Bukkit.getPlayerExact(args[0]) else src.executor as? Player
            if (t == null) { s.sendMessage(if (args.isEmpty()) "Usage: givecloak <player>" else "Could not find ${args[0]}"); return@BasicCommand }
            t.inventory.addItem(item()).values.forEach { t.world.dropItemNaturally(t.location, it) }
            t.playSound(t.location, Sound.ITEM_ARMOR_EQUIP_LEATHER, 1f, 0.8f)
            t.sendMessage("You got an Invisibility Cloak! Wear it and mobs will not see you.")
            if (t != s) s.sendMessage("Gave ${t.name} an Invisibility Cloak.")
        })
    }
}
