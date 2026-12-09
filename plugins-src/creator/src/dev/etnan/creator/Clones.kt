package dev.etnan.creator

import io.papermc.paper.datacomponent.item.ResolvableProfile
import java.util.TreeMap
import java.util.UUID
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.block.Container
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Enemy
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mannequin
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Pose
import org.bukkit.entity.Projectile
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin

/**
 * Clones of a player (Mannequin with the player's skin) standing in a row beside them. They follow the player,
 * repeat block breaks (harvest) and block placements at their own offset, and hit monsters near them.
 */
class Clones(plugin: JavaPlugin) : Listener {
    companion object {
        const val MAX = 20
        const val MAX_SECS = 600
        const val LIVES = 3                         // the third hit makes a clone go poof

        private fun ripe(d: BlockData): Boolean = d is Ageable && d.age >= d.maximumAge

        private fun dress(p: Player, m: Mannequin) {
            val e = m.equipment
            val pe = p.equipment
            e.setItemInMainHand(pe.itemInMainHand.clone())
            e.setItemInOffHand(pe.itemInOffHand.clone())
            e.setHelmet(pe.helmet?.clone())
            e.setChestplate(pe.chestplate?.clone())
            e.setLeggings(pe.leggings?.clone())
            e.setBoots(pe.boots?.clone())
            // no setDropChance: a Mannequin is not a Mob (Paper throws), and clones never die normally anyway
        }

        private fun poof(c: Clone) {
            if (!c.m.isValid) return
            val l = c.m.location.add(0.0, 1.0, 0.0)
            l.world.spawnParticle(Particle.POOF, l, 30, 0.35, 0.7, 0.35, 0.03)
            l.world.spawnParticle(Particle.CLOUD, l, 10, 0.3, 0.6, 0.3, 0.01)
            l.world.playSound(l, Sound.BLOCK_FIRE_EXTINGUISH, 0.35f, 1.8f)
            c.m.remove()
        }

        private fun remove(g: Group) {
            for (c in g.clones) poof(c)
        }
    }

    /** dx, dz: the fixed block offset from the player. */
    private class Clone(val m: Mannequin, val dx: Int, val dz: Int) {
        var hits = 0
        var lastHitTick = -100
    }

    private class Group(val until: Long) {
        val clones = ArrayList<Clone>()
        val bag = ArrayList<ItemStack>()            // collected loot, handed over when the clones go poof
        var xp = 0
    }

    private val groups = HashMap<UUID, Group>()
    private var tick = 0
    /** monster hit by a clone -> (player uuid, time) so its loot and XP go straight to the player */
    private val hitBy = HashMap<UUID, Pair<UUID, Long>>()

