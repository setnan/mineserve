package dev.etnan.creator

import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockShearEntityEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityDropItemEvent
import org.bukkit.event.player.PlayerShearEntityEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import kotlin.random.Random

/**
 * What the wand's big and small spells mean beyond the look (the health is done in WandMobs.sizeHealth):
 *
 *  - strength: what a sized mob (or player) hurts, it hurts [size] times as hard, by hand, bow or explosion;
 *  - resources: what a sized mob drops when it dies, is sheared (wool, mushrooms …) or lays (eggs, scutes) comes
 *    [size]² times (a 3× sheep gives 9 times the wool, a ¼ sheep mostly none), and so does the experience.
 *    Things that do not stack (swords, armor a mob wore) are never multiplied.
 *
 * Only what the wand sized counts: it is known by the wand_size modifier on its max health, so Haven's giant whales,
 * helpers and other mobs that are big by design are not touched.
 */
class MobSize(private val plugin: JavaPlugin) : Listener {

    /** Mobs sheared or killed this tick: those drops also come through EntityDropItemEvent, and must not be multiplied twice. */
    private val sheared = mutableSetOf<java.util.UUID>()

    private fun shorn(e: Entity) {
        if (sheared.add(e.uniqueId)) org.bukkit.Bukkit.getScheduler().runTask(plugin, Runnable { sheared.remove(e.uniqueId) })
    }

    private val sizeKey = NamespacedKey(plugin, "wand_size")

    /** The wand size of e (1 when the wand did not size it). */
    fun size(e: Entity?): Double {
        val le = e as? LivingEntity ?: return 1.0
        val mod = le.getAttribute(Attribute.MAX_HEALTH)?.getModifier(sizeKey) ?: return 1.0
        return 1.0 + mod.amount
    }

    private fun resources(e: Entity?): Double = size(e).let { it * it }

    /** n times the items, split into full stacks; a fraction is a chance of one more. */
    private fun multiply(items: List<ItemStack>, n: Double): List<ItemStack> {
        val out = mutableListOf<ItemStack>()
        for (it in items) {
            if (it.type.isAir || it.maxStackSize <= 1) { out.add(it); continue }
            val exact = it.amount * n
            var total = exact.toInt() + if (Random.nextDouble() < exact - exact.toInt()) 1 else 0
            while (total > 0) {
                val take = minOf(total, it.maxStackSize)
                out.add(it.clone().also { c -> c.amount = take })
                total -= take
            }
        }
        return out
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onHit(e: EntityDamageByEntityEvent) {
        val d = e.damager
        val who = if (d is Projectile) d.shooter as? Entity else d
        val f = size(who)
        if (f != 1.0) e.damage = e.damage * f
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onDeath(e: EntityDeathEvent) {
        if (e.entity is Player) return
        shorn(e.entity)                                // the drops come through EntityDropItemEvent too
        val n = resources(e.entity)
        if (n == 1.0) return
        val more = multiply(e.drops.toList(), n)
        e.drops.clear()
        e.drops.addAll(more)
        e.droppedExp = (e.droppedExp * n).toInt()
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onShear(e: PlayerShearEntityEvent) {
        shorn(e.entity)
        val n = resources(e.entity)
        if (n != 1.0) e.drops = multiply(e.drops, n)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onShear(e: BlockShearEntityEvent) {
        shorn(e.entity)
        val n = resources(e.entity)
        if (n != 1.0) e.drops = multiply(e.drops, n)
    }

    /** Eggs, scutes and the like: a big chicken lays more. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onLay(e: EntityDropItemEvent) {
        if (e.entity.uniqueId in sheared) return
        val n = resources(e.entity)
        if (n == 1.0) return
        val item = e.itemDrop.itemStack
        val more = multiply(listOf(item), n)
        if (more.isEmpty()) { e.isCancelled = true; return }
        e.itemDrop.itemStack = more[0]
        for (extra in more.drop(1)) e.entity.world.dropItemNaturally(e.itemDrop.location, extra)
    }
}
