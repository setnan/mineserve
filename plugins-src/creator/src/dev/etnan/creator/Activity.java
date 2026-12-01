package dev.etnan.creator;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Writes what the players do to the server log (./mc.sh logs), as lines that start with "[Creator] ACT <player>:".
 * Single events are written as they happen: joining and leaving, changing world, long teleports, dying, chat,
 * advancements, game mode, sleeping and opening a chest or another container. The many small things (blocks dug and
 * placed, mobs killed, things picked up, dropped, crafted and fished) are counted and written as one line a minute
 * with where the player is, so the log can be read while people play.
 * Commands are not repeated here: the server writes "<player> issued server command" itself.
 */
final class Activity implements Listener {
    private static final int SHOWN = 6;                                     // kinds named per group in the minute line
    private final JavaPlugin plugin;
    private final Map<UUID, Map<String, Map<String, Integer>>> tally = new ConcurrentHashMap<>();   // player -> group -> kind -> count
    private final Map<UUID, Long> joined = new HashMap<>();
    private final Map<UUID, String> lastOpened = new HashMap<>();
    private final Map<UUID, String> lastSpot = new HashMap<>();

    Activity(JavaPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, () -> { for (Player p : Bukkit.getOnlinePlayers()) minute(p); }, 1200L, 1200L);
    }

    private void log(Player p, String text) {
        plugin.getLogger().info("ACT " + p.getName() + ": " + text);
    }

    private static String at(Location l) {
        return l.getWorld().getName() + " " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
    }

    private static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    private void count(Player p, String group, Enum<?> kind, int n) {
        tally.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>()).computeIfAbsent(group, k -> new ConcurrentHashMap<>())
                .merge(kind.name().toLowerCase(Locale.ROOT), n, Integer::sum);
    }

    /** One line with what the player did since the last one; nothing when they did nothing and stand where they stood. */
    private void minute(Player p) {
        Map<String, Map<String, Integer>> t = tally.remove(p.getUniqueId());
        String spot = at(p.getLocation());
        boolean moved = !spot.equals(lastSpot.put(p.getUniqueId(), spot));
        List<String> parts = new ArrayList<>();
        if (t != null)
            for (String group : new String[] {"broke", "placed", "killed", "picked up", "dropped", "crafted", "fished", "hit"}) {
                Map<String, Integer> m = t.get(group);
                if (m == null) continue;
                List<Map.Entry<String, Integer>> kinds = new ArrayList<>(m.entrySet());
                kinds.sort((a, b) -> b.getValue() - a.getValue());
                List<String> named = new ArrayList<>();
                for (int i = 0; i < kinds.size() && i < SHOWN; i++) named.add(kinds.get(i).getValue() + " " + kinds.get(i).getKey());
                if (kinds.size() > SHOWN) named.add("and " + (kinds.size() - SHOWN) + " other kinds");
                parts.add(group + " " + String.join(", ", named));
            }
        if (parts.isEmpty() && !moved) return;
        log(p, "at " + spot + (parts.isEmpty() ? "" : " | " + String.join(" | ", parts)));
    }

    // --- Single events -----------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        joined.put(p.getUniqueId(), System.currentTimeMillis());
        lastSpot.put(p.getUniqueId(), at(p.getLocation()));
        log(p, "joined at " + at(p.getLocation()) + ", " + p.getGameMode().name().toLowerCase(Locale.ROOT) + ", health " + Math.round(p.getHealth()) + ", level " + p.getLevel());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        minute(p);
        Long since = joined.remove(p.getUniqueId());
        log(p, "left at " + at(p.getLocation()) + (since == null ? "" : " after " + (System.currentTimeMillis() - since) / 60_000 + " min"));
        tally.remove(p.getUniqueId());
        lastOpened.remove(p.getUniqueId());
        lastSpot.remove(p.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent e) {
        log(e.getPlayer(), "went from " + e.getFrom().getName() + " to " + at(e.getPlayer().getLocation()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        Location from = e.getFrom(), to = e.getTo();
        if (to == null || from.getWorld() != to.getWorld()) return;          // another world: onWorld writes that
        if (from.distanceSquared(to) < 50 * 50) return;
        log(e.getPlayer(), "teleported (" + e.getCause().name().toLowerCase(Locale.ROOT) + ") from " + at(from) + " to " + at(to));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        Component msg = e.deathMessage();
        log(p, "died at " + at(p.getLocation()) + (msg == null ? "" : ": " + plain(msg)) + " (level " + p.getLevel() + (e.getKeepInventory() ? ", kept the inventory" : ", dropped " + e.getDrops().size() + " stacks") + ")");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {                                   // off the main thread: only the logger is touched
        log(e.getPlayer(), "said: " + plain(e.message()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAdvancement(PlayerAdvancementDoneEvent e) {
        var shown = e.getAdvancement().getDisplay();
        if (shown != null && shown.doesAnnounceToChat()) log(e.getPlayer(), "advancement: " + plain(shown.title()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent e) {
        log(e.getPlayer(), "game mode " + e.getNewGameMode().name().toLowerCase(Locale.ROOT));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBed(PlayerBedEnterEvent e) {
        if (e.getBedEnterResult() == PlayerBedEnterEvent.BedEnterResult.OK) log(e.getPlayer(), "went to bed at " + at(e.getBed().getLocation()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player p)) return;
        Location l = e.getInventory().getLocation();
        if (l == null || l.getWorld() == null) return;                       // a menu, not a block or an animal in the world
        String what = e.getInventory().getType().name().toLowerCase(Locale.ROOT) + " at " + at(l);
        if (what.equals(lastOpened.put(p.getUniqueId(), what))) return;      // the same one again: written once
        log(p, "opened " + what);
    }

    // --- Counted, one line a minute ----------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        count(e.getPlayer(), "broke", e.getBlock().getType(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        count(e.getPlayer(), "placed", e.getBlockPlaced().getType(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKill(EntityDeathEvent e) {
        Player p = e.getEntity().getKiller();
        if (p != null && !(e.getEntity() instanceof Player)) count(p, "killed", e.getEntityType(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {                         // only players hitting players: mobs are counted when they die
        if (e.getDamager() instanceof Player p && e.getEntity() instanceof Player other && p != other) count(p, "hit", org.bukkit.entity.EntityType.PLAYER, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p) count(p, "picked up", e.getItem().getItemStack().getType(), e.getItem().getItemStack().getAmount() - e.getRemaining());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        count(e.getPlayer(), "dropped", e.getItemDrop().getItemStack().getType(), e.getItemDrop().getItemStack().getAmount());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCraft(CraftItemEvent e) {                                  // a shift-click makes many at once: counted as one round
        if (e.getWhoClicked() instanceof Player p && e.getRecipe() != null) count(p, "crafted", e.getRecipe().getResult().getType(), e.getRecipe().getResult().getAmount());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent e) {
        if (e.getState() == PlayerFishEvent.State.CAUGHT_FISH && e.getCaught() instanceof org.bukkit.entity.Item it) count(e.getPlayer(), "fished", it.getItemStack().getType(), it.getItemStack().getAmount());
    }
}
