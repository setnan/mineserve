package dev.etnan.creator

import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.Directional
import org.bukkit.block.data.type.CaveVinesPlant
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Handy work for builders and farmers (cast through [Wonders]):
 *
 *  roof     point at the wall of a house: a gable roof of stairs of the walls' own wood (or stone), with a slab ridge,
 *           an overhang all round and the gable ends filled in. Over the outline of the wall at the height you point at.
 *  path     point far away: a path from you to there, 3 wide, that follows the land with steps up and down the hills,
 *           cuts through bumps and trees, bridges water and gaps with planks and has lanterns along the edge.
 *  harvest  ripe crops around you (radius) are picked and planted again, berries and glow berries picked, melons and
 *           pumpkins cut, sugar cane, cactus and bamboo cut down to the bottom one: all of it into your inventory.
 *
 * roof and path can be undone with /wand undo; harvest cannot (you have the crops).
 */
class Works(private val terrain: Terrain) {

    private val wall = 40                                  // how far a house may reach from where you point
    private val horizontal = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)

    private fun free(b: Block) = b.type.isAir || (b.isReplaceable && !b.isLiquid)

    // --- roof ----------------------------------------------------------------------------------------------

    /** Built by someone: solid, not ground, not leaves. */
    private fun built(b: Block): Boolean {
        val m = b.type
        return m.isSolid && !terrain.natural(m) && !Tag.LEAVES.isTagged(m) && m != Material.BEDROCK
    }

    private fun mat(name: String): Material? = Material.matchMaterial(name)?.takeIf { it.isBlock }

    /** The stairs of the material of a wall: oak planks or logs → oak stairs, stone bricks → stone brick stairs. */
    private fun stairsFor(m: Material): Material {
        val n = m.name.removePrefix("STRIPPED_")
        val base = listOf("_PLANKS", "_LOG", "_WOOD", "_STEM", "_HYPHAE", "_BLOCK").fold(n) { s, suf -> s.removeSuffix(suf) }
        return mat(base + "_STAIRS") ?: mat(n + "_STAIRS") ?: mat(n.removeSuffix("S") + "_STAIRS") ?: Material.SPRUCE_STAIRS
    }

    fun roof(p: Player): List<Array<Any>>? {
        val hit: Block = p.rayTraceBlocks(64.0, FluidCollisionMode.NEVER)?.hitBlock?.takeIf { built(it) }
            ?: run { bar(p, "Point at the wall of a house", false); return null }
        val w = hit.world
        var top = hit
        while (built(top.getRelative(BlockFace.UP)) && top.y - hit.y < 40) top = top.getRelative(BlockFace.UP)
        val y0 = top.y
        // the outline of the walls at the top: everything built that hangs together there
        val seen = HashSet<Block>()
        val queue = ArrayDeque<Block>()
        queue.add(top); seen.add(top)
        val count = HashMap<Material, Int>()
        var minX = top.x; var maxX = top.x; var minZ = top.z; var maxZ = top.z
        while (queue.isNotEmpty()) {
            val b = queue.removeFirst()
            count.merge(b.type, 1, Int::plus)
            minX = minOf(minX, b.x); maxX = maxOf(maxX, b.x); minZ = minOf(minZ, b.z); maxZ = maxOf(maxZ, b.z)
            if (seen.size > 6000) { bar(p, "That is too big for one roof", false); return null }
            for (dx in -1..1) for (dz in -1..1) {
                val n = w.getBlockAt(b.x + dx, y0, b.z + dz)
                if (n in seen || abs(n.x - hit.x) > wall || abs(n.z - hit.z) > wall || !built(n)) continue
                seen.add(n); queue.add(n)
            }
        }
        if (maxX - minX < 2 || maxZ - minZ < 2) { bar(p, "Point at the wall of a house (at least 3 by 3)", false); return null }
        val wallMat = count.maxByOrNull { it.value }!!.key
        val stairs = stairsFor(wallMat)
        val slab = mat(stairs.name.removeSuffix("_STAIRS") + "_SLAB") ?: Material.SPRUCE_SLAB
        val gable = if (wallMat.isOccluding) wallMat else mat(stairs.name.removeSuffix("_STAIRS") + "_PLANKS") ?: wallMat

        // the ridge runs along the long side; a = along it, s = across it (up one side and down the other)
        val alongX = maxX - minX >= maxZ - minZ
        val aMin = if (alongX) minX else minZ; val aMax = if (alongX) maxX else maxZ
        val sMin = if (alongX) minZ else minX; val sMax = if (alongX) maxZ else maxX
        val up = if (alongX) BlockFace.SOUTH else BlockFace.EAST           // the way up from the sMin side
        fun at(a: Int, s: Int, y: Int) = if (alongX) w.getBlockAt(a, y, s) else w.getBlockAt(s, y, a)
        fun step(face: BlockFace) = Bukkit.createBlockData("minecraft:${stairs.key.key}[facing=${face.name.lowercase()},half=bottom]")
        val ch = Terrain.Changes()
        fun put(b: Block, d: org.bukkit.block.data.BlockData) { if (free(b)) ch.set(b, d) }
        val low = sMin - 1; val high = sMax + 1
        var k = 0
        while (low + k <= high - k && k < 40) {
            val y = y0 + 1 + k
            if (y >= w.maxHeight) break
            for (a in aMin - 1..aMax + 1) {
                if (low + k == high - k) put(at(a, low + k, y), slab.createBlockData())
                else { put(at(a, low + k, y), step(up)); put(at(a, high - k, y), step(up.oppositeFace)) }
            }
            for (s in low + k + 1 until high - k) { put(at(aMin, s, y), gable.createBlockData()); put(at(aMax, s, y), gable.createBlockData()) }
            k++
        }
        if (ch.map.isEmpty()) { bar(p, "There is no room for a roof here", false); return null }
        w.playSound(hit.location, Sound.BLOCK_WOOD_PLACE, 1.5f, 0.8f)
        w.spawnParticle(Particle.CLOUD, at((aMin + aMax) / 2, (sMin + sMax) / 2, y0 + k / 2).location.add(0.5, 0.5, 0.5), 30, 2.0, 1.0, 2.0, 0.02)
        bar(p, "A roof of ${stairs.name.lowercase().replace('_', ' ')}, ${aMax - aMin + 1} by ${sMax - sMin + 1}. /wand undo takes it off.", true)
        return ch.list()
    }

    // --- path ----------------------------------------------------------------------------------------------

    private class Look(val top: Material, val step: Material, val fill: Material, val post: Material, val lamp: Material)

    private fun lookFor(m: Material, nether: Boolean): Look = when {
        nether -> Look(Material.POLISHED_BLACKSTONE, Material.POLISHED_BLACKSTONE_STAIRS, Material.BLACKSTONE, Material.NETHER_BRICK_FENCE, Material.SOUL_LANTERN)
        Tag.SAND.isTagged(m) || m.name.contains("SANDSTONE") ->
            Look(Material.SMOOTH_SANDSTONE, Material.SMOOTH_SANDSTONE_STAIRS, Material.SANDSTONE, Material.OAK_FENCE, Material.LANTERN)
        Tag.DIRT.isTagged(m) && m != Material.MUD -> Look(Material.DIRT_PATH, Material.COBBLESTONE_STAIRS, Material.DIRT, Material.SPRUCE_FENCE, Material.LANTERN)
        else -> Look(Material.GRAVEL, Material.COBBLESTONE_STAIRS, Material.COBBLESTONE, Material.SPRUCE_FENCE, Material.LANTERN)
    }

    fun path(p: Player): List<Array<Any>>? {
        val hit = p.rayTraceBlocks(256.0, FluidCollisionMode.ALWAYS)?.hitBlock ?: run { bar(p, "Point at where the path should go", false); return null }
        val w = p.world
        val nether = w.environment == World.Environment.NETHER
        val sx = p.location.blockX; val sz = p.location.blockZ
        val dx = hit.x - sx; val dz = hit.z - sz
        val n = maxOf(abs(dx), abs(dz))
        if (n < 4) { bar(p, "Point further away", false); return null }
        val alongX = abs(dx) >= abs(dz)
        val fwd = if (alongX) (if (dx > 0) BlockFace.EAST else BlockFace.WEST) else (if (dz > 0) BlockFace.SOUTH else BlockFace.NORTH)
        val side = if (alongX) BlockFace.SOUTH else BlockFace.EAST

        // the ground under the middle of the path, step by step, followed from where you stand
        val xs = IntArray(n + 1); val zs = IntArray(n + 1); val ys = IntArray(n + 1)
        val wet = BooleanArray(n + 1); val ground = arrayOfNulls<Material>(n + 1)
        var prev = p.location.blockY - 1
        for (i in 0..n) {
            val x = sx + (dx * i.toDouble() / n).roundToInt(); val z = sz + (dz * i.toDouble() / n).roundToInt()
            xs[i] = x; zs[i] = z
            val g = terrain.surface(w, x, z, prev + 6, prev - 16)
            var y: Int
            if (g == null) { y = prev; wet[i] = true }                                    // a gap: a plank bridge
            else {
                y = g.y; ground[i] = g.type
                var above = g.getRelative(BlockFace.UP)
                while (above.isLiquid && above.y < prev + 6) { y = above.y; wet[i] = true; above = above.getRelative(BlockFace.UP) }
            }
            // never more than one block up or down per step: higher ground is cut into, lower is built up
            ys[i] = if (i == 0) y else y.coerceIn(ys[i - 1] - 1, ys[i - 1] + 1)
            prev = ys[i]
        }

        val ch = Terrain.Changes()
        var lamps = 0
        for (i in 0..n) {
            val look = lookFor(ground[i] ?: Material.STONE, nether)
            val y = ys[i]
            val upNext = i < n && ys[i + 1] > y
            val upBack = i > 0 && ys[i - 1] > y
            for (o in -1..1) {
                val col = w.getBlockAt(xs[i] + side.modX * o, y, zs[i] + side.modZ * o)
                if (!(terrain.diggable(col) || col.isLiquid || col.type.isAir)) continue             // never through a build
                val d = when {
                    wet[i] -> Material.SPRUCE_PLANKS.createBlockData()
                    upNext -> Bukkit.createBlockData("minecraft:${look.step.key.key}[facing=${fwd.name.lowercase()},half=bottom]")
                    upBack -> Bukkit.createBlockData("minecraft:${look.step.key.key}[facing=${fwd.oppositeFace.name.lowercase()},half=bottom]")
                    else -> look.top.createBlockData()
                }
                ch.set(col, d)
                if (!wet[i]) {                                                               // built up underneath
                    var b = col.getRelative(BlockFace.DOWN)
                    var k = 0
                    while (k++ < 8 && (b.type.isAir || terrain.soft(b) || b.isLiquid)) { ch.set(b, look.fill); b = b.getRelative(BlockFace.DOWN) }
                }
                for (h in 1..3) {                                                             // room to walk
                    val a = col.getRelative(BlockFace.UP, h)
                    if (!a.type.isAir && !a.isLiquid && terrain.diggable(a)) ch.set(a, Material.AIR)
                }
            }
            if (i % 10 == 5 && !wet[i]) {                                                     // a lantern on a post, every other side
                val o = if ((i / 10) % 2 == 0) 2 else -2
                val base = w.getBlockAt(xs[i] + side.modX * o, y, zs[i] + side.modZ * o)
                val post = base.getRelative(BlockFace.UP); val lamp = post.getRelative(BlockFace.UP)
                if (base.type.isSolid && free(post) && free(lamp)) { ch.set(post, look.post); ch.set(lamp, look.lamp); lamps++ }
            }
        }
        if (ch.map.isEmpty()) { bar(p, "No path could be laid there", false); return null }
        w.playSound(p.location, Sound.BLOCK_GRAVEL_PLACE, 1.5f, 0.8f)
        bar(p, "A path ${n + 1} blocks long${if (lamps > 0) " with $lamps lanterns" else ""}. /wand undo takes it away.", true)
        return ch.list()
    }

    // --- cozy ----------------------------------------------------------------------------------------------

    private fun bd(m: Material, face: BlockFace? = null): org.bukkit.block.data.BlockData =
        m.createBlockData { d -> if (face != null) (d as? Directional)?.let { if (face in it.faces) it.facing = face } }

    private fun bd(s: String): org.bukkit.block.data.BlockData = Bukkit.createBlockData(s)

    private val pots = listOf(Material.POTTED_FERN, Material.POTTED_RED_TULIP, Material.POTTED_AZALEA_BUSH, Material.POTTED_FLOWERING_AZALEA_BUSH,
        Material.POTTED_LILY_OF_THE_VALLEY, Material.POTTED_CORNFLOWER, Material.POTTED_POPPY, Material.POTTED_OXEYE_DAISY, Material.POTTED_PINK_TULIP,
        Material.POTTED_BLUE_ORCHID, Material.POTTED_ALLIUM, Material.POTTED_RED_MUSHROOM, Material.POTTED_CACTUS, Material.POTTED_BAMBOO)
    private val colours = listOf("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan",
        "purple", "blue", "brown", "green", "red", "black")
    private val woods = listOf("oak", "spruce", "birch", "dark_oak", "cherry", "mangrove", "jungle", "acacia", "pale_oak", "bamboo", "crimson", "warped")

    /**
     * cozy: point into a dark cave (or a bare room) and it becomes a home, different every time and after how big it
     * is: the wood, the colours, what stands in the middle (a table with chairs, a long table, a sofa corner, a hearth
     * with benches, an enchanting nook) and how many of them, what stands along the walls (beds, bookshelves, kitchen,
     * workshop, pots, candles …) with gaps between, lanterns from the roof and along the walls, glow berries and spore
     * blossoms, and where there is room a garden of moss and flowers, now and then with a pond, and a tree as high as
     * the roof allows. Only into the air of the room you point into (up to /wa radius, at least 12), never over what is
     * there, never where you stand. /wand undo.
     */
    fun cozy(p: Player, radius: Int): List<Array<Any>>? {
        val w = p.world
        val rnd = kotlin.random.Random.Default
        fun air(b: Block) = b.type.isAir || (b.isReplaceable && !b.isLiquid && b.type != Material.LIGHT)
        fun solid(b: Block) = b.type.isOccluding
        val aim = p.rayTraceBlocks(48.0, FluidCollisionMode.NEVER)
        var start = aim?.hitBlock?.getRelative(aim.hitBlockFace ?: BlockFace.UP) ?: p.location.block
        if (!air(start)) start = p.location.block
        if (!air(start)) { bar(p, "Point into the cave or room", false); return null }
        val r = maxOf(radius, 12).coerceAtMost(24)
        // the room: the air where you point, as far as the radius
        val room = HashSet<Block>()
        val queue = ArrayDeque<Block>()
        room += start; queue += start
        while (queue.isNotEmpty() && room.size < 40000) {
            val b = queue.removeFirst()
            for (f in listOf(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN)) {
                val n = b.getRelative(f)
                if (n in room || abs(n.x - start.x) > r || abs(n.z - start.z) > r || abs(n.y - start.y) > 10 || !air(n)) continue
                room += n; queue += n
            }
        }
        val sky = room.count { it.y >= w.getHighestBlockYAt(it.x, it.z) }
        if (sky > room.size / 2) { bar(p, "That is outdoors: point into a cave or a room", false); return null }
        val floors = room.filter { solid(it.getRelative(BlockFace.DOWN)) && it.getRelative(BlockFace.UP) in room }
        if (floors.size < 6) { bar(p, "Too little room there for a home", false); return null }
        val size = floors.size
        val big = size >= 140
        val middling = size >= 50

        val ch = Terrain.Changes()
        val used = HashSet<Block>()
        fun near(a: Block, b: Block, d: Int) = abs(a.x - b.x) <= d && abs(a.z - b.z) <= d && abs(a.y - b.y) <= 2
        fun put(b: Block, d: org.bukkit.block.data.BlockData): Boolean { if (b !in room || b in used) return false; ch.set(b, d); used += b; return true }
        fun free(b: Block) = b in floors && b !in used
        val me = p.location.block
        for (b in listOf(me, me.getRelative(BlockFace.UP))) used += b           // never shut you in
        val cx = floors.sumOf { it.x }.toDouble() / size
        val cz = floors.sumOf { it.z }.toDouble() / size
        fun dist(b: Block) = (b.x - cx) * (b.x - cx) + (b.z - cz) * (b.z - cz)
        val horizontal = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
        fun wallOf(b: Block) = horizontal.shuffled().firstOrNull { solid(b.getRelative(it)) && solid(b.getRelative(it).getRelative(BlockFace.UP)) }
        fun open(b: Block, d: Int) = (-d..d).all { x -> (-d..d).all { z -> b.getRelative(x, 0, z) in floors } }
        val wood = woods.random()
        fun wm(what: String): Material = Material.matchMaterial("${wood}_$what") ?: Material.matchMaterial("OAK_$what")!!
        val bedColour = colours.random()
        val (rugEdge, rugInner) = colours.shuffled().take(2)
        val lampKind = if (rnd.nextInt(6) == 0) "soul_lantern" else "lantern"
        var things = 0
        val pieces = ArrayList<String>()

        // what stands out in the room, one to four of them after how big it is, each with room round it
        fun rug(c: Block, a: Int, b: Int, alongX: Boolean) {
            for (i in -a..a) for (j in -b..b) {
                val t = w.getBlockAt(c.x + if (alongX) i else j, c.y, c.z + if (alongX) j else i)
                if (free(t)) ch.set(t, bd(Material.matchMaterial("${if (abs(i) == a || abs(j) == b) rugEdge else rugInner}_CARPET")!!))
            }
        }
        fun chair(c: Block, away: BlockFace) { if (free(c) && c.getRelative(BlockFace.UP) in room) { ch.set(c, bd(wm("STAIRS"), away)); used += c } }
        fun table(c: Block, top: Material = Material.matchMaterial("${colours.random()}_CARPET")!!) { if (put(c, bd(wm("FENCE")))) { put(c.getRelative(BlockFace.UP), bd(top)) } }
        val centrePieces = buildList {
            add("table"); add("table"); add("hearth"); add("sofa")
            if (middling) { add("longtable"); add("hearth") }
            if (big) { add("enchanting"); add("longtable") }
        }.shuffled()
        val count = when { big -> rnd.nextInt(2, 5); middling -> rnd.nextInt(1, 3); else -> 1 }
        val spots = ArrayList<Block>()
        for (piece in centrePieces) {
            if (pieces.size >= count) break
            val want = if (piece == "longtable" || piece == "enchanting") 2 else 1
            val c = floors.filter { free(it) && open(it, want) && spots.none { s -> near(s, it, 5) } }
                .let { l -> if (spots.isEmpty()) l.minByOrNull { dist(it) + rnd.nextDouble() * 6 } else l.randomOrNull() } ?: continue
            val alongX = rnd.nextBoolean()
            val ax = if (alongX) BlockFace.EAST else BlockFace.SOUTH
            val side = if (alongX) BlockFace.SOUTH else BlockFace.EAST
            if (rnd.nextInt(3) != 0) rug(c, rnd.nextInt(1, if (big) 4 else 3), rnd.nextInt(1, 3), alongX)
            when (piece) {
                "table" -> { table(c); for (f in horizontal.shuffled().take(rnd.nextInt(2, 5))) chair(c.getRelative(f), f) }
                "longtable" -> {
                    for (i in -1..1) table(c.getRelative(ax, i))
                    for (i in -1..1) { chair(c.getRelative(ax, i).getRelative(side), side); chair(c.getRelative(ax, i).getRelative(side.oppositeFace), side.oppositeFace) }
                    chair(c.getRelative(ax, 2), ax); chair(c.getRelative(ax, -2), ax.oppositeFace)
                }
                "sofa" -> {                                                        // a sofa of stairs, a low table and a lamp
                    for (i in -1..1) chair(c.getRelative(ax, i).getRelative(side, -1), side.oppositeFace)
                    put(c.getRelative(side, 1), bd("minecraft:${wm("TRAPDOOR").key.key}[half=top,open=false]"))
                    put(c.getRelative(side, 1).getRelative(ax, 2), bd(lampKind.let { Material.matchMaterial(it)!! }))
                    used += c
                }
                "hearth" -> {                                                      // a campfire with benches round it
                    if (!put(c, bd("minecraft:campfire[lit=true,signal_fire=false]"))) continue
                    for (f in horizontal.shuffled().take(rnd.nextInt(2, 5))) chair(c.getRelative(f, 2), f)
                }
                "enchanting" -> {
                    if (!put(c, bd(Material.ENCHANTING_TABLE))) continue
                    for (i in -2..2) for (j in -2..2) if ((abs(i) == 2 || abs(j) == 2) && rnd.nextInt(3) != 0) {
                        val s = c.getRelative(i, 0, j)
                        if (free(s) && !(abs(i) == 2 && abs(j) == 2)) put(s, bd(Material.BOOKSHELF))
                    }
                }
            }
            spots += c
            pieces += piece
            for (b in floors) if (near(b, c, 2)) used += b                       // room round it stays free
            things++
        }

        // along the walls, round the room, with gaps: beds, work things, shelves, pots and candles, shuffled
        val walls = floors.filter { free(it) && wallOf(it) != null }.sortedBy { Math.atan2(it.z - cz, it.x - cx) }
        val beds = when { big -> rnd.nextInt(2, 4); middling -> rnd.nextInt(1, 3); else -> 1 }
        val pool = ArrayList<String>()
        repeat(beds) { pool += "bed" }
        pool += listOf("crafting", "furnace", "chest")                         // what a home needs
        val extra = listOf("bookshelf", "bookshelf", "pot", "pot", "barrel", "barrel", "shelf", "shelf", "candles", "lantern", "smoker",
            "blast", "chest", "jukebox", "loom", "cartography", "brewing", "cauldron", "composter", "anvil", "grindstone", "lectern",
            "stonecutter", "decorated", "chiseled", "bush", "campfire")
        val room4things = walls.size / rnd.nextInt(2, 4)
        while (pool.size < room4things) pool += extra.random()
        pool.shuffle()
        if ("hearth" in pieces) pool.remove("campfire")
        var last: Block? = null
        for (b in walls) {
            if (pool.isEmpty()) break
            if (b in used || (last != null && near(b, last, 1)) || rnd.nextInt(4) == 0) continue   // now and then a gap
            val wall = wallOf(b) ?: continue
            val out = wall.oppositeFace
            val up = b.getRelative(BlockFace.UP)
            val what = pool.removeFirst()
            val ok = when (what) {
                "bed" -> {
                    val foot = b.getRelative(out)
                    if (!free(foot)) { pool += "bed"; false } else {
                        ch.set(b, bd("minecraft:${bedColour}_bed[facing=${wall.name.lowercase()},part=head]"))
                        ch.set(foot, bd("minecraft:${bedColour}_bed[facing=${wall.name.lowercase()},part=foot]"))
                        used += b; used += foot
                        if (rnd.nextBoolean()) b.getRelative(wall.oppositeFace).getRelative(if (wall == BlockFace.NORTH || wall == BlockFace.SOUTH) BlockFace.EAST else BlockFace.SOUTH)
                            .let { if (free(it) && wallOf(it) != null) put(it, bd(Material.matchMaterial("${colours.random()}_CANDLE")!!).also { d -> (d as? org.bukkit.block.data.type.Candle)?.let { c -> c.candles = 1; c.isLit = true } }) }
                        true
                    }
                }
                "bookshelf" -> { put(b, bd(Material.BOOKSHELF)); if (rnd.nextBoolean()) put(up, bd(Material.BOOKSHELF)); true }
                "chiseled" -> put(b, bd(Material.CHISELED_BOOKSHELF, out))
                "crafting" -> put(b, bd(Material.CRAFTING_TABLE))
                "furnace" -> put(b, bd(Material.FURNACE, out))
                "smoker" -> put(b, bd(Material.SMOKER, out))
                "blast" -> put(b, bd(Material.BLAST_FURNACE, out))
                "chest" -> put(b, bd(Material.CHEST, out))
                "barrel" -> { put(b, bd(Material.BARREL, BlockFace.UP)); if (rnd.nextBoolean()) put(up, bd("minecraft:candle[candles=${rnd.nextInt(1, 5)},lit=true]")) else if (rnd.nextBoolean()) put(up, bd(pots.random())); true }
                "pot" -> put(b, bd(pots.random()))
                "decorated" -> put(b, bd(Material.DECORATED_POT, out))
                "lantern" -> put(b, bd(Material.matchMaterial(lampKind)!!))
                "candles" -> put(b, bd("minecraft:${colours.random()}_candle[candles=${rnd.nextInt(2, 5)},lit=true]"))
                "campfire" -> put(b, bd("minecraft:campfire[lit=true,signal_fire=false,facing=${out.name.lowercase()}]"))
                "jukebox" -> put(b, bd(Material.JUKEBOX))
                "loom" -> put(b, bd(Material.LOOM, out))
                "cartography" -> put(b, bd(Material.CARTOGRAPHY_TABLE))
                "brewing" -> put(b, bd(Material.BREWING_STAND))
                "cauldron" -> put(b, bd("minecraft:water_cauldron[level=3]"))
                "composter" -> put(b, bd("minecraft:composter[level=${rnd.nextInt(0, 8)}]"))
                "anvil" -> put(b, bd(Material.ANVIL, if (wall == BlockFace.NORTH || wall == BlockFace.SOUTH) BlockFace.EAST else BlockFace.NORTH))
                "grindstone" -> put(b, bd("minecraft:grindstone[face=floor,facing=${out.name.lowercase()}]"))
                "lectern" -> put(b, bd(Material.LECTERN, out))
                "stonecutter" -> put(b, bd(Material.STONECUTTER, out))
                "bush" -> put(b, bd(if (rnd.nextBoolean()) Material.FLOWERING_AZALEA else Material.AZALEA))
                "shelf" -> {
                    val shelf = Material.matchMaterial("${wood}_SHELF") ?: Material.SPRUCE_SHELF
                    put(up, bd(shelf, out)); if (rnd.nextBoolean()) put(b, bd(pots.random())); true
                }
                else -> false
            }
            if (ok) { used += b; last = b; things++ }
        }

        // light: lanterns from the roof, on chains where it is high
        val lamps = ArrayList<Block>()
        val gap = if (big) rnd.nextInt(5, 7) else rnd.nextInt(4, 6)
        for (c in room.filter { solid(it.getRelative(BlockFace.UP)) }.shuffled()) {
            if (lamps.any { near(it, c, gap) } || c in used) continue
            var depth = 0
            var b = c
            while (b.getRelative(BlockFace.DOWN) in room && depth < 10) { b = b.getRelative(BlockFace.DOWN); depth++ }
            if (depth < 2) continue
            val chain = if (depth >= 4 && rnd.nextInt(4) != 0) minOf(depth - 3, rnd.nextInt(1, 4)) else 0
            var at = c
            repeat(chain) { if (at !in used) { put(at, bd(Material.IRON_CHAIN)); at = at.getRelative(BlockFace.DOWN) } }
            put(at, bd("minecraft:$lampKind[hanging=true]"))
            lamps += c
        }
        // the roof: glow berries, spore blossoms, hanging roots
        val roof = room.filter { solid(it.getRelative(BlockFace.UP)) && it !in used && lamps.none { l -> near(l, it, 1) } }.shuffled()
        var blossoms = rnd.nextInt(0, size / 80 + 2)
        for (c in roof.take(size / rnd.nextInt(20, 50) + 1)) {
            if (blossoms-- > 0) { put(c, bd(Material.SPORE_BLOSSOM)); continue }
            val len = rnd.nextInt(1, 4)
            var b = c
            for (i in 1..len) {
                if (b.getRelative(BlockFace.DOWN) !in room) break
                put(b, bd(if (i == len) "minecraft:cave_vines[berries=${rnd.nextBoolean()},age=25]" else "minecraft:cave_vines_plant[berries=${rnd.nextBoolean()}]"))
                b = b.getRelative(BlockFace.DOWN)
            }
        }

        // a garden where there is room: moss and flowers, sometimes a pond, and a tree as high as the roof allows
        var trees = 0
        val gardens = when { big -> rnd.nextInt(1, 3); middling -> 1; else -> if (rnd.nextBoolean()) 1 else 0 }
        repeat(gardens) {
            val g = floors.filter { free(it) && dist(it) > 3.0 && spots.none { s -> near(s, it, 3) } }.maxByOrNull { dist(it) + rnd.nextDouble() * 30 } ?: return@repeat
            val reach = when { big -> rnd.nextInt(2, 4); middling -> rnd.nextInt(1, 3); else -> 1 }
            val patch = floors.filter { free(it) && near(it, g, reach) && it.y == g.y }
            val pond = middling && rnd.nextInt(3) == 0
            for (b in patch) {
                val ground = b.getRelative(BlockFace.DOWN)
                if (!terrain.diggable(ground)) continue
                if (pond && near(b, g, 0) || pond && near(b, g, 1) && rnd.nextInt(3) == 0 && b.x != g.x && b.z == g.z) {
                    ch.set(ground, Material.WATER); if (rnd.nextBoolean()) put(b, bd(Material.LILY_PAD)) else used += b; continue
                }
                ch.set(ground, bd(if (rnd.nextInt(3) == 0) Material.GRASS_BLOCK else Material.MOSS_BLOCK))
                when (rnd.nextInt(9)) {
                    0, 1, 2 -> put(b, bd(Terrain.FLOWERS.random()))
                    3 -> put(b, bd(Material.FERN))
                    4 -> put(b, bd(Material.MOSS_CARPET))
                    5 -> put(b, bd(if (rnd.nextBoolean()) Material.RED_MUSHROOM else Material.BROWN_MUSHROOM))
                    6 -> put(b, bd("minecraft:sweet_berry_bush[age=${rnd.nextInt(1, 4)}]"))
                    7 -> put(b, bd(Material.SHORT_GRASS))
                    else -> used += b
                }
            }
            if (pond) return@repeat
            // the tallest spot in the garden decides the tree
            val spot = patch.filter { terrain.diggable(it.getRelative(BlockFace.DOWN)) }.maxByOrNull { b -> (1..12).takeWhile { b.getRelative(BlockFace.UP, it) in room }.size } ?: return@repeat
            val high = (1..12).takeWhile { spot.getRelative(BlockFace.UP, it) in room }.size
            val kinds = when {
                high >= 9 -> listOf(org.bukkit.TreeType.AZALEA, org.bukkit.TreeType.CHERRY, org.bukkit.TreeType.BIRCH, org.bukkit.TreeType.TREE)
                high >= 6 -> listOf(org.bukkit.TreeType.AZALEA, org.bukkit.TreeType.AZALEA, org.bukkit.TreeType.TREE)
                else -> emptyList()
            }
            if (kinds.isNotEmpty()) {
                if (spot in used) ch.set(spot, Material.AIR)
                ch.set(spot.getRelative(BlockFace.DOWN), bd(Material.ROOTED_DIRT))
                val grew = w.generateTree(spot.location, java.util.Random(), kinds.random(), java.util.function.Predicate<org.bukkit.block.BlockState> { st ->
                    if ((st.block in room && (st.block !in used || st.block == spot)) || st.block == spot.getRelative(BlockFace.DOWN)) ch.set(st.block, st.blockData); false })
                if (grew) trees++ else ch.set(spot, bd(Material.FLOWERING_AZALEA))
            } else ch.set(spot, bd(Material.FLOWERING_AZALEA))
            used += spot
        }

        // light along the walls where it is still dark
        for (b in floors.filter { free(it) && wallOf(it) != null }.shuffled()) {
            if (lamps.any { near(it, b, gap) }) continue
            put(b, bd(if (rnd.nextInt(3) == 0) "minecraft:candle[candles=${rnd.nextInt(1, 5)},lit=true]" else "minecraft:$lampKind[hanging=false]")); lamps += b
        }

        // no dark floor left: hostile mobs only spawn where the block light is 0. The light is worked out here (the
        // world's own light is not updated yet): what lit the room before, and every light put up, spreading through
        // the room's air one level less per block, not through furniture that shuts light out; then a lantern for
        // every dark spot until there is none.
        val level = HashMap<Block, Int>()
        val buckets = Array(16) { ArrayDeque<Block>() }
        fun blocks(b: Block) = (ch.map[b]?.get(2) as? org.bukkit.block.data.BlockData)?.material?.isOccluding == true
        fun seed(b: Block, l: Int) { if (l > (level[b] ?: 0)) { level[b] = l; buckets[l] += b } }
        fun spread() {
            for (l in 15 downTo 2) while (buckets[l].isNotEmpty()) {
                val b = buckets[l].removeFirst()
                if ((level[b] ?: 0) != l) continue
                for (f in listOf(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN)) {
                    val n = b.getRelative(f)
                    if (n in room && !blocks(n)) seed(n, l - 1)
                }
            }
            for (l in 0..1) buckets[l].clear()
        }
        for (b in room) seed(b, b.lightFromBlocks.toInt())
        for (e in ch.map.values) { val l = (e[2] as org.bukkit.block.data.BlockData).lightEmission; if (l > 0) seed(e[0] as Block, l) }
        spread()
        val hopeless = HashSet<Block>()
        var added = 0
        while (added < 200) {
            val dark = floors.firstOrNull { (level[it] ?: 0) == 0 && !blocks(it) && it !in hopeless } ?: break
            // a lantern above the dark spot (hanging from the roof), else on the floor there or beside it
            var lit: Block? = null
            var up = dark
            while (up.getRelative(BlockFace.UP) in room) up = up.getRelative(BlockFace.UP)
            if (up != dark && up.y - dark.y >= 2 && put(up, bd("minecraft:$lampKind[hanging=true]"))) lit = up
            if (lit == null) lit = (listOf(dark) + horizontal.map { dark.getRelative(it) }).firstOrNull { free(it) }
                ?.takeIf { put(it, bd("minecraft:$lampKind[hanging=false]")) }
            if (lit == null) { hopeless += dark; continue }
            seed(lit, if (lampKind == "soul_lantern") 10 else 15)
            spread()
            lamps += lit
            added++
        }
        val darkLeft = floors.count { (level[it] ?: 0) == 0 && !blocks(it) }

        w.playSound(start.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.5f, 0.8f)
        w.playSound(start.location, Sound.BLOCK_CAMPFIRE_CRACKLE, 1.5f, 1f)
        w.spawnParticle(Particle.HAPPY_VILLAGER, start.location.add(0.5, 1.0, 0.5), 60, r / 3.0, 2.0, r / 3.0, 0.0)
        val what = pieces.distinct().joinToString(", ") { when (it) { "longtable" -> "a long table"; "sofa" -> "a sofa corner"; "hearth" -> "a hearth"; "enchanting" -> "an enchanting nook"; else -> "a table" } }
        bar(p, "Home, sweet home ($size blocks of floor, ${wood.replace('_', ' ')}): $what, $things things, ${lamps.size} lights" +
            "${if (gardens > 0) ", a garden" else ""}${if (trees > 0) " with ${if (trees == 1) "a tree" else "$trees trees"}" else ""}" +
            (if (darkLeft == 0) ". No dark corner left for monsters." else ". $darkLeft dark spots it could not reach.") + " /wand undo takes it away.", true)
        return ch.list()
    }

    // --- harvest -------------------------------------------------------------------------------------------

    private val crops = setOf(Material.WHEAT, Material.CARROTS, Material.POTATOES, Material.BEETROOTS, Material.NETHER_WART, Material.COCOA)
    private val tall = setOf(Material.SUGAR_CANE, Material.CACTUS, Material.BAMBOO)

    fun harvest(p: Player, r: Int): List<Array<Any>>? {
        val w = p.world
        val c = p.location.block
        val got = ArrayList<ItemStack>()
        var n = 0
        for (dx in -r..r) for (dz in -r..r) {
            if (dx * dx + dz * dz > r * r) continue
            for (dy in -4..4) {
                val b = w.getBlockAt(c.x + dx, c.y + dy, c.z + dz)
                val m = b.type
                when {
                    m in crops -> {
                        val d = b.blockData as Ageable
                        if (d.age < d.maximumAge) continue
                        got += b.drops
                        val young = d.clone() as Ageable
                        young.age = 0
                        b.setBlockData(young, false)                                         // planted again
                        n++
                    }
                    m == Material.SWEET_BERRY_BUSH -> {
                        val d = b.blockData as Ageable
                        if (d.age < 2) continue
                        got += ItemStack(Material.SWEET_BERRIES, if (d.age == 3) 3 else 2)
                        val young = d.clone() as Ageable
                        young.age = 1
                        b.setBlockData(young, false)
                        n++
                    }
                    m == Material.CAVE_VINES || m == Material.CAVE_VINES_PLANT -> {
                        val d = b.blockData as CaveVinesPlant
                        if (!d.isBerries) continue
                        got += ItemStack(Material.GLOW_BERRIES)
                        val picked = d.clone() as CaveVinesPlant
                        picked.isBerries = false
                        b.setBlockData(picked, false)
                        n++
                    }
                    m == Material.MELON || m == Material.PUMPKIN -> {
                        val stem = if (m == Material.MELON) Material.ATTACHED_MELON_STEM else Material.ATTACHED_PUMPKIN_STEM
                        if (horizontal.none { f -> b.getRelative(f).let { s -> s.type == stem && (s.blockData as Directional).facing == f.oppositeFace } }) continue
                        got += b.drops
                        b.type = Material.AIR                                                // with physics: the stem lets go
                        n++
                    }
                    m in tall -> {
                        // the second from the bottom: cut it and all above, the bottom one grows again
                        val below = b.getRelative(BlockFace.DOWN)
                        if (below.type != m || below.getRelative(BlockFace.DOWN).type == m) continue
                        val stack = ArrayList<Block>()
                        var s = b
                        while (s.type == m && stack.size < 32) { stack += s; s = s.getRelative(BlockFace.UP) }
                        got += ItemStack(m, stack.size)
                        for (t in stack.asReversed()) t.setType(Material.AIR, false)
                        n++
                    }
                }
            }
        }
        if (n == 0) { bar(p, "Nothing ripe within $r blocks", false); return null }
        val total = got.sumOf { it.amount }
        for (left in p.inventory.addItem(*got.toTypedArray()).values) w.dropItemNaturally(p.location, left)
        w.playSound(p.location, Sound.BLOCK_CROP_BREAK, 1.2f, 1f)
        w.playSound(p.location, Sound.ENTITY_ITEM_PICKUP, 1f, 0.8f)
        w.spawnParticle(Particle.HAPPY_VILLAGER, p.location.add(0.0, 0.5, 0.0), 40, r / 2.0, 0.5, r / 2.0, 0.0)
        bar(p, "Harvested $n plants: $total items in your inventory", true)
        return emptyList()
    }

    private fun bar(p: Player, text: String, ok: Boolean) =
        p.sendActionBar(net.kyori.adventure.text.Component.text(text, if (ok) net.kyori.adventure.text.format.NamedTextColor.GOLD else net.kyori.adventure.text.format.NamedTextColor.RED))
}