    init {
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)
    }

    fun summon(p: Player, count: Int, seconds: Int): Boolean {
        dismiss(p, false)
        val n = count.coerceIn(1, MAX)
        val secs = seconds.coerceIn(1, MAX_SECS)
        val dir = p.location.direction
        val alongX = Math.abs(dir.x) > Math.abs(dir.z)                       // looking along X -> row along Z
        val g = Group(System.currentTimeMillis() + secs * 1000L)
        val prof = ResolvableProfile.resolvableProfile(p.playerProfile)
        for (i in 0 until n) {
            val side = if (i % 2 == 0) 1 else -1
            val k = (i / 2 + 1) * 2 * side
            val dx = if (alongX) 0 else k
            val dz = if (alongX) k else 0
            val at = spot(p, dx, dz)
            val man = p.world.spawn(at, Mannequin::class.java) { m ->
                m.setProfile(prof)
                m.setDescription(Component.text("Clone", NamedTextColor.AQUA))
                m.customName(Component.text(p.name, NamedTextColor.AQUA))
                m.setGravity(false)
                m.isPersistent = false
                m.isSilent = true
                m.isCollidable = false
            }
            dress(p, man)
            at.world.spawnParticle(Particle.CLOUD, at.clone().add(0.0, 1.0, 0.0), 15, 0.3, 0.6, 0.3, 0.02)
            g.clones.add(Clone(man, dx, dz))
        }
        groups[p.uniqueId] = g
        p.playSound(p.location, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, 1f)
        p.sendActionBar(Component.text("$n${if (n == 1) " clone for " else " clones for "}$secs seconds", NamedTextColor.AQUA))
        return true
    }

    /** Where a clone stands: the player's position + offset, moved up or down to the ground nearby. */
    private fun spot(p: Player, dx: Int, dz: Int): Location {
        val l = p.location.add(dx.toDouble(), 0.0, dz.toDouble())
        var b = l.block
        var i = 0
        while (i < 4 && !(b.isPassable && b.getRelative(0, 1, 0).isPassable)) { b = b.getRelative(0, 1, 0); l.add(0.0, 1.0, 0.0); i++ }
        if (p.isOnGround) {
            i = 0
            while (i < 4 && b.getRelative(0, -1, 0).isPassable) { b = b.getRelative(0, -1, 0); l.add(0.0, -1.0, 0.0); i++ }
        }
        if (l.blockY != p.location.blockY) l.y = b.y.toDouble()
        return l
    }

    private fun tick() {
        tick++
        val now = System.currentTimeMillis()
        for (id in ArrayList(groups.keys)) {
            val p = Bukkit.getPlayer(id)
            val g = groups[id] ?: continue
            if (p == null) { remove(g); groups.remove(id); continue }
            if (g.until < now || p.isDead) { dismiss(p, true); continue }
            if (tick % 200 == 0) hitBy.values.removeIf { now - it.second > 10_000 }
            if (g.until - now < 3000 && tick % 20 == 0)
                p.sendActionBar(Component.text("The clones vanish in ${(g.until - now) / 1000 + 1} s", NamedTextColor.GRAY))
            for (c in g.clones) {
                if (!c.m.isValid) continue
                val to = spot(p, c.dx, c.dz)
                to.yaw = p.location.yaw
                to.pitch = p.location.pitch
                c.m.teleport(to)
                c.m.setPose(if (p.isSneaking) Pose.SNEAKING else Pose.STANDING, true)
                if (tick % 20 == 0) dress(p, c.m)
                if (tick % 10 == 0) fight(p, c)
            }
        }
    }

    private fun fight(p: Player, c: Clone) {
        var best: LivingEntity? = null
        var bd = 6.0 * 6.0
        for (e in c.m.getNearbyEntities(6.0, 4.0, 6.0))
            if (e is Enemy && e is LivingEntity && !e.isDead) {
                val d = e.location.distanceSquared(c.m.location)
                if (d < bd) { bd = d; best = e }
            }
        val foe = best ?: return
        val look = c.m.location.setDirection(foe.location.toVector().subtract(c.m.location.toVector()))
        c.m.setRotation(look.yaw, look.pitch)
        c.m.swingMainHand()
        hitBy[foe.uniqueId] = Pair(p.uniqueId, System.currentTimeMillis())
        if (foe is Mob && foe.target !is Mannequin) foe.target = c.m         // monsters go for the clones
        foe.damage(5.0, p)
        foe.velocity = foe.location.toVector().subtract(c.m.location.toVector()).setY(0).normalize().multiply(0.4).setY(0.25)
    }

    // --- Copying the player -------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBreak(e: BlockBreakEvent) {
        val p = e.player
        val g = groups[p.uniqueId] ?: return
        val o = e.block
        val type = o.type
        val crop = o.blockData is Ageable
        val ripe = ripe(o.blockData)
        val tool = p.inventory.itemInMainHand
        for (c in g.clones) {
            val b = o.getRelative(c.dx, 0, c.dz)
            if (b.type != type || b.type.hardness < 0 || b.state is Container) continue
            if (crop && ripe && !ripe(b.blockData)) continue
            if (p.gameMode != GameMode.CREATIVE) g.bag.addAll(b.getDrops(tool, p))
            b.world.spawnParticle(Particle.BLOCK, b.location.add(0.5, 0.5, 0.5), 12, 0.3, 0.3, 0.3, b.blockData)
            b.type = Material.AIR
            c.m.swingMainHand()
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlace(e: BlockPlaceEvent) {
        val p = e.player
        val g = groups[p.uniqueId] ?: return
        val o = e.blockPlaced
        val item = e.itemInHand.type
        val free = p.gameMode == GameMode.CREATIVE
        for (c in g.clones) {
            val b = o.getRelative(c.dx, 0, c.dz)
            if (!(b.isEmpty || b.isReplaceable && !b.isLiquid)) continue
            if (!free) {
                if (!p.inventory.containsAtLeast(ItemStack(item), 1)) { p.sendActionBar(Component.text("Out of ${item.key.key}", NamedTextColor.RED)); break }
                p.inventory.removeItem(ItemStack(item, 1))
            }
            b.blockData = o.blockData.clone()
            c.m.swingMainHand()
        }
    }

    /** Clones never really take damage: each hit (max one per 10 ticks, so lava = a few jolts) counts, on hit LIVES they go poof. */
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onHurt(e: EntityDamageEvent) {
        val m = e.entity as? Mannequin ?: return
        for ((owner, g) in groups) {
            val c = g.clones.firstOrNull { it.m === m } ?: continue
            e.isCancelled = true
            m.fireTicks = 0
            if (e is EntityDamageByEntityEvent) {
                var d = e.damager
                val shooter = (d as? Projectile)?.shooter
                if (shooter is Entity) d = shooter
                if (d.uniqueId == owner || d is Mannequin) return            // the owner and other clones don't count
            }
            if (tick - c.lastHitTick < 10) return
            c.lastHitTick = tick
            c.hits++
            m.playHurtAnimation(0f)
            m.world.playSound(m.location, Sound.ENTITY_PLAYER_HURT, 0.6f, 1.2f)
            if (c.hits >= LIVES) {
                poof(c)
                g.clones.remove(c)
                val p = Bukkit.getPlayer(owner)
                if (p != null) {
                    if (g.clones.isEmpty()) dismiss(p, true)                 // last one gone: hand over the bag now
                    else p.sendActionBar(Component.text("Poof! A clone is gone (${g.clones.size} left)", NamedTextColor.GRAY))
                }
            }
            return
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onDeath(e: EntityDeathEvent) {
        val (who, at) = hitBy.remove(e.entity.uniqueId) ?: return
        if (System.currentTimeMillis() - at > 10_000) return
        val p = Bukkit.getPlayer(who)
        if (p == null || p.world != e.entity.world) return
        val g = groups[p.uniqueId]
        if (g != null) { g.bag.addAll(e.drops); g.xp += e.droppedExp }
        else {
            for (d in e.drops) p.inventory.addItem(d).values.forEach { p.world.dropItemNaturally(p.location, it) }
            if (e.droppedExp > 0) p.giveExp(e.droppedExp, true)
        }
        e.drops.clear()
        e.droppedExp = 0
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) { dismiss(e.player, false) }

    @EventHandler
    fun onWorld(e: PlayerChangedWorldEvent) { dismiss(e.player, true) }

    fun dismiss(p: Player, tell: Boolean) {
        val g = groups.remove(p.uniqueId) ?: return
        remove(g)
        // hand over everything the clones gathered
        val sum = TreeMap<String, Int>()
        for (d in g.bag) {
            sum.merge(d.type.key.key.replace('_', ' '), d.amount) { a, b -> a + b }
            if (p.isDead) p.world.dropItemNaturally(p.location, d)
            else p.inventory.addItem(d).values.forEach { p.world.dropItemNaturally(p.location, it) }
        }
        if (g.xp > 0) p.giveExp(g.xp, true)
        if (!tell && sum.isEmpty()) return
        val text = if (sum.isEmpty() && g.xp == 0) "The clones are gone." else {
            val parts = sum.entries.sortedByDescending { it.value }.take(8).map { "${it.value} ${it.key}" }.toMutableList()
            if (sum.size > 8) parts.add("…")
            if (g.xp > 0) parts.add("${g.xp} XP")
            "The clones gave you ${parts.joinToString(", ")}."
        }
        p.sendMessage(Component.text("Poof! $text", NamedTextColor.AQUA))
    }

    fun shutdown() {
        for (id in ArrayList(groups.keys)) {
            val p = Bukkit.getPlayer(id)
            if (p != null) dismiss(p, false) else groups.remove(id)?.let { remove(it) }
        }
    }
}
