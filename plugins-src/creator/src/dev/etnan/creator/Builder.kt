package dev.etnan.creator

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.Locale
import java.util.TreeMap
import java.util.TreeSet
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.regex.Matcher
import java.util.regex.Pattern
import org.bukkit.Bukkit
import org.bukkit.DyeColor
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Biome
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.type.Leaves
import org.bukkit.block.data.type.Wall
import org.bukkit.entity.Player
import org.bukkit.entity.Sheep
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.scheduler.BukkitTask

/** Buildings by hand: a house from the built-in plan, or anything else the AI draws. It clears the plot, gathers
 *  wood, stone and sand (further away if it has to), crafts what it needs and sets the blocks one by one. A building
 *  in progress is saved when the server stops and taken up again after the start. Also "undo build" and taking
 *  other things down. */
class Builder(@JvmField val core: Helper) {
    companion object {
        // --- Building ----------------------------------------------------------------------------------
        private val BUILD_WORDS = Pattern.compile("(?:build|bygg)(?: \\S+){0,6}? (house|cottage|hut|cabin|hus|hytte)\\b(.*)")
        private val XYZ = Pattern.compile("(-?\\d+)[ ,]+(-?\\d+)[ ,]+(-?\\d+)(?:\\s+(\\w+))?")
        private val FACES = listOf("south", "west", "north", "east")
        private val DOWN_WORDS = Pattern.compile("(?:undo|remove|take down|tear down|pull down|demolish|angre|fjern|riv|ta ned)(?: the| my| your| last| det| siste| mitt| ditt| this| that)* ?(?:build|building|house|bygg|bygget|bygningen|huset|hus)\\b(.*)")
        private val WOODS = arrayOf("OAK", "SPRUCE", "BIRCH", "JUNGLE", "ACACIA", "DARK_OAK", "MANGROVE", "CHERRY", "PALE_OAK", "POPLAR")
        private val WOOD_KINDS = arrayOf("DARK_OAK", "PALE_OAK", "POPLAR", "OAK", "SPRUCE", "BIRCH", "JUNGLE", "ACACIA", "MANGROVE", "CHERRY", "BAMBOO", "CRIMSON", "WARPED")
        private val WOOD_PARTS = setOf("LOG", "PLANKS", "STAIRS", "SLAB", "DOOR")
        private val PLAIN_HOUSE = Pattern.compile("(?:build|bygg|a|an|the|me|us|et|en|ei|small|little|liten|lite|house|cottage|hut|cabin|hus|hytte|here|her|for|yourself|myself|deg|selv|meg|oss|please|-?\\d+|[a-z_]*world[a-z_]*|[\\s,.!])*")
        private val ANY_BUILD = Pattern.compile("(?:build|bygg|construct|make|lag)\\s+(?:me |us |meg |oss )?(.{3,300})")
        private val BUILD_ON = Pattern.compile("(?:(?:continue|keep|go on|carry on|resume|finish)(?: on| with)?(?: the)? build(?:ing)?|keep building|build on|finish (?:the |my )?(?:house|building)|bygg videre|fortsett (?:å bygge|byggingen|bygget)|bygg ferdig)(?: .*)?")
        private val NO_BUILD = setOf("WATER", "LAVA", "FIRE", "SOUL_FIRE", "TNT", "BEDROCK", "BARRIER", "SPAWNER", "TRIAL_SPAWNER", "JIGSAW", "LIGHT", "END_PORTAL_FRAME")
        private val TREE_BIOMES = arrayOf("forest", "birch_forest", "dark_forest", "flower_forest", "old_growth_birch_forest", "taiga", "old_growth_pine_taiga", "old_growth_spruce_taiga",
            "dappled_forest", "snowy_taiga", "jungle", "sparse_jungle", "savanna", "cherry_grove", "windswept_forest", "grove", "swamp", "mangrove_swamp", "pale_garden", "wooded_badlands")
        private val SAND_BIOMES = arrayOf("desert", "beach")
        private val FACING = Pattern.compile("facing=([a-z]+)")
        private val WS = Pattern.compile("\\s+")
        private val COMMA = Pattern.compile(",")
        private val EQUALS = Pattern.compile("=")
        private val SIDES = arrayOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
        private val ROT = arrayOf(intArrayOf(1, 0, 0, 1), intArrayOf(0, -1, 1, 0), intArrayOf(-1, 0, 0, -1), intArrayOf(0, 1, -1, 0))      // dx = a*u + b*v, dz = c*u + d*v

        private const val BUSY = "I am already at work on a building. Say stop building first."

        /** The whole text matches the pattern, as String.matches in Java. */
        private fun String.like(re: String): Boolean = Pattern.matches(re, this)

        private fun only(m: Material?): Predicate<Material> = Predicate { it == m }
        private val WOOL: Predicate<Material> = Predicate { Tag.WOOL.isTagged(it) }

        /** The part of a plan word before its properties, and the properties ("[facing=north]" or nothing). */
        private fun baseOf(what: String): String = if (what.contains("[")) what.substring(0, what.indexOf('[')) else what

        @JvmStatic
        fun builtBlock(m: Material): Boolean = (!Helper.natural(m) || Tag.LOGS.isTagged(m)) && !m.name.endsWith("_ORE") && m != Material.BEDROCK

        @JvmStatic
        fun turn(props: String, turns: Int): String {                    // the drawing has its front to the south
            if (props.isEmpty()) return props
            val out = StringBuilder("[")
            for (kv in COMMA.split(props.substring(1, props.length - 1))) {
                val a = EQUALS.split(kv.trim())
                if (a.size != 2 || !a[0].like("[a-z_]+") || !a[1].like("[a-z0-9_]+")) continue
                val i = FACES.indexOf(a[1])
                if (a[0] == "facing" && i >= 0) a[1] = FACES[(i + turns) % 4]
                else if (a[0] == "axis" && turns % 2 == 1) a[1] = if (a[1] == "x") "z" else if (a[1] == "z") "x" else a[1]
                else if (FACES.contains(a[0])) continue                     // fence and pane arms: worked out when it stands
                if (out.length > 1) out.append(',')
                out.append(a[0]).append('=').append(a[1])
            }
            return if (out.length == 1) "" else out.append(']').toString()
        }

        /** The thing in the hand for a block: a torch for a wall torch, a sign for a wall sign. */
        @JvmStatic
        fun asItem(m: Material): Material {
            if (m.isItem) return m
            return try { val i = m.createBlockData().placementMaterial; if (i.isAir) m else i } catch (e: RuntimeException) { m }
        }

        /** Fences, panes, bars and walls reach out to what stands next to them (they are set without the game's own tidying). */
        @JvmStatic
        fun connect(b: Block) {
            val d = b.blockData
            val type = b.type
            val pane = type.name.endsWith("_PANE")
            if (d is Wall) {
                for (f in SIDES) { val n = b.getRelative(f).type; d.setHeight(f, if (n.isOccluding || Tag.WALLS.isTagged(n)) Wall.Height.LOW else Wall.Height.NONE) }
                b.setBlockData(d, false)
            } else if (d is MultipleFacing && (Tag.FENCES.isTagged(type) || pane || type == Material.IRON_BARS)) {
                for (f in SIDES) if (d.allowedFaces.contains(f)) {
                    val n = b.getRelative(f).type
                    d.setFace(f, n.isOccluding || n == type || Tag.FENCES.isTagged(type) && (Tag.FENCES.isTagged(n) || Tag.FENCE_GATES.isTagged(n)) || n.name.endsWith("_PANE") && pane || n.name.endsWith("GLASS") && pane)
                }
                b.setBlockData(d, false)
            }
        }

        @JvmStatic fun xyz(b: Block): String = "${b.x} ${b.y} ${b.z}"

        @JvmStatic fun xyzs(bs: Collection<Block>): List<String> = bs.map { xyz(it) }

        @JvmStatic
        fun blocks(w: World, from: List<String>, to: MutableCollection<Block>) {
            for (k in from) {
                val a = k.split(" ")
                try { to.add(w.getBlockAt(a[0].toInt(), a[1].toInt(), a[2].toInt())) } catch (ignored: RuntimeException) { }
            }
        }

        /** The most logs there are of one kind of wood that stairs can be made of. */
        @JvmStatic
        fun most(trees: Map<String, List<Block>>): Int {
            var n = 0
            for ((wood, logs) in trees) if (Helper.mat(wood + "_STAIRS") != null) n = Math.max(n, logs.size)
            return n
        }

        /** Adds the blocks that are not in the list already, after those that are. */
        private fun addNew(into: MutableList<Block>, more: Collection<Block>) {
            val known = HashSet(into)
            for (b in more) if (known.add(b)) into.add(b)
        }

        private fun count(invs: List<Inventory>, m: Material?): Int = Helper.count(invs, only(m))
    }

    /** One block of a building: where it goes, and what ("PLANKS", "STAIRS[facing=north]", "cobblestone"). */
    class Part(@JvmField val block: Block, @JvmField val what: String)

