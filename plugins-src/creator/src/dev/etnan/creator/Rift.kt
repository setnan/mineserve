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
import org.bukkit.NamespacedKey
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.event.EventHandler
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.persistence.PersistentDataType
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
 * The home spell opens the same kind of window (orange) for [HOME_SECONDS] s: every player through it comes out at
 * their own home in the world they are in: where most of the chests they placed in it stand (within 16 blocks),
 * else their bed if it is in this world. Never another world.
 * Chosen with /wa rift <place>. Not in the pure worlds, lava or winter. Pets near you come along (WandMobs).
 */
class Rift(private val plugin: JavaPlugin) : org.bukkit.event.Listener {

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

    /** The places a rift can go from w: the worlds of its family that are there, not w itself. */
    fun places(w: World): List<String> = PLACES.filter { val t = target(w, it); t != null && t != w }

    private val chestKey = NamespacedKey(plugin, "chest_home")

    /** The chests p has placed, per world name, oldest first (kept on the player, "world=x,y,z|x,y,z;…"). */
    private fun chests(p: Player): MutableMap<String, MutableList<String>> {
        val raw = p.persistentDataContainer.get(chestKey, PersistentDataType.STRING) ?: return LinkedHashMap()
        val m = LinkedHashMap<String, MutableList<String>>()
        for (part in raw.split(';')) if ('=' in part) m[part.substringBefore('=')] = part.substringAfter('=').split('|').filter { it.count { c -> c == ',' } == 2 }.toMutableList()
        return m
    }

    private fun saveChests(p: Player, m: Map<String, List<String>>) =
        p.persistentDataContainer.set(chestKey, PersistentDataType.STRING, m.entries.filter { it.value.isNotEmpty() }.joinToString(";") { "${it.key}=${it.value.joinToString("|")}" })

    private fun isChest(b: Block) = b.type == Material.CHEST || b.type == Material.TRAPPED_CHEST

    /** Every chest you place counts: where most of yours stand together is your home in that world. */
    @EventHandler(ignoreCancelled = true)
    fun onChest(e: BlockPlaceEvent) {
        val b = e.blockPlaced
        if (!isChest(b)) return
        val m = chests(e.player)
        val list = m.getOrPut(b.world.name) { ArrayList() }
        val at = "${b.x},${b.y},${b.z}"
        list.remove(at); list += at
        // chests that are gone are forgotten, and no more than 300 a world are kept
        list.removeAll { s -> s.split(',').map { it.toInt() }.let { (x, y, z) -> b.world.isChunkLoaded(x shr 4, z shr 4) && !isChest(b.world.getBlockAt(x, y, z)) } }
        while (list.size > 300) list.removeAt(0)
        saveChests(e.player, m)
        val home = homeChest(e.player, b.world)
        if (home != null && home.distanceSquared(b.location) < 16.0 * 16.0)
            e.player.sendActionBar(Component.text("Your home in this world is here (${near(e.player, b.world, home)} of your chests)", NamedTextColor.GRAY))
    }

    @EventHandler(ignoreCancelled = true)
    fun onChestGone(e: org.bukkit.event.block.BlockBreakEvent) {
        val b = e.block
        if (!isChest(b)) return
        val m = chests(e.player)
        if (m[b.world.name]?.remove("${b.x},${b.y},${b.z}") == true) saveChests(e.player, m)
    }

