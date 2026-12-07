package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import kotlin.math.roundToInt
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.util.UUID

/**
 * Rising lava: a round game in an ordinary world. Everybody starts with empty hands in a small piece of the world
 * (80 x 80, inside the world border), gets a few minutes to gather wood, food and blocks, and then lava rises from the
 * bottom of the world, layer by layer, and never stops. Whoever dies watches the rest of the round as a spectator.
 *
 *   lava     together against the lava: no fighting each other; the round ends when the last one is gone, and how high
 *            the lava got is the score. The record is kept.
 *   lavavs   everybody for themselves: the last one alive wins. No fighting while you gather.
 *
 * Any world whose name begins with "lava" is one (with "vs" in the name: the second kind). The plugin makes `lava`
 * and `lavavs` the first time it starts. Every round is played in a new piece of the world, 1000 blocks from the
 * last, so nothing has to be cleaned up. No powers of this plugin work there, and the world has no nether, end or
 * Haven and an inventory group of its own.
 *
 * /lavastart [seconds to gather] starts a round for everybody in the world, /lavastop ends it, /lavastatus tells how it stands
 * (/lava and /lavavs are the world shortcuts that take you there).
 */
object LavaRise {
    val names = listOf("lava", "lavavs")

    @JvmStatic
    fun named(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("lava") && !n.endsWith("_nether") && !n.endsWith("_the_end") && !n.endsWith("_haven")
    }

    @JvmStatic fun isLava(w: World?): Boolean = w != null && named(w.name)

    fun versus(w: World) = "vs" in w.name.lowercase()
}

class LavaWorlds(private val plugin: JavaPlugin) : Listener {

    private enum class State { WAITING, GATHER, RISING, OVER }

