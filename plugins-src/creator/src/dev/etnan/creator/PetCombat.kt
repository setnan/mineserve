package dev.etnan.creator

import io.papermc.paper.event.entity.WardenAngerChangeEvent
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Bee
import org.bukkit.entity.Blaze
import org.bukkit.entity.Breeze
import org.bukkit.entity.Camel
import org.bukkit.entity.CaveSpider
import org.bukkit.entity.Creeper
import org.bukkit.entity.Drowned
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.Enderman
import org.bukkit.entity.Enemy
import org.bukkit.entity.Entity
import org.bukkit.entity.EvokerFangs
import org.bukkit.entity.Ghast
import org.bukkit.entity.Goat
import org.bukkit.entity.Hoglin
import org.bukkit.entity.IronGolem
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Llama
import org.bukkit.entity.LlamaSpit
import org.bukkit.entity.Mob
import org.bukkit.entity.Pillager
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.PufferFish
import org.bukkit.entity.Ravager
import org.bukkit.entity.Shulker
import org.bukkit.entity.Silverfish
import org.bukkit.entity.AbstractHorse
import org.bukkit.entity.AbstractSkeleton
import org.bukkit.entity.Snowman
import org.bukkit.entity.Vex
import org.bukkit.entity.Warden
import org.bukkit.entity.Witch
import org.bukkit.entity.Wither
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockIgniteEvent
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityCombustByBlockEvent
import org.bukkit.event.entity.EntityCombustByEntityEvent
import org.bukkit.event.entity.EntityCombustEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.event.entity.ExplosionPrimeEvent
import org.bukkit.event.entity.PotionSplashEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import java.util.UUID
import java.util.function.BiConsumer
import java.util.function.Function
import java.util.function.Predicate

/**
 * How wand pets and allies fight (see WandMobs). Any mob can be a pet, and it fights with what it has:
 *
 *  - Mobs with an attack of their own use it: zombies hit, skeletons and pillagers shoot, blazes and ghasts throw
 *    fire, witches throw potions, the Warden roars, evokers bite and call vexes (who fight for the owner too), a
 *    creeper blows up without dying and without breaking blocks.
 *  - Mobs with no attack (cows, sheep, villagers, horses …) run at the enemy and hit it themselves, as hard as they are
 *    big and strong. Some have their own way: bees and pufferfish poison (and a bee does not die from it), goats,
 *    horses, camels, hoglins and ravagers knock the enemy far back, llamas spit.
 *
 * Whom they fight: what hurts the owner, what the owner hits (both remembered for [FOCUS_MS]), and otherwise the
 * nearest monster around the owner. Never players, other pets, allies or helpers. What pets and allies do never
 * breaks or burns blocks and never hurts players or each other. Pets do not burn in the sun, and heal slowly when not fighting.
 *
 * [friendly]: on a player's side (pet, ally, helper). [ownerOf]: the player a pet or ally belongs to, else null.
 * [summoned]: makes a vex called by a pet or ally an ally of the same player.
 */
