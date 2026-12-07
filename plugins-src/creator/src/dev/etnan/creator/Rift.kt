package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.data.Orientable
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Transformation
import org.bukkit.util.Vector
import org.joml.AxisAngle4f
import org.joml.Vector3f
import java.util.UUID
import kotlin.random.Random

/**
 * The wand's rift spell: a window 2 wide and 3 high opens 3 blocks in front of you for [SECONDS] seconds, and whoever
 * walks through it (players and mobs) comes out in the chosen place of the same world family:
 *
 *   overworld   the world itself (from the nether at x8)
 *   nether      <world>_nether (at /8), on safe ground or a small obsidian ledge
 *   end         <world>_the_end, on the platform at 100 49 0 (made like Minecraft's own)
 *   haven       <world>_haven, on an island near the same spot, or a small quartz ledge
 *
 * The home spell opens the same kind of window (orange) for [HOME_SECONDS] s: every
 * player through it comes out at their own home, the one from /save home (set it in your base), else their bed.
 * Chosen with /wa rift <place>. Not in the pure worlds, lava or winter. Pets near you come along (WandMobs).
 */
class Rift(private val plugin: JavaPlugin) {

    companion object {
        const val SECONDS = 5
        const val HOME_SECONDS = 2
        val PLACES = listOf("nether", "end", "haven", "overworld")
    }

    private fun allowed(w: World) = !Pure.isPure(w) && !LavaRise.isLava(w) && !WinterGame.isWinter(w)

    private fun target(from: World, place: String): World? {
        val root = Haven.root(from)
        return when (place) {
            "overworld" -> Bukkit.getWorld(root)
            "nether" -> Bukkit.getWorld(root + "_nether")
            "end" -> Bukkit.getWorld(root + "_the_end")
            "haven" -> Bukkit.getWorld(root + "_haven")
            else -> null
        }
    }

