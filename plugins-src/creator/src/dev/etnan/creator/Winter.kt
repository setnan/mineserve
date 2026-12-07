package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.Difficulty
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.block.Block
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.block.data.Levelled
import org.bukkit.block.data.Lightable
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Chicken
import org.bukkit.entity.Cow
import org.bukkit.entity.Enemy
import org.bukkit.entity.Goat
import org.bukkit.entity.Pig
import org.bukkit.entity.Player
import org.bukkit.entity.Rabbit
import org.bukkit.entity.Sheep
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockGrowEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.world.StructureGrowEvent
import org.bukkit.event.world.TimeSkipEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.util.UUID

/**
 * Winter: become self-sufficient before the world ends. Everybody plays together. You start with empty hands in an
 * ordinary world and have seven Minecraft days of summer to build a base that can feed, warm and shelter you. Then
 * the long winter comes: the sun is gone, it storms, nothing grows under the open sky, and out in the cold you freeze.
 * Whoever is alive after three days of winter has made it. The world is hard but peaceful: hunger kills, and there
 * are no monsters.
 *
 * The list of what a base needs is there to steer by (/winterlist), and how much of it was ready when the winter
 * came is part of the score: beds under a roof, a field, animals, water, a hearth, fuel and a store of food. What
 * really decides it is the winter itself.
 *
 * The clock only runs while somebody is in the world, and a round is kept over a restart, so it can be played over
 * several evenings. Any world whose name begins with "winter" is one; the plugin makes `winter` the first time it
 * starts. Every round is played in a new piece of the world (400 x 400 inside the world border, 3000 blocks from the
 * last). No powers of this plugin work there, and the world has no nether, end or Haven and an inventory group of its own.
 *
 * /winterstart [summer days] [winter days], /winterstop, /winterlist, /winterbase (moves the base to where you stand).
 */
object WinterGame {
    const val NAME = "winter"

    @JvmStatic
    fun named(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith(NAME) && !n.endsWith("_nether") && !n.endsWith("_the_end") && !n.endsWith("_haven")
    }

    @JvmStatic fun isWinter(w: World?): Boolean = w != null && named(w.name)
}

class WinterWorlds(private val plugin: JavaPlugin) : Listener {

    private enum class State { WAITING, SUMMER, WINTER, OVER }

    private class Check(val name: String, val have: Int, val need: Int, val hint: String) { val ok get() = have >= need }