    /** A building job: a house going up (clear the plot, gather, place) or something coming down. One thing every 0.4 s. */
    class Site(@JvmField val id: UUID, @JvmField val w: World) {
        var x = 0
        var y = 0
        var z = 0
        var fx = 0
        var fz = 0
        @JvmField var where = ""
        var wood: String? = null
        @JvmField var down = false
        val clear = java.util.ArrayDeque<Block>()
        val trees = java.util.ArrayDeque<Block>()
        val stone = java.util.ArrayDeque<Block>()
        val sand = java.util.ArrayDeque<Block>()
        val place = ArrayList<Part>()
        var at = 0
        var wait = 0
        var far = 0
        var phase = 0
        var needLogs = 0
        var needCobble = 0
        var needSand = 0
        var sheep = 0
        var broke = 0
        var put = 0
        var door = false
        @JvmField var paused = false
        var bed: String? = null
        val held = ArrayList<LongArray>()
        val placed = ArrayList<String>()
        val lacked = TreeSet<String>()
        val had = HashSet<String>()                                     // set in an earlier round of the same drawing
        var from: MutableList<Inventory>? = null
        var fromAt = 0L
        var stance: Helper.Stance? = null
        var anchor: Location? = null
        var task: BukkitTask? = null
        var out = 5                                                     // how far in front of the middle it stands
        @JvmField var name = "little house"                             // what is built
        var plan = false                                                // from a drawing
        val keep = HashSet<Material>()                                  // what a drawing needs: kept when the plot is cleared
        val pile: Inventory = Bukkit.createInventory(null, 54)          // the materials for this job, kept apart from the bag (which may be full)

        /** Where the figure stands and the leftovers are dropped: in front of the building. */
        fun front(): Location = Location(w, x + 0.5 + fx * out, y.toDouble(), z + 0.5 + fz * out)

        fun centre(): Location = Location(w, x.toDouble(), y.toDouble(), z.toDouble())

        /** This job's own kind of wood: "LOG", "PLANKS", "STAIRS" … */
        fun wood(part: String): Material? = Helper.mat(wood + "_" + part)
    }

    /** How a thing is made: what goes in, how many come out, and the wait (a furnace takes its time). */
    private class Made(val from: List<Pair<Material?, Int>>, val out: Int = 1, val wait: Int = 0)

    /** Waiting for a drawing: where it is to stand, which way, and since when. */
    private class Design(val w: World, val x: Int, val y: Int, val z: Int, val facing: String, val at: Long)

    @JvmField val sites = HashMap<UUID, Site>()

    private val razing = HashMap<UUID, Pair<MutableList<Block>, Long>>()   // asked to take something down: the blocks, and when
    private val designs = HashMap<UUID, Design>()
    private val buildingOn = HashSet<UUID>()
    private val seeking = HashSet<UUID>()
    private val farWood = HashMap<UUID, Map<String, List<Block>>>()
    private val farSand = HashMap<UUID, List<Block>>()

    fun note(s: Site, text: String) {
        val p = Bukkit.getPlayer(s.id)
        if (p != null) core.say(p, text) else core.awayLog(s.id, text)
    }

    fun stock(s: Site): MutableList<Inventory> {
        val now = System.currentTimeMillis()
        s.from?.let { if (now - s.fromAt <= 10_000) return it }
        val from = ArrayList<Inventory>(listOf(s.pile, core.bag(s.id)))
        from.addAll(Helper.stores(s.centre(), 12))
        s.from = from
        s.fromAt = now
        return from
    }

    fun stow(s: Site, it: ItemStack?) {
        if (it == null || Helper.empty(it)) return
        var rest: Map<Int, ItemStack> = s.pile.addItem(it.clone())
        if (rest.isNotEmpty()) { rest = core.bag(s.id).addItem(rest.values.iterator().next()); core.dirty.add(s.id) }
        for (r in rest.values) s.w.dropItemNaturally(s.front(), r)
    }

    private fun take(s: Site, m: Material?, n: Int) = Helper.take(stock(s), only(m), n)

    fun ensure(s: Site, m: Material?, n: Int, depth: Int): Boolean {
        if (m == null) return false
        while (count(stock(s), m) < n) if (depth > 6 || !make(s, m, depth + 1)) return false
        return true
    }

    private fun recipe(s: Site, m: Material): Made? {
        val log = s.wood("LOG")
        val planks = s.wood("PLANKS")
        val n = m.name
        val smelt = if (s.plan) 2 else 25
        return when {
            m == planks -> Made(listOf(log to 1), 4)
            m == s.wood("STAIRS") -> Made(listOf(planks to 6), 4)
            m == s.wood("SLAB") -> Made(listOf(planks to 3), 6)
            m == s.wood("DOOR") -> Made(listOf(planks to 6), 3)
            m == s.wood("FENCE") -> Made(listOf(planks to 4, Material.STICK to 2), 3)
            m == s.wood("FENCE_GATE") -> Made(listOf(Material.STICK to 4, planks to 2))
            m == s.wood("TRAPDOOR") -> Made(listOf(planks to 6), 2)
            m == s.wood("PRESSURE_PLATE") -> Made(listOf(planks to 2))
            m == s.wood("BUTTON") -> Made(listOf(planks to 1))
            m == Material.CHEST -> Made(listOf(planks to 8))
            m == Material.BARREL -> Made(listOf(planks to 7))
            m == Material.CRAFTING_TABLE -> Made(listOf(planks to 4))
            m == Material.LADDER -> Made(listOf(Material.STICK to 7), 3)
            m == Material.FURNACE -> Made(listOf(Material.COBBLESTONE to 8))
            m == Material.STICK -> Made(listOf(planks to 2), 4)
            m == Material.CHARCOAL -> Made(listOf(log to 1), 1, smelt)
            m == Material.CAMPFIRE -> Made(listOf(Material.STICK to 3, Material.CHARCOAL to 1, log to 3))
            m == Material.WALL_TORCH -> Made(listOf(Material.TORCH to 1))
            m == Material.TORCH -> Made(listOf(Material.STICK to 1, Material.CHARCOAL to 1), 4)
            m == Material.IRON_NUGGET -> Made(listOf(Material.IRON_INGOT to 1), 9)
            m == Material.LANTERN -> Made(listOf(Material.IRON_NUGGET to 8, Material.TORCH to 1))
            m == Material.GLASS -> Made(listOf(Material.SAND to 1), 1, smelt)
            m == Material.GLASS_PANE -> Made(listOf(Material.GLASS to 6), 16)
            m == Material.STONE -> Made(listOf(Material.COBBLESTONE to 1), 1, smelt)
            m == Material.SMOOTH_STONE -> Made(listOf(Material.STONE to 1), 1, smelt)
            m == Material.STONE_BRICKS -> Made(listOf(Material.STONE to 4), 4)
            m == Material.SANDSTONE -> Made(listOf(Material.SAND to 4))
            n.endsWith("_STAIRS") || n.endsWith("_SLAB") || n.endsWith("_WALL") -> {                // of stone: from the block of the same name
                val stem = n.substring(0, n.lastIndexOf('_'))
                val from = Helper.mat(stem)?.takeIf { it.isBlock } ?: Helper.mat(stem + "S")
                if (from == null || !from.isBlock || from == m || Tag.PLANKS.isTagged(from)) null
                else Made(listOf(from to (if (n.endsWith("_SLAB")) 3 else 6)), if (n.endsWith("_STAIRS")) 4 else 6)
            }
            else -> null
        }
    }

    /** Makes one batch of something from what is in the bag and the chests by the plot, the way a crafting table or a furnace would. */
    fun make(s: Site, m: Material, depth: Int): Boolean {
        val r = recipe(s, m) ?: return false
        for ((k, n) in r.from) if (!ensure(s, k, n, depth)) return false
        for ((k, n) in r.from) take(s, k, n)
        stow(s, ItemStack(m, r.out))
        s.wait += r.wait                                                // a furnace takes its time
        return true
    }

    /** The world that is meant: the one named, or else the player's, the one home is in, or the first. */
    private fun worldFor(name: String?, p: Player?, id: UUID): World =
        (if (name == null) null else Bukkit.getWorld(name)) ?: p?.world ?: core.home(id)?.world ?: Bukkit.getWorlds()[0]

    private fun drawing(id: UUID, built: Boolean): File =
        File(File(core.plugin.dataFolder, "blueprints"), Bukkit.getOfflinePlayer(id).name + (if (built) ".built.json" else ".json"))

    /** Reads a drawing and orders it built; tells how it went. */
    private fun build(id: UUID, f: File, w: World, x: Int, y: Int, z: Int, facing: String, tell: Consumer<String>) {
        try {
            Files.newBufferedReader(f.toPath()).use { tell.accept(blueprint(id, JsonParser.parseReader(it).asJsonObject, w, x, y, z, facing)) }
        } catch (e: IOException) {
            core.plugin.logger.warning("Blueprint $f: $e")
            tell.accept("I could not read my own drawing. Ask me again?")
        } catch (e: RuntimeException) {
            core.plugin.logger.warning("Blueprint $f: $e")
            tell.accept("I could not read my own drawing. Ask me again?")
        }
    }

    /** "build a stone tower with a spiral stair here": asks for a drawing. False: not a wish for a building. */
    fun designOrder(id: UUID, p: Player?, t: String, tell: Consumer<String>): Boolean {
        val m = ANY_BUILD.matcher(t)
        if (!m.matches() || m.group(1).like("(?:a |an |the |en |ei |et )?(?:bridge|stairs|bro|trapp|super ?tool.*)")) return false
        val thing = Helper.ARTICLE.matcher(m.group(1).trim().replace(Regex("\\s+(?:here|for me|please|her|til meg|takk)$"), "")).replaceFirst("").trim()
        val key = thing.uppercase(Locale.ROOT).replace(Regex("[\\s-]+"), "_")
        val one = if (key.isEmpty()) null else Material.matchMaterial(key)
        if (key == "BED" || key == "SENG" || one != null && one.isItem && Bukkit.getRecipesFor(ItemStack(one)).isNotEmpty()) {      // one thing, not a building: it is crafted and handed over
            core.chores.craft(id, p, p?.location, thing, false, tell)
            return true
        }
        if (sites.containsKey(id)) { tell.accept(BUSY); return true }
        var wish = m.group(1)
        val who = Bukkit.getOfflinePlayer(id).name
        val c = XYZ.matcher(wish)
        val there = c.find()
        val now = System.currentTimeMillis()
        if (there) {                                                    // "... 100 64 100 [world]": there, the front to the south
            designs[id] = Design(worldFor(c.group(4), p, id), c.group(1).toInt(), c.group(2).toInt(), c.group(3).toInt(), "north", now)
            wish = (wish.substring(0, c.start()) + wish.substring(c.end())).replace(Regex("\\b(?:at|ved|på)\\s*$"), "").trim()
        } else if (p != null) {
            val l = p.location
            designs[id] = Design(l.world, l.blockX, l.blockY, l.blockZ, p.facing.name.lowercase(Locale.ROOT), now)
        } else { tell.accept("Where? Say build <what> <x> <y> <z> [world] (y is the level you walk on)."); return true }
        if (who == null || wish.length < 3) { designs.remove(id); return false }
        core.plugin.logger.info("HELPER_BUILD $who|${core.name(id).replace('|', ' ')}|${wish.replace('|', ' ').replace(Regex("\\s+"), " ")}")
        tell.accept("Let me draw it first. Give me a minute or two, then I start" + if (there) " there." else " in front of where you stand now.")
        return true
    }

