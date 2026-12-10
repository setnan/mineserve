package dev.etnan.creator

import java.util.Locale
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Registry
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.Openable
import org.bukkit.block.data.type.Door
import org.bukkit.entity.Enemy
import org.bukkit.entity.EntityType
import org.bukkit.entity.IronGolem
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Tameable
import org.bukkit.entity.Villager
import org.bukkit.entity.ZombieVillager
import org.bukkit.inventory.meta.Damageable
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType

/**
 * The small Magic Wand spells that need no class of their own: what the wand does to the mob you point at (friendly,
 * hostile, outfit, big, small, normal, lift, fetch, freeze, disarm), to you (blink, shield, guardian, radar, reveal,
 * repair) and to the world (open, water, fire, day).
 */
class WandCharms(private val plugin: JavaPlugin, private val aim: WandAim, private val mobs: WandMobs) {
    private val stayKey = NamespacedKey(plugin, "pet_stay")

    private fun say(p: Player, text: String, color: NamedTextColor = NamedTextColor.RED): Boolean {
        p.sendActionBar(Component.text(text, color))
        return false
    }

    // --- Mobs ---------------------------------------------------------------------------------------

    /** Monster to friendly animal (nice) or animal to monster. */
    fun morph(p: Player, nice: Boolean): Boolean {
        if (!nice && p.world.name.lowercase(Locale.ROOT).endsWith("_haven")) return say(p, "Nothing turns evil in Haven", NamedTextColor.GOLD)
        val t = aim.living(p, 32.0, false) ?: return aim.miss(p)
        if (t.type in BOSSES) return say(p, "Bosses are too strong for the wand")
        if (t is Tameable && t.isTamed) return say(p, "Tame animals are left alone")
        val from = t.type.key.key
        val to = (if (nice) NICE else MEAN)[from] ?: return say(p, "No transformation for $from", NamedTextColor.GRAY)
        val l = t.location
        val name = t.customName()
        if (!nice && t is Villager) {
            t.zombify()
        } else {
            val type = Registry.ENTITY_TYPE.get(NamespacedKey.minecraft(to))
            if (type == null || type.entityClass == null) return false
            t.remove()
            val n = l.world.spawnEntity(l, type)
            if (name != null) n.customName(name)
            if (n is Mob) n.isPersistent = true
        }
        l.world.spawnParticle(if (nice) Particle.HEART else Particle.ANGRY_VILLAGER, l.clone().add(0.0, 1.0, 0.0), 12, 0.5, 0.6, 0.5, 0.0)
        l.world.spawnParticle(Particle.WITCH, l.clone().add(0.0, 1.0, 0.0), 30, 0.4, 0.6, 0.4, 0.0)
        return true
    }

    /** The next look of the villager p points at. */
    fun outfit(p: Player): Boolean {
        val t = aim.living(p, 32.0, false) ?: return say(p, "Point at a villager")
        val cur = when (t) {
            is Villager -> t.villagerType
            is ZombieVillager -> t.villagerType
            else -> return say(p, "Point at a villager")
        }
        val i = (OUTFITS.indexOf(cur) + 1) % OUTFITS.size
        if (t is Villager) t.villagerType = OUTFITS[i] else (t as ZombieVillager).villagerType = OUTFITS[i]
        sparkle(t, Particle.HAPPY_VILLAGER, 20)
        say(p, "Look: " + OUTFIT_NAMES[i], NamedTextColor.GOLD)
        return true
    }

    private fun sparkle(t: LivingEntity, particle: Particle, n: Int) {
        t.world.spawnParticle(particle, t.location.add(0.0, t.height / 2, 0.0), n, 0.4, 0.6, 0.4, 0.0)
    }

    /** Bigger (up to 3×) or smaller (down to ¼). */
    fun resize(p: Player, bigger: Boolean): Boolean {
        val t = aim.living(p, 32.0, true) ?: return say(p, "Point at an animal, monster or player")
        val a = t.getAttribute(Attribute.SCALE) ?: return false
        var v = if (bigger) minOf(3.0, a.baseValue * 1.5) else maxOf(0.25, a.baseValue / 1.5)
        if (Math.abs(v - 1.0) < 0.1) v = 1.0
        a.baseValue = v
        mobs.sizeHealth(t, v)                              // bigger takes more, smaller takes less
        sparkle(t, Particle.WITCH, 30)
        say(p, String.format(Locale.ROOT, "Size: %.2f×", v), NamedTextColor.GOLD)
        return true
    }