class PetCombat(
    private val plugin: JavaPlugin,
    private val friendly: Predicate<Entity?>,
    private val ownerOf: Function<Entity, UUID?>,
    private val summoned: BiConsumer<Mob, UUID>,
) : Listener {

    companion object {
        const val FOCUS_MS = 15_000L
        const val HIT_MS = 1_400L
        const val LEASH = 20.0                          // how far from the owner a pet goes after an enemy
    }

    private val focus = mutableMapOf<UUID, Pair<UUID, Long>>()     // owner -> (enemy, until)
    private val lastDealt = mutableMapOf<UUID, Long>()            // pet -> when it last hurt something
    private val lionKey = NamespacedKey(plugin, "the_lion")

    private fun now() = System.currentTimeMillis()

    /** Mobs that fight from afar by themselves: they need not run up to the enemy. */
    private fun ranged(m: Mob) = m is AbstractSkeleton || m is Pillager || m is Blaze || m is Ghast || m is Witch || m is Snowman
            || m is Breeze || m is Shulker || m is Wither || m is Llama || m is Drowned && m.equipment.itemInMainHand.type.name == "TRIDENT"
            || m.type.name == "EVOKER" || m.type.name == "ILLUSIONER"

    private fun knocksFar(m: Mob) = m is Goat || m is AbstractHorse || m is Camel || m is Hoglin || m is Ravager || m is IronGolem

    private fun fair(e: Entity?, owner: UUID?): Boolean =
        e is LivingEntity && e !is Player && !e.isDead && e.isValid && !friendly.test(e) && !e.persistentDataContainer.has(lionKey)

    /** The real attacker behind a hit: the shooter of a projectile, the evoker of the fangs. */
    private fun source(d: Entity?): Entity? = when (d) {
        is Projectile -> d.shooter as? Entity
        is EvokerFangs -> d.owner
        else -> d
    }

    /**
     * Lets m fight for owner: picks an enemy near [anchor], goes for it and attacks it the way m can.
     * Returns true while it is fighting (then it should not be called back to its owner).
     */
    fun fight(m: Mob, owner: UUID?, anchor: Location, range: Int): Boolean {
        val reach = range + 8.0
        fun near(e: Entity) = e.world == anchor.world && e.location.distanceSquared(anchor) < reach * reach
        var t: LivingEntity? = m.target?.takeIf { fair(it, owner) && near(it) }
        if (t == null && owner != null) {
            val f = focus[owner]
            if (f != null && f.second > now()) t = (Bukkit.getEntity(f.first) as? LivingEntity)?.takeIf { fair(it, owner) && near(it) && it != m }
        }
        if (t == null) {
            var bd = range.toDouble() * range
            for (e in anchor.world.getNearbyEntities(anchor, range.toDouble(), 6.0, range.toDouble())) {
                if (e !is Enemy || e == m || !fair(e, owner)) continue
                val d = e.location.distanceSquared(anchor)
                if (d < bd) { bd = d; t = e as LivingEntity }
            }
        }
        if (t == null) {
            if (m.target != null && !fair(m.target, owner)) m.target = null
            return false
        }
        if (m.target != t) m.target = t
        if (m is Warden) m.setAnger(t, 150)
        val dist = m.location.distance(t.location)
        val hitReach = 1.6 + m.width / 2 + t.width / 2
        if (!ranged(m) && dist > hitReach - 0.3 || ranged(m) && dist > 14) m.pathfinder.moveTo(t, 1.35)
        val n = now()
        if (m is Llama) {                                                         // spits from up to 12 blocks
            if (dist < 12 && n - (lastDealt[m.uniqueId] ?: 0L) > HIT_MS) {
                val dir = t.eyeLocation.toVector().subtract(m.eyeLocation.toVector()).normalize()
                m.launchProjectile(LlamaSpit::class.java, dir.multiply(1.5))
                lastDealt[m.uniqueId] = n
            }
        } else if (m !is Creeper && dist <= hitReach && n - (lastDealt[m.uniqueId] ?: 0L) > HIT_MS) hit(m, t)
        return true
    }

    /** A hit of m's own, for mobs that have none (or did not use it lately). */
    private fun hit(m: Mob, t: LivingEntity) {
        // the wand size is added by MobSize.onHit (bigger hits harder), so here only the mob's own strength
        val own = m.getAttribute(Attribute.ATTACK_DAMAGE)?.value ?: 0.0
        val maxHp = m.getAttribute(Attribute.MAX_HEALTH)?.baseValue ?: 10.0
        val dmg = if (own > 0) own else (2.0 + maxHp * 0.12).coerceAtMost(10.0)
        t.damage(dmg, m)
        m.swingMainHand()
        val push = t.location.toVector().subtract(m.location.toVector()).setY(0)
        if (push.lengthSquared() > 0) {
            val far = knocksFar(m)
            t.velocity = t.velocity.add(push.normalize().multiply(if (far) 1.3 else 0.4).setY(if (far) 0.5 else 0.25))
        }
        if (m is Bee || m is PufferFish || m is CaveSpider) t.addPotionEffect(PotionEffect(PotionEffectType.POISON, 100, 0))
        m.world.playSound(m.location, if (knocksFar(m)) Sound.ENTITY_GOAT_RAM_IMPACT else Sound.ENTITY_PLAYER_ATTACK_STRONG, 0.7f, 1.1f)
        lastDealt[m.uniqueId] = now()
    }

    /** Heals a pet slowly while it is not fighting. */
    fun rest(m: Mob) {
        val max = m.getAttribute(Attribute.MAX_HEALTH)?.value ?: return
        if (m.health < max) m.health = (m.health + 0.25).coerceAtMost(max)
    }

    // --- Who the pets go for ----------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDamage(e: EntityDamageByEntityEvent) {
        val d = source(e.damager)
        val v = e.entity
        if (v is Player && d is LivingEntity && fair(d, v.uniqueId)) focus[v.uniqueId] = d.uniqueId to now() + FOCUS_MS
        if (d is Player && v is LivingEntity && fair(v, d.uniqueId)) focus[d.uniqueId] = v.uniqueId to now() + FOCUS_MS
        if (d != null && friendly.test(d)) {
            lastDealt[d.uniqueId] = now()
            if (d is Bee) Bukkit.getScheduler().runTask(plugin, Runnable { if (d.isValid) d.setHasStung(false) })
        }
    }

    /** A pet or ally only picks things it may fight; golems leave pets alone. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onTarget(e: EntityTargetEvent) {
        val t = e.target ?: return
        if ((e.entity is IronGolem || e.entity is Snowman) && !friendly.test(e.entity) && ownerOf.apply(t) != null) { e.isCancelled = true; return }
        val owner = ownerOf.apply(e.entity) ?: return
        if (t is Player || friendly.test(t)) return                     // WandMobs cancels those
        val ok = e.reason == EntityTargetEvent.TargetReason.CUSTOM || e.reason == EntityTargetEvent.TargetReason.TARGET_ATTACKED_ENTITY
                || t is Enemy || focus[owner]?.first == t.uniqueId
        if (!ok) e.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onAnger(e: WardenAngerChangeEvent) {
        if (friendly.test(e.entity) && (e.target is Player || friendly.test(e.target))) e.isCancelled = true
    }

    // --- Their strengths, without the damage around them -----------------------------------------------

    /** A pet creeper blows up and lives on; nothing breaks, and the owner and friends are not hurt (WandMobs.onHit). */
    @EventHandler(ignoreCancelled = true)
    fun onPrime(e: ExplosionPrimeEvent) {
        val c = e.entity as? Creeper ?: return
        if (!friendly.test(c)) return
        e.isCancelled = true
        c.world.createExplosion(c.location, if (c.isPowered) 6f else 3f, false, false, c)
        lastDealt[c.uniqueId] = now()
    }

    @EventHandler(ignoreCancelled = true)
    fun onExplode(e: EntityExplodeEvent) {
        if (friendly.test(source(e.entity))) e.blockList().clear()
    }

    @EventHandler(ignoreCancelled = true)
    fun onIgnite(e: BlockIgniteEvent) {
        if (friendly.test(source(e.ignitingEntity))) e.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onSplash(e: PotionSplashEvent) {
        if (!friendly.test(e.potion.shooter as? Entity)) return
        for (le in e.affectedEntities) if (le is Player || friendly.test(le)) e.setIntensity(le, 0.0)
    }

    @EventHandler(ignoreCancelled = true)
    fun onChangeBlock(e: EntityChangeBlockEvent) {
        val x = source(e.entity)
        if ((x is Wither || x is Enderman || x is Ravager || x is Silverfish || x is EnderDragon || e.entity.type.name == "WITHER_SKULL") && friendly.test(x)) e.isCancelled = true
    }

    /** Pets and allies do not burn in the sun (fire and lava still burn). */
    @EventHandler(ignoreCancelled = true)
    fun onCombust(e: EntityCombustEvent) {
        if (e is EntityCombustByEntityEvent || e is EntityCombustByBlockEvent) return
        if (ownerOf.apply(e.entity) != null) e.isCancelled = true
    }

    /** Vexes called by a pet evoker fight for the same player. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onSpawn(e: CreatureSpawnEvent) {
        val v = e.entity as? Vex ?: return
        val s = v.summoner ?: return
        val owner = ownerOf.apply(s) ?: return
        summoned.accept(v, owner)
    }

    fun forget(id: UUID) { lastDealt.remove(id) }
}