    /** The drawing has come (plugins/Creator/blueprints/<player>.json): build it. */
    fun buildPlan(id: UUID, tell: Consumer<String>) {
        val d = designs.remove(id)
        if (d == null || System.currentTimeMillis() - d.at > 20 * 60_000L) { tell.accept("I have no drawing waiting. Tell me what to build."); return }
        val f = drawing(id, false)
        core.conf.set(core.path(id, "plan"), "${d.w.name} ${d.x} ${d.y} ${d.z} ${d.facing}")      // for "continue building"
        core.save()
        try { Files.copy(f.toPath(), drawing(id, true).toPath(), StandardCopyOption.REPLACE_EXISTING) } catch (ignored: IOException) { }   // a later drawing does not take this one away
        build(id, f, d.w, d.x, d.y, d.z, d.facing, tell)
    }

    /** "continue building": the last drawing again on the same spot; what already stands is kept and the rest is set. */
    fun buildOn(id: UUID, at: String, tell: Consumer<String>) {
        var a = WS.split((if (at.isBlank()) core.conf.getString(core.path(id, "plan"), "") ?: "" else at).trim())
        val built = core.conf.getString(core.path(id, "built.world"))
        if (a.size == 4 && built != null) a = arrayOf(built, a[0], a[1], a[2], a[3])
        val w = if (a.size == 5) Bukkit.getWorld(a[0]) else null
        var f = drawing(id, true)
        if (!f.isFile) f = drawing(id, false)                              // a build from before the copies were kept
        if (w == null || !f.isFile || !FACES.contains(a[4])) { tell.accept("I have no half-built drawing to go on with. Tell me what to build."); return }
        buildingOn.add(id)
        try {
            val x = a[1].toInt()
            val y = a[2].toInt()
            val z = a[3].toInt()
            build(id, f, w, x, y, z, a[4], tell)
        } catch (e: NumberFormatException) {
            core.plugin.logger.warning("Blueprint $f: $e")
            tell.accept("I could not read my own drawing. Ask me again?")
        } finally { buildingOn.remove(id) }
    }

    /** The thing that is set for a word of a plan: LOG, PLANKS, WOOD:FENCE (of the wood of this job), or a block's own name. */
    fun planItem(s: Site, base: String): Material? = when (base) {
        "LOG", "PLANKS", "STAIRS", "SLAB", "DOOR" -> s.wood(base)
        "BED" -> null
        else -> if (base.startsWith("WOOD:")) s.wood(base.substring(5)) else Helper.mat(base)
    }

    /** How much wood (0), stone (1) and sand (2) it takes to make n of this from nothing. False: it cannot be made. */
    fun raw(s: Site, m: Material?, n: Double, acc: DoubleArray, depth: Int): Boolean {
        if (m == null || depth > 8) return false
        if (m == s.wood("LOG")) { acc[0] += n; return true }
        if (m == Material.COBBLESTONE) { acc[1] += n; return true }
        if (m == Material.SAND) { acc[2] += n; return true }
        val r = recipe(s, m) ?: return false
        val sub = DoubleArray(3)
        for ((k, each) in r.from) if (!raw(s, k, n / r.out * each, sub, depth + 1)) return false
        for (i in 0 until 3) acc[i] += sub[i]
        return true
    }

    /** The kind of wood there is most of: in the bag and the chests, and standing as trees. Null and -1 when there is none to be had. */
    private fun bestWood(all: List<Inventory>, trees: Map<String, List<Block>>): Pair<String?, Int> {
        var best: String? = null
        var bestLogs = -1
        for (wd in WOODS) {
            val lg = Helper.mat(wd + "_LOG")
            val pl = Helper.mat(wd + "_PLANKS")
            if (lg == null || pl == null || Helper.mat(wd + "_STAIRS") == null) continue
            val have = count(all, lg) + count(all, pl) / 4 + (trees[wd]?.size ?: 0)
            if (have > bestLogs) { bestLogs = have; best = wd }
        }
        return best to bestLogs
    }

    /** From the chests at home to the pile: as many as there are, up to n. */
    private fun bring(s: Site, home: List<Inventory>, k: Material?, n: Int): Int {
        val there = Math.min(n, count(home, k))
        if (there > 0 && k != null) { Helper.take(home, only(k), there); stow(s, ItemStack(k, there)) }
        return Math.max(there, 0)
    }

    /** Three pieces of wool for the bed, from the chests at home. */
    private fun bringWool(s: Site, home: List<Inventory>) {
        for (inv in home) for (it in inv.contents) if (it != null && !Helper.empty(it) && Tag.WOOL.isTagged(it.type) && it.amount >= 3 && Helper.count(stock(s), WOOL) < 3) {
            it.amount -= 3
            stow(s, ItemStack(it.type, 3))
        }
    }

    /** The trees and the sand around the plot, with what was found further away after the near ones. */
    private fun around(id: UUID, w: World, x: Int, y: Int, z: Int, far: Map<String, List<Block>>?): Pair<HashMap<String, MutableList<Block>>, MutableList<Block>> {
        val trees = HashMap<String, MutableList<Block>>()
        val sands = ArrayList<Block>()
        survey(w, x, y, z, trees, sands)
        farSand[id]?.let { addNew(sands, it) }
        if (far != null) for ((wood, logs) in far) addNew(trees.computeIfAbsent(wood) { ArrayList() }, logs)
        return trees to sands
    }

    /** The stone right under the plot: a little quarry, as deep as it takes. */
    private fun quarry(s: Site, first: Int, last: Int, want: Int, half: Int, lowest: Int) {
        var dy = first
        while (dy <= last && s.stone.size < want && s.y - dy > lowest) {
            for (u in -half..half) for (v in -half..half) {
                val b = s.w.getBlockAt(s.x + u, s.y - dy, s.z + v)
                if (b.type == Material.STONE || b.type == Material.COBBLESTONE) s.stone.add(b)
            }
            dy++
        }
    }