    /** What p points at gets its normal size again; pointing at nothing: p. */
    fun normal(p: Player): Boolean {
        val t = aim.living(p, 32.0, true) ?: p
        val self = t === p
        val a = t.getAttribute(Attribute.SCALE) ?: return false
        if (Math.abs(a.baseValue - 1.0) < 0.01) return say(p, if (self) "You are your normal size" else "It is its normal size already", NamedTextColor.GRAY)
        a.baseValue = 1.0
        mobs.sizeHealth(t, 1.0)
        sparkle(t, Particle.WITCH, 30)
        t.world.playSound(t.location, Sound.BLOCK_AMETHYST_BLOCK_RESONATE, 1f, 1f)
        say(p, if (self) "You are your normal size again" else "Normal size again", NamedTextColor.GOLD)
        return true
    }

    fun lift(p: Player): Boolean {
        val t = aim.living(p, 32.0, true) ?: return aim.miss(p)
        t.addPotionEffect(PotionEffect(PotionEffectType.LEVITATION, 60, 1))
        return true
    }

    fun fetch(p: Player): Boolean {
        val t = aim.pointed(p, players = false) ?: return aim.miss(p)
        if (aim.beyond(p, t)) return false
        val to = p.location.add(p.location.direction.setY(0).normalize().multiply(1.5))
        to.yaw = t.location.yaw
        t.teleport(to)
        t.persistentDataContainer.remove(stayKey)          // a pet sent off with apport comes along again
        t.world.spawnParticle(Particle.ENCHANT, to.clone().add(0.0, 0.5, 0.0), 30, 0.3, 0.3, 0.3, 0.5)
        return true
    }

    fun freeze(p: Player): Boolean {
        val m = aim.living(p, 32.0, false) as? Mob ?: return aim.miss(p)
        m.setAI(false)
        m.addPotionEffect(PotionEffect(PotionEffectType.GLOWING, 200, 0))
        m.world.spawnParticle(Particle.SNOWFLAKE, m.location.add(0.0, 1.0, 0.0), 40, 0.4, 0.8, 0.4, 0.0)
        Bukkit.getScheduler().runTaskLater(plugin, Runnable { if (m.isValid) m.setAI(true) }, 200L)
        return true
    }

    fun disarm(p: Player): Boolean {
        val t = aim.living(p, 32.0, false) ?: return aim.miss(p)
        val gear = t.equipment ?: return aim.miss(p)
        val h = gear.itemInMainHand
        if (h.type.isAir) return say(p, "It is not holding anything", NamedTextColor.GRAY)
        gear.setItemInMainHand(null)
        t.world.dropItemNaturally(t.location.add(0.0, 1.0, 0.0), h)
        return true
    }

    // --- Yourself -----------------------------------------------------------------------------------

    fun blink(p: Player): Boolean {
        val eye = p.eyeLocation
        val r = aim.blockHit(p, 15.0)
        val dist = if (r == null) 15.0 else r.hitPosition.distance(eye.toVector()) - 1.0
        if (dist < 1.5) return say(p, "No room")
        val to = eye.clone().add(eye.direction.multiply(dist)).subtract(0.0, 1.62, 0.0)
        var i = 0
        while (i < 3 && !(to.block.isPassable && to.clone().add(0.0, 1.0, 0.0).block.isPassable)) { to.add(0.0, 1.0, 0.0); i++ }
        p.world.spawnParticle(Particle.PORTAL, p.location.add(0.0, 1.0, 0.0), 40, 0.3, 0.6, 0.3, 0.2)
        p.teleport(to)
        p.fallDistance = 0f
        p.world.spawnParticle(Particle.REVERSE_PORTAL, to.clone().add(0.0, 1.0, 0.0), 40, 0.3, 0.6, 0.3, 0.05)
        p.playSound(to, Sound.ENTITY_ENDERMAN_TELEPORT, 0.7f, 1.2f)
        return true
    }

