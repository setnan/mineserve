package dev.etnan.creator

import io.papermc.paper.event.player.AsyncChatEvent
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.EntityType
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.CraftItemEvent
import org.bukkit.event.inventory.InventoryOpenEvent
import org.bukkit.event.player.PlayerAdvancementDoneEvent
import org.bukkit.event.player.PlayerBedEnterEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerFishEvent
import org.bukkit.event.player.PlayerGameModeChangeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.plugin.java.JavaPlugin

/**
 * Writes what the players do to the server log (./mc.sh logs), as lines that start with "[Creator] ACT <player>:".
 * Single events are written as they happen: joining and leaving, changing world, long teleports, dying, chat,
 * advancements, game mode, sleeping and opening a chest or another container. The many small things (blocks dug and
 * placed, mobs killed, things picked up, dropped, crafted and fished) are counted and written as one line a minute
 * with where the player is, so the log can be read while people play.
 * Commands are not repeated here: the server writes "<player> issued server command" itself.
 */
class Activity(private val plugin: JavaPlugin) : Listener {
    companion object {
        private const val SHOWN = 6                                          // kinds named per group in the minute line
        private val GROUPS = listOf("broke", "placed", "killed", "picked up", "dropped", "crafted", "fished", "hit")

        private fun at(l: Location): String = "${l.world.name} ${l.blockX} ${l.blockY} ${l.blockZ}"

        private fun plain(c: Component): String = PlainTextComponentSerializer.plainText().serialize(c)

        private fun lower(e: Enum<*>): String = e.name.lowercase(Locale.ROOT)
    }

    private val tally = ConcurrentHashMap<UUID, MutableMap<String, MutableMap<String, Int>>>()   // player -> group -> kind -> count
    private val joined = HashMap<UUID, Long>()
    private val lastOpened = HashMap<UUID, String>()
    private val lastSpot = HashMap<UUID, String>()

    init {
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { for (p in Bukkit.getOnlinePlayers()) minute(p) }, 1200L, 1200L)
    }

    private fun log(p: Player, text: String) {
        plugin.logger.info("ACT ${p.name}: $text")
    }

    private fun count(p: Player, group: String, kind: Enum<*>, n: Int) {
        tally.computeIfAbsent(p.uniqueId) { ConcurrentHashMap() }.computeIfAbsent(group) { ConcurrentHashMap() }
            .merge(lower(kind), n) { a, b -> a + b }
    }

    /** One line with what the player did since the last one; nothing when they did nothing and stand where they stood. */
    private fun minute(p: Player) {
        val t = tally.remove(p.uniqueId)
        val spot = at(p.location)
        val moved = spot != lastSpot.put(p.uniqueId, spot)
        val parts = ArrayList<String>()
        if (t != null)
            for (group in GROUPS) {
                val kinds = (t[group] ?: continue).entries.sortedByDescending { it.value }
                val named = kinds.take(SHOWN).map { "${it.value} ${it.key}" }.toMutableList()
                if (kinds.size > SHOWN) named.add("and ${kinds.size - SHOWN} other kinds")
                parts.add("$group ${named.joinToString(", ")}")
            }
        if (parts.isEmpty() && !moved) return
        log(p, "at $spot" + if (parts.isEmpty()) "" else " | " + parts.joinToString(" | "))
    }

    // --- Single events -----------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(e: PlayerJoinEvent) {
        val p = e.player
        joined[p.uniqueId] = System.currentTimeMillis()
        lastSpot[p.uniqueId] = at(p.location)
        log(p, "joined at ${at(p.location)}, ${lower(p.gameMode)}, health ${Math.round(p.health)}, level ${p.level}")
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(e: PlayerQuitEvent) {
        val p = e.player
        minute(p)
        val since = joined.remove(p.uniqueId)
        log(p, "left at ${at(p.location)}" + if (since == null) "" else " after ${(System.currentTimeMillis() - since) / 60_000} min")
        tally.remove(p.uniqueId)
        lastOpened.remove(p.uniqueId)
        lastSpot.remove(p.uniqueId)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorld(e: PlayerChangedWorldEvent) {
        log(e.player, "went from ${e.from.name} to ${at(e.player.location)}")
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onTeleport(e: PlayerTeleportEvent) {
        val from = e.from
        val to: Location? = e.to
        if (to == null || from.world !== to.world) return                    // another world: onWorld writes that
        if (from.distanceSquared(to) < 50 * 50) return
        log(e.player, "teleported (${lower(e.cause)}) from ${at(from)} to ${at(to)}")
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onDeath(e: PlayerDeathEvent) {
        val p = e.entity
        val msg = e.deathMessage()
        log(p, "died at ${at(p.location)}" + (if (msg == null) "" else ": ${plain(msg)}") + " (level ${p.level}"
            + (if (e.keepInventory) ", kept the inventory" else ", dropped ${e.drops.size} stacks") + ")")
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onChat(e: AsyncChatEvent) {                                          // off the main thread: only the logger is touched
        log(e.player, "said: ${plain(e.message())}")
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onAdvancement(e: PlayerAdvancementDoneEvent) {
        val shown = e.advancement.display
        if (shown != null && shown.doesAnnounceToChat()) log(e.player, "advancement: ${plain(shown.title())}")
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onGameMode(e: PlayerGameModeChangeEvent) {
        log(e.player, "game mode ${lower(e.newGameMode)}")
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBed(e: PlayerBedEnterEvent) {
        if (e.bedEnterResult == PlayerBedEnterEvent.BedEnterResult.OK) log(e.player, "went to bed at ${at(e.bed.location)}")
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onOpen(e: InventoryOpenEvent) {
        val p = e.player as? Player ?: return
        val l = e.inventory.location
        if (l == null || l.world == null) return                             // a menu, not a block or an animal in the world
        val what = "${lower(e.inventory.type)} at ${at(l)}"
        if (what == lastOpened.put(p.uniqueId, what)) return                 // the same one again: written once
        log(p, "opened $what")
    }

    // --- Counted, one line a minute ----------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBreak(e: BlockBreakEvent) {
        count(e.player, "broke", e.block.type, 1)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlace(e: BlockPlaceEvent) {
        count(e.player, "placed", e.blockPlaced.type, 1)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onKill(e: EntityDeathEvent) {
        val p = e.entity.killer
        if (p != null && e.entity !is Player) count(p, "killed", e.entityType, 1)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onHit(e: EntityDamageByEntityEvent) {                                // only players hitting players: mobs are counted when they die
        val p = e.damager
        val other = e.entity
        if (p is Player && other is Player && p !== other) count(p, "hit", EntityType.PLAYER, 1)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPickup(e: EntityPickupItemEvent) {
        val p = e.entity as? Player ?: return
        count(p, "picked up", e.item.itemStack.type, e.item.itemStack.amount - e.remaining)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDrop(e: PlayerDropItemEvent) {
        count(e.player, "dropped", e.itemDrop.itemStack.type, e.itemDrop.itemStack.amount)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onCraft(e: CraftItemEvent) {                                         // a shift-click makes many at once: counted as one round
        val p = e.whoClicked as? Player ?: return
        val made = e.recipe?.result ?: return
        count(p, "crafted", made.type, made.amount)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onFish(e: PlayerFishEvent) {
        val it = e.caught as? Item ?: return
        if (e.state == PlayerFishEvent.State.CAUGHT_FISH) count(e.player, "fished", it.itemStack.type, it.itemStack.amount)
    }
}