    /** p's chests in w that are still there. */
    private fun standing(p: Player, w: World): List<Location> =
        (chests(p)[w.name] ?: emptyList()).mapNotNull { s -> s.split(',').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 3 } }
            .map { (x, y, z) -> w.getBlockAt(x, y, z) }.filter { isChest(it) }.map { it.location }

    private fun near(p: Player, w: World, at: Location) = standing(p, w).count { it.distanceSquared(at) <= 16.0 * 16.0 }

    /** The chest at the heart of the place where most of p's chests in w stand (within 16 blocks); a tie: the newest. */
    private fun homeChest(p: Player, w: World): Location? {
        val all = standing(p, w)
        if (all.isEmpty()) return null
        return all.withIndex().maxWith(compareBy<IndexedValue<Location>> { c -> all.count { it.distanceSquared(c.value) <= 16.0 * 16.0 } }.thenBy { it.index }).value
    }

    /** Where p's home is in the world p is in: where most of p's chests stand, else the bed if it is in this world.
     *  Never another world. */
    private fun homeOf(p: Player): Location? {
        val w = p.world
        homeChest(p, w)?.let { c -> standBy(c.block)?.let { return it } }
        return p.respawnLocation?.takeIf { it.world == w }
    }

    /** A spot to stand by the chest, in front of it if there is room, facing it. */
    private fun standBy(c: Block): Location? {
        fun fits(b: Block) = b.isPassable && b.getRelative(BlockFace.UP).isPassable && !b.getRelative(BlockFace.DOWN).isPassable && !b.isLiquid
        val front = (c.blockData as? Directional)?.facing
        val tries = ArrayList<Block>()
        if (front != null) tries += c.getRelative(front)
        for (r in 1..2) for (dx in -r..r) for (dz in -r..r) for (dy in -1..1) tries += c.getRelative(dx, dy, dz)
        val at = tries.firstOrNull { fits(it) } ?: return null
        val l = at.location.add(0.5, 0.0, 0.5)
        l.direction = c.location.add(0.5, 0.5, 0.5).toVector().subtract(l.toVector().add(Vector(0.0, 1.6, 0.0)))
        return l
    }

    /** Takes p home in this world. False if p has none here. */
    private fun goHome(p: Player): Boolean {
        val to = homeOf(p) ?: return false
        p.teleport(to, PlayerTeleportEvent.TeleportCause.PLUGIN)
        return true
    }

    /** The home portal: a window open for [HOME_SECONDS] s; every player through it comes out at their own home. */
    fun openHome(p: Player): Boolean = open(p, "home")

    /** Opens the window. False (with a message) when it cannot. */
    fun open(p: Player, place: String): Boolean {
        fun no(msg: String): Boolean { p.sendActionBar(Component.text(msg, NamedTextColor.RED)); return false }
        if (!allowed(p.world)) return no("No rifts here")
        val home = place == "home"
        if (home && homeOf(p) == null) return no("You have no home in this world: place a chest where you live (or sleep in a bed here)")
        // the place chosen is not there from this world (or is this world): the first one that is
        val ok = places(p.world)
        val go = if (home || place in ok) place else ok.firstOrNull()
            ?: return no(if (target(p.world, place) == p.world) "You are in the $place already, and there is nowhere else to go from here"
                         else "This world has no nether, end or Haven to open a rift to")
        if (go != place) p.sendMessage(Component.text("No $place from here, so the rift goes to $go" +
            (if (ok.size > 1) " (sneak + scroll to choose: ${ok.joinToString(", ")})" else ""), NamedTextColor.GRAY))
        val to = if (home) p.world else target(p.world, go)!!
        val seconds = if (home) HOME_SECONDS else SECONDS
        val dir = p.location.direction.setY(0)
        if (dir.lengthSquared() < 1e-6) return no("Look ahead, not straight up or down")
        dir.normalize()
        val base = p.location.add(dir.clone().multiply(3.0))
        base.y = p.location.y
        base.yaw = p.location.yaw + 180f
        base.pitch = 0f
        val right = Vector(-dir.z, 0.0, dir.x)

        val look = when (go) {
            "nether" -> Material.NETHER_PORTAL.createBlockData { (it as Orientable).axis = org.bukkit.Axis.X }
            "end" -> Material.BLACK_CONCRETE.createBlockData()
            "haven" -> Material.WHITE_STAINED_GLASS.createBlockData()
            "home" -> Material.ORANGE_STAINED_GLASS.createBlockData()
            else -> Material.LIGHT_BLUE_STAINED_GLASS.createBlockData()
        }
        val thin = go != "nether"                                  // the portal block is thin by itself
        val d = p.world.spawn(base, BlockDisplay::class.java) { x ->
            x.block = look
            x.transformation = Transformation(
                Vector3f(-1f, 0f, if (thin) -0.05f else -1f), AxisAngle4f(),
                Vector3f(2f, 3f, if (thin) 0.1f else 2f), AxisAngle4f())
            x.brightness = Display.Brightness(15, 15)
            x.isPersistent = false
            if (go == "haven") { x.isGlowing = true; x.glowColorOverride = Color.fromRGB(0xFFD860) }
            if (home) { x.isGlowing = true; x.glowColorOverride = Color.fromRGB(0xFF9A3C) }
        }
        val particle = when (go) { "nether" -> Particle.PORTAL; "end" -> Particle.REVERSE_PORTAL; "haven" -> Particle.END_ROD; "home" -> Particle.HAPPY_VILLAGER; else -> Particle.CLOUD }
        p.world.playSound(base, Sound.BLOCK_END_PORTAL_SPAWN, 0.6f, 1.6f)
        p.sendActionBar(Component.text(if (home) "The way home – $seconds s. Walk through!" else "A window to the $go – $seconds s. Walk through!", NamedTextColor.GOLD))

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
                    else e.sendActionBar(Component.text("You have no home in this world: place a chest where you live", NamedTextColor.RED))
                    continue
                }
                gone.add(e.uniqueId)
                val at = arrival(e.location, to, go) ?: continue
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
