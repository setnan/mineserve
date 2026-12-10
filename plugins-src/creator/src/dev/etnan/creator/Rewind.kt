package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.BlockData
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import java.io.File
import kotlin.math.abs

/**
 * Turning time back, and keeping people safe while the land moves.
 *
 * The journal: every block the wand changes (whatever the spell, whoever cast it) is written down with when, what it
 * was and what it became, for [KEEP_DAYS] days, also over restarts (plugins/Creator/rewind.txt).
 *
 * rewind: everything the wand changed round where you point (the wand's radius) in the last 10 minutes, hour, day
 * or week (/wa rewind <time>) goes back to how it was, the newest first, a wave at a time. A block somebody has
 * changed by hand since is left alone. /wand undo puts it back again.
 *
 * /wa rewind all: everything the wand has changed in the whole world you are in, as far back as the journal goes.
 * The first cast only says how much that is; cast again within [CONFIRM_SECONDS] s and it happens.
 *
 * Safety: where a spell moves the land, players and mobs are safe for [SAFE_SECONDS] s: whoever is buried is lifted
 * out, and nobody is hurt by suffocating, falling, falling blocks, lava, fire or a hot floor there.
 */
class Rewind(private val plugin: JavaPlugin) : Listener {

    companion object {
        const val KEEP_DAYS = 30
        const val SAFE_SECONDS = 15
        const val MAX = 1_500_000
        const val ALL = "all"                    // the whole world, as far back as the journal goes
        const val CONFIRM_SECONDS = 15
        val TIMES = linkedMapOf("10m" to 10L, "1h" to 60L, "1d" to 1440L, "1w" to 10080L, ALL to KEEP_DAYS * 1440L)
        const val DEFAULT = "1h"
    }

    private class Entry(val time: Long, val world: String, val x: Int, val y: Int, val z: Int, val old: String, val now: String)

    private val journal = ArrayList<Entry>()
    private val file = File(plugin.dataFolder, "rewind.txt")
    private var dirty = false
    private val asked = HashMap<java.util.UUID, Long>()        // who was told how much "all" is, and until when a cast more confirms it

