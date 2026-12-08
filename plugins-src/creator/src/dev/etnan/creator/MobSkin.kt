package dev.etnan.creator

import com.destroystokyo.paper.profile.ProfileProperty
import io.papermc.paper.datacomponent.item.ResolvableProfile
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mannequin
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID

/**
 * skin: the mob you point at looks like a person with a skin from skins/ (or an online player's skin), at its own
 * size, and goes on being itself: a zombie still hunts you, a cow still moos and gives milk. The mob turns invisible and
 * a Mannequin with the skin follows it every tick, holding what it holds, swinging when it hits and flinching when it
 * is hurt; hits on the figure go to the mob. Cast it again on the mob to take the skin off.
 *
 * Kept on the mob (PDC mob_skin), so it comes back after a restart; the figures themselves are never saved.
 */
class MobSkin(private val plugin: JavaPlugin) : Listener {

    companion object { const val DEFAULT = "alex" }

    private val skinKey = NamespacedKey(plugin, "mob_skin")
    private val figureKey = NamespacedKey(plugin, "skin_of")
    private val figures = HashMap<UUID, Mannequin>()
    private val task: BukkitTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)
    private var ticks = 0L

    init {
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {                 // mobs already loaded at start
            for (w in Bukkit.getWorlds()) for (e in w.livingEntities) if (e.persistentDataContainer.has(skinKey)) attach(e)
        }, 20L)
    }

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    /** The skins to choose from: the ones in skins/, then the players online. */
    fun names(): List<String> = Haven.skins.names() + Bukkit.getOnlinePlayers().map { it.name }

    private fun profile(name: String): ResolvableProfile? {
        Bukkit.getPlayerExact(name)?.let { return ResolvableProfile.resolvableProfile(it.playerProfile) }
        val slug = Skins.slug(name)
        Haven.skins.packProfile(slug)?.let { return it }
        val s = Haven.skins.signed(slug) ?: return null
        return ResolvableProfile.resolvableProfile().addProperty(ProfileProperty("textures", s[0], s[1])).build()
    }

    fun cast(p: Player, t: LivingEntity?, skin: String): Boolean {
        if (t == null || t is Player || t is Mannequin) { bar(p, "Point at an animal or a monster", false); return false }
        val pdc = t.persistentDataContainer
        if (pdc.has(skinKey)) {                                               // again: itself again
            pdc.remove(skinKey)
            figures.remove(t.uniqueId)?.remove()
            t.isInvisible = false
            t.world.spawnParticle(Particle.CLOUD, t.location.add(0.0, t.height / 2, 0.0), 25, t.width / 2, t.height / 2, t.width / 2, 0.02)
            t.world.playSound(t.location, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, 0.8f)
            bar(p, "It is a ${t.type.name.lowercase().replace('_', ' ')} again", true)
            return true
        }
        if (profile(skin) == null) { bar(p, "No skin called $skin (/wa skin <name>, Tab shows them)", false); return false }
        pdc.set(skinKey, PersistentDataType.STRING, skin)
        if (attach(t) == null) { pdc.remove(skinKey); bar(p, "The skin would not hold", false); return false }
        t.world.spawnParticle(Particle.CLOUD, t.location.add(0.0, t.height / 2, 0.0), 25, t.width / 2, t.height / 2, t.width / 2, 0.02)
        t.world.playSound(t.location, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, 1.2f)
        bar(p, "The ${t.type.name.lowercase().replace('_', ' ')} looks like $skin now. Cast again to take it off.", true)
        return true
    }

    private fun attach(t: LivingEntity): Mannequin? {
        figures.remove(t.uniqueId)?.remove()
        val prof = profile(t.persistentDataContainer.get(skinKey, PersistentDataType.STRING) ?: return null) ?: return null
        t.isInvisible = true
        val m = t.world.spawn(t.location, Mannequin::class.java) { m ->
            m.setProfile(prof)
            m.setDescription(Component.empty())
            t.customName()?.let { m.customName(it); m.isCustomNameVisible = t.isCustomNameVisible }
            m.isPersistent = false
            m.setGravity(false)
            m.isSilent = true
            m.isCollidable = false
            m.isImmovable = true
            m.isInvulnerable = true
            m.persistentDataContainer.set(figureKey, PersistentDataType.STRING, t.uniqueId.toString())
        }
        figures[t.uniqueId] = m
        follow(t, m, true)
        return m
    }

    private fun follow(t: LivingEntity, m: Mannequin, dress: Boolean) {
        val to = t.location
        to.yaw = t.bodyYaw
        m.teleport(to)
        m.setRotation(t.location.yaw, t.location.pitch)
        if (t.pose in Mannequin.validPoses() && m.pose != t.pose) m.setPose(t.pose, true)
        m.fireTicks = t.fireTicks
        if (!dress) return
        m.getAttribute(Attribute.SCALE)?.baseValue = (t.height / 1.8).coerceIn(0.25, 4.0)
        val te = t.equipment ?: return
        val me = m.equipment
        for (s in listOf(EquipmentSlot.HAND, EquipmentSlot.OFF_HAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET))
            if (me.getItem(s) != te.getItem(s)) me.setItem(s, te.getItem(s).clone())
    }

    private fun tick() {
        ticks++
        val it = figures.entries.iterator()
        while (it.hasNext()) {
            val (id, m) = it.next()
            val t = Bukkit.getEntity(id) as? LivingEntity
            if (t == null || !t.isValid || t.isDead || !m.isValid) { m.remove(); it.remove(); continue }
            follow(t, m, ticks % 20 == 0L)
        }
    }

    private fun mobOf(e: Entity): LivingEntity? =
        e.persistentDataContainer.get(figureKey, PersistentDataType.STRING)?.let { Bukkit.getEntity(UUID.fromString(it)) as? LivingEntity }

    /** Hits on the figure go to the mob; the mob's hits and hurts show on the figure. */
    @EventHandler(priority = EventPriority.HIGH)
    fun onDamage(e: EntityDamageEvent) {
        val ent = e.entity
        if (ent is Mannequin && ent.persistentDataContainer.has(figureKey)) {
            e.isCancelled = true
            val mob = mobOf(ent) ?: return
            if (e is EntityDamageByEntityEvent) mob.damage(e.damage, e.damager) else mob.damage(e.damage)
            return
        }
        if (!e.isCancelled) figures[ent.uniqueId]?.playHurtAnimation(0f)
        if (e is EntityDamageByEntityEvent && !e.isCancelled) figures[e.damager.uniqueId]?.swingMainHand()
    }

    @EventHandler
    fun onDeath(e: EntityDeathEvent) {
        val m = figures.remove(e.entity.uniqueId) ?: return
        m.world.spawnParticle(Particle.POOF, m.location.add(0.0, 1.0, 0.0), 20, 0.3, 0.6, 0.3, 0.02)
        m.remove()
    }

    /** A figure for every skinned mob that comes into the world (a chunk loads, an egg or a pocket lets it out);
     *  a figure with no mob of its own (copied with a pocket, left from a crash) goes. Looked at the next tick. */
    @EventHandler
    fun onAdd(e: EntityAddToWorldEvent) {
        val x = e.entity
        if (x is Mannequin && x.persistentDataContainer.has(figureKey))
            Bukkit.getScheduler().runTask(plugin, Runnable { if (x.isValid && figures.values.none { it === x }) x.remove() })
        else if (x is LivingEntity && x.persistentDataContainer.has(skinKey))
            Bukkit.getScheduler().runTask(plugin, Runnable { if (x.isValid && figures[x.uniqueId]?.isValid != true) attach(x) })
    }

    @EventHandler
    fun onRemove(e: EntityRemoveFromWorldEvent) {
        val m = figures[e.entity.uniqueId] ?: return
        Bukkit.getScheduler().runTask(plugin, Runnable { if (!e.entity.isValid && figures[e.entity.uniqueId] === m) { figures.remove(e.entity.uniqueId); m.remove() } })
    }

    /** A skin figure: the wand looks through it, at the mob. */
    fun isFigure(e: Entity) = e is Mannequin && e.persistentDataContainer.has(figureKey)

    fun shutdown() {
        task.cancel()
        for (m in figures.values) m.remove()
        figures.clear()
    }
}
