package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityToggleGlideEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector
import java.util.UUID

/**
 * The wand's soar spell: flying as with an elytra, without one.
 *
 *  - Right-click: a rocket boost where you look (from the ground it lifts you first). You glide as with an elytra
 *    (the game's own gliding: look down to dive, up to climb, steer by looking) and every right-click is another
 *    rocket, like fireworks.
 *  - Scroll (without sneaking) while you soar with the wand in hand: speed from 1x (a firework rocket) up to 10x.
 *    Remembered until the server restarts. Faster than the world loads at the top: you may reach land not yet there.
 *  - The power is in the wand: put it away (another slot, drop it) and you fall like anybody else. Holding a wand
 *    is enough to glide, whatever spell it is on: fall more than 3 blocks with it in hand (and not sneaking) and you
 *    glide as with an elytra; the rocket and the speed come only from the soar spell.
 *  - It ends when you land, go into water or lava, or sneak while gliding; no fall damage while you fly and for 3 s after,
 *    and no damage from flying into a wall.
 *  - Not in the pure worlds, lava or winter.
 *
 * How: the server lets a player glide only with an elytra on, and turns gliding off otherwise (EntityToggleGlideEvent).
 * While soaring that event is cancelled, so the game's own elytra flight goes on.
 */
class Soar(private val plugin: JavaPlugin, private val holdsWand: java.util.function.Predicate<Player>) : Listener {

    companion object { const val BOOST_TICKS = 22 }

    private val soaring = mutableMapOf<UUID, Long>()         // player -> since (ms)
    private val boost = mutableMapOf<UUID, Int>()            // player -> rocket ticks left
    private val safeUntil = mutableMapOf<UUID, Long>()       // no fall damage until
    private val speed = mutableMapOf<UUID, Int>()            // player -> 1..10

    fun isSoaring(p: Player) = p.uniqueId in soaring

    /** One step faster (+1) or slower (-1), shown as a bar. */
    fun changeSpeed(p: Player, d: Int) {
        val n = ((speed[p.uniqueId] ?: 1) + d).coerceIn(1, 10)
        speed[p.uniqueId] = n
        p.sendActionBar(Component.text("Speed ", NamedTextColor.GOLD)
            .append(Component.text("■".repeat(n), if (n > 6) NamedTextColor.RED else if (n > 3) NamedTextColor.YELLOW else NamedTextColor.GREEN))
            .append(Component.text("□".repeat(10 - n) + "  ${n}x", NamedTextColor.GRAY)))
        p.playSound(p.location, Sound.BLOCK_NOTE_BLOCK_PLING, 0.5f, 0.6f + n * 0.12f)
    }

    init {
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)
    }

    private fun allowed(p: Player) = !Pure.isPure(p.world) && !LavaRise.isLava(p.world) && !WinterGame.isWinter(p.world)

    fun cast(p: Player): Boolean {
        if (!allowed(p)) { p.sendActionBar(Component.text("No flying here", NamedTextColor.RED)); return false }
        if (p.gameMode == GameMode.SPECTATOR) return false
        if (p.isInsideVehicle) p.leaveVehicle()
        val id = p.uniqueId
        if (id !in soaring) {
            soaring[id] = System.currentTimeMillis()
            if (p.isOnGround || !p.isGliding) {                    // lift off first, then glide
                p.velocity = p.velocity.add(Vector(0.0, 1.1, 0.0))
                Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                    if (p.isOnline && p.uniqueId in soaring) { p.isGliding = true; boost[p.uniqueId] = BOOST_TICKS }
                }, 5L)
            } else boost[id] = BOOST_TICKS
            p.sendActionBar(Component.text("Soaring! Look where you want to go, right-click = rocket, scroll = speed (${speed[id] ?: 1}x), sneak to drop", NamedTextColor.GOLD))
        } else {
            p.isGliding = true
            boost[id] = BOOST_TICKS
        }
        p.world.playSound(p.location, Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 1f, 1f)
        return true
    }

    private fun stop(p: Player) {
        soaring.remove(p.uniqueId)
        boost.remove(p.uniqueId)
        safeUntil[p.uniqueId] = System.currentTimeMillis() + 3000
        if (p.isGliding) p.isGliding = false
    }

    /** Falling with a wand in hand: glide. */
    private fun catchFalling() {
        for (p in Pure.players()) {
            if (p.uniqueId in soaring || p.isOnGround || p.isGliding || p.isFlying || p.isSneaking || p.isInWater || p.isInLava
                || p.isInsideVehicle || p.gameMode == GameMode.SPECTATOR || p.fallDistance < 3f || !allowed(p) || !holdsWand.test(p)) continue
            soaring[p.uniqueId] = System.currentTimeMillis() - 1000
            p.isGliding = true
            p.world.playSound(p.location, Sound.ITEM_ELYTRA_FLYING, 0.3f, 1.4f)
        }
    }

    private fun tick() {
        catchFalling()
        val now = System.currentTimeMillis()
        for (id in soaring.keys.toList()) {
            val p = Bukkit.getPlayer(id)
            if (p == null) { soaring.remove(id); boost.remove(id); continue }
            val since = now - (soaring[id] ?: now)
            if (!allowed(p) || p.isInWater || p.isInLava || p.isFlying || p.isInsideVehicle
                || since > 600 && (p.isOnGround || !p.isGliding && boost[id] == null)
                || since > 600 && p.isSneaking && p.isGliding) { stop(p); continue }
            if (!holdsWand.test(p)) {                                 // the power is in the wand
                stop(p)
                safeUntil.remove(id)
                p.sendActionBar(Component.text("You let go of the wand – you fall!", NamedTextColor.RED))
                continue
            }
            val left = boost[id] ?: continue
            // what a firework rocket does to a gliding player, each tick
            val look = p.location.direction
            val v = p.velocity
            val k = (speed[id] ?: 1).toDouble()                      // 1x = a firework rocket
            val top = 1.5 * k
            p.velocity = v.add(Vector(look.x * 0.1 * k + (look.x * top - v.x) * 0.5, look.y * 0.1 * k + (look.y * top - v.y) * 0.5, look.z * 0.1 * k + (look.z * top - v.z) * 0.5))
            p.world.spawnParticle(Particle.FIREWORK, p.location.add(0.0, 0.5, 0.0), 2, 0.1, 0.1, 0.1, 0.02)
            if (left <= 1) boost.remove(id) else boost[id] = left - 1
        }
    }

    /** Keeps the game's own gliding going without an elytra while soaring. */
    @EventHandler(priority = EventPriority.HIGH)
    fun onGlide(e: EntityToggleGlideEvent) {
        val p = e.entity as? Player ?: return
        if (e.isGliding || p.uniqueId !in soaring) return
        if (p.isOnGround || p.isInWater || p.isInLava) return
        e.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onFall(e: EntityDamageEvent) {
        val p = e.entity as? Player ?: return
        if (e.cause != EntityDamageEvent.DamageCause.FALL && e.cause != EntityDamageEvent.DamageCause.FLY_INTO_WALL) return
        if (p.uniqueId in soaring || (safeUntil[p.uniqueId] ?: 0L) > System.currentTimeMillis()) e.isCancelled = true
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) { soaring.remove(e.player.uniqueId); boost.remove(e.player.uniqueId) }
}