    private class Round {
        var state = State.WAITING
        var index = 0                                                    // which piece of the world: its centre is found from this
        var cx = 0
        var cz = 0
        var level = 0                                                    // the next layer to fill; the lava stands at level - 1
        var ticks = 0                                                    // in this state, or since the last layer
        var age = 0                                                      // ticks all in all, for what happens once a second
        var gather = GATHER
        var row = -1                                                     // the row of the layer being filled, or -1
        var started = 0                                                  // how many began the round
        val alive = mutableSetOf<UUID>()
        val bar: BossBar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS)
    }

    private companion object {
        const val SIZE = 80
        const val HALF = SIZE / 2
        const val GATHER = 180                                           // seconds
        const val APART = 1000
        const val SPEED = 2.0
    }

    private val file = File(plugin.dataFolder, "lava.yml")
    private val conf = YamlConfiguration.loadConfiguration(file)
    private val rounds = mutableMapOf<String, Round>()

    init {
        Bukkit.getScheduler().runTask(plugin, Runnable { worlds(); Bukkit.getWorlds().filter { LavaRise.isLava(it) }.forEach { setUp(it) } })
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)
    }

    // --- The worlds --------------------------------------------------------------------------------------

    /** Makes `lava` and `lavavs` if they are not there (asked for once: delete one with Multiverse and it stays gone). */
    private fun worlds() {
        for (name in LavaRise.names) {
            if (Bukkit.getWorld(name) != null || conf.getBoolean("asked.$name")) continue
            conf.set("asked.$name", true)
            save()
            plugin.logger.info("Lava: creating $name")
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "mv create $name normal")
        }
    }

    @EventHandler
    fun onLoad(e: WorldLoadEvent) {
        val w = e.world
        if (LavaRise.isLava(w)) Bukkit.getScheduler().runTask(plugin, Runnable { if (Bukkit.getWorld(w.uid) != null) setUp(w) })
    }

    private fun setUp(w: World) {
        if (rounds.containsKey(w.name)) return
        val r = Round().also { it.index = conf.getInt("round.${w.name}") }
        rounds[w.name] = r
        HavenWorlds.group(w)                                             // an inventory group of its own
        arena(w, r)
        plugin.logger.info("Lava: ${w.name} (${if (LavaRise.versus(w)) "last one alive wins" else "together"}), round ${r.index + 1} " +
            "at ${r.cx} ${r.cz}, record y=${conf.get("record.${w.name}") ?: "-"}")
    }

    /** The piece of the world of this round: 1000 blocks on from the last, and not in the sea if that can be helped. */
    private fun arena(w: World, r: Round) {
        r.cx = r.index * APART
        r.cz = 0
        for (k in 0 until 8) {
            val biome = runCatching { w.getBiome(r.cx, 64, k * APART).key.key }.getOrDefault("")
            if ("ocean" !in biome && "river" !in biome) { r.cz = k * APART; break }
        }
        w.worldBorder.setCenter(r.cx.toDouble(), r.cz.toDouble())
        w.worldBorder.size = SIZE.toDouble()
        w.setSpawnLocation(r.cx, w.getHighestBlockYAt(r.cx, r.cz) + 1, r.cz)
        r.level = w.minHeight
        r.state = State.WAITING
        r.ticks = 0
        r.row = -1
        r.alive.clear()
    }

    private fun spot(w: World, r: Round): Location =
        Haven.safeSpot(w, r.cx, r.cz, 14) ?: Location(w, r.cx + 0.5, w.getHighestBlockYAt(r.cx, r.cz) + 1.0, r.cz + 0.5)

    private fun above(w: World, r: Round) =
        Location(w, r.cx + 0.5, (maxOf(r.level, w.getHighestBlockYAt(r.cx, r.cz)) + 12.0).coerceAtMost(w.maxHeight + 20.0), r.cz + 0.5)

    private fun tickets(w: World, r: Round, on: Boolean) {
        for (x in ((r.cx - HALF) shr 4)..((r.cx + HALF - 1) shr 4)) for (z in ((r.cz - HALF) shr 4)..((r.cz + HALF - 1) shr 4))
            if (on) w.addPluginChunkTicket(x, z, plugin) else w.removePluginChunkTicket(x, z, plugin)
    }

    // --- A round -----------------------------------------------------------------------------------------

    private fun fresh(p: Player) {
        p.gameMode = GameMode.SURVIVAL
        p.inventory.clear()
        p.activePotionEffects.forEach { p.removePotionEffect(it.type) }
        p.health = p.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
        p.foodLevel = 20
        p.saturation = 5f
        p.fireTicks = 0
        p.fallDistance = 0f
        p.level = 0
        p.exp = 0f
    }

    private fun start(w: World, r: Round, gather: Int) {
        r.state = State.GATHER
        r.ticks = 0
        r.gather = gather
        r.level = w.minHeight
        r.row = -1
        r.alive.clear()
        tickets(w, r, true)
        for (p in w.players) {
            fresh(p)
            p.teleport(spot(w, r))
            r.alive.add(p.uniqueId)
            p.showTitle(Title.title(Component.text("Gather!", NamedTextColor.GOLD), Component.text("The lava comes in ${clock(gather)}", NamedTextColor.GRAY)))
            p.sendMessage(Component.text(if (LavaRise.versus(w)) "Everybody for themselves: the last one alive wins. No fighting until the lava comes."
                else "Together against the lava: keep each other alive as long as you can. Record: y=${conf.get("record.${w.name}") ?: "none yet"}", NamedTextColor.GOLD))
        }
        r.started = r.alive.size
        plugin.logger.info("Lava: ${w.name} round ${r.index + 1} started with ${r.started} player(s) at ${r.cx} ${r.cz}")
    }

    /** How long a layer takes (ticks) at speed 1: fast through the deep, slower where people live, a little faster high up. */
    private fun pace(y: Int) = when { y < 0 -> 20; y < 50 -> 40; y < 120 -> 80; else -> 60 }

    /** How many times faster than that the lava rises: /lavaspeed, kept in lava.yml. */
    private var speed: Double
        get() = conf.getDouble("speed", SPEED).coerceIn(0.25, 20.0)
        set(v) { conf.set("speed", v); save() }

    private fun layerTicks(y: Int) = (pace(y) / speed).roundToInt().coerceAtLeast(1)

    private fun tick() {
        for ((name, r) in rounds) {
            val w = Bukkit.getWorld(name) ?: continue
            r.ticks++
            when (r.state) {
                State.WAITING -> {}
                State.GATHER -> if (r.ticks >= r.gather * 20) {
                    r.state = State.RISING
                    r.ticks = 0
                    for (p in w.players) {
                        p.showTitle(Title.title(Component.text("The lava is rising", NamedTextColor.RED), Component.text("from the bottom of the world", NamedTextColor.GRAY)))
                        p.playSound(p.location, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.6f, 0.8f)
                    }
                }
                State.RISING -> rise(w, r)
                State.OVER -> if (r.ticks >= 300) again(w, r)
            }
            if (++r.age % 20 == 0) second(w, r)
        }
        if (Bukkit.getCurrentTick() % 20 == 0) for (p in Bukkit.getOnlinePlayers()) for ((name, r) in rounds)
            if (p.world.name == name) p.showBossBar(r.bar) else p.hideBossBar(r.bar)
    }

    private fun rise(w: World, r: Round) {
        if (r.row < 0) {
            if (r.level >= w.maxHeight) return finish(w, r, null, true)
            r.row = 0
        }
        val time = layerTicks(r.level)
        repeat((SIZE + time - 1) / time) {                               // the layer is filled row by row over its time
            if (r.row >= SIZE) return@repeat
            val x = r.cx - HALF + r.row++
            for (z in r.cz - HALF until r.cz + HALF) {
                if (!w.isChunkLoaded(x shr 4, z shr 4)) continue
                val b = w.getBlockAt(x, r.level, z)
                if (!b.type.isSolid && b.type != Material.LAVA) b.setType(Material.LAVA, false)
            }
        }
        if (r.row >= SIZE && r.ticks >= time) { r.row = -1; r.level++; r.ticks = 0 }
    }

    /** Once a second: who is still in it, the heat below the lava, no flying, the bar, and whether the round is over. */
    private fun second(w: World, r: Round) {
        val playing = r.state == State.GATHER || r.state == State.RISING
        if (playing) {
            r.alive.removeIf { id -> Bukkit.getPlayer(id)?.takeIf { it.world == w && !it.isDead && it.gameMode != GameMode.SPECTATOR } == null }
            for (p in w.players) if (p.uniqueId in r.alive) {
                if (p.gameMode != GameMode.SURVIVAL) p.gameMode = GameMode.SURVIVAL
                if (p.allowFlight) { p.isFlying = false; p.allowFlight = false }
                if (p.isInvulnerable) p.isInvulnerable = false
                // nobody waits it out in a hole under the lava
                if (r.state == State.RISING && p.eyeLocation.y < r.level - 3) {
                    p.damage(3.0)
                    p.sendActionBar(Component.text("The heat under the lava is killing you: get up", NamedTextColor.RED))
                }
            }
            if (r.started > 0) {
                if (LavaRise.versus(w) && r.started > 1 && r.alive.size <= 1) finish(w, r, r.alive.firstOrNull()?.let { Bukkit.getPlayer(it) }, false)
                else if (r.alive.isEmpty()) finish(w, r, null, false)
            }
        }
        val record = conf.get("record.${w.name}")?.let { " · record y=$it" } ?: ""
        val (text, progress, color) = when (r.state) {
            State.WAITING -> Triple("/lavastart to begin$record", 1f, BossBar.Color.GREEN)
            State.GATHER -> Triple("Gather! Lava in ${clock(r.gather - r.ticks / 20)}", 1f - r.ticks / (r.gather * 20f), BossBar.Color.YELLOW)
            State.RISING -> Triple("Lava at y=${r.level - 1} · ${r.alive.size} alive$record",
                ((r.level - w.minHeight).toFloat() / (w.maxHeight - w.minHeight)), BossBar.Color.RED)
            State.OVER -> Triple("Round over: the lava reached y=${r.level - 1}$record", 1f, BossBar.Color.WHITE)
        }
        r.bar.name(Component.text(text)).progress(progress.coerceIn(0f, 1f)).color(color)
    }

    private fun clock(seconds: Int) = "${seconds.coerceAtLeast(0) / 60}:${(seconds.coerceAtLeast(0) % 60).toString().padStart(2, '0')}"

    private fun finish(w: World, r: Round, winner: Player?, top: Boolean) {
        if (r.state == State.WAITING || r.state == State.OVER) return
        val reached = r.level - 1
        r.state = State.OVER
        r.ticks = 0
        r.row = -1
        val old = if (conf.contains("record.${w.name}")) conf.getInt("record.${w.name}") else null
        val record = r.started > 0 && reached > (old ?: Int.MIN_VALUE)
        if (record) conf.set("record.${w.name}", reached)
        val head = when {
            winner != null -> "${winner.name} wins!"
            top -> "You beat the lava!"
            else -> "The lava won"
        }
        val sub = "It reached y=$reached" + if (record) ": a new record" else old?.let { " (record y=$it)" } ?: ""
        for (p in w.players) {
            p.showTitle(Title.title(Component.text(head, NamedTextColor.GOLD), Component.text(sub, NamedTextColor.GRAY)))
            p.sendMessage(Component.text("$head $sub. A new round can start in a moment.", NamedTextColor.GOLD))
            p.playSound(p.location, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1f)
        }
        plugin.logger.info("Lava: ${w.name} round ${r.index + 1} over. $head $sub")
    }

    /** A new piece of the world for the next round, and everybody there, alive again and with empty hands. */
    private fun again(w: World, r: Round) {
        tickets(w, r, false)
        r.index++
        conf.set("round.${w.name}", r.index)
        save()
        arena(w, r)
        for (p in w.players) { fresh(p); p.teleport(spot(w, r)) }
        for (p in w.players) p.sendMessage(Component.text("A new place. /lavastart begins the next round.", NamedTextColor.GREEN))
    }

    // --- The players -------------------------------------------------------------------------------------

    @EventHandler
    fun onWorld(e: PlayerChangedWorldEvent) {
        val p = e.player
        val w = p.world
        val r = rounds[w.name] ?: return
        Bukkit.getScheduler().runTask(plugin, Runnable {                   // after Multiverse has set the game mode of the world
            if (!p.isOnline || p.world != w) return@Runnable
            if (r.state == State.GATHER || r.state == State.RISING) {
                p.gameMode = GameMode.SPECTATOR
                p.teleport(above(w, r))
                p.sendMessage(Component.text("A round is on: you watch this one and are in the next.", NamedTextColor.GOLD))
            } else {
                p.gameMode = GameMode.SURVIVAL
                p.teleport(spot(w, r))
                p.sendMessage(Component.text(if (LavaRise.versus(w)) "Rising lava, everybody for themselves: the last one alive wins. /lavastart begins."
                    else "Rising lava, together: keep each other alive as long as you can. /lavastart begins.", NamedTextColor.GOLD))
            }
        })
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onDeath(e: PlayerDeathEvent) {
        val p = e.player
        val r = rounds[p.world.name] ?: return
        if (!r.alive.remove(p.uniqueId)) return
        val msg = Component.text("${p.name} is out. ${r.alive.size} left.", NamedTextColor.RED)
        p.world.players.forEach { it.sendMessage(msg) }
    }

    /** Out of the round you come back as a spectator above the lava; between rounds on the ground. */
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onRespawn(e: PlayerRespawnEvent) {
        val p = e.player
        val w = p.world
        val r = rounds[w.name] ?: return
        val watching = r.state == State.GATHER || r.state == State.RISING
        e.respawnLocation = if (watching) above(w, r) else spot(w, r)
        if (watching) Bukkit.getScheduler().runTask(plugin, Runnable { if (p.isOnline && p.world == w) p.gameMode = GameMode.SPECTATOR })
    }

    /** Nobody is hurt between rounds, and players do not hurt each other while they gather, or ever when they play together. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onDamage(e: EntityDamageEvent) {
        val p = e.entity as? Player ?: return
        val r = rounds[p.world.name] ?: return
        if (r.state == State.WAITING || r.state == State.OVER) { e.isCancelled = true; return }
        val by = (e as? EntityDamageByEntityEvent)?.damager ?: return
        val attacker = by as? Player ?: (by as? Projectile)?.shooter as? Player ?: return
        if (attacker != p && (r.state == State.GATHER || !LavaRise.versus(p.world))) e.isCancelled = true
    }

    /** The ground of the next round is left as it is until the round begins. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onBreak(e: BlockBreakEvent) { if (idle(e.block.world)) e.isCancelled = true }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onPlace(e: BlockPlaceEvent) { if (idle(e.block.world)) e.isCancelled = true }

    private fun idle(w: World) = rounds[w.name]?.let { it.state == State.WAITING || it.state == State.OVER } == true

    // --- Commands ----------------------------------------------------------------------------------------

    fun register(r: Commands) {
        /** The lava world a command is about: the one named in it, or the one the player is in. */
        fun which(src: io.papermc.paper.command.brigadier.CommandSourceStack, args: Array<String>): World? =
            args.firstNotNullOfOrNull { a -> Bukkit.getWorld(a)?.takeIf { rounds.containsKey(it.name) } }
                ?: (src.executor as? Player)?.world?.takeIf { rounds.containsKey(it.name) }

        r.register("lavastart", "Rising lava: starts a round for everybody in the world. /lavastart [seconds to gather]", BasicCommand { src, args ->
            val w = which(src, args) ?: return@BasicCommand src.sender.sendMessage(Component.text("Go to a lava world first: /go lava (together) or /go lavavs (last one alive wins)", NamedTextColor.RED))
            val round = rounds[w.name]!!
            if (round.state != State.WAITING) return@BasicCommand src.sender.sendMessage(Component.text("A round is on already. /lavastop ends it.", NamedTextColor.RED))
            start(w, round, args.firstNotNullOfOrNull { it.toIntOrNull() }?.coerceIn(0, 1800) ?: GATHER)
        })
        r.register("lavastop", "Rising lava: ends the round", BasicCommand { src, args ->
            val w = which(src, args) ?: return@BasicCommand src.sender.sendMessage(Component.text("Only in a lava world", NamedTextColor.RED))
            val round = rounds[w.name]!!
            if (round.state == State.WAITING || round.state == State.OVER) return@BasicCommand src.sender.sendMessage(Component.text("No round is on", NamedTextColor.RED))
            round.started = 0                                            // a stopped round sets no record
            finish(w, round, null, false)
        })
        r.register("lavaspeed", "Rising lava: how fast the lava rises. /lavaspeed [0.25-20], 1 is slow, 2 is the usual", BasicCommand { src, args ->
            val v = args.firstNotNullOfOrNull { it.toDoubleOrNull() }
            if (v != null) speed = v.coerceIn(0.25, 20.0)
            val top = Bukkit.getWorlds().firstOrNull { rounds.containsKey(it.name) }
            val all = if (top == null) 0 else (top.minHeight until top.maxHeight).sumOf { layerTicks(it) } / 20
            src.sender.sendMessage(Component.text("Lava speed $speed: from the bottom to the top of the world in ${clock(all)}" +
                if (v == null) ". /lavaspeed <number> changes it" else "", NamedTextColor.GOLD))
        })
        r.register("lavastatus", "Rising lava: how it stands", BasicCommand { src, _ ->
            for ((name, round) in rounds) {
                val w = Bukkit.getWorld(name) ?: continue
                val state = when (round.state) {
                    State.WAITING -> "waiting for /lavastart"
                    State.GATHER -> "gathering, lava in ${clock(round.gather - round.ticks / 20)}"
                    State.RISING -> "lava at y=${round.level - 1}, ${round.alive.size} alive"
                    State.OVER -> "round over"
                }
                src.sender.sendMessage(Component.text("$name (${if (LavaRise.versus(w)) "last one alive wins" else "together"}): $state, " +
                    "record y=${conf.get("record.$name") ?: "none yet"}. /go $name", NamedTextColor.GOLD))
            }
            if (rounds.isEmpty()) src.sender.sendMessage(Component.text("No lava worlds are loaded", NamedTextColor.RED))
        })
    }

    private fun save() { runCatching { conf.save(file) }.onFailure { plugin.logger.warning("Lava: could not save $file: $it") } }
}
