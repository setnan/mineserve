package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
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
import org.bukkit.World
import org.bukkit.block.Biome
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Enemy
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.generator.BiomeProvider
import org.bukkit.generator.ChunkGenerator
import org.bukkit.generator.WorldInfo
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector
import java.io.File
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * OneBlock worlds: an empty sky with a single block in it. Break the block and a new one takes its place, and what
 * you get changes as the world goes through its phases (plains, underground, winter, ocean, jungle, desert, nether,
 * the deep, the end, and then everything at once). Now and then the block is a chest, or an animal or a monster
 * turns up on top of it.
 *
 * A new world becomes one when its name has a number or "one" in it, and the number says how many blocks there are:
 * `/new one` and `/new sky1` have one, `/new sky3` has three (see [WorldNames], which hands the world to the generator
 * "Creator:oneblock" or "Creator:oneblock3"). Worlds that exist already are never changed, whatever they are called:
 * what makes a world a OneBlock world is its generator.
 *
 * The blocks stand 50 apart, near enough to see each other's bases. Each block has its own count and goes through
 * the phases on its own. Everybody gets a block of their own the first time they come (the one with the fewest
 * players; with more players than blocks some share), and that is where they land and respawn. Falling out of the world kills you and takes what you carried. All of
 * it is kept in plugins/Creator/oneblock.yml. The world has no nether, end or Haven, and an inventory group of its own.
 */
object OneBlock {
    const val GENERATOR = "oneblock"
    const val Y = 64
    const val APART = 50
    const val MOST = 64

    /**
     * How many blocks a new world with this name gets: the first number in the name (sky3: three, at most 64), one
     * for a name with "one" in it, and 0 for a name that makes an ordinary world.
     */
    @JvmStatic
    fun blocksFor(name: String): Int {
        val n = name.lowercase()
        if (n.endsWith("_nether") || n.endsWith("_the_end") || n.endsWith("_haven") || LavaRise.named(n) || WinterGame.named(n)) return 0
        val number = Regex("\\d+").find(n)?.value?.toBigInteger()?.min(MOST.toBigInteger())?.toInt() ?: 0
        return if (number > 0) number else if ("one" in n) 1 else 0
    }

    /** Does a new world with this name become a OneBlock world? */
    @JvmStatic fun named(name: String): Boolean = blocksFor(name) > 0

    /** The generator id of a world with so many blocks: "oneblock", "oneblock2", "oneblock3" ... */
    fun generatorId(blocks: Int) = if (blocks <= 1) GENERATOR else "$GENERATOR$blocks"

    /** How many blocks a generator id stands for, or 0 if it is not one of ours. */
    @JvmStatic
    fun blocksOf(id: String?): Int {
        if (id == null || !id.startsWith(GENERATOR)) return 0
        val rest = id.removePrefix(GENERATOR)
        return if (rest.isEmpty()) 1 else rest.toIntOrNull()?.coerceIn(1, MOST) ?: 0
    }

    /** Where the blocks stand (x, z): a square grid from (0, 0), 50 apart. */
    fun spots(blocks: Int): List<Pair<Int, Int>> {
        val side = ceil(sqrt(blocks.toDouble())).toInt().coerceAtLeast(1)
        return (0 until blocks).map { (it % side) * APART to (it / side) * APART }
    }

    @JvmStatic fun isOneBlock(w: World?): Boolean = w?.generator is OneBlockGenerator

    val worlds: List<World> get() = Bukkit.getWorlds().filter { isOneBlock(it) }

    fun spots(w: World): List<Pair<Int, Int>> = (w.generator as? OneBlockGenerator)?.spots ?: emptyList()

    /** Where you stand on block number i. */
    fun top(w: World, i: Int): Location {
        val (x, z) = spots(w).getOrNull(i) ?: (0 to 0)
        return Location(w, x + 0.5, Y + 1.0, z + 0.5)
    }
}

/** Nothing but the first blocks, in a world that is plains all over. */
class OneBlockGenerator(blocks: Int = 1) : ChunkGenerator() {
    val spots = OneBlock.spots(blocks)