    /** The datapack's home (/save home) of p exists: checked with a score, since its storage has no API. */
    private fun hasSavedHome(p: Player): Boolean {
        val sb = Bukkit.getScoreboardManager().mainScoreboard
        if (sb.getObjective("creator_home") == null) sb.registerNewObjective("creator_home", org.bukkit.scoreboard.Criteria.DUMMY, Component.text("home"))
        val id = (p.uniqueId.mostSignificantBits shr 32).toInt()
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "execute store success score #home creator_home run data get storage supermann:home h.\"$id\"")
        return sb.getObjective("creator_home")!!.getScore("#home").score == 1
    }

    /** Takes p home: the home from /save home, else the bed (or respawn anchor). False if p has neither. */
    private fun goHome(p: Player): Boolean {
        if (hasSavedHome(p)) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "execute as ${p.uniqueId} run function supermann:home")
            return true
        }
        val bed = p.respawnLocation ?: return false
        p.teleport(bed, PlayerTeleportEvent.TeleportCause.PLUGIN)
        return true
    }

    /** The home portal: a window open for [HOME_SECONDS] s; every player through it comes out at their own home. */
    fun openHome(p: Player): Boolean = open(p, "home")

    /** Opens the window. False (with a message) when it cannot. */
    fun open(p: Player, place: String): Boolean {
        fun no(msg: String): Boolean { p.sendActionBar(Component.text(msg, NamedTextColor.RED)); return false }
        if (!allowed(p.world)) return no("No rifts here")
        val home = place == "home"
        if (home && !hasSavedHome(p) && p.respawnLocation == null) return no("You have no home: stand in your base and type /save home (or sleep in a bed)")
        val to = if (home) p.world else target(p.world, place) ?: return no("This world has no $place")
        if (!home && to == p.world) return no("You are in the $place already")
        val seconds = if (home) HOME_SECONDS else SECONDS
        val dir = p.location.direction.setY(0)
        if (dir.lengthSquared() < 1e-6) return no("Look ahead, not straight up or down")
        dir.normalize()
        val base = p.location.add(dir.clone().multiply(3.0))
        base.y = p.location.y
        base.yaw = p.location.yaw + 180f
        base.pitch = 0f
        val right = Vector(-dir.z, 0.0, dir.x)

        val look = when (place) {
            "nether" -> Material.NETHER_PORTAL.createBlockData { (it as Orientable).axis = org.bukkit.Axis.X }
            "end" -> Material.BLACK_CONCRETE.createBlockData()
            "haven" -> Material.WHITE_STAINED_GLASS.createBlockData()
            "home" -> Material.ORANGE_STAINED_GLASS.createBlockData()
            else -> Material.LIGHT_BLUE_STAINED_GLASS.createBlockData()
        }
        val thin = place != "nether"                                  // the portal block is thin by itself
        val d = p.world.spawn(base, BlockDisplay::class.java) { x ->
            x.block = look
            x.transformation = Transformation(
                Vector3f(-1f, 0f, if (thin) -0.05f else -1f), AxisAngle4f(),
                Vector3f(2f, 3f, if (thin) 0.1f else 2f), AxisAngle4f())
            x.brightness = Display.Brightness(15, 15)
            x.isPersistent = false
            if (place == "haven") { x.isGlowing = true; x.glowColorOverride = Color.fromRGB(0xFFD860) }
            if (home) { x.isGlowing = true; x.glowColorOverride = Color.fromRGB(0xFF9A3C) }
        }
        val particle = when (place) { "nether" -> Particle.PORTAL; "end" -> Particle.REVERSE_PORTAL; "haven" -> Particle.END_ROD; "home" -> Particle.HAPPY_VILLAGER; else -> Particle.CLOUD }
        p.world.playSound(base, Sound.BLOCK_END_PORTAL_SPAWN, 0.6f, 1.6f)
        p.sendActionBar(Component.text(if (home) "The way home – $seconds s. Walk through!" else "A window to the $place – $seconds s. Walk through!", NamedTextColor.GOLD))

        val gone = mutableSetOf<UUID>()
        var t = 0
        Bukkit.getScheduler().runTaskTimer(plugin, { task ->
            t++
            if (t > seconds * 20 || !d.isValid) {
                if (d.isValid) { d.world.spawnParticle(Particle.CLOUD, base.clone().add(0.0, 1.5, 0.0), 30, 0.6, 1.0, 0.6, 0.02); d.remove() }
                base.world.playSound(base, Sound.BLOCK_BEACON_DEACTIVATE, 0.7f, 1.4f)
                task.cancel(); return@runTaskTimer
            }
            if (t % 3 == 0) for (i in 0 until 6) {
                val side = right.clone().multiply(Random.nextDouble(-1.0, 1.0))
                base.world.spawnParticle(particle, base.clone().add(side).add(0.0, Random.nextDouble(0.0, 3.0), 0.0), 1, 0.0, 0.0, 0.0, 0.02)
            }
            for (e in base.world.getNearbyEntities(base, 2.5, 3.5, 2.5)) {
                if (e !is LivingEntity || e.uniqueId in gone || e.isInsideVehicle) continue
                val v = e.location.toVector().subtract(base.toVector())
                if (Math.abs(v.dot(dir)) > 0.7 || Math.abs(v.dot(right)) > 1.1 || v.y < -0.6 || v.y > 2.6) continue
                if (home) {                                            // players only, each to their own home
                    if (e !is Player) continue
                    gone.add(e.uniqueId)
                    if (goHome(e)) { e.fallDistance = 0f; e.playSound(e.location, Sound.BLOCK_PORTAL_TRAVEL, 0.25f, 1.6f) }
                    else e.sendActionBar(Component.text("You have no home: /save home in your base", NamedTextColor.RED))
                    continue
                }
                gone.add(e.uniqueId)
                val at = arrival(e.location, to, place) ?: continue
                at.yaw = e.location.yaw
                e.teleport(at, PlayerTeleportEvent.TeleportCause.PLUGIN)
                e.fallDistance = 0f
                to.playSound(at, Sound.BLOCK_PORTAL_TRAVEL, 0.25f, 1.6f)
            }
        }, 1L, 1L)
        return true
    }

    /** Where someone at [from] comes out in [to]. */
    private fun arrival(from: Location, to: World, place: String): Location? {
        val fw = from.world
        val factor = when {
            place == "nether" && fw.environment != World.Environment.NETHER -> 1.0 / 8
            fw.environment == World.Environment.NETHER && place != "nether" -> 8.0
            else -> 1.0
        }
        val x = (from.x * factor).toInt().coerceIn(-29_000_000, 29_000_000)
        val z = (from.z * factor).toInt().coerceIn(-29_000_000, 29_000_000)
        return when (place) {
            "end" -> endPlatform(to)
            "nether" -> netherSpot(to, x, z)
            "haven" -> Haven.safeSpot(to, x, z, 48) ?: ledge(to, x, 120, z, Material.QUARTZ_BLOCK)
            else -> Haven.safeSpot(to, x, z, 16) ?: to.getHighestBlockAt(x, z).location.add(0.5, 1.0, 0.5)
        }
    }

    private fun netherSpot(w: World, x: Int, z: Int): Location {
        for (i in 0 until 60) {
            val bx = x + Random.nextInt(-16, 17)
            val bz = z + Random.nextInt(-16, 17)
            for (y in 32..112) {
                val b = w.getBlockAt(bx, y, bz)
                if (b.type.isSolid && b.type != Material.MAGMA_BLOCK && w.getBlockAt(bx, y + 1, bz).type.isAir && w.getBlockAt(bx, y + 2, bz).type.isAir)
                    return Location(w, bx + 0.5, y + 1.0, bz + 0.5)
            }
        }
        return ledge(w, x, 64, z, Material.OBSIDIAN)
    }

    /** A 3x3 floor of m under (x, y, z) with room above. */
    private fun ledge(w: World, x: Int, y: Int, z: Int, m: Material): Location {
        for (dx in -1..1) for (dz in -1..1) {
            w.getBlockAt(x + dx, y - 1, z + dz).type = m
            for (dy in 0..2) w.getBlockAt(x + dx, y + dy, z + dz).type = Material.AIR
        }
        return Location(w, x + 0.5, y.toDouble(), z + 0.5)
    }

    /** Minecraft's own end platform: obsidian 5x5 at y 48 with air above, arriving at 100 49 0. */
    private fun endPlatform(w: World): Location {
        for (dx in -2..2) for (dz in -2..2) {
            w.getBlockAt(100 + dx, 48, dz).type = Material.OBSIDIAN
            for (dy in 1..3) w.getBlockAt(100 + dx, 48 + dy, dz).type = Material.AIR
        }
        return Location(w, 100.5, 49.0, 0.5, 90f, 0f)
    }
}
