package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.Wither
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityCombustEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.util.Transformation
import org.bukkit.util.Vector
import org.joml.AxisAngle4f
import org.joml.Vector3f
import java.util.UUID
import kotlin.random.Random

/**
 * The wand's element spell: the mob you point at becomes a living figure of water, fire, wood, ice, earth or air
 * (/wa element <kind>). The mob is invisible and a figure of blocks in its shape (see Statue.shape) moves with it.
 * Cast the same element on it again and it is itself again.
 *
 *   water  its hits only make you wet (no harm, puts out fire); puts out fires it passes; breathes under water;
 *          strong against fire elementals
 *   fire   its hits set you alight; it sets fire to what burns around it (not in Haven) and melts snow and ice;
 *          fire and lava do nothing to it, water and rain hurt it
 *   wood   a walking tree: its hits knock far and root you (slow); grass and flowers come up where it walks; burns badly
 *   ice    its hits freeze you; water freezes under it and snow falls where it walks; fire hurts it double, the nether too
 *   earth  hits hard and throws you up; takes little harm, no fall or suffocation
 *   air    its hits blow you far away without harm; floats down slowly and takes no fall damage
 *
 * The element is kept on the mob (PDC creator:element), so it lasts over restarts. Not in the pure worlds, lava or
 * winter. Not for players, helpers, the Lion, angels, builders, the Ender Dragon, the Wither or someone else's pet.
 */
class Elementals(private val plugin: JavaPlugin, private val statue: Statue) : Listener {

    companion object {
        val KINDS = listOf("water", "fire", "wood", "ice", "earth", "air")
        const val DEFAULT = "fire"
    }

    private val key = NamespacedKey(plugin, "element")
    private val partKey = NamespacedKey(plugin, "element_part")
    private val bodies = mutableMapOf<UUID, MutableList<BlockDisplay>>()     // mob -> its figure
    private val built = mutableMapOf<UUID, Double>()                         // mob -> its height when the figure was made
    private var tick = 0