    fun blueprint(id: UUID, j: JsonObject, w: World, px: Int, py: Int, pz: Int, facing: String): String {
        if (sites.containsKey(id)) return BUSY
        var title = if (j.has("name")) j.get("name").asString.replace(Regex("[^\\p{L}\\p{N} '-]"), "").trim() else ""
        if (title.isEmpty()) title = "building"
        if (title.length > 40) title = title.substring(0, 40)
        val legend = HashMap<Char, String>()
        for (e in j.getAsJsonArray("legend")) {
            val k = e.asJsonObject.get("key").asString
            val b = e.asJsonObject.get("block").asString.trim().lowercase(Locale.ROOT).replace("minecraft:", "")
            if (k.length == 1 && b.isNotEmpty()) legend[k[0]] = b
        }
        val layers = TreeMap<Int, List<String>>()
        var cols = 0
        var rows = 0
        for (e in j.getAsJsonArray("layers")) {
            val rs = e.asJsonObject.getAsJsonArray("rows").map { it.asString }
            cols = Math.max(cols, rs.maxOfOrNull { it.length } ?: 0)
            rows = Math.max(rows, rs.size)
            layers[e.asJsonObject.get("y").asInt] = rs
        }
        if (layers.isEmpty() || cols == 0) return "My drawing came out empty. Ask me again, maybe with a few more words about what you want."
        val ymin = layers.firstKey()
        val ymax = layers.lastKey()
        if (cols > 25 || rows > 25 || ymin < -10 || ymax > 30) return "What I drew is too big for me to build by hand ($cols x $rows, from $ymin to $ymax). Ask for something smaller: at most 25 x 25 and 30 high."
        if (py + ymin < w.minHeight + 6 || py + ymax > w.maxHeight - 4) return "That is too high or too low to build."
        val cu = cols / 2
        val cv = rows / 2
        val fi = Math.max(0, FACES.indexOf(facing))
        val turns = (fi + 2) % 4
        val gap = rows - 1 - cv + 3
        val x = px + (if (facing == "east") gap else if (facing == "west") -gap else 0)
        val y = py
        val z = pz + (if (facing == "south") gap else if (facing == "north") -gap else 0)
        val r = ROT[turns]
        fun cell(u: Int, h: Int, v: Int): Block = w.getBlockAt(x + r[0] * u + r[1] * v, y + h, z + r[2] * u + r[3] * v)
        val s = Site(id, w)
        s.x = x; s.y = y; s.z = z; s.fx = r[1]; s.fz = r[3]; s.out = gap + 1; s.name = title.lowercase(Locale.ROOT); s.plan = true; s.wood = "OAK"
        s.where = "${w.name} $x $y $z"
        // the drawing, cell by cell
        val plan = LinkedHashMap<String, String>()                         // "u y v" -> what
        val unknown = TreeSet<String>()
        val beds = HashSet<String>()
        for ((ly, lines) in layers) for (row in lines.indices) {
            val line = lines[row]
            for (col in line.indices) {
                val spec = legend[line[col]]
                if (spec == null || spec == "air" || spec == "cave_air") continue
                val base = baseOf(spec)
                var props = if (spec.contains("[") && spec.endsWith("]")) spec.substring(spec.indexOf('[')) else ""
                val m = Helper.mat(base)
                val up = m?.name ?: ""
                if (m == null || !m.isBlock || m.isAir || NO_BUILD.contains(up) || up.contains("COMMAND") || up.contains("STRUCTURE") || up.contains("PORTAL") || up.contains("INFESTED")) { unknown.add(base.replace('_', ' ')); continue }
                val key = "${col - cu} $ly ${row - cv}"
                var word = base
                props = turn(props, turns)
                if (up.endsWith("_BED")) { beds.add(key); continue }
                val bare = if (up.startsWith("STRIPPED_")) up.substring(9) else up
                for (wd in WOOD_KINDS) if (bare.startsWith(wd + "_")) {
                    var part = bare.substring(wd.length + 1)
                    if (part == "STEM" || part == "HYPHAE" || part == "BLOCK" || part == "WOOD") part = "LOG"
                    if (part == "LEAVES" || part == "SAPLING" || part == "PROPAGULE" || part == "ROOTS" || part == "MOSAIC") break
                    if (part == "DOOR") {
                        val low = plan["${col - cu} ${ly - 1} ${row - cv}"] ?: ""
                        var face = "north"
                        val fm = FACING.matcher(spec)
                        if (fm.find() && FACES.contains(fm.group(1))) face = fm.group(1)
                        props = if (low.startsWith("DOOR[half=lower")) low.substring(low.indexOf('[')).replace("half=lower", "half=upper")
                            else "[half=lower,facing=" + FACES[(FACES.indexOf(face) + turns) % 4] + "]"
                    }
                    word = if (WOOD_PARTS.contains(part)) part else "WOOD:$part"
                    break
                }
                plan[key] = word + props
            }
        }
        for (head in ArrayList(beds)) {                                     // a bed is two blocks: the other half next to it
            if (!beds.contains(head)) continue
            val a = head.split(" ")
            val u = a[0].toInt()
            val hy = a[1].toInt()
            val v = a[2].toInt()
            val side = arrayOf(intArrayOf(0, 1), intArrayOf(-1, 0), intArrayOf(0, -1), intArrayOf(1, 0))               // south, west, north, east
            fun next(k: Int): String = "${u + side[k][0]} $hy ${v + side[k][1]}"
            var pick = (0 until 4).firstOrNull { beds.contains(next(it)) } ?: -1
            if (pick < 0) pick = (0 until 4).firstOrNull { !plan.containsKey(next(it)) && Math.abs(u + side[it][0]) <= cu && Math.abs(v + side[it][1]) <= cv } ?: -1
            beds.remove(head)
            if (pick < 0) continue
            val foot = next(pick)
            val face = FACES[((pick + 2) % 4 + turns) % 4]                  // it faces from the foot to the head
            beds.remove(foot)
            plan[head] = "BED[part=head,facing=$face]"
            plan[foot] = "BED[part=foot,facing=$face]"
        }
        if (plan.isEmpty()) return "Nothing in my drawing is something I can build" + (if (unknown.isEmpty()) "." else " (${unknown.joinToString(", ")}).") + " Ask me again?"
        if (plan.size > 4000) return "What I drew takes ${plan.size} blocks. That is too much to build by hand; ask for something smaller."
        // the plot: everything from the top down, and the hole for what goes under the ground
        val on = buildingOn.contains(id)
        if (on && w.name == core.conf.getString(core.path(id, "built.world"))) { s.had.addAll(core.conf.getStringList(core.path(id, "built.blocks"))); s.placed.addAll(s.had) }
        for (h in ymax + 1 downTo ymin) for (u in -cu - 1..cols - cu) for (v in -cv - 1..rows - cv) {
            val rim = u < -cu || u > cols - 1 - cu || v < -cv || v > rows - 1 - cv
            if (h < 0 && rim) continue
            val b = cell(u, h, v)
            if (s.had.contains(xyz(b))) continue                             // what it set itself last time stays
            val wild = Helper.natural(b.type)
            if (on && !wild) { s.had.add(xyz(b)); continue }                 // what its owner has set in the meantime stays too, and is not hers to take down
            if (!wild && h <= 0) { s.had.add(xyz(b)); continue }             // a foundation at your feet or lower: it stays, she builds on it
            if (!wild) return "I cannot build there: there is ${Helper.word(b.type)} at ${xyz(b)}, above where you stand. I build on untouched ground or on a foundation at your feet or lower. Pick another spot."
            if (!b.type.isAir) s.clear.add(b)
        }
        for (k in plan.keys.sortedWith(compareBy<String>({ it.split(" ")[1].toInt() }, { val what = plan[it]!!; if (what.contains("part=foot") || what.contains("half=upper")) 1 else 0 }))) {
            val a = k.split(" ")
            s.place.add(Part(cell(a[0].toInt(), a[1].toInt(), a[2].toInt()), plan[k]!!))
        }
        // what there is around: trees and sand within 40 blocks, the chests at home
        val (trees, sands) = around(id, w, x, y, z, farWood[id])
        val hm = core.homeIn(id, w)
        val homeChests: List<Inventory> = if (hm == null) ArrayList() else Helper.stores(hm, Helper.HOME)
        val (found, bestLogs) = bestWood(stock(s) + homeChests, trees)
        val best = found ?: "OAK"
        s.wood = best
        val lg = s.wood("LOG")
        val pl = s.wood("PLANKS")
        val hasBed = plan.values.any { it.startsWith("BED") }
        val want = LinkedHashMap<Material, Int>()
        for (what in plan.values) {
            val base = baseOf(what)
            if (what.contains("half=upper") || what.contains("part=foot")) continue
            val m = if (base == "BED") pl else planItem(s, base)?.let { asItem(it) }
            if (m == null) { unknown.add(base.lowercase(Locale.ROOT).replace("wood:", "").replace('_', ' ')); continue }
            want.merge(m, if (base == "BED") 3 else 1) { a, b -> a + b }
        }
        val acc = DoubleArray(3)
        val cannot = TreeSet<String>()
        fun woodNow(): Int = count(stock(s), lg) + count(stock(s), pl) / 4
        fun sandNow(): Int = count(stock(s), Material.GLASS) + count(stock(s), Material.SAND)
        val before0 = woodNow()
        val before1 = count(stock(s), Material.COBBLESTONE)
        val before2 = sandNow()
        for ((k, n) in want) {
            s.keep.add(k)
            var lack = n - count(stock(s), k)
            lack -= bring(s, homeChests, k, lack)
            if (lack > 0 && !raw(s, k, lack.toDouble(), acc, 0)) cannot.add("$lack ${Helper.word(k)}")
        }
        val cobble = Math.ceil(acc[1]).toInt()
        val sand = Math.ceil(acc[2]).toInt()
        bring(s, homeChests, lg, Math.ceil(acc[0]).toInt() + 2)
        bring(s, homeChests, Material.COBBLESTONE, cobble)
        bring(s, homeChests, Material.SAND, sand)
        if (hasBed) bringWool(s, homeChests) else s.sheep = 99
        val logs = if (acc[0] > 0) Math.ceil(acc[0]).toInt() + 2 else 0
        s.needLogs = before0 + logs
        val woodHere = woodNow() + (trees[best]?.size ?: 0)
        val sandHere = sandNow() + sands.size
        val sandAll = before2 + sand
        if ((woodHere < s.needLogs || sandHere < sandAll) && !farWood.containsKey(id) && !seeking.contains(id) && w.environment == World.Environment.NORMAL) {
            val need = s.needLogs
            val lackWood = woodHere < need
            val lackSand = sandHere < sandAll
            endSite(s)                                                      // what was taken out of the chests goes back into the bag
            seekFar(id, w, x, y, z, if (lackWood) need else 0, if (lackSand) sandAll - sandHere + sands.size else 0) { fw, fs ->
                farWood[id] = fw
                farSand[id] = fs
                if (on) buildingOn.add(id)
                try { blueprint(id, j, w, px, py, pz, facing) } finally { farWood.remove(id); farSand.remove(id); if (on) buildingOn.remove(id) }
            }
            return "I have drawn a ${title.lowercase(Locale.ROOT)}. I find too little " + (if (lackWood) (if (lackSand) "wood and sand" else "wood") else "sand") + " around here, so I go looking for it first, however far that is, and then I build."
        }
        s.needCobble = before1 + cobble
        s.needSand = before2 + sand
        s.trees.addAll(trees[best] ?: emptyList())
        val centre = s.centre()
        sands.sortBy { it.location.distanceSquared(centre) }
        s.sand.addAll(sands.subList(0, Math.min(sands.size, sand + 4)))
        holdFar(s)
        quarry(s, 4 - ymin, 40 - ymin, cobble + 12, 3, w.minHeight + 6)       // a quarry right under it
        startSite(s)
        core.awayLog(id, "starts to build a ${s.name} at ${s.where} (${s.clear.size} blocks to clear, ${s.place.size} to set, wood: ${best.lowercase(Locale.ROOT)})")
        val mins = Math.max(3, (s.clear.size + logs + cobble + sand + s.place.size) * 8 / 20 / 60 + 2)
        val short1 = if (logs > bestLogs) " I find only about ${Math.max(0, bestLogs)} of the $logs logs it takes, so some wood may be missing." else ""
        val miss = if (cannot.isEmpty()) "" else " I have no way to make ${cannot.joinToString(", ")}: put it in a chest at home or by the plot and I use it, or I leave it out."
        val odd = if (unknown.isEmpty()) "" else " I left out what I cannot set: ${unknown.joinToString(", ")}."
        return "I have drawn a ${s.name}: $cols x $rows and ${ymax - ymin + 1} high, ${s.place.size} blocks, at $x $y $z. I clear the plot, fetch what I need and build it by hand, so give me about " +
            "$mins minutes.$short1$miss$odd Say stop building if you change your mind."
    }

