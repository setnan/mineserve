package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Allay
import org.bukkit.entity.Bat
import org.bukkit.entity.Bee
import org.bukkit.entity.Blaze
import org.bukkit.entity.Breeze
import org.bukkit.entity.ElderGuardian
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.Enemy
import org.bukkit.entity.Entity
import org.bukkit.entity.Flying
import org.bukkit.entity.IronGolem
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Parrot
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.Snowman
import org.bukkit.entity.Vex
import org.bukkit.entity.Warden
import org.bukkit.entity.Wither
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffectType
import java.util.UUID

/**
 * The wand's possess spell: you take over the mob you point at and are it until you cast possess again or die.
 *
 *  - You move, and the mob's body goes with you (its own will is off). Other players see only the mob; you do not
 *    see its body (so it is not in the way), and you get its height and, for flying mobs, flight.
 *  - Monsters and animals take you for one of their own and leave you alone (unless you hit them first). Iron and
 *    snow golems still go for you when you are a monster, and the Warden, Wither and Elder Guardian are not fooled.
 *  - You hit as hard as the mob does, if it hits harder than you.
 *  - What hits the body hits you. If you would die, you do not: the body dies instead and you are yourself again,
 *    with the health you had when you took it over.
 *  - It ends by itself when you leave the world, log out or the server stops. Not in pure worlds, lava or winter.
 *
 * Not for players, helpers, the Lion, the crowned pig, angels, builders, the Ender Dragon or the Wither, or another player's pet.
 */
class Possession(private val plugin: JavaPlugin) : Listener {

    private class Taken(
        val body: Mob, val hadAi: Boolean, val hadGravity: Boolean, val wasCollidable: Boolean,
        val health: Double, val scale: Double, val allowFlight: Boolean, val flying: Boolean,
    )

    private val taken = mutableMapOf<UUID, Taken>()           // player -> what they took over
    private val bodies = mutableMapOf<UUID, UUID>()           // body -> player