    override fun generateSurface(info: WorldInfo, random: java.util.Random, chunkX: Int, chunkZ: Int, data: ChunkData) {
        for ((x, z) in spots) if (x shr 4 == chunkX && z shr 4 == chunkZ) data.setBlock(x and 15, OneBlock.Y, z and 15, Material.GRASS_BLOCK)
    }

    override fun getFixedSpawnLocation(world: World, random: java.util.Random): Location = Location(world, 0.5, OneBlock.Y + 1.0, 0.5)

    override fun getDefaultBiomeProvider(info: WorldInfo): BiomeProvider = Plains

    private object Plains : BiomeProvider() {
        override fun getBiome(info: WorldInfo, x: Int, y: Int, z: Int): Biome = Biome.PLAINS
        override fun getBiomes(info: WorldInfo): List<Biome> = listOf(Biome.PLAINS)
    }
}

class OneBlockWorlds(private val plugin: JavaPlugin) : Listener {

    private class Loot(val item: Material, val min: Int, val max: Int = min)

    /** A stretch of the world: how many blocks it lasts, what the block can be (with weights), who turns up, what is in the chests. */
    private class Phase(val name: String, val length: Int, val color: BossBar.Color, val blocks: List<Pair<Material, Int>>,
                        val mobs: List<EntityType>, val loot: List<Loot>)

    private val rnd = Random(System.nanoTime())
    private val file = File(plugin.dataFolder, "oneblock.yml")
    private val count = mutableMapOf<String, Int>()                      // blocks gone so far, per block (see key)
    private val homes = mutableMapOf<String, MutableMap<UUID, Int>>()    // whose block is which, per world
    private val bars = mutableMapOf<String, BossBar>()
    private var dirty = false

    /** The first blocks of a new world are always these, so nobody starts with a block they cannot use. The last is a chest. */
    private val opening = listOf(Material.OAK_LOG, Material.OAK_LOG, Material.DIRT, Material.OAK_LOG, Material.GRASS_BLOCK,
        Material.DIRT, Material.OAK_LOG, Material.DIRT, Material.CHEST)
    private val starter = listOf(Loot(Material.OAK_SAPLING, 4), Loot(Material.WHEAT_SEEDS, 6), Loot(Material.BONE_MEAL, 8),
        Loot(Material.WATER_BUCKET, 1), Loot(Material.BREAD, 6), Loot(Material.DIRT, 8))