    /** "build a house here", "build a house 100 64 100 [world]", "stop building", "undo build" (its own last house),
     *  "tear down the house here / 100 64 100" (anything built, asked by an op or from the console, after a yes). */
    fun buildOrder(id: UUID, p: Player?, t: String, tell: Consumer<String>): Boolean {
        if (t.like("(?:stop|cancel|avbryt|stopp)(?: the)? ?(?:build|building|bygg|bygging|byggingen|bygginga|riving|rivingen)")) {
            val s = sites[id]
            if (s == null) { tell.accept("I am not building anything."); return true }
            endSite(s)
            tell.accept(if (s.down) "I stopped. What is left stands as it is." else "I stopped. What I have built stands as it is; say undo build and I take it down again.")
            return true
        }
        if (razing.containsKey(id) && t.like("(?:(?:tear|take|pull) (?:it )?down |riv |ta ned )?(?:yes|ja)(?: (?:tear|take|pull) it down| riv)?")) {
            val (blocks, asked) = razing.remove(id)!!
            if (System.currentTimeMillis() - asked > 60_000) { tell.accept("That was more than a minute ago. Ask me again."); return true }
            tell.accept(raze(id, blocks, false))
            return true
        }
        val d = DOWN_WORDS.matcher(t)
        if (d.matches()) {
            val c = XYZ.matcher(d.group(1))
            val at = c.find()
            val here = d.group(1).like(".*\\b(here|her|this|that|den|det der)\\b.*")
            if (!at && !here) { tell.accept(unbuild(id)); return true }
            if (p != null && !p.isOp) { tell.accept("Only an op can ask me to take down something I did not build. My own last house I take down when you say undo build."); return true }
            var start: Block
            if (at) start = worldFor(c.group(4), p, id).getBlockAt(c.group(1).toInt(), c.group(2).toInt(), c.group(3).toInt())
            else if (p != null) start = p.getTargetBlockExact(10) ?: p.location.block.getRelative(BlockFace.DOWN)
            else { tell.accept("Where? Say tear down the house <x> <y> <z> [world]."); return true }
            if (!builtBlock(start.type)) {
                var found: Block? = null
                find@ for (dx in -2..2) for (dy in -2..2) for (dz in -2..2)
                    if (builtBlock(start.getRelative(dx, dy, dz).type)) { found = start.getRelative(dx, dy, dz); break@find }
                if (found == null) { tell.accept("I see nothing built at ${xyz(start)}."); return true }
                start = found
            }
            val all = ArrayList<Block>()
            val seen = hashSetOf(start)
            val open = java.util.ArrayDeque(listOf(start))
            val lo = intArrayOf(start.x, start.y, start.z)
            val hi = lo.clone()
            while (open.isNotEmpty() && all.size <= 4000) {
                val b = open.poll()
                all.add(b)
                val at3 = intArrayOf(b.x, b.y, b.z)
                for (i in 0 until 3) { lo[i] = Math.min(lo[i], at3[i]); hi[i] = Math.max(hi[i], at3[i]) }
                for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
                    val nb = b.getRelative(dx, dy, dz)
                    if (builtBlock(nb.type) && seen.add(nb)) open.add(nb)
                }
            }
            if (all.size > 4000) { tell.accept("That is more than 4000 blocks hanging together. Too big for me to be sure what you mean."); return true }
            razing[id] = all to System.currentTimeMillis()
            tell.accept("That is ${all.size} blocks, from ${lo[0]} ${lo[1]} ${lo[2]} to ${hi[0]} ${hi[1]} ${hi[2]}. I take it apart block by block and keep the materials. Say tear down yes within a minute.")
            return true
        }
        val on = Bukkit.getPlayer(id)
        val say: Consumer<String> = if (on != null) Consumer { core.say(on, it) } else tell
        if (t == "mergeskin") {                                           // the skin is signed now: the figure shows it to all, and so does a merged owner
            val hh = core.helpers[id]
            if (on != null && hh != null && hh.m != null) hh.m.setProfile(core.profile(on))
            if (on != null && hh != null && hh.merged) core.wearSkin(on, false)
            return true
        }
        if (t == "buildplan") { buildPlan(id, say); return true }
        if (t.startsWith("buildon") || BUILD_ON.matcher(t).matches()) { buildOn(id, if (t.startsWith("buildon")) t.substring(7) else "", say); return true }
        if (!PLAIN_HOUSE.matcher(t).matches() && designOrder(id, p, t, tell)) return true      // more than "a little house": it is drawn first
        val m = BUILD_WORDS.matcher(t)
        if (!m.matches()) return false
        val c = XYZ.matcher(m.group(2))
        if (c.find()) tell.accept(house(id, worldFor(c.group(4), p, id), c.group(1).toInt(), c.group(2).toInt(), c.group(3).toInt(), 0, null))
        else if (p != null) {                                             // six blocks in front of the player, the door towards them
            val f = p.facing.name.lowercase(Locale.ROOT)
            val turns = (Math.max(0, FACES.indexOf(f)) + 2) % 4
            val l = p.location
            tell.accept(house(id, l.world, l.blockX + (if (f == "east") 6 else if (f == "west") -6 else 0), l.blockY, l.blockZ + (if (f == "south") 6 else if (f == "north") -6 else 0), turns, null))
        } else tell.accept("Where? Say build a house <x> <y> <z> [world] (y is the floor you walk on).")
        return true
    }

    /** The trees (by kind of wood) and the open sand within 40 blocks of a plot. */
    fun survey(w: World, x: Int, y: Int, z: Int, trees: MutableMap<String, MutableList<Block>>, sands: MutableList<Block>) {
        val lo = Math.max(w.minHeight + 1, y - 12)
        val hi = Math.min(w.maxHeight - 2, y + 30)
        for (cx in (x - 40 shr 4)..(x + 40 shr 4)) for (cz in (z - 40 shr 4)..(z + 40 shr 4)) {
            if (!w.isChunkGenerated(cx, cz)) continue
            val snap = w.getChunkAt(cx, cz).chunkSnapshot
            for (bx in 0 until 16) for (bz in 0 until 16) for (yy in lo..hi) {
                val t = snap.getBlockType(bx, yy, bz)
                if (t == Material.SAND) { if (snap.getBlockType(bx, yy + 1, bz).isAir && sands.size < 400) sands.add(w.getBlockAt(cx * 16 + bx, yy, cz * 16 + bz)); continue }
                if (!Tag.LOGS.isTagged(t) || !t.name.endsWith("_LOG") || t.name.startsWith("STRIPPED") || !Tag.DIRT.isTagged(snap.getBlockType(bx, yy - 1, bz))) continue
                val base = w.getBlockAt(cx * 16 + bx, yy, cz * 16 + bz)
                var top = base
                while (top.getRelative(BlockFace.UP).type == t && top.y < hi + 30) top = top.getRelative(BlockFace.UP)
                var tree = false
                leaves@ for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
                    val lv = top.getRelative(dx, dy, dz).blockData
                    if (lv is Leaves && !lv.isPersistent) { tree = true; break@leaves }
                }
                if (!tree) continue                                         // a log somebody set down, not a tree
                val logs = trees.computeIfAbsent(t.name.replace("_LOG", "")) { ArrayList() }
                val seen = hashSetOf(base)
                val open = java.util.ArrayDeque(listOf(base))
                var n = 0
                while (open.isNotEmpty() && n++ < 120) {
                    val b = open.poll()
                    if (!logs.contains(b)) logs.add(b)
                    for (dx in -1..1) for (dy in 0..1) for (dz in -1..1) {
                        val nb = b.getRelative(dx, dy, dz)
                        if (nb.type == t && seen.add(nb)) open.add(nb)
                    }
                }
            }
        }
    }

    fun saveSites() {
        for (s in ArrayList(sites.values)) {
            s.task?.cancel()
            val k = core.path(s.id, "site")
            core.conf.set(k, null)
            core.conf.set("$k.world", s.w.name)
            core.conf.set("$k.at", listOf(s.x, s.y, s.z, s.fx, s.fz, s.out, s.phase, s.at, s.needLogs, s.needCobble, s.needSand, s.sheep, s.broke, s.put))
            core.conf.set("$k.where", s.where)
            core.conf.set("$k.wood", s.wood)
            core.conf.set("$k.name", s.name)
            core.conf.set("$k.bed", s.bed)
            core.conf.set("$k.flags", (if (s.down) "d" else "") + (if (s.door) "o" else "") + (if (s.plan) "p" else ""))
            core.conf.set("$k.clear", xyzs(s.clear))
            core.conf.set("$k.trees", xyzs(s.trees))
            core.conf.set("$k.stone", xyzs(s.stone))
            core.conf.set("$k.sand", xyzs(s.sand))
            core.conf.set("$k.place", s.place.map { xyz(it.block) + "|" + it.what })
            core.conf.set("$k.placed", s.placed)
            core.conf.set("$k.lacked", ArrayList(s.lacked))
            core.conf.set("$k.had", ArrayList(s.had))
            core.conf.set("$k.keep", s.keep.map { it.name })
            core.conf.set("$k.pile", Base64.getEncoder().encodeToString(ItemStack.serializeItemsAsBytes(s.pile.contents)))
            core.awayLog(s.id, "saves the ${s.name} at ${s.where} for after the restart")
        }
        sites.clear()
    }

    fun loadSites() {
        for (key in core.conf.getKeys(false)) {
            val id = try { UUID.fromString(key) } catch (e: IllegalArgumentException) { continue }
            val k = core.path(id, "site")
            if (!core.conf.contains(k)) continue
            val w = Bukkit.getWorld(core.conf.getString("$k.world", "") ?: "")
            try {
                if (w == null || sites.containsKey(id)) continue
                val n = core.conf.getIntegerList("$k.at")
                val s = Site(id, w)
                s.x = n[0]; s.y = n[1]; s.z = n[2]; s.fx = n[3]; s.fz = n[4]; s.out = n[5]; s.phase = n[6]; s.at = n[7]
                s.needLogs = n[8]; s.needCobble = n[9]; s.needSand = n[10]; s.sheep = n[11]; s.broke = n[12]; s.put = n[13]
                s.where = core.conf.getString("$k.where") ?: ""
                s.wood = core.conf.getString("$k.wood", "OAK")
                s.name = core.conf.getString("$k.name", "little house") ?: "little house"
                s.bed = core.conf.getString("$k.bed")
                val f = core.conf.getString("$k.flags", "") ?: ""
                s.down = f.contains("d"); s.door = f.contains("o"); s.plan = f.contains("p")
                blocks(w, core.conf.getStringList("$k.clear"), s.clear)
                blocks(w, core.conf.getStringList("$k.trees"), s.trees)
                blocks(w, core.conf.getStringList("$k.stone"), s.stone)
                blocks(w, core.conf.getStringList("$k.sand"), s.sand)
                for (pl in core.conf.getStringList("$k.place")) {
                    val bar = pl.indexOf('|')
                    val one = ArrayList<Block>()
                    blocks(w, listOf(pl.substring(0, bar)), one)
                    if (one.isNotEmpty()) s.place.add(Part(one[0], pl.substring(bar + 1)))
                }
                s.placed.addAll(core.conf.getStringList("$k.placed"))
                s.lacked.addAll(core.conf.getStringList("$k.lacked"))
                s.had.addAll(core.conf.getStringList("$k.had"))
                for (m in core.conf.getStringList("$k.keep")) Helper.mat(m)?.let { s.keep.add(it) }
                core.conf.getString("$k.pile")?.let { s.pile.contents = ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(it)) }
                startSite(s)
                holdFar(s)
                core.awayLog(id, "goes on with the ${s.name} at ${s.where} after the restart")
                Bukkit.getPlayer(id)?.let { core.say(it, "I go on with the ${s.name} at ${s.where} where I stopped.") }
            } catch (e: RuntimeException) {
                core.plugin.logger.warning("Could not take up the building of $id again: $e")
            }
            core.conf.set(k, null)
        }
        core.save()
    }

    /** The forest further away stays loaded while she fells there. */
    fun holdFar(s: Site) {
        val faraway = HashSet<Pair<Int, Int>>()
        for (b in s.trees + s.sand) if ((Math.abs(b.x - s.x) > 40 || Math.abs(b.z - s.z) > 40) && faraway.add((b.x shr 4) to (b.z shr 4))) {
            s.w.addPluginChunkTicket(b.x shr 4, b.z shr 4, core.plugin)
            s.held.add(longArrayOf((b.x shr 4).toLong(), (b.z shr 4).toLong()))
        }
    }

    /** A search further away for wood or for sand: how many times it has looked, and where it looked last. */
    private class Hunt(var x: Int, var z: Int) { var tries = 0 }

    /** Too little wood or sand by the plot: first the land already seen within 120 blocks, then the nearest forest (and
     *  the nearest desert or beach) however far that is, a little at a time so the server keeps its pace. When it is
     *  found the building is ordered again with the trees and the sand. */
    fun seekFar(id: UUID, w: World, x: Int, y: Int, z: Int, needLogs: Int, needSand: Int, again: (Map<String, List<Block>>, List<Block>) -> String) {
        seeking.add(id)
        val found = HashMap<String, MutableList<Block>>()
        val sand = ArrayList<Block>()
        val spots = ArrayList<IntArray>()
        for (dx in -80..80 step 80) for (dz in -80..80 step 80) if (dx != 0 || dz != 0) spots.add(intArrayOf(x + dx, z + dz))
        var spot = 0
        var stage = 0
        var tx = 0
        var tz = 0
        val wood = Hunt(x, z)
        val snd = Hunt(x, z)
        val gen = java.util.ArrayDeque<IntArray>()
        fun top(bx: Int, bz: Int): Int = w.getHighestBlockYAt(bx, bz, HeightMap.MOTION_BLOCKING_NO_LEAVES)
        fun done(task: BukkitTask) {
            task.cancel()
            seeking.remove(id)
            val p = Bukkit.getPlayer(id)
            if (p != null && wood.tries > 0 && most(found) >= needLogs) core.say(p, "I found a forest ${Math.hypot((wood.x - x).toDouble(), (wood.z - z).toDouble()).toInt()} blocks away, at x ${wood.x}, z ${wood.z}.")
            if (p != null && snd.tries > 0 && sand.size >= needSand) core.say(p, "I found sand ${Math.hypot((snd.x - x).toDouble(), (snd.z - z).toDouble()).toInt()} blocks away, at x ${snd.x}, z ${snd.z}.")
            val res = again(found, sand)
            if (p != null) core.say(p, res) else core.awayLog(id, res)
        }
        Bukkit.getScheduler().runTaskTimer(core.plugin, Consumer<BukkitTask> { task ->
            try {
                val lackWood = most(found) < needLogs
                val lackSand = sand.size < needSand
                if (stage == 0) {
                    if (spot < spots.size && (lackWood || lackSand)) {
                        val sp = spots[spot++]
                        if (w.isChunkGenerated(sp[0] shr 4, sp[1] shr 4)) survey(w, sp[0], top(sp[0], sp[1]), sp[1], found, sand)
                        return@Consumer
                    }
                    stage = 1
                }
                if (stage == 1) {                                           // where is the nearest forest, or the nearest sand?
                    val t = if (lackWood && wood.tries < 8) wood else if (lackSand && snd.tries < 4) snd else null
                    if (t == null) { done(task); return@Consumer }
                    val reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME)
                    val biomes = (if (t === wood) TREE_BIOMES else SAND_BIOMES).mapNotNull { reg.get(NamespacedKey.minecraft(it)) }
                    val from = Location(w, (if (t.tries == 0) x else t.x + (if (t.x - x >= 0) 96 else -96)).toDouble(), y.toDouble(), (if (t.tries == 0) z else t.z + (if (t.z - z >= 0) 96 else -96)).toDouble())
                    t.tries++
                    val r = w.locateNearestBiome(from, 12800, 64, 64, *biomes.toTypedArray<Biome>())
                    if (r == null) { t.tries = 99; return@Consumer }           // none in this world: on to the other thing, or home
                    tx = r.location.blockX
                    tz = r.location.blockZ
                    t.x = tx
                    t.z = tz
                    for (cx in (tx - 40 shr 4)..(tx + 40 shr 4)) for (cz in (tz - 40 shr 4)..(tz + 40 shr 4)) gen.add(intArrayOf(cx, cz))
                    stage = 2
                    return@Consumer
                }
                var i = 0
                while (i < 2 && gen.isNotEmpty()) { val c = gen.poll(); w.getChunkAt(c[0], c[1]); i++ }      // the land there is made, two chunks at a time
                if (gen.isNotEmpty()) return@Consumer
                survey(w, tx, top(tx, tz), tz, found, sand)
                stage = 1
            } catch (e: RuntimeException) {
                core.plugin.logger.warning("Search for wood and sand stopped: $e")
                task.cancel()
                seeking.remove(id)
            }
        }, 4L, 4L)
    }

    /** A little cottage, 7 x 7 with a gabled roof, built by hand: the plot is cleared, the wood is felled from the trees
     *  around (or taken from the bag and the chests at home and by the plot), stone is dug under the plot, sand is dug
     *  and smelted to glass, and every part is crafted and set one block at a time. Only on untouched ground. */
    fun house(id: UUID, w: World, x: Int, y: Int, z: Int, turns: Int, far: Map<String, List<Block>>?): String {
        if (sites.containsKey(id)) return BUSY
        if (seeking.contains(id)) return "I am out looking for wood for the house. I will tell you when I have found it."
        if (y < w.minHeight + 24 || y > w.maxHeight - 12) return "That is too high or too low to build."
        val front = FACES[turns]
        val right = FACES[(turns + 3) % 4]
        val back = FACES[(turns + 2) % 4]
        val left = FACES[(turns + 1) % 4]
        val plan = LinkedHashMap<String, String>()                         // "u h v" -> what goes there
        for (u in -3..3) for (v in -3..3) {
            val edge = Math.abs(u) == 3 || Math.abs(v) == 3
            val corner = Math.abs(u) == 3 && Math.abs(v) == 3
            plan["$u -1 $v"] = if (edge) "cobblestone" else "PLANKS"
            if (edge) for (h in 0..2) plan["$u $h $v"] = if (corner) "LOG" else "PLANKS"
            if (Math.abs(u) == 3) plan["$u 3 $v"] = "PLANKS"
        }
        for (h in 3..6) for (u in -(6 - h)..6 - h) { plan["$u $h 3"] = "PLANKS"; plan["$u $h -3"] = "PLANKS" }
        for (win in arrayOf("-3 1 0", "3 1 0", "0 1 -3", "-2 1 3", "2 1 3", "0 4 3", "0 4 -3")) plan[win] = "glass"
        plan["0 0 3"] = "DOOR[half=lower,facing=$back]"
        plan["0 1 3"] = "DOOR[half=upper,facing=$back]"
        for (k in 0..3) for (v in -4..4) {
            plan["${-(4 - k)} ${3 + k} $v"] = "STAIRS[facing=$right]"
            plan["${4 - k} ${3 + k} $v"] = "STAIRS[facing=$left]"
        }
        for (v in -4..4) plan["0 7 $v"] = "SLAB"
        plan["2 0 -2"] = "furnace[facing=$front]"
        for (h in 1..6) plan["2 $h -2"] = "cobblestone"
        plan["2 7 -2"] = "campfire[lit=true]"
        plan["-2 0 -2"] = "BED[part=head,facing=$back]"
        plan["-2 0 -1"] = "BED[part=foot,facing=$back]"
        plan["-2 0 1"] = "chest[facing=$right]"
        plan["2 0 0"] = "crafting_table"
        plan["2 1 0"] = "lantern"
        val r = ROT[turns]
        fun cell(u: Int, h: Int, v: Int): Block = w.getBlockAt(x + r[0] * u + r[1] * v, y + h, z + r[2] * u + r[3] * v)
        val s = Site(id, w)
        s.x = x; s.y = y; s.z = z; s.fx = r[1]; s.fz = r[3]
        s.where = "${w.name} $x $y $z"
        for (h in 8 downTo -1) for (u in -4..4) for (v in -4..4) {
            if (h == -1 && (Math.abs(u) > 3 || Math.abs(v) > 3)) continue
            val b = cell(u, h, v)
            val wild = Helper.natural(b.type)
            if (!wild && h <= 0) { s.had.add(xyz(b)); continue }             // a foundation at your feet or lower: it stays, she builds on it
            if (!wild) return "I cannot build there: there is ${Helper.word(b.type)} at ${xyz(b)}, above where you stand. I build on untouched ground or on a foundation at your feet or lower. Pick another spot."
            if (!b.type.isAir) s.clear.add(b)
        }
        var legs = 0
        for (u in -3..3) for (v in -3..3) if (Math.abs(u) == 3 || Math.abs(v) == 3) for (h in -2 downTo -5) {   // legs down to the ground
            val b = cell(u, h, v)
            if (b.type.isOccluding || !Helper.natural(b.type)) break
            s.place.add(Part(b, "cobblestone"))
            legs++
        }
        var nPlanks = 0
        var nLogs = 0
        var nStairs = 0
        var nSlab = 0
        var nCobble = legs
        var nGlass = 0
        for (k in plan.keys.sortedBy { it.split(" ")[1].toInt() }) {
            val a = k.split(" ")
            val what = plan[k]!!
            s.place.add(Part(cell(a[0].toInt(), a[1].toInt(), a[2].toInt()), what))
            if (what == "PLANKS") nPlanks++ else if (what == "LOG") nLogs++ else if (what.startsWith("STAIRS")) nStairs++
            else if (what == "SLAB") nSlab++ else if (what == "cobblestone") nCobble++ else if (what == "glass") nGlass++
        }
        val planks = nPlanks + (nStairs + 3) / 4 * 6 + (nSlab + 5) / 6 * 3 + 6 + 8 + 4 + 3 + 2      // door, chest, table, bed, sticks
        val logsAll = nLogs + 3 + 2 + (planks + 3) / 4                                              // campfire, charcoal
        // what there is: the bag, the chests by the plot and at home, and the trees and the sand within 40 blocks
        val (trees, sands) = around(id, w, x, y, z, far)
        val hm = core.homeIn(id, w)
        val homeChests: List<Inventory> = if (hm == null) ArrayList() else Helper.stores(hm, Helper.HOME)
        val all = stock(s) + homeChests
        val (best, bestLogs) = bestWood(all, trees)
        val sandHave = sands.size + count(all, Material.GLASS) + count(all, Material.SAND)
        val lackWood = best == null || bestLogs < logsAll
        val lackSand = sandHave < nGlass
        if ((lackWood || lackSand) && far == null && w.environment == World.Environment.NORMAL) {
            seekFar(id, w, x, y, z, if (lackWood) logsAll else 0, if (lackSand) nGlass - sandHave + sands.size else 0) { fw, fs ->
                farSand[id] = fs
                try { house(id, w, x, y, z, turns, fw) } finally { farSand.remove(id) }
            }
            return "A house takes about $logsAll logs of one kind of wood and sand for $nGlass windows, and I find too little " + (if (lackWood) (if (lackSand) "wood and sand" else "wood") else "sand") +
                " around here. I go looking for it, however far that is, and come back to build."
        }
        if (best == null || bestLogs < logsAll) return "A house takes about $logsAll logs of one kind of wood, and I find only ${Math.max(0, bestLogs)}" + (if (best == null) "" else " of " + best.lowercase(Locale.ROOT).replace('_', ' ')) +
            (if (far == null) " (trees within 40 blocks, my bag and the chests at home)" else ", even in the nearest forest I could find") + ". Pick a spot nearer a forest, or put logs in a chest at home."
        s.wood = best
        // from the chests at home into the bag: what the house needs
        for ((k, n) in listOf(s.wood("LOG") to logsAll, s.wood("PLANKS") to planks, Material.COBBLESTONE to nCobble + 8, Material.GLASS to nGlass, Material.SAND to nGlass, Material.LANTERN to 1, Material.IRON_INGOT to 1,
            Material.COAL to 2, Material.CHARCOAL to 2)) bring(s, homeChests, k, n - count(stock(s), k))
        bringWool(s, homeChests)
        s.needLogs = logsAll
        s.needCobble = nCobble + 8
        s.needSand = nGlass
        s.trees.addAll(trees[best] ?: emptyList())
        val centre = s.centre()
        sands.sortBy { it.location.distanceSquared(centre) }
        s.sand.addAll(sands.subList(0, Math.min(sands.size, nGlass + 4)))
        holdFar(s)
        quarry(s, 4, 22, nCobble + 12, 2, Int.MIN_VALUE)                     // a little quarry right under the house
        startSite(s)
        core.awayLog(id, "starts to build a house at ${s.where} (${s.clear.size} blocks to clear, ${s.place.size} to set, wood: ${best.lowercase(Locale.ROOT)})")
        val mins = Math.max(3, (s.clear.size + logsAll + nCobble + s.place.size) * 8 / 20 / 60 + 2)
        return "I will build a little house of ${best.lowercase(Locale.ROOT).replace('_', ' ')} at $x $y $z, the door to the $front. I clear the plot, fetch what I need and build it by hand, so give me about " +
            "$mins minutes. Say stop building if you change your mind."
    }

    fun startSite(s: Site) {
        for (cx in (s.x - 44 shr 4)..(s.x + 44 shr 4)) for (cz in (s.z - 44 shr 4)..(s.z + 44 shr 4)) { s.w.addPluginChunkTicket(cx, cz, core.plugin); s.held.add(longArrayOf(cx.toLong(), cz.toLong())) }
        core.helpers[s.id]?.let { s.stance = it.stance; s.anchor = it.anchor }
        sites[s.id] = s
        s.task = Bukkit.getScheduler().runTaskTimer(core.plugin, Runnable {
            try { step(s) } catch (e: RuntimeException) { core.plugin.logger.warning("Building stopped: $e"); endSite(s) }
        }, 8L, 8L)
    }

    fun endSite(s: Site) {
        s.task?.cancel()
        if (sites[s.id] === s) sites.remove(s.id)
        for (c in s.held) s.w.removePluginChunkTicket(c[0].toInt(), c[1].toInt(), core.plugin)
        val h = core.helpers[s.id]
        val stance = s.stance; if (h != null && stance != null) { h.stance = stance; h.anchor = s.anchor }
        if (h != null && h.watching && Bukkit.getPlayer(s.id) == null) {   // built while you were away: back to its post at home, where the away job takes over
            val post = core.home(s.id) ?: h.w.location
            h.stance = Helper.Stance.GUARD
            h.anchor = post
            if (h.w.world !== post.world || h.w.location.distanceSquared(post) > 32 * 32) h.w.teleport(post)
        }
        for (it in s.pile.contents) {                                       // what is left over: into the bag, the chests at home, or on the ground by the plot
            if (it == null || Helper.empty(it)) continue
            var rest: Map<Int, ItemStack> = if (core.group(s.w) == core.grp(s.id)) core.bag(s.id).addItem(it) else hashMapOf(0 to it)      // never into the bag of another world
            core.dirty.add(s.id)
            val hm = core.homeIn(s.id, s.w)
            if (rest.isNotEmpty() && hm != null) for (inv in Helper.stores(hm, Helper.HOME)) { if (rest.isEmpty()) break; rest = inv.addItem(rest.values.iterator().next()) }
            for (r in rest.values) s.w.dropItemNaturally(s.front(), r)
        }
        s.pile.clear()
        if (!s.down && s.placed.isNotEmpty()) { core.conf.set(core.path(s.id, "built.world"), s.w.name); core.conf.set(core.path(s.id, "built.blocks"), s.placed); core.save() }
        core.flushBags()
    }

    /** The figure goes to where the work is. False while it is still on its way (it is fetched after five seconds). */
    fun reach(s: Site, b: Block): Boolean {
        val h = core.helpers[s.id]
        if (h == null || h.merged || h.w == null || h.w.isDead) return true
        val l = b.location.add(0.5, 0.0, 0.5)
        h.stance = Helper.Stance.GUARD
        h.anchor = l
        val at = h.w.location
        val near = at.world === s.w && Math.abs(at.x - l.x) <= 9 && Math.abs(at.z - l.z) <= 9
        if (!near) {
            if (++s.far > 12) { h.w.teleport(s.front()); s.far = 0; if (Math.abs(b.x - s.x) > 12 || Math.abs(b.z - s.z) > 12) h.w.teleport(l.clone().add(1.0, 1.0, 0.0)) }
            return false
        }
        s.far = 0
        Helper.toolFor(b.type)?.let { core.wield(h, it) }
        try { h.m.swingMainHand() } catch (ignored: RuntimeException) { }
        return true
    }

    fun take1(s: Site, b: Block, keepAll: Boolean) {
        val holder = b.state
        if (holder is InventoryHolder) {
            for (it in holder.inventory.contents) if (it != null && !Helper.empty(it)) stow(s, it)
            holder.inventory.clear()
        }
        val m = b.type
        for (it in Helper.drops(b)) {
            val k = it.type
            if (keepAll || s.keep.contains(k) || Tag.LOGS.isTagged(k) || Tag.PLANKS.isTagged(k) || k == Material.COBBLESTONE || k == Material.SAND || Tag.WOOL.isTagged(k)) stow(s, it)
            else b.world.dropItemNaturally(b.location.add(0.5, 0.5, 0.5), it)
        }
        b.world.playSound(b.location, m.createBlockData().soundGroup.breakSound, 0.8f, 1f)
        b.setType(Material.AIR, s.down)
        s.broke++
        s.from = null
    }

    /** The next block of a list that is still what it was, taken off the list. Null when there is none left. */
    private fun next(queue: java.util.ArrayDeque<Block>, still: (Block) -> Boolean): Block? {
        while (true) {
            val b = queue.poll() ?: return null
            if (still(b)) return b
        }
    }

    /** The next block that is in the way, still on the list. Null when the list is done. */
    private fun inTheWay(queue: java.util.ArrayDeque<Block>): Block? {
        var b = queue.peek()
        while (b != null && b.type.isAir) { queue.poll(); b = queue.peek() }
        return b
    }

    /** One thing every 0.4 seconds: a block broken, a block set, or a wait for the furnace. */
    fun step(s: Site) {
        if (core.paused() || s.paused) return
        if (s.wait > 0) { s.wait--; return }
        val id = s.id
        if (s.down) {
            val b = inTheWay(s.clear)
            if (b == null) {
                endSite(s)
                core.conf.set(core.path(id, "built"), null)
                core.save()
                note(s, "It is down: ${s.broke} blocks taken apart at ${s.where}. The materials are in my bag and the chests at home; what did not fit lies on the ground there.")
                return
            }
            if (!reach(s, b)) return
            s.clear.poll()
            take1(s, b, true)
            return
        }
        if (s.phase == 0) {                                                // the plot
            val b = inTheWay(s.clear)
            if (b == null) { s.phase = 1; note(s, "The plot is clear. Now I fetch what I need: wood, stone and sand."); return }
            if (!reach(s, b)) return
            s.clear.poll()
            take1(s, b, false)
            return
        }
        val lg = s.wood("LOG")
        val pl = s.wood("PLANKS")
        if (s.phase == 1) {
            val from = stock(s)
            val logs = count(from, lg) + count(from, pl) / 4
            var b: Block? = null
            if (logs < s.needLogs) b = next(s.trees) { it.type == lg }
            if (b == null && count(from, Material.COBBLESTONE) < s.needCobble) b = next(s.stone) { it.type == Material.STONE || it.type == Material.COBBLESTONE }
            if (b == null && count(from, Material.GLASS) + count(from, Material.SAND) < s.needSand) b = next(s.sand) { it.type == Material.SAND }
            if (b != null) {
                if (!reach(s, b)) { (if (lg == b.type) s.trees else if (b.type == Material.SAND) s.sand else s.stone).addFirst(b); return }
                take1(s, b, false)
                return
            }
            if (Helper.count(from, WOOL) < 3 && s.sheep < 4) {                 // wool for the bed
                s.sheep++
                for (e in s.w.getNearbyEntities(s.centre(), 40.0, 16.0, 40.0)) if (e is Sheep && e.isAdult && !e.isSheared) {
                    e.isSheared = true
                    stow(s, ItemStack(Helper.mat("${e.color?.name ?: "WHITE"}_WOOL") ?: Material.WHITE_WOOL, 1 + ThreadLocalRandom.current().nextInt(3)))
                    s.w.playSound(e.location, Sound.ENTITY_SHEEP_SHEAR, 1f, 1f)
                    s.from = null
                    return
                }
            }
            s.phase = 2
            note(s, "I have what I could find. Now I build.")
            return
        }
        if (s.at >= s.place.size) {
            if (s.plan) for (pb in s.place) connect(pb.block)
            endSite(s)
            val lack = if (s.lacked.isEmpty()) "" else " I had to leave out: ${s.lacked.joinToString(", ")}."
            core.awayLog(id, "the ${s.name} at ${s.where} is finished (${s.put} blocks set, ${s.broke} broken)$lack")
            val owner = Bukkit.getPlayer(id)
            if (owner != null) core.say(owner, "Your ${s.name} at ${s.x} ${s.y} ${s.z} is ready! I built it by hand.$lack Say undo build and I take it down again.")
            else {
                val finds = core.conf.getStringList(core.path(id, "away.finds"))
                if (finds.size < 30) { finds.add("a ${s.name} I built for you at ${s.x} ${s.y} ${s.z}"); core.conf.set(core.path(id, "away.finds"), finds) }
            }
            return
        }
        val b = s.place[s.at].block
        val what = s.place[s.at].what
        val base = baseOf(what)
        var props = if (what.contains("[")) what.substring(what.indexOf('[')) else ""
        if (!b.type.isAir && s.had.contains(xyz(b))) { s.at++; return }        // it stands already
        if (!reach(s, b)) return
        s.at++
        var picked: Material?
        var free = false
        when (base) {
            "LOG" -> picked = lg
            "PLANKS" -> picked = pl
            "stone", "stone_bricks", "cobblestone" -> {
                picked = Helper.mat(base)
                if (s.plan && picked != null && !ensure(s, picked, 1, 0) && picked != Material.COBBLESTONE && ensure(s, Material.COBBLESTONE, 1, 0)) picked = Material.COBBLESTONE
            }
            "STAIRS", "SLAB" -> picked = s.wood(base)
            "DOOR" -> { picked = s.wood("DOOR"); if (props.contains("upper")) { if (!s.door) return; free = true } }
            "BED" -> {
                if (props.contains("foot")) { if (s.bed == null) return; picked = Helper.mat(s.bed + "_BED"); free = true }
                else {
                    picked = null
                    val from = stock(s)
                    for (c in DyeColor.values()) {
                        val wool = Helper.mat(c.name + "_WOOL")
                        if (wool == null || count(from, wool) < 3 || !ensure(s, pl, 3, 0)) continue
                        take(s, wool, 3)
                        take(s, pl, 3)
                        s.bed = c.name
                        picked = Helper.mat(c.name + "_BED")
                        free = true
                        break
                    }
                    if (picked == null) { s.lacked.add("the bed (no three pieces of wool of one colour)"); return }
                }
            }
            else -> picked = if (base.startsWith("WOOD:")) s.wood(base.substring(5)) else Helper.mat(base)
        }
        if (picked == null) { if (s.plan) s.lacked.add(base.lowercase(Locale.ROOT).replace("wood:", "").replace('_', ' ')); return }
        var block: Material = picked                                         // a wall torch is set, a torch is what it takes
        var item = asItem(picked)
        if (!free && !ensure(s, item, 1, 0)) {
            block = item
            if (item == Material.COBBLESTONE && pl != null && ensure(s, pl, 1, 0)) { item = pl; props = "" }                    // no stone: wood will do
            else if (item == Material.LANTERN && ensure(s, Material.TORCH, 1, 0)) { item = Material.TORCH; props = "" }
            else { s.lacked.add(if (item == Material.GLASS) "the window glass (no sand to be found)" else Helper.word(item)); return }
        }
        if (!free) { take(s, item, 1); core.dirty.add(id) }
        if (base == "DOOR") s.door = true
        if (block != item && (!block.isBlock || props.isNotEmpty() && item != asItem(block))) block = item      // swapped for something else on the way
        if (!block.isBlock) { s.lacked.add(Helper.word(block)); return }
        val data = try { Bukkit.createBlockData(block.key.toString() + props) } catch (e: IllegalArgumentException) { block.createBlockData() }
        b.setBlockData(data, false)
        b.world.playSound(b.location, data.soundGroup.placeSound, 0.8f, 1f)
        s.placed.add(xyz(b))
        s.put++
        s.from = null
    }

    /** Takes its own last house down again, block by block; the materials go into the bag. */
    fun unbuild(id: UUID): String {
        val running = sites[id]
        if (running != null) { if (running.down) return "I am taking it down already."; endSite(running) }
        val was = core.conf.getStringList(core.path(id, "built.blocks"))
        val w = Bukkit.getWorld(core.conf.getString(core.path(id, "built.world"), "") ?: "")
        if (was.isEmpty() || w == null) return "I have no house of mine to take down."
        val all = ArrayList<Block>()
        blocks(w, was, all)
        return raze(id, all, true)
    }

    fun raze(id: UUID, blocks: MutableList<Block>, own: Boolean): String {
        if (sites.containsKey(id)) return BUSY
        if (blocks.isEmpty()) return "There is nothing to take down."
        val s = Site(id, blocks[0].world)
        s.down = true
        blocks.sortBy { -it.y }
        val low = blocks[blocks.size - 1]
        s.x = low.x; s.y = low.y + 1; s.z = low.z
        s.where = "${s.w.name} ${s.x} ${s.y} ${s.z}"
        s.clear.addAll(blocks)
        startSite(s)
        core.awayLog(id, "starts to take down ${blocks.size} blocks at ${s.where}")
        return "I take it down block by block, from the top: ${blocks.size} blocks, about ${Math.max(1, blocks.size * 8 / 20 / 60 + 1)} minutes. The materials go into my bag. Say stop building to stop me."
    }
}