    private class Round {
        var state = State.WAITING
        var index = 0
        var cx = 0
        var cz = 0
        var ticks = 0                                                    // played in this state: only counts while somebody is there
        var summer = SUMMER                                              // days
        var winter = WINTER
        var base: Location? = null
        var ready = 0                                                    // how much of the list was ready when the winter came
        val members = mutableSetOf<UUID>()
        val dead = mutableSetOf<UUID>()
        var list: List<Check> = emptyList()
        val bar: BossBar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS)
    }

    private companion object {
        const val SIZE = 400
        const val APART = 3000
        const val SUMMER = 7
        const val WINTER = 3
        const val DAY = 24000
        const val REACH = 24                                             // the base: this far from its middle
        val CROPS = setOf(Material.WHEAT, Material.CARROTS, Material.POTATOES, Material.BEETROOTS, Material.MELON_STEM, Material.PUMPKIN_STEM,
            Material.ATTACHED_MELON_STEM, Material.ATTACHED_PUMPKIN_STEM, Material.SWEET_BERRY_BUSH)
        val HEARTHS = setOf(Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.FURNACE, Material.SMOKER, Material.BLAST_FURNACE)
        val HOT = setOf(Material.FIRE, Material.SOUL_FIRE, Material.LAVA, Material.MAGMA_BLOCK)
        val NOT_FOOD = setOf(Material.ROTTEN_FLESH, Material.SPIDER_EYE, Material.POISONOUS_POTATO, Material.PUFFERFISH, Material.CHORUS_FRUIT,
            Material.SUSPICIOUS_STEW)
    }

    private val file = File(plugin.dataFolder, "winter.yml")
    private val conf = YamlConfiguration.loadConfiguration(file)
    private val rounds = mutableMapOf<String, Round>()

    init {
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (Bukkit.getWorld(WinterGame.NAME) == null && !conf.getBoolean("asked.${WinterGame.NAME}")) {
                conf.set("asked.${WinterGame.NAME}", true)
                save()
                plugin.logger.info("Winter: creating ${WinterGame.NAME}")
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "mv create ${WinterGame.NAME} normal")
            }
            Bukkit.getWorlds().filter { WinterGame.isWinter(it) }.forEach { setUp(it) }
        })
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)
    }

    // --- The world and what is kept of a round ------------------------------------------------------------

    @EventHandler
    fun onLoad(e: WorldLoadEvent) {
        val w = e.world
        if (WinterGame.isWinter(w)) Bukkit.getScheduler().runTask(plugin, Runnable { if (Bukkit.getWorld(w.uid) != null) setUp(w) })
    }

    private fun setUp(w: World) {
        if (rounds.containsKey(w.name)) return
        val r = Round()
        val k = "round.${w.name}"
        r.index = conf.getInt("$k.index")
        rounds[w.name] = r
        HavenWorlds.group(w)                                             // an inventory group of its own
        place(w, r)
        r.state = runCatching { State.valueOf(conf.getString("$k.state") ?: "WAITING") }.getOrDefault(State.WAITING)
        if (r.state == State.OVER) r.state = State.WAITING
        r.ticks = conf.getInt("$k.ticks")
        r.summer = conf.getInt("$k.summer", SUMMER)
        r.winter = conf.getInt("$k.winter", WINTER)
        r.ready = conf.getInt("$k.ready")
        conf.getStringList("$k.members").forEach { runCatching { r.members.add(UUID.fromString(it)) } }
        conf.getStringList("$k.dead").forEach { runCatching { r.dead.add(UUID.fromString(it)) } }
        conf.getString("$k.base")?.split(";")?.takeIf { it.size == 3 }?.let { f ->
            runCatching { r.base = Location(w, f[0].toDouble(), f[1].toDouble(), f[2].toDouble()) } }
        season(w, r)
        plugin.logger.info("Winter: ${w.name}, round ${r.index + 1} at ${r.cx} ${r.cz}: ${r.state.name.lowercase()}" +
            if (r.state == State.SUMMER || r.state == State.WINTER) ", day ${r.ticks / DAY + 1}" else "")
    }

    private fun keep(w: World, r: Round) {
        val k = "round.${w.name}"
        conf.set("$k.index", r.index)
        conf.set("$k.state", r.state.name)
        conf.set("$k.ticks", r.ticks)
        conf.set("$k.summer", r.summer)
        conf.set("$k.winter", r.winter)
        conf.set("$k.ready", r.ready)
        conf.set("$k.members", r.members.map { it.toString() })
        conf.set("$k.dead", r.dead.map { it.toString() })
        conf.set("$k.base", r.base?.let { "${it.blockX};${it.blockY};${it.blockZ}" })
        save()
    }

    /** The piece of the world of this round: 3000 blocks on from the last, and not in the sea if that can be helped. */
    private fun place(w: World, r: Round) {
        r.cx = r.index * APART
        r.cz = 0
        for (i in 0 until 8) {
            val biome = runCatching { w.getBiome(r.cx, 64, i * APART).key.key }.getOrDefault("")
            if ("ocean" !in biome && "river" !in biome) { r.cz = i * APART; break }
        }
        w.worldBorder.setCenter(r.cx.toDouble(), r.cz.toDouble())
        w.worldBorder.size = SIZE.toDouble()
        w.setSpawnLocation(r.cx, w.getHighestBlockYAt(r.cx, r.cz) + 1, r.cz)
    }

    /** Summer has days and nights and fair weather; the winter is one long night with a storm. */
    private fun season(w: World, r: Round) {
        val winter = r.state == State.WINTER
        w.setGameRule(org.bukkit.GameRules.ADVANCE_TIME, !winter)
        w.setGameRule(org.bukkit.GameRules.ADVANCE_WEATHER, false)
        hard(w)
        w.setStorm(winter)
        w.isThundering = false
        if (winter) w.time = 18000
    }

    /** Hard, so that hunger kills, but peaceful: no monsters (see onSpawn). Multiverse keeps the difficulty over a restart. */
    private fun hard(w: World) {
        if (w.difficulty == Difficulty.HARD) return
        w.difficulty = Difficulty.HARD
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "mv modify ${w.name} set difficulty hard")
    }

    /** No monsters, ever: what you have to get through is the hunger and the cold. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onSpawn(e: CreatureSpawnEvent) {
        if (e.entity is Enemy && rounds.containsKey(e.location.world?.name)) e.isCancelled = true
    }

    private fun spot(w: World, r: Round): Location =
        Haven.safeSpot(w, r.cx, r.cz, 10) ?: Location(w, r.cx + 0.5, w.getHighestBlockYAt(r.cx, r.cz) + 1.0, r.cz + 0.5)

    private fun playing(r: Round) = r.state == State.SUMMER || r.state == State.WINTER

    // --- A round -----------------------------------------------------------------------------------------

    private fun fresh(p: Player) {
        p.gameMode = GameMode.SURVIVAL
        p.inventory.clear()
        p.activePotionEffects.forEach { p.removePotionEffect(it.type) }
        p.health = p.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
        p.foodLevel = 20
        p.saturation = 5f
        p.fireTicks = 0
        p.freezeTicks = 0
        p.fallDistance = 0f
        p.level = 0
        p.exp = 0f
    }

    private fun start(w: World, r: Round, summer: Int, winter: Int) {
        r.state = State.SUMMER
        r.ticks = 0
        r.summer = summer
        r.winter = winter
        r.base = null
        r.ready = 0
        r.list = emptyList()
        r.members.clear()
        r.dead.clear()
        season(w, r)
        w.time = 0
        for (p in w.players) {
            fresh(p)
            p.teleport(spot(w, r))
            r.members.add(p.uniqueId)
            p.showTitle(Title.title(Component.text("Summer", NamedTextColor.GREEN), Component.text("The winter comes in $summer days", NamedTextColor.GRAY)))
            p.sendMessage(Component.text("Build a base that can feed, warm and shelter you all before the winter: $summer days from now. " +
                "The first bed or campfire you place is the middle of the base. /winterlist shows what it needs.", NamedTextColor.GOLD))
        }
        keep(w, r)
        plugin.logger.info("Winter: ${w.name} round ${r.index + 1} started with ${r.members.size} player(s), $summer + $winter days")
    }

    private fun tick() {
        for ((name, r) in rounds) {
            val w = Bukkit.getWorld(name) ?: continue
            val here = w.players.isNotEmpty()
            when (r.state) {
                State.WAITING -> {}
                State.SUMMER -> if (here) {
                    r.ticks++
                    val left = r.summer * DAY - r.ticks
                    if (left == DAY) tell(w, "One day left of the summer.", NamedTextColor.YELLOW)
                    if (left == 6000) tell(w, "The winter is five minutes away.", NamedTextColor.RED)
                    if (left <= 0) fall(w, r)
                }
                State.WINTER -> if (here) {
                    r.ticks++
                    if (r.ticks % 60 == 0) cold(w, r)
                    if (r.ticks >= r.winter * DAY) finish(w, r, true)
                    else if (r.members.isNotEmpty() && r.dead.containsAll(r.members)) finish(w, r, false)
                }
                State.OVER -> if (++r.ticks >= 600) again(w, r)
            }
            if (Bukkit.getCurrentTick() % 20 == 0) second(w, r)
            if (playing(r) && here && r.ticks % 600 == 0) keep(w, r)
        }
        if (Bukkit.getCurrentTick() % 20 == 0) for (p in Bukkit.getOnlinePlayers()) for ((name, r) in rounds)
            if (p.world.name == name) p.showBossBar(r.bar) else p.hideBossBar(r.bar)
    }

    private fun tell(w: World, text: String, color: NamedTextColor) { val c = Component.text(text, color); w.players.forEach { it.sendMessage(c) } }

    /** The summer is over. */
    private fun fall(w: World, r: Round) {
        r.list = list(w, r)
        r.ready = r.list.count { it.ok }
        r.state = State.WINTER
        r.ticks = 0
        season(w, r)
        keep(w, r)
        for (p in w.players) {
            p.showTitle(Title.title(Component.text("The winter is here", NamedTextColor.AQUA),
                Component.text("${r.ready} of ${r.list.size} ready. Stay alive for ${r.winter} days", NamedTextColor.GRAY)))
            p.playSound(p.location, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.5f, 0.6f)
            p.sendMessage(Component.text("Nothing grows under the open sky now, and out in the cold you freeze. Stay under a roof with light, " +
                "or near a fire. Die, and you are out.", NamedTextColor.AQUA))
        }
        plugin.logger.info("Winter: ${w.name} round ${r.index + 1}: the winter came, ${r.ready} of ${r.list.size} ready")
    }

    /** Is it warm here: near a fire, or under a roof with light? */
    private fun warm(p: Player): Boolean {
        val b = p.location.block
        if (b.world.getHighestBlockYAt(b.x, b.z) > b.y + 1 && b.lightFromBlocks >= 8) return true
        for (x in -5..5) for (y in -3..3) for (z in -5..5) {
            val n = b.getRelative(x, y, z)
            val t = n.type
            if (t in HOT) return true
            if (t in HEARTHS && (n.blockData as? Lightable)?.isLit == true) return true
        }
        return false
    }

    private fun cold(w: World, r: Round) {
        for (p in w.players) {
            if (p.uniqueId !in r.members || p.uniqueId in r.dead || p.gameMode != GameMode.SURVIVAL || p.isDead) continue
            if (warm(p)) continue
            p.freezeTicks = p.maxFreezeTicks + 60
            p.damage(1.0)
            p.sendActionBar(Component.text("You are freezing: get under a roof with light, or to a fire", NamedTextColor.AQUA))
        }
    }

    private fun finish(w: World, r: Round, survived: Boolean) {
        if (!playing(r)) return
        val alive = (r.members - r.dead).size
        val stopped = r.members.isEmpty()
        val winter = r.state == State.WINTER
        r.state = State.OVER
        r.ticks = 0
        season(w, r)
        val score = if (stopped || !winter) 0 else (if (survived) 1000 else 0) + r.ready * 10 + alive
        val record = score > conf.getInt("record.${w.name}.score")
        val head = if (survived) "You made it through the winter" else if (winter) "The winter took you all" else "The round is over"
        val sub = if (winter) "$alive alive, ${r.ready} of ${r.list.size.coerceAtLeast(7)} ready when it came" + (if (record) ": a new record" else "") else ""
        if (record) { conf.set("record.${w.name}.score", score); conf.set("record.${w.name}.text", "$head ($alive alive, ${r.ready} ready)") }
        for (p in w.players) {
            p.showTitle(Title.title(Component.text(head, NamedTextColor.GOLD), Component.text(sub, NamedTextColor.GRAY)))
            p.sendMessage(Component.text("$head. $sub", NamedTextColor.GOLD))
            p.playSound(p.location, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1f)
        }
        keep(w, r)
        plugin.logger.info("Winter: ${w.name} round ${r.index + 1} over. $head. $sub")
    }

    /** A new piece of the world for the next round. */
    private fun again(w: World, r: Round) {
        r.index++
        r.state = State.WAITING
        r.ticks = 0
        r.base = null
        r.members.clear()
        r.dead.clear()
        r.list = emptyList()
        place(w, r)
        season(w, r)
        keep(w, r)
        for (p in w.players) { fresh(p); p.teleport(spot(w, r)); p.sendMessage(Component.text("A new place. /winterstart begins the next round.", NamedTextColor.GREEN)) }
    }

    // --- The list ----------------------------------------------------------------------------------------

    /** What a base needs, counted around its middle. Everything is per player except the water, the hearth and the animals. */
    private fun list(w: World, r: Round): List<Check> {
        val n = r.members.size.coerceAtLeast(1)
        val base = r.base
        var crops = 0; var water = 0; var hearth = 0; var fuel = 0; var food = 0
        if (base != null) {
            val bx = base.blockX; val by = base.blockY; val bz = base.blockZ
            for (x in bx - REACH..bx + REACH) for (z in bz - REACH..bz + REACH) {
                if (!w.isChunkLoaded(x shr 4, z shr 4)) continue
                for (y in (by - 8).coerceAtLeast(w.minHeight)..(by + 12).coerceAtMost(w.maxHeight - 1)) {
                    val b = w.getBlockAt(x, y, z)
                    val t = b.type
                    when {
                        t.isAir -> {}
                        t in CROPS -> crops++
                        t == Material.WATER -> if ((b.blockData as? Levelled)?.level == 0) water++
                        t in HEARTHS -> { if (t == Material.CAMPFIRE || t == Material.SOUL_CAMPFIRE) { if ((b.blockData as? Lightable)?.isLit == true) hearth++ } else hearth++ }
                        t == Material.CHEST || t == Material.TRAPPED_CHEST || t == Material.BARREL -> {
                            val state = b.getState(false)
                            val inv = (state as? Chest)?.blockInventory ?: (state as? Container)?.inventory
                            inv?.contents?.forEach { s -> if (s != null) { fuel += fuel(s); if (s.type.isEdible && s.type !in NOT_FOOD) food += s.amount } }
                        }
                    }
                }
            }
        }
        val animals = if (base == null) emptyList() else w.getNearbyEntities(base, 32.0, 16.0, 32.0)
            .filter { it is Cow || it is Sheep || it is Pig || it is Chicken || it is Goat || it is Rabbit }
        val kinds = animals.map { it.type }.distinct().size
        val beds = if (base == null) 0 else r.members.count { id ->
            val l = Bukkit.getOfflinePlayer(id).respawnLocation ?: return@count false
            l.world == w && l.distanceSquared(base) < 40.0 * 40.0 && w.getHighestBlockYAt(l.blockX, l.blockZ) > l.blockY
        }
        return listOf(
            Check("Beds under a roof", beds, n, "a bed for each of you, slept in, with a roof over it"),
            Check("Field", crops, 16 * n, "crops planted near the base, 16 for each of you"),
            Check("Animals", if (kinds >= 2) animals.size else animals.size.coerceAtMost(5), 6, "six farm animals of at least two kinds"),
            Check("Water", water, 2, "two water sources (enough for a well that never runs dry)"),
            Check("Hearth", hearth, 1, "a lit campfire or a furnace"),
            Check("Fuel", fuel, 64 * n, "logs, coal or charcoal in chests, 64 for each of you"),
            Check("Food store", food, 64 * n, "food in chests, 64 for each of you"))
    }

    private fun fuel(s: ItemStack) = when {
        s.type == Material.COAL || s.type == Material.CHARCOAL || Tag.LOGS.isTagged(s.type) -> s.amount
        s.type == Material.COAL_BLOCK -> s.amount * 9
        else -> 0
    }

    private fun show(to: org.bukkit.command.CommandSender, r: Round) {
        if (r.base == null) to.sendMessage(Component.text("No base yet: place a bed or a campfire, or stand where it is and type /winterbase", NamedTextColor.YELLOW))
        for (c in r.list) to.sendMessage(Component.text((if (c.ok) "✔ " else "✘ ") + "${c.name}: ${c.have.coerceAtMost(c.need)}/${c.need}" +
            (if (c.ok) "" else " (${c.hint})"), if (c.ok) NamedTextColor.GREEN else NamedTextColor.RED))
    }

    /** Once a second: the bar. Every ten seconds of summer: the list, and a word when something on it is done. */
    private fun second(w: World, r: Round) {
        if (r.state == State.SUMMER && w.players.isNotEmpty() && Bukkit.getCurrentTick() % 200 == 0) {
            val before = r.list.filter { it.ok }.map { it.name }.toSet()
            r.list = list(w, r)
            for (c in r.list) if (c.ok && c.name !in before && before.size + 1 <= r.list.size && r.ticks > 200)
                tell(w, "✔ ${c.name} is ready (${r.list.count { it.ok }} of ${r.list.size})", NamedTextColor.GREEN)
            // the sun follows the round, which stands still when nobody is there
            val time = (r.ticks % DAY).toLong()
            if (kotlin.math.abs(w.time - time) > 200 && kotlin.math.abs(w.time - time) < DAY - 200) w.time = time
        }
        val record = conf.getString("record.${w.name}.text")?.let { " · best: $it" } ?: ""
        val (text, progress, color) = when (r.state) {
            State.WAITING -> Triple("/winterstart to begin$record", 1f, BossBar.Color.GREEN)
            State.SUMMER -> Triple("Summer, day ${r.ticks / DAY + 1} of ${r.summer} · winter in ${clock((r.summer * DAY - r.ticks) / 20)} · " +
                "${r.list.count { it.ok }} of ${r.list.size.coerceAtLeast(7)} ready", 1f - r.ticks / (r.summer * DAY.toFloat()), BossBar.Color.GREEN)
            State.WINTER -> Triple("Winter, day ${r.ticks / DAY + 1} of ${r.winter} · ${clock((r.winter * DAY - r.ticks) / 20)} left · " +
                "${(r.members - r.dead).size} alive", 1f - r.ticks / (r.winter * DAY.toFloat()), BossBar.Color.BLUE)
            State.OVER -> Triple("The round is over$record", 1f, BossBar.Color.WHITE)
        }
        r.bar.name(Component.text(text)).progress(progress.coerceIn(0f, 1f)).color(color)
    }

    private fun clock(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        return if (s >= 3600) "${s / 3600}:${(s / 60 % 60).toString().padStart(2, '0')}:${(s % 60).toString().padStart(2, '0')}"
        else "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    // --- The players -------------------------------------------------------------------------------------

    @EventHandler fun onWorld(e: PlayerChangedWorldEvent) = arrive(e.player)
    @EventHandler fun onJoin(e: PlayerJoinEvent) = arrive(e.player)

    /** Come in during the summer and you are in the round; during the winter only if you were in it and are not dead. */
    private fun arrive(p: Player) {
        val w = p.world
        val r = rounds[w.name] ?: return
        Bukkit.getScheduler().runTask(plugin, Runnable {                   // after Multiverse has set the game mode of the world
            if (!p.isOnline || p.world != w) return@Runnable
            val member = p.uniqueId in r.members
            when {
                !playing(r) -> { p.gameMode = GameMode.SURVIVAL; p.teleport(spot(w, r))
                    p.sendMessage(Component.text("Winter: become self-sufficient before the winter comes. /winterstart begins.", NamedTextColor.GOLD)) }
                member && p.uniqueId !in r.dead -> if (p.gameMode != GameMode.SURVIVAL) p.gameMode = GameMode.SURVIVAL
                r.state == State.SUMMER && !member -> {
                    fresh(p)
                    p.teleport(r.base?.clone()?.add(0.5, 1.0, 0.5) ?: spot(w, r))
                    r.members.add(p.uniqueId)
                    keep(w, r)
                    tell(w, "${p.name} joins the round. The list now counts ${r.members.size} players.", NamedTextColor.GOLD)
                }
                else -> { p.gameMode = GameMode.SPECTATOR
                    p.sendMessage(Component.text("The winter has come: you watch this round and are in the next.", NamedTextColor.GOLD)) }
            }
        })
    }

    /** The first bed or campfire of a round is the middle of the base. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlace(e: BlockPlaceEvent) {
        val r = rounds[e.block.world.name] ?: return
        if (r.state != State.SUMMER || r.base != null) return
        val t = e.block.type
        if (!Tag.BEDS.isTagged(t) && t != Material.CAMPFIRE && t != Material.SOUL_CAMPFIRE) return
        base(e.block.world, r, e.block.location)
    }

    private fun base(w: World, r: Round, l: Location) {
        r.base = l.block.location
        keep(w, r)
        tell(w, "The base is here now (${l.blockX} ${l.blockY} ${l.blockZ}): what is within $REACH blocks counts. /winterbase moves it.", NamedTextColor.GOLD)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onDeath(e: PlayerDeathEvent) {
        val p = e.player
        val r = rounds[p.world.name] ?: return
        if (r.state != State.WINTER || p.uniqueId !in r.members || !r.dead.add(p.uniqueId)) return
        keep(p.world, r)
        tell(p.world, "${p.name} did not make it. ${(r.members - r.dead).size} left.", NamedTextColor.RED)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onRespawn(e: PlayerRespawnEvent) {
        val p = e.player
        val w = p.world
        val r = rounds[w.name] ?: return
        if (!playing(r)) { e.respawnLocation = spot(w, r); return }
        if (p.uniqueId in r.dead) {
            Bukkit.getScheduler().runTask(plugin, Runnable { if (p.isOnline && p.world == w) p.gameMode = GameMode.SPECTATOR })
        } else if (!e.isBedSpawn && !e.isAnchorSpawn) e.respawnLocation = r.base?.clone()?.add(0.5, 1.0, 0.5) ?: spot(w, r)
    }

    /** Nobody is hurt between rounds, and players never hurt each other. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onDamage(e: EntityDamageEvent) {
        val p = e.entity as? Player ?: return
        val r = rounds[p.world.name] ?: return
        if (!playing(r)) { e.isCancelled = true; return }
        val by = (e as? EntityDamageByEntityEvent)?.damager ?: return
        val attacker = by as? Player ?: (by as? org.bukkit.entity.Projectile)?.shooter as? Player ?: return
        if (attacker != p) e.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onBreak(e: BlockBreakEvent) { if (rounds[e.block.world.name]?.let { !playing(it) } == true) e.isCancelled = true }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onIdlePlace(e: BlockPlaceEvent) { if (rounds[e.block.world.name]?.let { !playing(it) } == true) e.isCancelled = true }

    /** In the winter things only grow under a roof, with light. */
    private fun grows(b: Block) = b.world.getHighestBlockYAt(b.x, b.z) > b.y && b.lightFromBlocks >= 9

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onGrow(e: BlockGrowEvent) { if (rounds[e.block.world.name]?.state == State.WINTER && !grows(e.block)) e.isCancelled = true }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onTree(e: StructureGrowEvent) { if (rounds[e.world.name]?.state == State.WINTER && !grows(e.location.block)) e.isCancelled = true }

    /** Sleeping through a night takes that night off the summer. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onSleep(e: TimeSkipEvent) {
        val r = rounds[e.world.name] ?: return
        if (r.state == State.SUMMER && e.skipReason == org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.NIGHT_SKIP) r.ticks += e.skipAmount.toInt().coerceIn(0, DAY)
    }

    // --- Commands ----------------------------------------------------------------------------------------

    fun register(reg: Commands) {
        fun which(src: CommandSourceStack, args: Array<String>): World? =
            args.firstNotNullOfOrNull { a -> Bukkit.getWorld(a)?.takeIf { rounds.containsKey(it.name) } }
                ?: (src.executor as? Player)?.world?.takeIf { rounds.containsKey(it.name) }
        val elsewhere = Component.text("Go to the winter world first: /go ${WinterGame.NAME}", NamedTextColor.RED)

        reg.register("winterstart", "Winter: starts a round for everybody in the world. /winterstart [summer days] [winter days]", BasicCommand { src, args ->
            val w = which(src, args) ?: return@BasicCommand src.sender.sendMessage(elsewhere)
            val r = rounds[w.name]!!
            if (r.state != State.WAITING) return@BasicCommand src.sender.sendMessage(Component.text("A round is on already. /winterstop ends it.", NamedTextColor.RED))
            val days = args.mapNotNull { it.toIntOrNull() }
            start(w, r, (days.getOrNull(0) ?: SUMMER).coerceIn(1, 30), (days.getOrNull(1) ?: WINTER).coerceIn(1, 30))
        })
        reg.register("winterstop", "Winter: ends the round", BasicCommand { src, args ->
            val w = which(src, args) ?: return@BasicCommand src.sender.sendMessage(elsewhere)
            val r = rounds[w.name]!!
            if (!playing(r)) return@BasicCommand src.sender.sendMessage(Component.text("No round is on", NamedTextColor.RED))
            r.members.clear()                                            // a stopped round sets no record
            finish(w, r, false)
        })
        reg.register("winterlist", "Winter: what the base needs, and what is ready", BasicCommand { src, args ->
            val w = which(src, args) ?: return@BasicCommand src.sender.sendMessage(elsewhere)
            val r = rounds[w.name]!!
            if (r.state == State.SUMMER) r.list = list(w, r)
            if (r.list.isEmpty()) r.list = list(w, r)
            show(src.sender, r)
            conf.getString("record.${w.name}.text")?.let { src.sender.sendMessage(Component.text("Best so far: $it", NamedTextColor.GRAY)) }
        })
        reg.register("winterbase", "Winter: the middle of the base is where you stand", BasicCommand { src, _ ->
            val p = src.executor as? Player ?: return@BasicCommand
            val r = rounds[p.world.name] ?: return@BasicCommand src.sender.sendMessage(elsewhere)
            if (r.state != State.SUMMER) return@BasicCommand src.sender.sendMessage(Component.text("Only during the summer", NamedTextColor.RED))
            base(p.world, r, p.location)
        })
    }

    private fun save() { runCatching { conf.save(file) }.onFailure { plugin.logger.warning("Winter: could not save $file: $it") } }
}