    init {
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 5L, 1L)
        // figures from before a restart are not saved (they are not persistent), but stray ones are cleared
        Bukkit.getScheduler().runTask(plugin, Runnable {
            for (w in Bukkit.getWorlds()) for (d in w.getEntitiesByClass(BlockDisplay::class.java)) if (d.persistentDataContainer.has(partKey)) d.remove()
        })
    }

    fun elementOf(e: Entity?): String? = e?.persistentDataContainer?.get(key, PersistentDataType.STRING)

    private fun allowed(w: World) = !Pure.isPure(w) && !LavaRise.isLava(w) && !WinterGame.isWinter(w)

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    /** The element spell on t: makes it [kind], or itself again if it is that already. */
    fun cast(p: Player, t: LivingEntity?, kind: String): Boolean {
        if (!allowed(p.world)) { bar(p, "The elements do not listen here", false); return false }
        val m = t as? Mob ?: run { bar(p, "Point at a mob", false); return false }
        val pdc = m.persistentDataContainer
        if (m is EnderDragon || m is Wither || pdc.has(NamespacedKey(plugin, "helper_owner")) || pdc.has(NamespacedKey(plugin, "the_lion"))
            || pdc.get(NamespacedKey(plugin, "haven_role"), PersistentDataType.STRING) != null) { bar(p, "That one keeps its own nature", false); return false }
        val owner = pdc.get(NamespacedKey(plugin, "pet_owner"), PersistentDataType.STRING)
        if (owner != null && owner != p.uniqueId.toString()) { bar(p, "That is someone else's pet", false); return false }
        if (elementOf(m) == kind) {
            pdc.remove(key)
            unmake(m)
            m.isInvisible = false
            m.world.spawnParticle(Particle.CLOUD, m.location.add(0.0, m.height / 2, 0.0), 30, m.width / 2, m.height / 2, m.width / 2, 0.02)
            bar(p, "It is itself again", true)
            return true
        }
        pdc.set(key, PersistentDataType.STRING, kind)
        unmake(m)
        make(m, kind)
        m.world.playSound(m.location, when (kind) {
            "water" -> Sound.ENTITY_PLAYER_SPLASH_HIGH_SPEED; "fire" -> Sound.ITEM_FIRECHARGE_USE; "wood" -> Sound.BLOCK_WOOD_PLACE
            "ice" -> Sound.BLOCK_GLASS_PLACE; "earth" -> Sound.BLOCK_ROOTED_DIRT_PLACE; else -> Sound.ENTITY_BREEZE_WIND_BURST
        }, 1f, 1f)
        bar(p, "A $kind ${m.type.name.lowercase().replace('_', ' ')}! Cast $kind on it again to undo.", true)
        return true
    }

    // --- The figure ---------------------------------------------------------------------------------------

    private fun look(kind: String, crown: Boolean): Material = when (kind) {
        "water" -> if (crown) Material.BLUE_STAINED_GLASS else Material.LIGHT_BLUE_STAINED_GLASS
        "fire" -> if (crown) Material.SHROOMLIGHT else Material.MAGMA_BLOCK
        "wood" -> if (crown) Material.OAK_LEAVES else Material.OAK_LOG
        "ice" -> if (crown) Material.ICE else Material.PACKED_ICE
        "earth" -> if (crown) Material.MOSS_BLOCK else Material.COARSE_DIRT
        else -> if (crown) Material.LIGHT_GRAY_STAINED_GLASS else Material.WHITE_STAINED_GLASS
    }

    private fun make(m: Mob, kind: String) {
        m.isInvisible = true
        val w = m.width.toFloat(); val h = m.height.toFloat()
        val list = mutableListOf<BlockDisplay>()
        val loc = m.location.apply { pitch = 0f; yaw = m.bodyYaw }
        val parts = statue.shape(m, w, h).toMutableList()
        if (kind == "fire") parts.add(floatArrayOf(0f, h * 0.85f, 0f, w * 0.9f, h * 0.35f, w * 0.9f))     // flames on top
        for ((i, part) in parts.withIndex()) {
            val flames = kind == "fire" && i == parts.size - 1
            val crown = part[1] + part[4] >= h * 0.9f
            list.add(m.world.spawn(loc, BlockDisplay::class.java) { d ->
                d.block = if (flames) Material.FIRE.createBlockData() else look(kind, crown).createBlockData()
                d.transformation = Transformation(Vector3f(part[0] - part[3] / 2, part[1], part[2] - part[5] / 2), AxisAngle4f(),
                    Vector3f(part[3], part[4], part[5]), AxisAngle4f())
                d.isPersistent = false
                d.teleportDuration = 2
                if (kind == "fire" || kind == "ice") d.brightness = Display.Brightness(15, 15)
                d.persistentDataContainer.set(partKey, PersistentDataType.STRING, m.uniqueId.toString())
            })
        }
        bodies[m.uniqueId] = list
        built[m.uniqueId] = m.height
    }

    private fun unmake(m: Entity) {
        bodies.remove(m.uniqueId)?.forEach { it.remove() }
        built.remove(m.uniqueId)
    }

    private fun tick() {
        tick++
        if (tick % 20 == 0) {                                     // find elementals that came into the world
            for (w in Bukkit.getWorlds()) if (allowed(w)) for (m in w.getEntitiesByClass(Mob::class.java)) {
                val k = elementOf(m) ?: continue
                if (m.uniqueId !in bodies) make(m, k)
            }
        }
        for ((id, parts) in bodies.toList()) {
            val m = Bukkit.getEntity(id) as? Mob
            if (m == null || !m.isValid || elementOf(m) == null || parts.any { !it.isValid } || Math.abs((built[id] ?: 0.0) - m.height) > 0.01) {
                bodies.remove(id); built.remove(id); parts.forEach { it.remove() }   // gone, or made bigger or smaller
                if (m != null && m.isValid && elementOf(m) != null) make(m, elementOf(m)!!)     // a lost part: build again
                continue
            }
            val at = m.location.apply { pitch = 0f; yaw = m.bodyYaw }
            for (d in parts) if (d.world == at.world) d.teleport(at) else d.remove()
            if (tick % 10 == 0) nature(m, elementOf(m)!!)
        }
    }

    /** What an elemental does to the world around it, twice a second. */
    private fun nature(m: Mob, kind: String) {
        val w = m.world
        val c = m.location.add(0.0, m.height / 2, 0.0)
        val r = (m.width / 2 + 1).toInt()
        val feet = m.location.block
        when (kind) {
            "water" -> {
                w.spawnParticle(Particle.FALLING_WATER, c, 6, m.width / 2, m.height / 2, m.width / 2, 0.0)
                around(feet, r, m.height.toInt() + 1) { if (it.type == Material.FIRE || it.type == Material.SOUL_FIRE) it.type = Material.AIR }
                if (m.fireTicks > 0) m.fireTicks = 0
                m.remainingAir = m.maximumAir
            }
            "fire" -> {
                w.spawnParticle(Particle.FLAME, c, 5, m.width / 2, m.height / 2, m.width / 2, 0.01)
                if (m.isInWaterOrRain) { m.damage(1.0); w.spawnParticle(Particle.CLOUD, c, 8, 0.3, 0.3, 0.3, 0.02); w.playSound(c, Sound.BLOCK_FIRE_EXTINGUISH, 0.4f, 1.4f) }
                if (!Haven.isHaven(w)) around(feet, r, m.height.toInt() + 1) { b ->
                    when {
                        b.type == Material.SNOW || b.type == Material.ICE -> b.type = if (b.type == Material.ICE) Material.WATER else Material.AIR
                        b.type.isAir && Random.nextInt(4) == 0 && BlockFace.entries.take(6).any { b.getRelative(it).type.isFlammable } -> b.type = Material.FIRE
                    }
                }
                for (e in m.getNearbyEntities(0.6, 0.4, 0.6)) if (e is LivingEntity && elementOf(e) != "fire" && elementOf(e) != "water") e.fireTicks = maxOf(e.fireTicks, 60)
            }
            "wood" -> {
                w.spawnParticle(Particle.COMPOSTER, c, 4, m.width / 2, m.height / 2, m.width / 2, 0.0)
                val ground = feet.getRelative(BlockFace.DOWN)
                if (ground.type == Material.DIRT || ground.type == Material.COARSE_DIRT) ground.type = Material.GRASS_BLOCK
                if (ground.type == Material.GRASS_BLOCK && feet.type.isAir && Random.nextInt(3) == 0) {
                    val behind = feet.location.subtract(m.location.direction.setY(0).normalize()).block
                    if (behind.type.isAir && behind.getRelative(BlockFace.DOWN).type == Material.GRASS_BLOCK)
                        behind.type = listOf(Material.SHORT_GRASS, Material.SHORT_GRASS, Material.DANDELION, Material.POPPY, Material.OXEYE_DAISY).random()
                }
            }
            "ice" -> {
                w.spawnParticle(Particle.SNOWFLAKE, c, 5, m.width / 2, m.height / 2, m.width / 2, 0.01)
                if (w.environment == World.Environment.NETHER) m.damage(1.0)
                around(feet.getRelative(BlockFace.DOWN), r + 1, 1) { b ->
                    if (b.type == Material.WATER && (b.blockData as? org.bukkit.block.data.Levelled)?.level == 0 && b.getRelative(BlockFace.UP).type.isAir) b.type = Material.FROSTED_ICE
                }
                val down = feet.getRelative(BlockFace.DOWN)
                if (feet.type.isAir && down.type.isSolid && down.type.isOccluding && w.environment == World.Environment.NORMAL) feet.type = Material.SNOW
            }
            "earth" -> {
                w.spawnParticle(Particle.BLOCK, m.location.add(0.0, 0.1, 0.0), 6, m.width / 2, 0.05, m.width / 2, 0.0, Material.DIRT.createBlockData())
                m.addPotionEffect(PotionEffect(PotionEffectType.RESISTANCE, 40, 1, true, false))
            }
            "air" -> {
                w.spawnParticle(Particle.CLOUD, c, 3, m.width / 2, m.height / 2, m.width / 2, 0.01)
                m.addPotionEffect(PotionEffect(PotionEffectType.SLOW_FALLING, 40, 0, true, false))
            }
        }
    }

    private inline fun around(center: Block, r: Int, up: Int, f: (Block) -> Unit) {
        for (dx in -r..r) for (dy in 0..up) for (dz in -r..r) f(center.getRelative(dx, dy, dz))
    }

    // --- Their hits --------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onHit(e: EntityDamageByEntityEvent) {
        val d = e.damager
        val src = if (d is Projectile) d.shooter as? Entity else d
        val kind = elementOf(src) ?: return
        val v = e.entity as? LivingEntity ?: return
        val push = v.location.toVector().subtract(src!!.location.toVector()).setY(0)
        if (push.lengthSquared() > 0) push.normalize()
        when (kind) {
            "water" -> {                                             // only wet
                if (elementOf(v) == "fire") { e.damage = e.damage * 3; return }
                e.isCancelled = true
                v.fireTicks = 0
                v.velocity = v.velocity.add(push.clone().multiply(0.3).setY(0.15))
                v.world.spawnParticle(Particle.SPLASH, v.location.add(0.0, v.height / 2, 0.0), 40, 0.3, 0.5, 0.3, 0.1)
                v.world.playSound(v.location, Sound.ENTITY_GENERIC_SPLASH, 0.8f, 1.3f)
                if (v is Player) v.sendActionBar(Component.text("Splash! You are soaking wet", NamedTextColor.AQUA))
            }
            "fire" -> if (elementOf(v) != "water") v.fireTicks = maxOf(v.fireTicks, 100)
            "wood" -> {
                v.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 50, 2))
                Bukkit.getScheduler().runTask(plugin, Runnable { v.velocity = v.velocity.add(push.clone().multiply(1.2).setY(0.4)) })
            }
            "ice" -> {
                v.freezeTicks = minOf(v.maxFreezeTicks + 100, v.freezeTicks + 140)
                v.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 60, 1))
                v.world.spawnParticle(Particle.SNOWFLAKE, v.location.add(0.0, v.height / 2, 0.0), 30, 0.3, 0.5, 0.3, 0.05)
            }
            "earth" -> {
                e.damage = e.damage * 1.5
                Bukkit.getScheduler().runTask(plugin, Runnable { v.velocity = v.velocity.add(Vector(0.0, 0.9, 0.0)) })
            }
            "air" -> {
                e.damage = 0.0
                Bukkit.getScheduler().runTask(plugin, Runnable { v.velocity = v.velocity.add(push.clone().multiply(2.2).setY(0.8)) })
                v.world.playSound(v.location, Sound.ENTITY_BREEZE_WIND_BURST, 0.8f, 1f)
            }
        }
    }

    /** What harms them, and what does not. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onHurt(e: EntityDamageEvent) {
        val kind = elementOf(e.entity) ?: return
        val c = e.cause
        val fire = c == DamageCause.FIRE || c == DamageCause.FIRE_TICK || c == DamageCause.LAVA || c == DamageCause.HOT_FLOOR || c == DamageCause.CAMPFIRE
        when (kind) {
            "fire" -> if (fire) e.isCancelled = true
            "water" -> if (c == DamageCause.DROWNING || c == DamageCause.FIRE || c == DamageCause.FIRE_TICK) e.isCancelled = true
            "wood" -> if (fire) e.damage = e.damage * 2
            "ice" -> if (c == DamageCause.FREEZE) e.isCancelled = true else if (fire) e.damage = e.damage * 2
            "earth" -> if (c == DamageCause.FALL || c == DamageCause.SUFFOCATION) e.isCancelled = true
            "air" -> if (c == DamageCause.FALL || c == DamageCause.FLY_INTO_WALL) e.isCancelled = true
        }
    }

    @EventHandler(ignoreCancelled = true)
    fun onBurn(e: EntityCombustEvent) {
        val k = elementOf(e.entity) ?: return
        if (k == "fire" || k == "water") e.isCancelled = true
    }

    fun shutdown() { for (l in bodies.values) l.forEach { it.remove() }; bodies.clear() }
}
