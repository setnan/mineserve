package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Creeper
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.Entity
import org.bukkit.entity.Flying
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Silly things for mobs, all of them for a while and then they are themselves again:
 *
 *  scare   every mob that can see you (48 blocks) is scared stiff of you: it screams, sweats and runs away from you
 *          as fast as it can for 15 s; monsters forget about hunting you, a creeper stops hissing
 *  dance   the mobs around you (16 blocks) dance for 12 s: they spin, hop and the notes fly
 *  conga   the mobs around you (16 blocks) line up behind you and follow you in a long line for 30 s, each one
 *          behind the one before, to the beat
 *  bounce  the mobs around you (16 blocks) bounce like rubber balls for 10 s, higher and higher
 *  pinata  the mob you point at floats up and spins, then POFF: it bursts in smoke and colours, confetti drifts down,
 *          and what it would have dropped lies scattered on the ground round about (and its XP)
 *
 * Not the Lion, angels, builders, the Ender Dragon, statues or a possessed body.
 */
class MobFun(private val plugin: JavaPlugin, private val exclude: (Entity) -> Boolean) : Listener {

    private class Spell(val kind: String, val until: Long, val from: UUID, val order: Int)

    private val on = HashMap<UUID, Spell>()
    private var ticks = 0L
    private val task: BukkitTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    private fun ok(e: Entity): Boolean {
        if (e !is Mob || e is EnderDragon || exclude(e) || !e.isValid || e.isDead) return false
        val pdc = e.persistentDataContainer
        return !pdc.has(NamespacedKey(plugin, "the_lion")) && !pdc.has(NamespacedKey(plugin, "haven_role"))
    }

    private fun around(p: Player, r: Double): List<Mob> = p.getNearbyEntities(r, r / 2, r).filter { ok(it) }.map { it as Mob }

    fun cast(p: Player, kind: String): Boolean {
        val now = ticks
        val mobs = when (kind) {
            "scare" -> around(p, 48.0).filter { it.hasLineOfSight(p) }
            else -> around(p, 16.0)
        }.sortedBy { it.location.distanceSquared(p.location) }
        if (mobs.isEmpty()) { bar(p, if (kind == "scare") "No mob can see you" else "No mobs near you", false); return false }
        val secs = when (kind) { "scare" -> 15; "dance" -> 12; "conga" -> 30; else -> 10 }
        mobs.forEachIndexed { i, m -> on[m.uniqueId] = Spell(kind, now + secs * 20, p.uniqueId, i) }
        when (kind) {
            "scare" -> {
                for (m in mobs) {
                    m.target = null
                    if (m is Creeper) { m.isIgnited = false; m.fuseTicks = 0 }
                    m.addPotionEffect(PotionEffect(PotionEffectType.SPEED, secs * 20, 2, false, false))
                    m.hurtSound?.let { s -> m.world.playSound(m.location, s, 1f, 1.8f) }
                    m.velocity = away(m, p).multiply(0.5).setY(0.45)                       // a jump of fright
                }
                p.world.playSound(p.location, Sound.ENTITY_WARDEN_ROAR, 0.6f, 1.6f)
                bar(p, "Boo! ${mobs.size} ${if (mobs.size == 1) "mob runs" else "mobs run"} for their lives", true)
            }
            "dance" -> { for ((i, pitch) in listOf(1f, 1.26f, 1.5f, 2f).withIndex()) Bukkit.getScheduler().runTaskLater(plugin, Runnable { p.world.playSound(p.location, Sound.BLOCK_NOTE_BLOCK_HARP, 1f, pitch) }, i * 3L); bar(p, "Dance! ${mobs.size} dancers for $secs s", true) }
            "conga" -> { p.world.playSound(p.location, Sound.BLOCK_NOTE_BLOCK_BELL, 1f, 1f); bar(p, "Conga! ${mobs.size} in the line behind you for $secs s", true) }
            "bounce" -> { p.world.playSound(p.location, Sound.ENTITY_SLIME_JUMP, 1f, 0.6f); bar(p, "Boing! ${mobs.size} bouncing mobs", true) }
        }
        return true
    }

    private fun away(m: Mob, p: Player): Vector {
        val v = m.location.toVector().subtract(p.location.toVector()).setY(0)
        return if (v.lengthSquared() < 0.01) Vector(Random.nextDouble(-1.0, 1.0), 0.0, Random.nextDouble(-1.0, 1.0)).normalize() else v.normalize()
    }

