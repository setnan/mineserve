package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.block.data.type.Dispenser
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Wither
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockDispenseEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import java.util.function.Consumer

/**
 * The wand's egg spell: the mob you point at becomes a spawn egg lying where it stood, to pick up and carry. Right-click
 * a block with the egg and that very mob comes out again: its name, health, size, element, equipment, pet owner and
 * all (it is kept in the egg, serialized). A dispenser lets it out in front of it.
 *
 * The egg is the mob's own spawn egg (a plain egg for mobs that have none), one per stack, named after the mob. On the
 * ground it never despawns and does not burn. It cannot be used on a spawner or to make a baby: it only lets its mob out.
 *
 * Not for players, helpers, the Lion, angels, builders, the Ender Dragon, the Wither, a possessed body or someone
 * else's pet.
 */
class MobEgg(private val plugin: JavaPlugin, private val woke: Consumer<Entity>) : Listener {

    private val mobKey = NamespacedKey(plugin, "egg_mob")

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    private fun isEgg(it: ItemStack?) = it != null && it.hasItemMeta() && it.itemMeta.persistentDataContainer.has(mobKey)

    /** The egg spell on t. */
    fun cast(p: Player, t: LivingEntity?, isBody: (Entity) -> Boolean): Boolean {
        val m = t as? Mob ?: run { bar(p, "Point at a mob", false); return false }
        val pdc = m.persistentDataContainer
        if (m is EnderDragon || m is Wither || isBody(m) || pdc.has(NamespacedKey(plugin, "helper_owner")) || pdc.has(NamespacedKey(plugin, "the_lion"))
            || pdc.get(NamespacedKey(plugin, "haven_role"), PersistentDataType.STRING) != null) { bar(p, "That one will not fit in an egg", false); return false }
        val owner = pdc.get(NamespacedKey(plugin, "pet_owner"), PersistentDataType.STRING)
        if (owner != null && owner != p.uniqueId.toString()) { bar(p, "That is someone else's pet", false); return false }
        m.eject(); m.leaveVehicle()
        @Suppress("DEPRECATION") val bytes = Bukkit.getUnsafe().serializeEntity(m)
        val kind = m.type.name.lowercase().replace('_', ' ')
        val name = m.customName()?.let { net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(it) }
        val egg = ItemStack(Material.matchMaterial(m.type.name + "_SPAWN_EGG") ?: Material.EGG)
        val meta = egg.itemMeta
        meta.displayName(Component.text(if (name != null) "$name ($kind)" else kind.replaceFirstChar { it.uppercase() }, NamedTextColor.LIGHT_PURPLE)
            .decoration(TextDecoration.ITALIC, false))
        meta.lore(listOfNotNull(
            Component.text("Right-click a block to let it out", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("Health ${"%.0f".format(m.health)}/${"%.0f".format(m.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH)?.value ?: m.health)}", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false),
            if (owner != null) Component.text("Pet of ${p.name}", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false) else null))
        meta.setMaxStackSize(1)
        meta.setEnchantmentGlintOverride(true)
        meta.persistentDataContainer.set(mobKey, PersistentDataType.BYTE_ARRAY, bytes)
        egg.itemMeta = meta
        val at = m.location.add(0.0, 0.3, 0.0)
        m.world.spawnParticle(Particle.WITCH, m.location.add(0.0, m.height / 2, 0.0), 30, m.width / 2, m.height / 2, m.width / 2, 0.0)
        m.remove()
        at.world.dropItem(at, egg) { i ->
            i.setUnlimitedLifetime(true)
            i.isInvulnerable = true
            i.pickupDelay = 10
            i.isGlowing = true
        }
        at.world.playSound(at, Sound.ENTITY_CHICKEN_EGG, 1f, 0.8f)
        bar(p, "It became an egg. Pick it up, and right-click a block to let it out.", true)
        return true
    }

    private fun release(egg: ItemStack, at: Location): Entity? {
        val bytes = egg.itemMeta.persistentDataContainer.get(mobKey, PersistentDataType.BYTE_ARRAY) ?: return null
        @Suppress("DEPRECATION") val mob = Bukkit.getUnsafe().deserializeEntity(bytes, at.world)
        mob.spawnAt(at)
        woke.accept(mob)
        at.world.spawnParticle(Particle.WITCH, at.clone().add(0.0, 0.5, 0.0), 30, 0.4, 0.5, 0.4, 0.0)
        at.world.playSound(at, Sound.ENTITY_TURTLE_EGG_HATCH, 1f, 1.2f)
        return mob
    }

    private fun use(p: Player, hand: EquipmentSlot, at: Location) {
        val inv = p.inventory
        val egg = if (hand == EquipmentSlot.OFF_HAND) inv.itemInOffHand else inv.itemInMainHand
        if (release(egg, at) == null) return
        if (hand == EquipmentSlot.OFF_HAND) inv.setItemInOffHand(null) else inv.setItemInMainHand(null)
    }

    /** Right-click a block: the mob comes out on that side. Right-click the air: nothing (and no thrown egg). */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onUse(e: PlayerInteractEvent) {
        if (!isEgg(e.item)) return
        e.setUseItemInHand(org.bukkit.event.Event.Result.DENY)
        e.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY)
        if (e.action != Action.RIGHT_CLICK_BLOCK || e.hand == null) return
        val b = e.clickedBlock!!.getRelative(e.blockFace)
        use(e.player, e.hand!!, b.location.add(0.5, 0.0, 0.5).apply { yaw = e.player.location.yaw + 180f })
    }

    /** Right-click a mob with the egg: it comes out next to it (no baby of that mob). */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onUseOnMob(e: PlayerInteractEntityEvent) {
        val it = e.player.inventory.getItem(e.hand)
        if (!isEgg(it)) return
        e.isCancelled = true
        use(e.player, e.hand, e.rightClicked.location)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onDispense(e: BlockDispenseEvent) {
        if (!isEgg(e.item)) return
        e.isCancelled = true
        val face = (e.block.blockData as? Dispenser)?.facing ?: return
        val egg = e.item.clone()
        Bukkit.getScheduler().runTask(plugin, Runnable {
            val inv = (e.block.state as? org.bukkit.block.Container)?.inventory ?: return@Runnable
            val slot = inv.contents.indexOfFirst { it != null && it.isSimilar(egg) }
            if (slot < 0) return@Runnable
            inv.setItem(slot, null)
            release(egg, e.block.getRelative(face).location.add(0.5, 0.0, 0.5))
        })
    }
}
