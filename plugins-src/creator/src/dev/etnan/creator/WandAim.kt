package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.FluidCollisionMode
import org.bukkit.NamespacedKey
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.RayTraceResult

/**
 * What the Magic Wand points at. The body a player has taken over, the figure of a mob with a skin and the parts of a
 * statue are never hit, and the Lion of Haven is beyond the wand.
 */
class WandAim(
    plugin: JavaPlugin,
    /** A possessed body or the figure of a skin: the wand looks straight through it. */
    private val unseen: (Entity) -> Boolean,
    private val statuePart: (Entity) -> Boolean,
) {
    private val lionKey = NamespacedKey(plugin, "the_lion")

    fun blockHit(p: Player, range: Double): RayTraceResult? = p.rayTraceBlocks(range, FluidCollisionMode.NEVER)

    /** The Lion of Haven: the wand does nothing to it at all. */
    private fun lion(e: Entity): Boolean = e.persistentDataContainer.has(lionKey)

    fun beyond(p: Player, e: Entity): Boolean {
        if (!lion(e)) return false
        p.sendActionBar(Component.text("The wand has no power over the Lion", NamedTextColor.GOLD))
        return true
    }

    /** The first entity within 32 blocks in p's line of sight, through walls too. */
    fun pointed(p: Player, players: Boolean = true): Entity? =
        p.world.rayTraceEntities(p.eyeLocation, p.eyeLocation.direction, 32.0, 0.6) { e -> e !== p && !unseen(e) && (players || e !is Player) }?.hitEntity

    /** The living thing p points at, when no wall is in the way. */
    fun living(p: Player, range: Double, players: Boolean): LivingEntity? {
        val eye = p.eyeLocation
        val r = p.world.rayTraceEntities(eye, eye.direction, range, 0.4) { e ->
            e !== p && !unseen(e) && !statuePart(e) && e is LivingEntity && (players || e !is Player)
        } ?: return null
        val hit = r.hitEntity ?: return null
        val wall = blockHit(p, range)
        if (wall != null && wall.hitPosition.distanceSquared(eye.toVector()) < r.hitPosition.distanceSquared(eye.toVector())) return null
        return hit as LivingEntity
    }

    fun miss(p: Player): Boolean {
        p.sendActionBar(Component.text("Missed – point at something", NamedTextColor.RED))
        return false
    }
}