    private fun tick() {
        ticks++
        if (on.isEmpty()) return
        val it = on.entries.iterator()
        // the line for conga: per player, its mobs in order
        val lines = HashMap<UUID, MutableList<Mob>>()
        while (it.hasNext()) {
            val (id, s) = it.next()
            val m = Bukkit.getEntity(id) as? Mob
            val p = Bukkit.getPlayer(s.from)
            if (m == null || !m.isValid || m.isDead || p == null || p.world != m.world || ticks > s.until) {
                if (m != null && m.isValid) m.pathfinder.stopPathfinding()
                it.remove(); continue
            }
            when (s.kind) {
                "scare" -> scare(m, p)
                "dance" -> dance(m, s)
                "conga" -> lines.getOrPut(p.uniqueId) { ArrayList() }.add(m)
                "bounce" -> bounce(m)
            }
        }
        for ((pid, line) in lines) {
            val p = Bukkit.getPlayer(pid) ?: continue
            line.sortBy { on[it.uniqueId]?.order ?: 0 }
            conga(p, line)
        }
    }

    private fun scare(m: Mob, p: Player) {
        m.target = null
        if (ticks % 10 == 0L) {
            val to = m.location.add(away(m, p).multiply(14.0)).add(Random.nextDouble(-3.0, 3.0), 0.0, Random.nextDouble(-3.0, 3.0))
            if (m is Flying || !m.pathfinder.moveTo(to, 1.8)) m.velocity = away(m, p).multiply(0.6).setY(if (m is Flying) 0.2 else m.velocity.y)
        }
        if (ticks % 6 == 0L) m.world.spawnParticle(Particle.FALLING_WATER, m.location.add(0.0, m.height, 0.0), 3, m.width / 3, 0.1, m.width / 3, 0.0)
        if (ticks % 40 == 0L) m.hurtSound?.let { s -> m.world.playSound(m.location, s, 0.7f, 1.9f) }
    }

    private fun dance(m: Mob, s: Spell) {
        m.pathfinder.stopPathfinding()
        m.target = null
        val step = ((ticks + s.order * 5) % 40).toInt()
        val loc = m.location
        m.setRotation(loc.yaw + 18f, if (step < 20) -20f else 20f)
        if (step % 10 == 0 && m.isOnGround) m.velocity = Vector(0.0, 0.42, 0.0)
        if (s.order == 0 && ticks % 10 == 0L) m.world.playSound(m.location, Sound.BLOCK_NOTE_BLOCK_BIT, 0.8f, listOf(1f, 1.19f, 1.5f, 1.19f, 1.33f, 1f, 0.89f, 1f)[((ticks / 10) % 8).toInt()])
        if (ticks % 8 == 0L) {
            m.world.spawnParticle(Particle.NOTE, m.location.add(0.0, m.height + 0.4, 0.0), 1, 0.3, 0.2, 0.3, Random.nextDouble())
        }
    }

    private fun conga(p: Player, line: List<Mob>) {
        if (ticks % 5 != 0L) return
        var lead: Location = p.location
        for ((i, m) in line.withIndex()) {
            m.target = null
            val back = lead.direction.setY(0).let { if (it.lengthSquared() < 0.01) Vector(0, 0, 1) else it.normalize() }.multiply(-(1.2 + m.width))
            val to = lead.clone().add(back)
            if (m.location.distanceSquared(to) > 1.0) m.pathfinder.moveTo(to, 1.3) else m.pathfinder.stopPathfinding()
            if (ticks % 20 == 0L) {                                                   // the beat: a little hop in turn
                if (m.isOnGround && (ticks / 20 + i) % 2 == 0L) m.velocity = m.velocity.setY(0.3)
                m.world.spawnParticle(Particle.NOTE, m.location.add(0.0, m.height + 0.3, 0.0), 1, 0.0, 0.0, 0.0, (i % 24) / 24.0)
            }
            lead = m.location
        }
        if (ticks % 20 == 0L) p.world.playSound(p.location, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 0.8f, if ((ticks / 20) % 2 == 0L) 1f else 1.3f)
    }

    private fun bounce(m: Mob) {
        if (!m.isOnGround) return
        val a = Random.nextDouble(0.0, Math.PI * 2)
        val h = 0.6 + Random.nextDouble(0.0, 0.5)
        m.velocity = Vector(cos(a) * 0.25, h, sin(a) * 0.25)
        m.world.playSound(m.location, Sound.ENTITY_SLIME_JUMP, 0.6f, 1.2f + Random.nextFloat() * 0.6f)
        m.world.spawnParticle(Particle.ITEM_SLIME, m.location, 6, m.width / 2, 0.0, m.width / 2, 0.0)
    }