    init {
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)
    }

    fun isPossessing(p: Player) = p.uniqueId in taken

    /** Is e the body of a possessing player? The wand's aim looks through it. */
    fun isBody(e: Entity) = e.uniqueId in bodies

    private fun flies(e: Entity) = e is Flying || e is Bee || e is Parrot || e is Allay || e is Vex || e is Bat || e is Blaze || e is Breeze

    private fun allowedIn(p: Player) = !Pure.isPure(p.world) && !LavaRise.isLava(p.world) && !WinterGame.isWinter(p.world)

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    /** Takes over t. False (with a message) when it cannot be taken. quiet: the caller tells the player what happened. */
    fun possess(p: Player, t: LivingEntity?, quiet: Boolean = false): Boolean {
        if (!allowedIn(p)) { bar(p, "No possessing here", false); return false }
        val m = t as? Mob
        val pdc = t?.persistentDataContainer
        if (m == null || m is EnderDragon || m is Wither || isBody(m)
            || pdc!!.has(NamespacedKey(plugin, "helper_owner")) || pdc.has(NamespacedKey(plugin, "the_lion")) || pdc.has(NamespacedKey(plugin, "crowned_pig"))
            || pdc.get(NamespacedKey(plugin, "haven_role"), PersistentDataType.STRING) != null) {
            bar(p, "Point at a mob you can take over", false); return false
        }
        val owner = pdc.get(NamespacedKey(plugin, "pet_owner"), PersistentDataType.STRING)
        if (owner != null && owner != p.uniqueId.toString()) { bar(p, "That is someone else's pet", false); return false }
        if (!m.passengers.isEmpty()) m.eject()
        if (p.isInsideVehicle) p.leaveVehicle()
        val scale = p.getAttribute(Attribute.SCALE)
        val tk = Taken(m, m.hasAI(), m.hasGravity(), m.isCollidable, p.health, scale?.baseValue ?: 1.0, p.allowFlight, p.isFlying)
        taken[p.uniqueId] = tk
        bodies[m.uniqueId] = p.uniqueId
        p.world.spawnParticle(Particle.SOUL, p.location.add(0.0, 1.0, 0.0), 40, 0.4, 0.8, 0.4, 0.05)
        p.teleport(m.location)
        m.setAI(false)
        m.setGravity(false)
        m.isCollidable = false
        m.isPersistent = true
        m.removeWhenFarAway = false
        scale?.baseValue = (m.height / 1.8).coerceIn(0.2, 5.0)
        if (flies(m)) p.allowFlight = true
        p.hideEntity(plugin, m)
        for (o in Bukkit.getOnlinePlayers()) if (o != p) o.hidePlayer(plugin, p)
        p.playSound(p.location, Sound.ENTITY_EVOKER_PREPARE_WOLOLO, 0.8f, 1.2f)
        if (!quiet) bar(p, "You are the ${m.type.name.lowercase().replace('_', ' ')} now. Cast possess again to leave it.", true)
        return true
    }

    /** Ends a possession. died: the body dies and the player gets back the health they had. */
    fun release(p: Player, died: Boolean) {
        val tk = taken.remove(p.uniqueId) ?: return
        val m = tk.body
        bodies.remove(m.uniqueId)
        p.getAttribute(Attribute.SCALE)?.baseValue = tk.scale
        p.isFlying = tk.flying && tk.allowFlight
        p.allowFlight = tk.allowFlight
        for (o in Bukkit.getOnlinePlayers()) if (o != p) o.showPlayer(plugin, p)
        p.showEntity(plugin, m)
        if (m.isValid) {
            m.setAI(tk.hadAi)
            m.setGravity(tk.hadGravity)
            m.isCollidable = tk.wasCollidable
            m.teleport(p.location)
            if (died) m.health = 0.0
        }
        p.world.spawnParticle(Particle.SOUL, p.location.add(0.0, 1.0, 0.0), 40, 0.4, 0.8, 0.4, 0.05)
        if (died) {
            p.health = tk.health.coerceIn(1.0, p.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0)
            p.fireTicks = 0
            p.fallDistance = 0f
            p.removePotionEffect(PotionEffectType.POISON)
            p.removePotionEffect(PotionEffectType.WITHER)
            p.sendMessage(Component.text("Your body died. You are yourself again.", NamedTextColor.LIGHT_PURPLE))
        } else bar(p, "You are yourself again", true)
    }

    fun releaseAll() { for (id in taken.keys.toList()) Bukkit.getPlayer(id)?.let { release(it, false) } }

    private fun tick() {
        for ((id, tk) in taken.toList()) {
            val p = Bukkit.getPlayer(id)
            val m = tk.body
            if (p == null || !m.isValid) { if (p != null) release(p, false) else { taken.remove(id); bodies.remove(m.uniqueId) }; continue }
            m.teleport(p.location)
            m.setRotation(p.location.yaw, p.location.pitch)
            m.setBodyYaw(p.location.yaw)
            m.fireTicks = 0
        }
    }

    // --- They take you for one of their own -------------------------------------------------------------

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onTarget(e: EntityTargetEvent) {
        val p = e.target as? Player ?: return
        val tk = taken[p.uniqueId] ?: return
        val x = e.entity
        if (x is Warden || x is Wither || x is ElderGuardian || x is EnderDragon) return
        if ((x is IronGolem || x is Snowman) && tk.body is Enemy) return
        if (e.reason == EntityTargetEvent.TargetReason.TARGET_ATTACKED_ENTITY) return     // you hit it first
        e.isCancelled = true
    }

    // --- The body and you are one ----------------------------------------------------------------------

    /** Hits on the body go to the player. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onBodyHurt(e: EntityDamageEvent) {
        val id = bodies[e.entity.uniqueId] ?: return
        e.isCancelled = true
        val p = Bukkit.getPlayer(id) ?: return
        val by = (e as? EntityDamageByEntityEvent)?.damager
        val src = if (by is Projectile) by.shooter as? Entity else by
        if (src == p) return
        if (src != null) p.damage(e.finalDamage, src) else if (e.cause != EntityDamageEvent.DamageCause.SUFFOCATION) p.damage(e.finalDamage)
    }

    /** You hit as hard as the mob does. */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onHit(e: EntityDamageByEntityEvent) {
        val p = e.damager as? Player ?: return
        val tk = taken[p.uniqueId] ?: return
        if (e.entity == tk.body) { e.isCancelled = true; return }
        val own = tk.body.getAttribute(Attribute.ATTACK_DAMAGE)?.value ?: return
        if (own > e.damage) e.damage = own
    }

    /** Dying as the mob: the body dies, you live on as yourself. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPlayerHurt(e: EntityDamageEvent) {
        val p = e.entity as? Player ?: return
        if (p.uniqueId !in taken || e.cause == EntityDamageEvent.DamageCause.VOID) return
        if (e.finalDamage < p.health) return
        e.isCancelled = true
        release(p, true)
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) = release(e.player, false)

    @EventHandler
    fun onWorld(e: PlayerChangedWorldEvent) = release(e.player, false)

    /** Someone who logs in while you are a mob does not see you either. */
    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        for (id in taken.keys) Bukkit.getPlayer(id)?.let { if (it != e.player) e.player.hidePlayer(plugin, it) }
    }
}