    /** Resistance for 10 s, and monsters close by are pushed away twice a second. */
    fun shield(p: Player): Boolean {
        p.addPotionEffect(PotionEffect(PotionEffectType.RESISTANCE, 200, 3))
        for (n in 0 until 20) {
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                if (!p.isOnline) return@Runnable
                p.world.spawnParticle(Particle.END_ROD, p.location.add(0.0, 1.0, 0.0), 12, 1.2, 1.0, 1.2, 0.0)
                for (e in p.getNearbyEntities(4.0, 3.0, 4.0))
                    if (e is Enemy && e is LivingEntity)
                        e.velocity = e.location.toVector().subtract(p.location.toVector()).setY(0).normalize().multiply(0.9).setY(0.3)
            }, n * 10L)
        }
        return true
    }

    /** An iron golem that guards p for 60 s. */
    fun guardian(p: Player): Boolean {
        val at = p.location.add(p.location.direction.setY(0).normalize().multiply(2))
        val g = p.world.spawn(at, IronGolem::class.java) { x ->
            x.isPlayerCreated = true
            x.customName(Component.text("Guardian (${p.name})", NamedTextColor.AQUA))
            x.isGlowing = true
            x.isPersistent = false
        }
        p.world.spawnParticle(Particle.TOTEM_OF_UNDYING, at.clone().add(0.0, 1.5, 0.0), 60, 0.5, 1.0, 0.5, 0.3)
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (g.isValid) { g.world.spawnParticle(Particle.CLOUD, g.location.add(0.0, 1.5, 0.0), 40, 0.5, 1.0, 0.5, 0.05); g.remove() }
        }, 1200L)
        return true
    }

    fun radar(p: Player): Boolean {
        var n = 0
        for (e in p.getNearbyEntities(32.0, 32.0, 32.0))
            if (e is Enemy && e is LivingEntity) { e.addPotionEffect(PotionEffect(PotionEffectType.GLOWING, 200, 0)); n++ }
        p.sendActionBar(Component.text("$n monsters within 32 blocks", NamedTextColor.LIGHT_PURPLE))
        return true
    }

    fun reveal(p: Player): Boolean {
        var n = 0
        for (o in p.world.players)
            if (o !== p && o.location.distanceSquared(p.location) < 100 * 100) { o.addPotionEffect(PotionEffect(PotionEffectType.GLOWING, 200, 0)); n++ }
        p.sendActionBar(Component.text("$n" + if (n == 1) " player revealed" else " players revealed", NamedTextColor.LIGHT_PURPLE))
        return true
    }

    fun repair(p: Player): Boolean {
        val off = p.inventory.itemInOffHand
        val d = off.itemMeta as? Damageable
        if (d == null || !d.hasDamage()) return say(p, "Hold something worn in your off hand")
        d.damage = 0
        off.itemMeta = d
        p.playSound(p.location, Sound.BLOCK_ANVIL_USE, 0.6f, 1.4f)
        return true
    }

    // --- The world ----------------------------------------------------------------------------------

    /** Opens or closes the door or trapdoor p points at, both halves of a door. */
    fun open(p: Player): Boolean {
        val b = aim.blockHit(p, 16.0)?.hitBlock
        val o = b?.blockData as? Openable
        if (b == null || o == null) return say(p, "Point at a door or trapdoor")
        val open = !o.isOpen
        o.isOpen = open
        b.blockData = o
        if (o is Door) {
            val other = b.getRelative(if (o.half == Bisected.Half.BOTTOM) BlockFace.UP else BlockFace.DOWN)
            val od = other.blockData
            if (od is Door) { od.isOpen = open; other.blockData = od }
        }
        p.playSound(b.location, if (open) Sound.BLOCK_IRON_DOOR_OPEN else Sound.BLOCK_IRON_DOOR_CLOSE, 1f, 1f)
        return true
    }

    /** Water or fire on the side of the block p points at. */
    fun pour(p: Player, water: Boolean): Boolean {
        val r = aim.blockHit(p, 32.0)
        val hit = r?.hitBlock
        val face = r?.hitBlockFace
        if (hit == null || face == null) return aim.miss(p)
        val b = hit.getRelative(face)
        if (!b.isEmpty) return aim.miss(p)
        if (water && p.world.isUltraWarm) return say(p, "Water evaporates here")
        b.type = if (water) Material.WATER else Material.FIRE
        return true
    }

    /** Night into day, and day into night. */
    fun day(p: Player): Boolean {
        val w = p.world
        if (w.environment != World.Environment.NORMAL) return say(p, "There is no day or night here", NamedTextColor.GRAY)
        val night = w.time in 12500L until 23500L
        w.time = if (night) 1000L else 13000L               // morning, or the start of the night
        Bukkit.broadcast(Component.text("${p.name} conjured up the ${if (night) "day" else "night"} in ${w.name}.",
            if (night) NamedTextColor.GOLD else NamedTextColor.DARK_PURPLE))
        return true
    }

    /** The weather of p's world: clear, rain or thunder, for ten minutes (a day when clear) before it goes its own way again. */
    fun weather(p: Player, kind: String): Boolean {
        val w = p.world
        if (w.environment != World.Environment.NORMAL) return say(p, "There is no weather here", NamedTextColor.GRAY)
        if (w.name.lowercase(Locale.ROOT).endsWith("_haven")) return say(p, "The weather of Haven is always fair", NamedTextColor.GOLD)
        if (WinterGame.isWinter(w)) return say(p, "The seasons decide the weather here", NamedTextColor.GRAY)
        if (kind !in WEATHERS) return say(p, "Choose the weather first: /wa weather <" + WEATHERS.joinToString("|") + ">")
        val now = if (!w.hasStorm()) "clear" else if (w.isThundering) "thunder" else "rain"
        if (now == kind) return say(p, "It is $kind already", NamedTextColor.GRAY)
        if (kind == "clear") {
            w.setStorm(false)
            w.isThundering = false
            w.clearWeatherDuration = 24000
        } else {
            w.setStorm(true)
            w.isThundering = kind == "thunder"
            w.weatherDuration = WEATHER_TICKS
            w.thunderDuration = WEATHER_TICKS
            w.clearWeatherDuration = 0
        }
        w.playSound(p.location, if (kind == "thunder") Sound.ENTITY_LIGHTNING_BOLT_THUNDER else if (kind == "rain") Sound.WEATHER_RAIN else Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1f)
        Bukkit.broadcast(Component.text("${p.name} conjured up " + (if (kind == "clear") "clear skies" else kind) + " in ${w.name}.",
            if (kind == "clear") NamedTextColor.GOLD else NamedTextColor.BLUE))
        return true
    }

    companion object {
        val WEATHERS = listOf("clear", "rain", "thunder")
        const val DEFAULT_WEATHER = "rain"
        private const val WEATHER_TICKS = 12000

        private val OUTFITS = listOf(Villager.Type.PLAINS, Villager.Type.DESERT, Villager.Type.JUNGLE, Villager.Type.SAVANNA,
            Villager.Type.SNOW, Villager.Type.SWAMP, Villager.Type.TAIGA)
        private val OUTFIT_NAMES = listOf("plains", "desert", "jungle", "savanna", "snow", "swamp", "taiga")

        /** Monster -> friendly animal. */
        private val NICE: Map<String, String> = mapOf("zombie" to "villager", "zombie_villager" to "villager", "husk" to "villager",
            "drowned" to "dolphin", "creeper" to "pig", "skeleton" to "sheep", "stray" to "sheep", "bogged" to "sheep",
            "wither_skeleton" to "sheep", "spider" to "cat", "cave_spider" to "cat", "witch" to "villager", "pillager" to "villager",
            "vindicator" to "villager", "evoker" to "villager", "slime" to "frog", "magma_cube" to "frog", "phantom" to "parrot",
            "enderman" to "allay", "blaze" to "chicken", "ghast" to "happy_ghast", "silverfish" to "rabbit", "endermite" to "rabbit",
            "guardian" to "squid", "hoglin" to "pig", "zoglin" to "pig", "piglin_brute" to "pig", "zombified_piglin" to "pig",
            "breeze" to "allay", "vex" to "allay")

        /** Friendly animal -> monster. */
        private val MEAN: Map<String, String> = mapOf("pig" to "creeper", "sheep" to "skeleton", "cow" to "zombie", "mooshroom" to "zombie",
            "chicken" to "blaze", "villager" to "zombie_villager", "cat" to "spider", "rabbit" to "silverfish", "squid" to "guardian",
            "frog" to "slime", "parrot" to "phantom", "allay" to "vex", "dolphin" to "drowned", "horse" to "zombie_horse",
            "goat" to "ravager", "fox" to "spider", "happy_ghast" to "ghast", "wandering_trader" to "witch", "iron_golem" to "ravager")

        private val BOSSES = setOf(EntityType.ENDER_DRAGON, EntityType.WITHER, EntityType.WARDEN, EntityType.ELDER_GUARDIAN)
    }
}