    // --- pinata ------------------------------------------------------------------------------------------

    private val popped = HashSet<UUID>()
    private val confetti = listOf("RED", "ORANGE", "YELLOW", "LIME", "LIGHT_BLUE", "BLUE", "PURPLE", "MAGENTA", "PINK", "WHITE", "CYAN", "GREEN")
        .map { org.bukkit.Material.valueOf("${it}_CONCRETE").createBlockData() }
    private val colours = listOf(org.bukkit.Color.RED, org.bukkit.Color.ORANGE, org.bukkit.Color.YELLOW, org.bukkit.Color.LIME, org.bukkit.Color.AQUA,
        org.bukkit.Color.BLUE, org.bukkit.Color.PURPLE, org.bukkit.Color.FUCHSIA, org.bukkit.Color.WHITE)

    fun pinata(p: Player, t: org.bukkit.entity.LivingEntity?): Boolean {
        if (t == null || !ok(t)) { bar(p, "Point at a mob", false); return false }
        val m = t as Mob
        val owner = m.persistentDataContainer.get(NamespacedKey(plugin, "pet_owner"), org.bukkit.persistence.PersistentDataType.STRING)
        if (owner != null && owner != p.uniqueId.toString()) { bar(p, "That is someone else's pet", false); return false }
        if (m.uniqueId in popped) return false
        popped += m.uniqueId
        m.setAI(false)
        m.setGravity(false)
        m.isInvulnerable = true
        m.world.playSound(m.location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 0.6f)
        var n = 0
        Bukkit.getScheduler().runTaskTimer(plugin, { task ->
            if (!m.isValid) { popped -= m.uniqueId; task.cancel(); return@runTaskTimer }
            n++
            if (n <= 16) {                                                             // up it goes, spinning
                val l = m.location.add(0.0, 0.09, 0.0)
                l.yaw += 25f + n * 2f
                m.teleport(l)
                if (n % 4 == 0) m.world.playSound(m.location, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 0.8f + n * 0.05f)
                return@runTaskTimer
            }
            task.cancel()
            pop(p, m)
        }, 1L, 1L)
        return true
    }

    private fun pop(p: Player, m: Mob) {
        val at = m.location.add(0.0, m.height / 2, 0.0)
        val w = m.world
        val size = maxOf(1.0, m.width.toDouble())
        w.playSound(at, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 1.5f, 1.4f)
        w.playSound(at, Sound.ENTITY_CHICKEN_EGG, 1.5f, 0.6f)
        w.playSound(at, Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.8f)
        w.spawnParticle(Particle.POOF, at, 40, size / 2, m.height / 2, size / 2, 0.08)
        for (c in colours) w.spawnParticle(Particle.DUST, at, 12, size, m.height / 2, size, 0.0, Particle.DustOptions(c, 1.6f))
        w.spawnParticle(Particle.FIREWORK, at, 30, 0.2, 0.2, 0.2, 0.25)
        // confetti: it keeps drifting down for a couple of seconds
        for (k in 0 until 4) Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            for (i in 0 until 60) w.spawnParticle(Particle.FALLING_DUST,
                at.clone().add(Random.nextDouble(-2.5, 2.5) * size, Random.nextDouble(0.5, 2.5), Random.nextDouble(-2.5, 2.5) * size),
                1, 0.0, 0.0, 0.0, 0.0, confetti.random())
        }, k * 8L)
        m.isInvisible = true
        m.isSilent = true
        m.isInvulnerable = false
        m.killer = p
        m.health = 0.0                                                                 // its drops and XP, as if you won it
    }

    /** A pinata's loot flies out and lies scattered round about. */
    @EventHandler
    fun onPop(e: org.bukkit.event.entity.EntityDeathEvent) {
        if (!popped.remove(e.entity.uniqueId)) return
        val at = e.entity.location.add(0.0, e.entity.height / 2, 0.0)
        for (item in e.drops) {
            val d = e.entity.world.dropItem(at, item)
            val a = Random.nextDouble(0.0, Math.PI * 2)
            val v = Random.nextDouble(0.15, 0.35)
            d.velocity = Vector(cos(a) * v, Random.nextDouble(0.25, 0.45), sin(a) * v)
        }
        e.drops.clear()
    }

    /** A scared, dancing or conga mob has no mind to hunt anyone. */
    @EventHandler
    fun onTarget(e: EntityTargetEvent) {
        val s = on[e.entity.uniqueId] ?: return
        if (s.kind != "bounce") e.isCancelled = true
    }

    fun shutdown() { task.cancel(); on.clear() }
}
