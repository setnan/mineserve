package dev.etnan.creator

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Entity
import org.bukkit.entity.Pig
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.PigZapEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A pig with a golden crown that lives in every Haven, in memory of Technoblade. It wanders near the players there.
 *
 *  - It never dies: nothing hurts it, lightning does not change it, and it cannot be saddled, leashed or possessed.
 *  - Hit it and you are a pig yourself for two minutes (the wand's possess spell does the work: see Possession.kt).
 *    It ends early if you leave the world, log out or would die.
 *
 * The crown is a few small gold blocks (block displays) that ride on the pig and turn with its head, so it needs
 * nothing from the resource pack. Pig and crown are temporary entities: gone when the server stops, back when
 * someone is in Haven.
 */
class CrownedPig(private val possession: Possession) : Listener {

    /** One piece of the crown: its corner seen from the pig's neck, in blocks (x to its left, z forwards). */
    private class Part(val display: BlockDisplay, val corner: Vector3f, val size: Vector3f)

    private class King(val pig: Pig, val crown: List<Part>) { var turn = Float.NaN; var alone = 0 }

    private class Curse(val body: Pig, val until: Long)

    private val kingKey = Haven.key("crowned_pig")
    private val bodyKey = Haven.key("pig_curse")
    private val kings = mutableMapOf<String, King>()                 // Haven world -> its pig
    private val cursed = mutableMapOf<UUID, Curse>()                 // player -> the pig they are

    init {
        Bukkit.getScheduler().runTaskTimer(Haven.plugin, Runnable { for (k in kings.values) if (k.pig.isValid) crownFollows(k) }, 1L, 1L)
        Bukkit.getScheduler().runTaskTimer(Haven.plugin, Runnable { second() }, 40L, 20L)
    }

    private fun isKing(e: Entity) = e is Pig && e.persistentDataContainer.has(kingKey)

    // --- The pig itself ------------------------------------------------------------------------------------------

    private fun second() {
        for (w in Haven.worlds) {
            val k = kings[w.name]
            if (k == null || !k.pig.isValid) {
                k?.let { gone(it) }
                kings.remove(w.name)
                if (w.players.isNotEmpty()) spawnNear(w.players.random())
                continue
            }
            // everyone walked off: it turns up again near someone
            k.alone = if (Haven.near(k.pig.location, 80.0)) 0 else k.alone + 1
            if (k.alone > 20) { gone(k); kings.remove(w.name) }
        }
        val now = System.currentTimeMillis()
        for ((id, c) in cursed.toList()) {
            val p = Bukkit.getPlayer(id)
            if (p != null && possession.isPossessing(p) && c.body.isValid && now < c.until) {
                val left = (c.until - now + 999) / 1000
                p.sendActionBar(Component.text("You are a pig for ${left / 60}:${(left % 60).toString().padStart(2, '0')}", NamedTextColor.LIGHT_PURPLE))
                continue
            }
            cursed.remove(id)
            if (p != null) possession.release(p, false)
            c.body.remove()
        }
    }

    private fun spawnNear(p: Player) {
        val w = p.world
        val a = Haven.rnd.nextDouble() * Math.PI * 2
        val at = Haven.safeSpot(w, p.location.blockX + (cos(a) * 20).toInt(), p.location.blockZ + (sin(a) * 20).toInt(), 8) ?: return
        val pig = w.spawn(at, Pig::class.java) { o ->
            o.isPersistent = false
            o.removeWhenFarAway = false
            o.isInvulnerable = true
            o.setAdult()
            o.ageLock = true
            o.customName(Component.text("Technoblade", NamedTextColor.GOLD))
            o.isCustomNameVisible = false                            // shown when you look at it
            o.persistentDataContainer.set(kingKey, PersistentDataType.BYTE, 1)
        }
        kings[w.name] = King(pig, crown(pig))
    }

    private fun gone(k: King) {
        k.crown.forEach { it.display.remove() }
        k.pig.remove()
    }

    // --- The crown -------------------------------------------------------------------------------------------------

    /** A golden band with a point in each corner and a red stone in front, on top of the head. */
    private fun crown(pig: Pig): List<Part> {
        val parts = ArrayList<Part>()
        fun piece(m: Material, x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float) {
            val d = pig.world.spawn(pig.location, BlockDisplay::class.java) { o ->
                o.isPersistent = false
                o.block = m.createBlockData()
                o.interpolationDuration = 2
                o.teleportDuration = 2
            }
            pig.addPassenger(d)
            parts.add(Part(d, Vector3f(x, HEAD_TOP + y, HEAD_MIDDLE - NECK + z), Vector3f(sx, sy, sz)))
        }
        piece(Material.GOLD_BLOCK, -0.17f, 0f, -0.17f, 0.34f, 0.07f, 0.34f)
        for (x in floatArrayOf(-0.17f, 0.09f)) for (z in floatArrayOf(-0.17f, 0.09f)) piece(Material.GOLD_BLOCK, x, 0.07f, z, 0.08f, 0.11f, 0.08f)
        piece(Material.GOLD_BLOCK, -0.04f, 0.07f, 0.09f, 0.08f, 0.15f, 0.08f)            // the tall point in front
        piece(Material.REDSTONE_BLOCK, -0.035f, 0.015f, 0.17f, 0.07f, 0.045f, 0.015f)   // the red stone
        return parts
    }

    /** The crown sits on the head: it turns with the head, around the neck. */
    private fun crownFollows(k: King) {
        val head = k.pig.location.yaw
        val turn = Math.toRadians((head - k.pig.bodyYaw).toDouble()).toFloat()
        val moved = k.turn.isNaN() || abs(turn - k.turn) > 0.02f
        if (moved) k.turn = turn
        val nx = NECK * sin(turn)
        val nz = NECK * cos(turn)
        for (part in k.crown) {
            val d = part.display
            if (!d.isValid) continue
            d.setRotation(head, 0f)
            if (!moved) continue
            d.interpolationDelay = 0
            d.transformation = Transformation(Vector3f(nx + part.corner.x, part.corner.y, nz + part.corner.z), Quaternionf(), part.size, Quaternionf())
        }
    }

    // --- Hit it, and you are a pig --------------------------------------------------------------------------------

    @EventHandler
    fun onAttack(e: PrePlayerAttackEntityEvent) {
        if (!isKing(e.attacked)) return
        e.isCancelled = true
        val p = e.player
        val at = e.attacked.location.add(0.0, 0.6, 0.0)
        at.world.spawnParticle(Particle.TOTEM_OF_UNDYING, at, 30, 0.3, 0.4, 0.3, 0.3)
        at.world.playSound(at, Sound.ENTITY_PIG_AMBIENT, 1f, 0.7f)
        if (p.uniqueId in cursed || possession.isPossessing(p)) return
        val body = p.world.spawn(p.location, Pig::class.java) { o ->
            o.isSilent = true
            o.persistentDataContainer.set(bodyKey, PersistentDataType.BYTE, 1)
        }
        if (!possession.possess(p, body, quiet = true)) { body.remove(); return }
        cursed[p.uniqueId] = Curse(body, System.currentTimeMillis() + CURSE_MS)
        p.sendMessage(Component.text("Technoblade never dies! You are a pig for two minutes.", NamedTextColor.GOLD))
    }

    @EventHandler(ignoreCancelled = true)
    fun onDamage(e: EntityDamageEvent) {
        if (isKing(e.entity)) e.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onLightning(e: PigZapEvent) {
        if (isKing(e.entity) || e.entity.persistentDataContainer.has(bodyKey)) e.isCancelled = true
    }

    /** No saddle, no lead, no carrots. */
    @EventHandler(ignoreCancelled = true)
    fun onInteract(e: PlayerInteractEntityEvent) {
        if (isKing(e.rightClicked)) e.isCancelled = true
    }

    fun shutdown() {
        for ((id, c) in cursed) { Bukkit.getPlayer(id)?.let { possession.release(it, false) }; c.body.remove() }
        cursed.clear()
        kings.values.forEach { gone(it) }
        kings.clear()
    }

    private companion object {
        const val CURSE_MS = 120_000L
        const val NECK = 0.375f            // from the middle of the pig forwards to where its head turns
        const val HEAD_MIDDLE = 0.625f     // from the middle of the pig forwards to the middle of its head
        const val HEAD_TOP = 0.13f         // from where a rider sits up to the top of the head
    }
}