    private val phases = listOf(
        Phase("Plains", 150, BossBar.Color.GREEN,
            listOf(Material.GRASS_BLOCK to 30, Material.DIRT to 22, Material.OAK_LOG to 22, Material.BIRCH_LOG to 10, Material.STONE to 8,
                Material.CLAY to 4, Material.PUMPKIN to 3, Material.MELON to 3, Material.HAY_BLOCK to 2, Material.COAL_ORE to 3),
            listOf(EntityType.COW, EntityType.PIG, EntityType.SHEEP, EntityType.CHICKEN, EntityType.RABBIT, EntityType.BEE),
            listOf(Loot(Material.OAK_SAPLING, 1, 3), Loot(Material.BIRCH_SAPLING, 1, 2), Loot(Material.WHEAT_SEEDS, 2, 6),
                Loot(Material.CARROT, 1, 3), Loot(Material.POTATO, 1, 3), Loot(Material.BONE_MEAL, 3, 8), Loot(Material.SAND, 4, 12),
                Loot(Material.GRAVEL, 3, 8), Loot(Material.STRING, 2, 5), Loot(Material.APPLE, 1, 4), Loot(Material.SUGAR_CANE, 1, 3),
                Loot(Material.WATER_BUCKET, 1), Loot(Material.DIRT, 6, 16))),
        Phase("Underground", 250, BossBar.Color.WHITE,
            listOf(Material.STONE to 30, Material.COBBLESTONE to 14, Material.ANDESITE to 8, Material.DIORITE to 8, Material.GRANITE to 8,
                Material.COAL_ORE to 12, Material.IRON_ORE to 10, Material.COPPER_ORE to 7, Material.MOSSY_COBBLESTONE to 3,
                Material.GOLD_ORE to 3, Material.REDSTONE_ORE to 3, Material.LAPIS_ORE to 2, Material.DIAMOND_ORE to 1, Material.OAK_LOG to 6,
                Material.DIRT to 5),
            listOf(EntityType.ZOMBIE, EntityType.SKELETON, EntityType.SPIDER, EntityType.BAT, EntityType.COW, EntityType.SHEEP),
            listOf(Loot(Material.LAVA_BUCKET, 1), Loot(Material.TORCH, 8, 16), Loot(Material.IRON_INGOT, 2, 5), Loot(Material.GRAVEL, 6, 14),
                Loot(Material.SAND, 6, 14), Loot(Material.FLINT, 2, 5), Loot(Material.BREAD, 3, 6), Loot(Material.RAIL, 6, 12),
                Loot(Material.BUCKET, 1), Loot(Material.OAK_SAPLING, 1, 3), Loot(Material.IRON_PICKAXE, 1))),
        Phase("Winter", 250, BossBar.Color.BLUE,
            listOf(Material.SNOW_BLOCK to 26, Material.SPRUCE_LOG to 22, Material.PACKED_ICE to 12, Material.ICE to 8, Material.STONE to 10,
                Material.DIRT to 6, Material.PODZOL to 5, Material.IRON_ORE to 6, Material.COAL_ORE to 6, Material.BLUE_ICE to 2,
                Material.EMERALD_ORE to 1),
            listOf(EntityType.POLAR_BEAR, EntityType.WOLF, EntityType.FOX, EntityType.GOAT, EntityType.RABBIT, EntityType.STRAY),
            listOf(Loot(Material.SPRUCE_SAPLING, 2, 4), Loot(Material.SWEET_BERRIES, 3, 8), Loot(Material.SNOWBALL, 8, 16),
                Loot(Material.LEATHER, 2, 5), Loot(Material.COD, 3, 6), Loot(Material.BONE, 3, 8), Loot(Material.WHITE_WOOL, 3, 6),
                Loot(Material.CAMPFIRE, 1), Loot(Material.IRON_INGOT, 2, 6))),
        Phase("Ocean", 250, BossBar.Color.BLUE,
            listOf(Material.PRISMARINE to 22, Material.SANDSTONE to 18, Material.CLAY to 12, Material.DARK_PRISMARINE to 8,
                Material.PRISMARINE_BRICKS to 8, Material.STONE to 10, Material.DRIED_KELP_BLOCK to 5, Material.SEA_LANTERN to 4,
                Material.WET_SPONGE to 2, Material.GOLD_ORE to 4, Material.LAPIS_ORE to 4, Material.DIAMOND_ORE to 1),
            listOf(EntityType.TURTLE, EntityType.DROWNED, EntityType.AXOLOTL, EntityType.FROG, EntityType.CAT),
            listOf(Loot(Material.SAND, 12, 24), Loot(Material.GRAVEL, 8, 16), Loot(Material.KELP, 3, 8), Loot(Material.FISHING_ROD, 1),
                Loot(Material.WATER_BUCKET, 1), Loot(Material.SEAGRASS, 2, 5), Loot(Material.COD, 4, 8), Loot(Material.SALMON, 3, 6),
                Loot(Material.NAUTILUS_SHELL, 1, 2), Loot(Material.OAK_BOAT, 1), Loot(Material.TURTLE_SCUTE, 1, 2), Loot(Material.SUGAR_CANE, 2, 5))),
        Phase("Jungle", 250, BossBar.Color.GREEN,
            listOf(Material.JUNGLE_LOG to 24, Material.MOSS_BLOCK to 12, Material.GRASS_BLOCK to 10, Material.MOSSY_COBBLESTONE to 10,
                Material.BAMBOO_BLOCK to 8, Material.MANGROVE_LOG to 8, Material.MUD to 6, Material.MELON to 6, Material.CHERRY_LOG to 5,
                Material.DARK_OAK_LOG to 5, Material.IRON_ORE to 5, Material.EMERALD_ORE to 1),
            listOf(EntityType.PARROT, EntityType.OCELOT, EntityType.PANDA, EntityType.CHICKEN, EntityType.SPIDER, EntityType.VILLAGER),
            listOf(Loot(Material.JUNGLE_SAPLING, 2, 4), Loot(Material.COCOA_BEANS, 2, 6), Loot(Material.BAMBOO, 3, 8),
                Loot(Material.MELON_SEEDS, 2, 4), Loot(Material.CHERRY_SAPLING, 1, 2), Loot(Material.DARK_OAK_SAPLING, 4),
                Loot(Material.MANGROVE_PROPAGULE, 1, 3), Loot(Material.VINE, 3, 8), Loot(Material.GLOW_BERRIES, 2, 6), Loot(Material.SADDLE, 1),
                Loot(Material.EMERALD, 2, 5))),
        Phase("Desert", 250, BossBar.Color.YELLOW,
            listOf(Material.SANDSTONE to 26, Material.RED_SANDSTONE to 12, Material.TERRACOTTA to 12, Material.ORANGE_TERRACOTTA to 6,
                Material.ACACIA_LOG to 14, Material.BONE_BLOCK to 4, Material.COARSE_DIRT to 6, Material.GOLD_ORE to 8, Material.COPPER_ORE to 6,
                Material.REDSTONE_ORE to 5, Material.DIAMOND_ORE to 1),
            listOf(EntityType.HUSK, EntityType.CAMEL, EntityType.RABBIT, EntityType.ARMADILLO, EntityType.HORSE, EntityType.VILLAGER),
            listOf(Loot(Material.SAND, 16, 32), Loot(Material.RED_SAND, 8, 16), Loot(Material.CACTUS, 2, 4), Loot(Material.ACACIA_SAPLING, 2, 3),
                Loot(Material.DEAD_BUSH, 1, 3), Loot(Material.GOLD_INGOT, 2, 6), Loot(Material.GUNPOWDER, 2, 6), Loot(Material.TNT, 1, 3),
                Loot(Material.EMERALD, 2, 5), Loot(Material.GOLDEN_APPLE, 1), Loot(Material.SADDLE, 1))),
        Phase("Nether", 300, BossBar.Color.RED,
            listOf(Material.NETHERRACK to 30, Material.SOUL_SOIL to 8, Material.NETHER_BRICKS to 8, Material.NETHER_QUARTZ_ORE to 10,
                Material.NETHER_GOLD_ORE to 8, Material.BASALT to 8, Material.BLACKSTONE to 8, Material.GLOWSTONE to 5, Material.MAGMA_BLOCK to 4,
                Material.CRIMSON_STEM to 6, Material.WARPED_STEM to 6, Material.CRIMSON_NYLIUM to 2, Material.WARPED_NYLIUM to 2,
                Material.ANCIENT_DEBRIS to 1),
            listOf(EntityType.ZOMBIFIED_PIGLIN, EntityType.BLAZE, EntityType.MAGMA_CUBE, EntityType.STRIDER, EntityType.PIGLIN),
            listOf(Loot(Material.NETHER_WART, 2, 5), Loot(Material.BLAZE_ROD, 1, 3), Loot(Material.LAVA_BUCKET, 1), Loot(Material.OBSIDIAN, 2, 5),
                Loot(Material.SOUL_SAND, 4, 8), Loot(Material.GOLD_INGOT, 3, 8), Loot(Material.QUARTZ, 4, 10), Loot(Material.CRIMSON_FUNGUS, 1, 3),
                Loot(Material.WARPED_FUNGUS, 1, 3), Loot(Material.GHAST_TEAR, 1), Loot(Material.FLINT_AND_STEEL, 1))),
        Phase("The Deep", 300, BossBar.Color.PURPLE,
            listOf(Material.DEEPSLATE to 30, Material.COBBLED_DEEPSLATE to 12, Material.TUFF to 10, Material.CALCITE to 4,
                Material.AMETHYST_BLOCK to 4, Material.DEEPSLATE_IRON_ORE to 8, Material.DEEPSLATE_GOLD_ORE to 6,
                Material.DEEPSLATE_REDSTONE_ORE to 6, Material.DEEPSLATE_LAPIS_ORE to 5, Material.DEEPSLATE_DIAMOND_ORE to 4,
                Material.DEEPSLATE_EMERALD_ORE to 2, Material.DEEPSLATE_COPPER_ORE to 4, Material.SCULK to 3, Material.OBSIDIAN to 2),
            listOf(EntityType.CAVE_SPIDER, EntityType.CREEPER, EntityType.ENDERMAN, EntityType.SLIME, EntityType.WITCH, EntityType.BAT),
            listOf(Loot(Material.DIAMOND, 1, 3), Loot(Material.AMETHYST_SHARD, 3, 8), Loot(Material.REDSTONE, 6, 16), Loot(Material.SLIME_BALL, 2, 6),
                Loot(Material.ENDER_PEARL, 1, 3), Loot(Material.GLOW_INK_SAC, 2, 4), Loot(Material.GOLDEN_APPLE, 1), Loot(Material.NAME_TAG, 1),
                Loot(Material.EXPERIENCE_BOTTLE, 4, 10), Loot(Material.DIAMOND_PICKAXE, 1))),
        Phase("The End", 300, BossBar.Color.PINK,
            listOf(Material.END_STONE to 40, Material.OBSIDIAN to 12, Material.PURPUR_BLOCK to 12, Material.END_STONE_BRICKS to 10,
                Material.CRYING_OBSIDIAN to 3, Material.DEEPSLATE_DIAMOND_ORE to 3, Material.AMETHYST_BLOCK to 3),
            listOf(EntityType.ENDERMAN, EntityType.ENDERMITE, EntityType.SHULKER),
            listOf(Loot(Material.ENDER_PEARL, 2, 6), Loot(Material.CHORUS_FRUIT, 3, 8), Loot(Material.CHORUS_FLOWER, 1, 2),
                Loot(Material.SHULKER_SHELL, 1, 2), Loot(Material.END_ROD, 2, 6), Loot(Material.DRAGON_BREATH, 1, 3), Loot(Material.DIAMOND, 2, 5),
                Loot(Material.ELYTRA, 1), Loot(Material.ENDER_EYE, 1, 3))))