    init {
        load()
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { if (dirty) save() }, 20L * 300, 20L * 300)
    }

    // --- the journal -------------------------------------------------------------------------------------

    /** Writes down what a spell changed: entries [Block, old] (the block is new now) or [Block, old, new]. */
    fun record(entries: List<Array<Any>>) {
        val t = System.currentTimeMillis()
        for (e in entries) {
            if (e.size < 2) continue
            val b = e[0] as? Block ?: continue
            val old = (e[1] as? BlockData)?.asString ?: continue
            val now = ((if (e.size >= 3) e[2] else null) as? BlockData ?: b.blockData).asString
            if (old == now) continue
            journal += Entry(t, b.world.name, b.x, b.y, b.z, old, now)
        }
        if (journal.size > MAX) journal.subList(0, journal.size - MAX).clear()
        dirty = true
        guard(entries.mapNotNull { it.getOrNull(0) as? Block })
    }

    private fun load() {
        if (!file.exists()) return
        val since = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        file.forEachLine { l ->
            val f = l.split('\t')
            if (f.size == 7) f[0].toLongOrNull()?.takeIf { it >= since }?.let { t ->
                journal += Entry(t, f[1], f[2].toInt(), f[3].toInt(), f[4].toInt(), f[5], f[6])
            }
        }
    }

    fun save() {
        val since = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        journal.removeAll { it.time < since }
        plugin.dataFolder.mkdirs()
        val tmp = File(plugin.dataFolder, "rewind.txt.tmp")
        tmp.bufferedWriter().use { w -> for (e in journal) w.write("${e.time}\t${e.world}\t${e.x}\t${e.y}\t${e.z}\t${e.old}\t${e.now}\n") }
        tmp.renameTo(file)
        dirty = false
    }

    // --- rewind --------------------------------------------------------------------------------------------

    /** Turns back what the wand changed round where p points. The undo entries [Block, old, new], or null. */
    fun cast(p: Player, radius: Int, time: String): List<Array<Any>>? {
        val minutes = TIMES[time] ?: TIMES[DEFAULT]!!
        val hit = p.rayTraceBlocks(96.0, FluidCollisionMode.NEVER)?.hitBlock?.location ?: p.location
        val w = p.world
        val all = time == ALL
        val r = if (all) Int.MAX_VALUE else radius.coerceIn(3, 64)
        val since = System.currentTimeMillis() - minutes * 60_000L
        // per block: what it was before the first change in the time, and what the wand made it last
        val first = HashMap<Long, Entry>()
        val last = HashMap<Long, Entry>()
        val used = ArrayList<Entry>()
        for (e in journal) {
            if (e.time < since || e.world != w.name || (!all && (abs(e.x - hit.blockX) > r || abs(e.z - hit.blockZ) > r))) continue
            val k = (e.x.toLong() shl 38) or ((e.z.toLong() and 0x3FFFFFF) shl 12) or (e.y.toLong() and 0xFFF)
            if (k !in first) first[k] = e
            last[k] = e
            used += e
        }
        if (first.isEmpty()) {
            p.sendActionBar(Component.text(if (all) "The wand has changed nothing in this world that I remember" else "The wand has changed nothing here in the last ${label(time)}", NamedTextColor.RED))
            return null
        }
        if (all) {                                                            // a whole world: say how much first
            val now = System.currentTimeMillis()
            if ((asked.remove(p.uniqueId) ?: 0L) < now) {
                asked[p.uniqueId] = now + CONFIRM_SECONDS * 1000L
                val days = ((now - used.minOf { it.time }) / 86_400_000L).toInt()
                p.sendMessage(Component.text("Rewind all: ${first.size} blocks the wand has changed in ${w.name}, the oldest ${if (days == 0) "from today" else "$days days ago"}, " +
                    "go back to how they were. What is built by hand stays. Cast again within $CONFIRM_SECONDS seconds to do it.", NamedTextColor.GOLD))
                return null
            }
        }
        val undo = ArrayList<Array<Any>>()
        var skipped = 0
        // the newest changes go first, top down, in waves
        val todo = last.entries.sortedWith(compareByDescending<Map.Entry<Long, Entry>> { it.value.time }.thenByDescending { it.value.y })
        for ((k, l) in todo) {
            val b = w.getBlockAt(l.x, l.y, l.z)
            val made = runCatching { Bukkit.createBlockData(l.now).material }.getOrNull()
            if (b.type != made) { skipped++; continue }                       // changed by hand since: left alone
            val back = runCatching { Bukkit.createBlockData(first[k]!!.old) }.getOrNull() ?: continue
            undo += arrayOf(b, b.blockData.clone(), back)
        }
        journal.removeAll(used.toSet())
        dirty = true
        guard(undo.map { it[0] as Block })
        var i = 0
        val per = 3000
        Bukkit.getScheduler().runTaskTimer(plugin, { task ->
            val end = minOf(undo.size, i + per)
            for (j in i until end) {
                val b = undo[j][0] as Block
                b.setBlockData(undo[j][2] as BlockData, false)
                if (j % 40 == 0) w.spawnParticle(Particle.REVERSE_PORTAL, b.location.add(0.5, 0.5, 0.5), 4, 0.3, 0.3, 0.3, 0.02)
            }
            i = end
            if (i >= undo.size) task.cancel()
        }, 1L, 1L)
        w.playSound(hit, Sound.BLOCK_BEACON_DEACTIVATE, 1.5f, 0.6f)
        w.playSound(hit, Sound.ITEM_TRIDENT_RETURN, 1.5f, 0.5f)
        p.sendActionBar(Component.text("Time turns back: ${undo.size} blocks as they were ${if (all) "before the wand touched them" else "${label(time)} ago"}" +
            (if (skipped > 0) ", $skipped changed by hand since are left" else "") + ". /wand undo puts it back.", NamedTextColor.GOLD))
        return undo
    }

    private fun label(t: String) = when (t) { "10m" -> "10 minutes"; "1h" -> "hour"; "1d" -> "day"; "1w" -> "week"; else -> t }

    // --- safety ----------------------------------------------------------------------------------------------

    private class Zone(val world: World, val x0: Int, val z0: Int, val x1: Int, val z1: Int, val y0: Int, val y1: Int, val until: Long) {
        fun has(l: Location) = l.world == world && l.blockX in x0..x1 && l.blockZ in z0..z1 && l.blockY in y0..y1
    }

    private val zones = ArrayList<Zone>()

    /** Round where p points (radius r), for spells whose changes are not all known now (they fall, flow, grow). */
    fun guard(p: Player, r: Int) {
        val at = p.rayTraceBlocks(96.0, FluidCollisionMode.NEVER)?.hitBlock?.location ?: p.location
        zone(at.world, at.blockX - r - 6, at.blockZ - r - 6, at.blockX + r + 6, at.blockZ + r + 6, at.blockY - 48, at.blockY + 64)
    }

    private fun guard(blocks: List<Block>) {
        if (blocks.isEmpty()) return
        val w = blocks[0].world
        zone(w, blocks.minOf { it.x } - 4, blocks.minOf { it.z } - 4, blocks.maxOf { it.x } + 4, blocks.maxOf { it.z } + 4,
            blocks.minOf { it.y } - 4, blocks.maxOf { it.y } + 16)
    }

    private fun zone(w: World, x0: Int, z0: Int, x1: Int, z1: Int, y0: Int, y1: Int) {
        val now = System.currentTimeMillis()
        zones.removeAll { it.until < now }
        val z = Zone(w, x0, z0, x1, z1, y0, y1, now + SAFE_SECONDS * 1000L)
        zones += z
        // whoever is buried now or in a moment (the land may still be moving) is lifted out
        for (delay in listOf(1L, 10L, 40L, 100L)) Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            val cx = (x0 + x1) / 2.0; val cz = (z0 + z1) / 2.0
            for (e in w.getNearbyEntities(Location(w, cx, (y0 + y1) / 2.0, cz), (x1 - x0) / 2.0 + 1, (y1 - y0) / 2.0 + 1, (z1 - z0) / 2.0 + 1)) {
                if (e is LivingEntity && z.has(e.location)) rescue(e)
            }
        }, delay)
    }

    private fun stuck(b: Block) = !b.isPassable || b.type == org.bukkit.Material.LAVA

    private fun rescue(e: LivingEntity) {
        val l = e.location
        var b = l.block
        if (!stuck(b) && !stuck(b.getRelative(0, 1, 0))) return
        for (i in 0 until 96) {
            b = b.getRelative(0, 1, 0)
            if (!stuck(b) && !stuck(b.getRelative(0, 1, 0)) && b.y < l.world.maxHeight - 2) {
                val to = b.location.add(0.5, 0.0, 0.5)
                to.yaw = l.yaw; to.pitch = l.pitch
                e.teleport(to)
                e.fallDistance = 0f
                e.fireTicks = 0
                e.world.spawnParticle(Particle.CLOUD, to.clone().add(0.0, 1.0, 0.0), 10, 0.3, 0.5, 0.3, 0.02)
                return
            }
        }
    }

    private val harmless = setOf(EntityDamageEvent.DamageCause.SUFFOCATION, EntityDamageEvent.DamageCause.FALL,
        EntityDamageEvent.DamageCause.FALLING_BLOCK, EntityDamageEvent.DamageCause.LAVA, EntityDamageEvent.DamageCause.FIRE,
        EntityDamageEvent.DamageCause.FIRE_TICK, EntityDamageEvent.DamageCause.HOT_FLOOR, EntityDamageEvent.DamageCause.CONTACT,
        EntityDamageEvent.DamageCause.DROWNING, EntityDamageEvent.DamageCause.FLY_INTO_WALL)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onHurt(e: EntityDamageEvent) {
        if (zones.isEmpty() || e.cause !in harmless) return
        val ent = e.entity as? LivingEntity ?: return
        val now = System.currentTimeMillis()
        if (zones.none { it.until >= now && it.has(ent.location) }) return
        e.isCancelled = true
        ent.fireTicks = 0
        if (e.cause == EntityDamageEvent.DamageCause.LAVA || e.cause == EntityDamageEvent.DamageCause.FIRE)
            ent.addPotionEffect(PotionEffect(PotionEffectType.FIRE_RESISTANCE, SAFE_SECONDS * 20, 0, false, false))
        if (e.cause == EntityDamageEvent.DamageCause.SUFFOCATION || e.cause == EntityDamageEvent.DamageCause.LAVA || e.cause == EntityDamageEvent.DamageCause.DROWNING) rescue(ent)
    }
}