    /** After the last phase: everything of every phase, for as long as you like. */
    private val everything = Phase("Everything", 0, BossBar.Color.WHITE, phases.flatMap { it.blocks }, phases.flatMap { it.mobs }.distinct(),
        phases.flatMap { it.loot })
    private val total = phases.sumOf { it.length }

    init {
        if (file.exists()) YamlConfiguration.loadConfiguration(file).let { y ->
            y.getConfigurationSection("blocks")?.getKeys(false)?.forEach { count[it] = y.getInt("blocks.$it") }
            y.getConfigurationSection("homes")?.getKeys(false)?.forEach { w ->
                y.getConfigurationSection("homes.$w")?.getKeys(false)?.forEach { id ->
                    runCatching { homes.getOrPut(w) { mutableMapOf() }[UUID.fromString(id)] = y.getInt("homes.$w.$id") } } }
        }
        Bukkit.getScheduler().runTask(plugin, Runnable { OneBlock.worlds.forEach { setUp(it) } })   // Multiverse has loaded its worlds by now
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { show() }, 20L, 20L)
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { save() }, 100L, 100L)
    }

    // --- The world ---------------------------------------------------------------------------------------

    @EventHandler
    fun onLoad(e: WorldLoadEvent) {
        val w = e.world
        if (!OneBlock.isOneBlock(w)) return
        w.setSpawnLocation(0, OneBlock.Y + 1, 0)
        // the rest a tick later: at startup Multiverse-Inventories is not ready when the worlds load
        Bukkit.getScheduler().runTask(plugin, Runnable { if (Bukkit.getWorld(w.uid) != null) setUp(w) })
    }

    private val ready = mutableSetOf<UUID>()

    private fun setUp(w: World) {
        if (!ready.add(w.uid)) return
        w.setSpawnLocation(0, OneBlock.Y + 1, 0)
        HavenWorlds.group(w)                                             // an inventory group of its own
        val each = OneBlock.spots(w).indices.joinToString { i -> "${n(w, i)} ${at(n(w, i)).first.name}" }
        plugin.logger.info("OneBlock: ${w.name}, ${OneBlock.spots(w).size} block(s): $each")
    }

    /** The first block of a world is counted under the name of the world, the others under name#1, name#2 ... */
    private fun key(w: World, i: Int) = if (i == 0) w.name else "${w.name}#$i"
    private fun n(w: World, i: Int) = count[key(w, i)] ?: 0

    /** The phase block number n belongs to, and how far into it that is. */
    private fun at(n: Int): Pair<Phase, Int> {
        var left = n
        for (p in phases) { if (left < p.length) return p to left; left -= p.length }
        return everything to left
    }

    // --- Whose block is which ----------------------------------------------------------------------------

    private fun homeOrNull(p: Player, w: World): Int? = homes[w.name]?.get(p.uniqueId)?.takeIf { it < OneBlock.spots(w).size }

    /** The block of a player: the one they got the first time, or now one of those with the fewest players. */
    private fun home(p: Player, w: World): Int {
        homeOrNull(p, w)?.let { return it }
        val blocks = OneBlock.spots(w).size
        val mine = homes.getOrPut(w.name) { mutableMapOf() }
        val taken = IntArray(blocks)
        mine.values.forEach { if (it < blocks) taken[it]++ }
        val i = (0 until blocks).filter { taken[it] == taken.min() }.random(rnd)
        mine[p.uniqueId] = i
        dirty = true
        return i
    }

    /** Coming into a world with several blocks: the first time, and whenever you arrive at the spawn, you go to your own. */
    @EventHandler
    fun onWorld(e: PlayerChangedWorldEvent) {
        val p = e.player
        val w = p.world
        val blocks = OneBlock.spots(w).size
        if (blocks < 2) return
        val first = homeOrNull(p, w) == null
        val i = home(p, w)
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (!p.isOnline || p.world != w) return@Runnable
            if (first || i != 0 && p.location.distanceSquared(OneBlock.top(w, 0)) < 9.0) {
                p.fallDistance = 0f
                p.teleport(OneBlock.top(w, i))
            }
            if (first) p.sendMessage(Component.text("This is your block, number ${i + 1} of $blocks. The others are ${OneBlock.APART} blocks apart. " +
                "/oneblock brings you back here.", NamedTextColor.GOLD))
        })
    }

    /** Without a bed you respawn on your own block. */
    @EventHandler(priority = EventPriority.HIGHEST)
    fun onRespawn(e: PlayerRespawnEvent) {
        val w = e.respawnLocation.world ?: return
        if (!OneBlock.isOneBlock(w) || e.isBedSpawn || e.isAnchorSpawn) return
        e.respawnLocation = OneBlock.top(w, home(e.player, w))
    }

    // --- The blocks --------------------------------------------------------------------------------------

    private fun tick() {
        for (w in OneBlock.worlds) {
            OneBlock.spots(w).forEachIndexed { i, (x, z) ->
                if (!w.isChunkLoaded(x shr 4, z shr 4)) return@forEachIndexed
                val b = w.getBlockAt(x, OneBlock.Y, z)
                if (b.type.isAir || b.isLiquid) next(w, i, b)            // broken, blown up, pushed away, melted: the next one
            }
            for (p in w.players) if (p.location.y < w.minHeight - 8) rescue(p)
        }
    }

    /**
     * Falling out of the world is the end of it: you die, what you carried is gone with you, and you are back on your
     * block with empty hands. (Only somebody in creative or spectator is simply put back.)
     */
    private fun rescue(p: Player) {
        if (p.isDead) return
        if (p.gameMode == GameMode.SURVIVAL || p.gameMode == GameMode.ADVENTURE) { p.health = 0.0; return }
        p.fallDistance = 0f
        p.velocity = Vector(0, 0, 0)
        p.teleport(OneBlock.top(p.world, home(p, p.world)))
        p.fallDistance = 0f
    }

    /** Nothing is left of somebody who fell out: no drops, no gravestone, no kept inventory, no levels. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onDeath(e: PlayerDeathEvent) {
        val p = e.player
        if (!OneBlock.isOneBlock(p.world) || p.location.y >= p.world.minHeight) return
        e.keepInventory = false
        e.drops.clear()
        e.keepLevel = false
        e.droppedExp = 0
        e.deathMessage(Component.text("${p.name} fell off the block"))
    }

    private fun next(w: World, i: Int, b: Block) {
        val n = n(w, i) + 1
        count[key(w, i)] = n
        dirty = true
        val (phase, into) = at(n)
        if (into == 0) announce(w, i, phase)
        when {
            n <= opening.size -> if (opening[n - 1] == Material.CHEST) chest(b, starter, starter.size) else b.type = opening[n - 1]
            rnd.nextInt(40) == 0 -> chest(b, phase.loot, rnd.nextInt(3, 6))
            else -> {
                b.type = pick(phase.blocks)
                if (rnd.nextInt(25) == 0) visitor(w, i, phase)
            }
        }
        lift(w, b)
        bar(w, i)
    }

    /**
     * Whoever stood on the old block has begun to fall by the time the new one is there, and somebody inside a block
     * falls straight through it (a chest is the worst: it is lower than a block). They are put on top of the new one.
     */
    private fun lift(w: World, b: Block) {
        for (p in w.players) {
            val l = p.location
            if (l.x < b.x - 0.3 || l.x > b.x + 1.3 || l.z < b.z - 0.3 || l.z > b.z + 1.3) continue
            if (l.y <= b.y - 1.0 || l.y >= b.y + 1.0) continue
            l.y = b.y + 1.0
            p.fallDistance = 0f
            p.velocity = Vector(0, 0, 0)
            p.teleport(l)
        }
    }

    private fun pick(blocks: List<Pair<Material, Int>>): Material {
        var r = rnd.nextInt(blocks.sumOf { it.second })
        for ((m, weight) in blocks) { r -= weight; if (r < 0) return m }
        return blocks.last().first
    }

    private fun chest(b: Block, loot: List<Loot>, picks: Int) {
        b.type = Material.CHEST
        val inv = (b.getState(false) as? Container)?.inventory ?: return
        for (l in loot.shuffled(rnd).take(picks)) {
            val amount = rnd.nextInt(l.min, l.max + 1)
            inv.addItem(ItemStack(l.item, amount.coerceAtMost(l.item.maxStackSize)))
        }
    }

    /** An animal or a monster on top of the block. No monsters in peaceful. */
    private fun visitor(w: World, i: Int, phase: Phase) {
        val type = phase.mobs.filter { w.difficulty != Difficulty.PEACEFUL || !Enemy::class.java.isAssignableFrom(it.entityClass ?: return@filter false) }
            .randomOrNull(rnd) ?: return
        val top = OneBlock.top(w, i)
        val e = runCatching { w.spawnEntity(top, type) }.getOrNull() ?: return
        val name = type.key.key.replace('_', ' ')
        for (p in w.players) if (p.location.distanceSquared(top) < 24.0 * 24.0)
            p.sendActionBar(Component.text("A $name turned up", if (e is Enemy) NamedTextColor.RED else NamedTextColor.GREEN))
    }

    /** What a block drops lands on top of it, not beside it and into the sky. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onDrops(e: BlockDropItemEvent) {
        val i = index(e.block)
        if (i < 0) return
        val stacks = e.items.map { it.itemStack }
        e.items.clear()
        stacks.forEach { drop(e.block.world, i, it) }
    }

    /** And so does what is in a chest (or a furnace somebody swapped in) when it is broken. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBreak(e: BlockBreakEvent) {
        val i = index(e.block)
        if (i < 0) return
        val inv = (e.block.getState(false) as? Container)?.inventory ?: return
        inv.contents.filterNotNull().filter { !it.type.isAir }.forEach { drop(e.block.world, i, it.clone()) }
        inv.clear()
    }

    /** Which of the blocks of its world this is, or -1. */
    private fun index(b: Block): Int =
        if (b.y != OneBlock.Y) -1 else OneBlock.spots(b.world).indexOfFirst { (x, z) -> x == b.x && z == b.z }

    private fun drop(w: World, i: Int, stack: ItemStack) {
        w.dropItem(OneBlock.top(w, i).add(0.0, 0.2, 0.0), stack) { it.velocity = Vector(0, 0, 0) }
    }

    // --- What you see ------------------------------------------------------------------------------------

    /** The players a block belongs to. In a world with one block that is everybody there. */
    private fun owners(w: World, i: Int) = w.players.filter { OneBlock.spots(w).size < 2 || homeOrNull(it, w) == i }

    private fun announce(w: World, i: Int, phase: Phase) {
        val title = Title.title(Component.text(phase.name, NamedTextColor.GOLD), Component.text("a new phase", NamedTextColor.GRAY))
        val mine = owners(w, i)
        for (p in mine) {
            p.showTitle(title)
            p.playSound(p.location, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1f)
        }
        if (OneBlock.spots(w).size > 1) for (p in w.players - mine.toSet())
            p.sendMessage(Component.text("Block ${i + 1} reached ${phase.name}", NamedTextColor.GRAY))
        plugin.logger.info("OneBlock: ${w.name} block ${i + 1} reached ${phase.name} (${n(w, i)} blocks)")
    }

    private fun bar(w: World, i: Int): BossBar {
        val n = n(w, i)
        val (phase, into) = at(n)
        val endless = phase === everything
        val which = if (OneBlock.spots(w).size > 1) "Block ${i + 1} · " else ""
        val text = Component.text(which + if (endless) "${phase.name} · $n blocks" else "${phase.name} · $into/${phase.length}", NamedTextColor.WHITE)
        val progress = if (endless) 1f else into.toFloat() / phase.length
        return bars.getOrPut(key(w, i)) { BossBar.bossBar(text, progress, phase.color, BossBar.Overlay.PROGRESS) }
            .name(text).progress(progress).color(phase.color)
    }

    /** Everybody in the world sees the bar of their own block, and it is gone when they leave. */
    private fun show() {
        val want = mutableMapOf<Player, BossBar>()
        for (w in OneBlock.worlds) for (p in w.players) want[p] = bar(w, homeOrNull(p, w) ?: 0)
        for (p in Bukkit.getOnlinePlayers()) for (bar in bars.values) if (want[p] === bar) p.showBossBar(bar) else p.hideBossBar(bar)
    }

    fun register(r: Commands) {
        r.register("oneblock", "OneBlock: how far the blocks have come, and back onto your own", BasicCommand { src, _ ->
            val p = src.executor as? Player
            val w = p?.world
            if (p == null || w == null || !OneBlock.isOneBlock(w)) {
                val names = OneBlock.worlds.joinToString { "${it.name} (${OneBlock.spots(it).size})" }.ifEmpty { "none yet" }
                src.sender.sendMessage(Component.text("OneBlock worlds: $names. Go there with /go <name>. A new world becomes one when its " +
                    "name has a number or one in it, and the number is how many blocks it gets: /new one, /new sky3", NamedTextColor.GOLD))
                return@BasicCommand
            }
            val mine = home(p, w)
            p.teleportAsync(OneBlock.top(w, mine)).thenRun { p.fallDistance = 0f }
            for (i in OneBlock.spots(w).indices) {
                val n = n(w, i)
                val (phase, into) = at(n)
                val left = if (phase === everything) "" else ", ${phase.length - into} to the next phase"
                val who = if (OneBlock.spots(w).size < 2) w.name else "Block ${i + 1}" + if (i == mine) " (yours)" else ""
                p.sendMessage(Component.text("$who: ${phase.name}, $n blocks so far$left", if (i == mine) NamedTextColor.GOLD else NamedTextColor.GRAY))
            }
        })
    }

    private fun save() {
        if (!dirty) return
        dirty = false
        val y = YamlConfiguration()
        count.forEach { (k, v) -> y.set("blocks.$k", v) }
        homes.forEach { (w, m) -> m.forEach { (id, i) -> y.set("homes.$w.$id", i) } }
        runCatching { y.save(file) }.onFailure { plugin.logger.warning("OneBlock: could not save $file: $it") }
    }
}
