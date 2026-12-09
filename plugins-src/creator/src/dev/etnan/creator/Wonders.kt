package dev.etnan.creator

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.FluidCollisionMode
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.TreeType
import org.bukkit.World
import org.bukkit.block.Biome
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.Directional
import org.bukkit.block.data.Levelled
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.Snowable
import org.bukkit.block.data.Waterlogged
import org.bukkit.block.data.type.Farmland
import org.bukkit.block.data.type.SeaPickle
import org.bukkit.block.data.type.Stairs
import org.bukkit.entity.Bee
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.TropicalFish
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * More wand spells for the land and what lives on it. Like the terrain spells they only dig natural ground and plants,
 * only build into air, plants and water, use /wa radius (default 8) and can be undone with /wand undo, except where
 * it says otherwise. Not in the pure worlds, lava or winter.
 *
 *  storm    lightning strikes where you point, and a short local storm around it: rain, clouds, more bolts (no undo)
 *  aurora   northern lights over you for two minutes, seen from far away (no undo)
 *  stairs   point at a mountainside: a staircase cut up into it, 3 wide, with torches, out on the top
 *  forest   a whole forest fit for the biome (radius x 2): trees of all sizes, ferns, grass, mushrooms, berries
 *  garden   a fenced garden at the ground you point at: rows of wheat, carrots, potatoes and beetroot on wet farmland,
 *           water in it, a path round, a gate towards you, lanterns on the corners
 *  reef     point into the sea: a coral reef on the bottom, with fans, sea pickles, seagrass, kelp and tropical fish
 *  meadow   flowers, tall grass and beehives with bees (radius)
 *  gravity  everything natural around where you point (radius) loses its hold and falls like sand: mountains slide
 *           down (no undo: the blocks land somewhere else)
 *  antigravity  the ground around where you point (a ball of radius, natural blocks and trees) comes loose and
 *           rises slowly r + 6 blocks, and stays floating there; mobs and players in it float up too
 *  time     a hundred years go by where you point (radius): crops ripe, saplings grown into trees, cane and cactus
 *           grown, bare dirt grassed over, bricks weathered, young animals grown up
 *  glow     the place you point at lights up softly (invisible light blocks on the ground every 4 blocks; radius)
 *  unglow   puts out every invisible light block around where you point (radius)
 *  herd     point at an animal: all of its kind nearby follow you; then point at a place and they go there
 *  warm     it gets warm where you point: snow and ice melt (a snowy mountain becomes bare stone), the biome loses
 *           its snow. Further away covers more (radius, or a third of the distance, up to 64)
 *  cold     it gets cold: water freezes, lava turns to obsidian, snow settles, the biome turns snowy (same size)
 */
class Wonders(private val plugin: JavaPlugin, private val terrain: Terrain) {

    companion object {
        val SPELLS = listOf("storm", "aurora", "stairs", "forest", "garden", "reef", "meadow", "gravity", "antigravity", "time", "glow", "unglow", "herd", "warm", "cold", "roof", "path", "harvest", "cozy")
        val SIZED = setOf("antigravity", "storm", "forest", "garden", "reef", "meadow", "gravity", "time", "glow", "unglow", "warm", "cold", "harvest", "cozy", "pocket", "rewind")   // pocket: cast in Wand (Pocket.kt), here for its radius
        private val WARM = mapOf("snowy_plains" to "plains", "snowy_taiga" to "taiga", "snowy_slopes" to "meadow", "frozen_peaks" to "stony_peaks",
            "jagged_peaks" to "stony_peaks", "grove" to "taiga", "ice_spikes" to "plains", "frozen_river" to "river", "frozen_ocean" to "ocean",
            "deep_frozen_ocean" to "deep_ocean", "snowy_beach" to "beach")
        private val COLD = mapOf("plains" to "snowy_plains", "sunflower_plains" to "snowy_plains", "meadow" to "snowy_slopes", "taiga" to "snowy_taiga",
            "old_growth_pine_taiga" to "snowy_taiga", "old_growth_spruce_taiga" to "snowy_taiga", "forest" to "grove", "birch_forest" to "grove",
            "stony_peaks" to "frozen_peaks", "windswept_hills" to "snowy_slopes", "windswept_forest" to "grove", "river" to "frozen_river",
            "ocean" to "frozen_ocean", "cold_ocean" to "frozen_ocean", "deep_ocean" to "deep_frozen_ocean", "deep_cold_ocean" to "deep_frozen_ocean",
            "beach" to "snowy_beach", "stony_shore" to "snowy_beach")
        private val HORIZONTAL = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
        private val CORALS = listOf("tube", "brain", "bubble", "fire", "horn")
    }

    private val rnd = Random.Default
    private val herds = HashMap<UUID, Herd>()
    private val works = Works(terrain)

    private class Herd(val mobs: MutableList<UUID>) { var to: Location? = null; var until = 0L; var task: BukkitTask? = null }

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))
    private fun allowed(w: World) = !Pure.isPure(w) && !LavaRise.isLava(w) && !WinterGame.isWinter(w)
    private fun aim(p: Player, range: Double) = p.rayTraceBlocks(range, FluidCollisionMode.NEVER)
    private fun natural(m: Material) = terrain.natural(m)
    private fun soft(b: Block) = terrain.soft(b)
    private fun tt(vararg names: String): List<TreeType> = names.mapNotNull { n -> TreeType.entries.firstOrNull { it.name == n } }
    private fun mat(name: String) = Material.matchMaterial(name)

    /** The spell [spell] (t: the mob pointed at, for herd); the undo list (empty: nothing to undo) or null. */
    fun cast(p: Player, spell: String, radius: Int, t: LivingEntity?): List<Array<Any>>? {
        if (!allowed(p.world)) { bar(p, "The land does not listen here", false); return null }
        val r = radius.coerceIn(3, 24)
        return when (spell) {
            "storm" -> storm(p, r)
            "aurora" -> aurora(p)
            "stairs" -> stairs(p)
            "forest" -> forest(p, r)
            "garden" -> garden(p, r)
            "reef" -> reef(p, r)
            "meadow" -> meadow(p, r)
            "gravity" -> gravity(p, r)
            "antigravity" -> antigravity(p, r)
            "time" -> time(p, r)
            "glow" -> glow(p, r, true)
            "unglow" -> glow(p, r, false)
            "herd" -> herd(p, t)
            "warm" -> climate(p, r, true)
            "cold" -> climate(p, r, false)
            "roof" -> works.roof(p)
            "path" -> works.path(p)
            "harvest" -> works.harvest(p, r)
            "cozy" -> works.cozy(p, r)
            else -> null
        }
    }

    // --- sky ---------------------------------------------------------------------------------------------

    private fun storm(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 160.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val w = hit.world
        val at = hit.location.add(0.5, 1.0, 0.5)
        val safe = Haven.isHaven(w)                                    // no fire in Haven: only the light of it
        if (safe) w.strikeLightningEffect(at) else w.strikeLightning(at)
        var t = 0
        Bukkit.getScheduler().runTaskTimer(plugin, { task ->
            t += 2
            if (t > 120) { task.cancel(); return@runTaskTimer }
            val top = at.clone().add(0.0, 18.0, 0.0)
            w.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, top, 8, r.toDouble(), 1.0, r.toDouble(), 0.0)
            w.spawnParticle(Particle.FALLING_WATER, top, 60, r.toDouble(), 6.0, r.toDouble(), 0.0)
            if (t % 20 == 0) {
                val bolt = at.clone().add(rnd.nextDouble(-r.toDouble(), r.toDouble()), 0.0, rnd.nextDouble(-r.toDouble(), r.toDouble()))
                bolt.y = w.getHighestBlockYAt(bolt).toDouble() + 1
                w.strikeLightningEffect(bolt)
            }
            if (t % 10 == 0) w.playSound(at, Sound.WEATHER_RAIN, 1.5f, 0.8f)
        }, 2L, 2L)
        bar(p, "A storm breaks loose!", true)
        return emptyList()
    }

    private fun aurora(p: Player): List<Array<Any>> {
        val w = p.world
        val c = p.location.clone()
        val y = minOf(w.maxHeight - 8.0, c.y + 40)
        val bands = listOf(Color.fromRGB(0x40FF90), Color.fromRGB(0x30E0D0), Color.fromRGB(0xB060FF))
        var t = 0
        Bukkit.getScheduler().runTaskTimer(plugin, { task ->
            t += 3
            if (t > 120 * 20) { task.cancel(); return@runTaskTimer }
            for ((i, col) in bands.withIndex()) {
                val dust = Particle.DustOptions(col, 3.5f)
                var x = -64.0
                while (x <= 64) {
                    val z = 20 * sin(x / 22 + t * 0.03 + i * 1.7) + i * 8 - 8
                    val h = 4 + 6 * (0.5 + 0.5 * sin(x / 9 + t * 0.05 + i))
                    for (k in 0 until 3) {
                        val yy = y + i * 3 + rnd.nextDouble(0.0, h)
                        w.spawnParticle(Particle.DUST, c.x + x, yy, c.z + z, 1, 0.0, 0.0, 0.0, 0.0, dust, true)
                    }
                    x += 1.8
                }
            }
        }, 1L, 3L)
        w.playSound(c, Sound.BLOCK_AMETHYST_BLOCK_RESONATE, 1.5f, 0.5f)
        bar(p, "Northern lights over you for two minutes. Look up!", true)
        return emptyList()
    }

    // --- cutting and building ----------------------------------------------------------------------------

    private fun stairs(p: Player): List<Array<Any>>? {
        val res = aim(p, 64.0)
        val hit = res?.hitBlock ?: run { bar(p, "Point at a mountainside", false); return null }
        val w = hit.world
        val d = p.location.direction
        val face = if (abs(d.x) > abs(d.z)) (if (d.x > 0) BlockFace.EAST else BlockFace.WEST) else (if (d.z > 0) BlockFace.SOUTH else BlockFace.NORTH)
        val dir = face.direction
        val side = Vector(-dir.z, 0.0, dir.x)
        val sideFace = HORIZONTAL.first { it.direction == side }
        val front = hit.getRelative(res.hitBlockFace ?: face.oppositeFace)
        var floorY = front.y
        for (k in 0 until 30) { if (!soft(w.getBlockAt(front.x, floorY - 1, front.z))) break; floorY-- }
        val stone = when {
            hit.type == Material.DEEPSLATE -> "minecraft:cobbled_deepslate_stairs"
            hit.type.name.contains("SANDSTONE") || hit.type == Material.SAND -> "minecraft:sandstone_stairs"
            hit.type == Material.BLACKSTONE || Tag.BASE_STONE_NETHER.isTagged(hit.type) -> "minecraft:blackstone_stairs"
            hit.type == Material.STONE -> "minecraft:stone_stairs"
            else -> "minecraft:cobblestone_stairs"
        }
        val step = Bukkit.createBlockData("$stone[facing=${face.name.lowercase()},half=bottom]")
        val ch = Terrain.Changes()
        // start where the mountain begins
        var x = front.x; var z = front.z
        for (k in 0 until 64) { if (!soft(w.getBlockAt(x + dir.blockX, floorY, z + dir.blockZ))) break; x += dir.blockX; z += dir.blockZ }
        var out = 0
        for (i in 1..160) {
            x += dir.blockX; z += dir.blockZ
            val feet = floorY + i
            if (feet + 3 >= w.maxHeight) break
            var cut = 0
            for (o in -1..1) {
                val sx = x + side.blockX * o; val sz = z + side.blockZ * o
                val s = w.getBlockAt(sx, feet - 1, sz)
                if (terrain.diggable(s) || s.isLiquid) { ch.set(s, step); if (!s.type.isAir) cut++ }
                for (h in 0..3) {
                    val b = w.getBlockAt(sx, feet + h, sz)
                    if (!b.type.isAir && terrain.diggable(b)) { ch.set(b, Material.AIR); cut++ }
                }
            }
            if (i % 6 == 0) {                                              // a torch on the wall
                val wall = w.getBlockAt(x + side.blockX * 2, feet + 1, z + side.blockZ * 2)
                val air = w.getBlockAt(x + side.blockX, feet + 1, z + side.blockZ)
                if (wall.type.isOccluding && air.type.isAir) ch.set(air, Bukkit.createBlockData("minecraft:wall_torch[facing=${sideFace.oppositeFace.name.lowercase()}]"))
            }
            val ground = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES)
            if (ground < feet && cut == 0) { if (++out >= 2) break } else out = 0
        }
        if (ch.map.isEmpty()) { bar(p, "No mountain to cut stairs into here", false); return null }
        w.playSound(hit.location, Sound.BLOCK_STONE_BREAK, 1.5f, 0.6f)
        bar(p, "A staircase up the mountain. /wand undo fills it in.", true)
        return ch.list()
    }

    private fun treesFor(b: Biome, nether: Boolean): List<TreeType> {
        if (nether) return tt("CRIMSON_FUNGUS", "WARPED_FUNGUS")
        val n = b.key.key
        return when {
            "birch" in n -> tt("BIRCH", "BIRCH", "TALL_BIRCH")
            "dark" in n -> tt("DARK_OAK", "DARK_OAK", "TREE", "BIG_TREE")
            "pale" in n -> tt("PALE_OAK", "PALE_OAK_CREAKING")
            "taiga" in n || "grove" in n || "snowy" in n -> tt("REDWOOD", "REDWOOD", "TALL_REDWOOD", "MEGA_REDWOOD", "MEGA_PINE")
            "jungle" in n -> tt("SMALL_JUNGLE", "JUNGLE", "COCOA_TREE", "JUNGLE_BUSH")
            "savanna" in n -> tt("ACACIA", "ACACIA", "TREE")
            "cherry" in n -> tt("CHERRY")
            "mangrove" in n -> tt("MANGROVE", "TALL_MANGROVE")
            "swamp" in n -> tt("SWAMP")
            else -> tt("TREE", "TREE", "BIRCH", "BIG_TREE", "TREE")
        }.ifEmpty { tt("TREE") }
    }

    private fun forest(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val w = hit.world
        val big = (r * 2).coerceIn(6, 40)
        val nether = w.environment == World.Environment.NETHER
        val kinds = treesFor(w.getBiome(hit.location), nether)
        val taiga = kinds.any { it.name.contains("REDWOOD") }
        val ch = Terrain.Changes()
        val placed = ArrayList<Block>()
        val tries = (big * big * Math.PI / 22).toInt()
        for (k in 0 until tries) {
            val dx = rnd.nextInt(-big, big + 1); val dz = rnd.nextInt(-big, big + 1)
            if (dx * dx + dz * dz > big * big) continue
            val g = terrain.surface(w, hit.x + dx, hit.z + dz, hit.y + 24, hit.y - 24) ?: continue
            val ok = if (nether) Tag.NYLIUM.isTagged(g.type) else Tag.DIRT.isTagged(g.type)
            if (!ok || placed.any { abs(it.x - g.x) < 4 && abs(it.z - g.z) < 4 }) continue
            val at = g.getRelative(BlockFace.UP)
            if (!soft(at) || Tag.LOGS.isTagged(at.type) || Tag.LEAVES.isTagged(at.type)) continue
            if (!at.type.isAir) ch.set(at, Material.AIR)
            val grew = w.generateTree(at.location, java.util.Random(), kinds.random(rnd),
                java.util.function.Predicate<org.bukkit.block.BlockState> { st -> if (soft(st.block)) ch.set(st.block, st.blockData); false })
            if (grew || ch.map.containsKey(at.getRelative(BlockFace.UP))) placed += g
        }
        // the undergrowth
        for (dx in -big..big) for (dz in -big..big) {
            if (dx * dx + dz * dz > big * big || rnd.nextInt(100) >= 28) continue
            val g = terrain.surface(w, hit.x + dx, hit.z + dz, hit.y + 24, hit.y - 24) ?: continue
            val a = g.getRelative(BlockFace.UP)
            if (!a.type.isAir) continue
            if (nether) { if (Tag.NYLIUM.isTagged(g.type)) ch.set(a, if (g.type == Material.WARPED_NYLIUM) Material.WARPED_ROOTS else Material.CRIMSON_ROOTS); continue }
            if (g.type != Material.GRASS_BLOCK && g.type != Material.PODZOL) continue
            if (taiga && rnd.nextInt(5) == 0) ch.set(g, Material.PODZOL)
            ch.set(a, when (rnd.nextInt(20)) {
                0 -> if (taiga) Bukkit.createBlockData("minecraft:sweet_berry_bush[age=3]") else Material.BROWN_MUSHROOM.createBlockData()
                1 -> Material.RED_MUSHROOM.createBlockData()
                in 2..8 -> Material.FERN.createBlockData()
                else -> Material.SHORT_GRASS.createBlockData()
            })
        }
        if (placed.isEmpty() && ch.map.isEmpty()) { bar(p, "No ground for trees here", false); return null }
        w.playSound(hit.location, Sound.BLOCK_AZALEA_LEAVES_PLACE, 1.5f, 0.6f)
        w.spawnParticle(Particle.COMPOSTER, hit.location.add(0.5, 2.0, 0.5), 200, big / 2.0, 2.0, big / 2.0, 0.0)
        bar(p, "A forest of ${placed.size} trees grows up. /wand undo clears it.", true)
        return ch.list()
    }

    private fun garden(p: Player, r: Int): List<Array<Any>>? {
        val res = aim(p, 64.0)
        val hit = res?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        if (res.hitBlockFace != BlockFace.UP) { bar(p, "Point at the top of the ground", false); return null }
        val w = hit.world
        val half = r.coerceIn(3, 12)
        val y0 = hit.y
        val ch = Terrain.Changes()
        val crops = listOf(Material.WHEAT, Material.CARROTS, Material.POTATOES, Material.BEETROOTS)
        val toP = p.location.toVector().subtract(hit.location.toVector())
        val gateSide = if (abs(toP.x) > abs(toP.z)) (if (toP.x > 0) BlockFace.EAST else BlockFace.WEST) else (if (toP.z > 0) BlockFace.SOUTH else BlockFace.NORTH)
        val fences = ArrayList<Block>()
        val edge = half + 2
        for (dx in -edge..edge) for (dz in -edge..edge) {
            val x = hit.x + dx; val z = hit.z + dz
            val ring = maxOf(abs(dx), abs(dz))
            val ground = w.getBlockAt(x, y0, z)
            if (!terrain.diggable(ground) && !ground.isLiquid) continue
            for (h in 1..4) { val b = w.getBlockAt(x, y0 + h, z); if (!b.type.isAir && terrain.diggable(b)) ch.set(b, Material.AIR) }
            val below = w.getBlockAt(x, y0 - 1, z)
            if (soft(below) || below.isLiquid) ch.set(below, Material.DIRT)
            when {
                ring <= half -> {
                    if (Math.floorMod(dx, 9) == 0 && Math.floorMod(dz, 9) == 0) { ch.set(ground, Material.WATER); continue }
                    val fl = Material.FARMLAND.createBlockData() as Farmland
                    fl.moisture = fl.maximumMoisture
                    ch.set(ground, fl)
                    val crop = crops[Math.floorMod((dz + half) / 2, crops.size)].createBlockData() as Ageable
                    crop.age = rnd.nextInt(0, crop.maximumAge + 1)
                    ch.set(w.getBlockAt(x, y0 + 1, z), crop)
                }
                ring == half + 1 -> ch.set(ground, Material.DIRT_PATH)
                else -> {
                    ch.set(ground, Material.GRASS_BLOCK)
                    val f = w.getBlockAt(x, y0 + 1, z)
                    val mid = when (gateSide) { BlockFace.EAST -> dx == edge && dz == 0; BlockFace.WEST -> dx == -edge && dz == 0
                        BlockFace.SOUTH -> dz == edge && dx == 0; else -> dz == -edge && dx == 0 }
                    if (mid) {
                        val g = Material.OAK_FENCE_GATE.createBlockData() as Directional
                        g.facing = gateSide
                        ch.set(f, g)
                    } else { ch.set(f, Material.OAK_FENCE); fences += f }
                    if (abs(dx) == edge && abs(dz) == edge) ch.set(w.getBlockAt(x, y0 + 2, z), Material.LANTERN)
                }
            }
        }
        for (f in fences) {                                                // join the fence up
            val d = f.blockData as MultipleFacing
            for (face in HORIZONTAL) { val n = f.getRelative(face).type; d.setFace(face, n == Material.OAK_FENCE || n == Material.OAK_FENCE_GATE) }
            ch.set(f, d)
        }
        val corner = w.getBlockAt(hit.x - half - 1, y0 + 1, hit.z - half - 1)
        if (corner.type.isAir) ch.set(corner, Material.COMPOSTER)
        w.playSound(hit.location, Sound.ITEM_HOE_TILL, 1.5f, 0.8f)
        bar(p, "A garden ${half * 2 + 1} wide. /wand undo takes it away.", true)
        return ch.list()
    }

    // --- life --------------------------------------------------------------------------------------------

    private fun reef(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point into the sea, at the bottom", false); return null }
        if (hit.getRelative(BlockFace.UP).type != Material.WATER) { bar(p, "Point into the sea, at the bottom", false); return null }
        val w = hit.world
        val ch = Terrain.Changes()
        val water = ArrayList<Location>()
        for (dx in -r..r) for (dz in -r..r) {
            val d = sqrt((dx * dx + dz * dz).toDouble())
            if (d > r) continue
            val x = hit.x + dx; val z = hit.z + dz
            var floorY = Int.MIN_VALUE
            for (y in hit.y + 12 downTo hit.y - 16) {
                val b = w.getBlockAt(x, y, z)
                if (b.type == Material.WATER || b.type == Material.SEAGRASS || b.type == Material.TALL_SEAGRASS || b.type == Material.KELP || b.type == Material.KELP_PLANT) continue
                if (w.getBlockAt(x, y + 1, z).type == Material.WATER) floorY = y
                break
            }
            if (floorY == Int.MIN_VALUE) continue
            val color = CORALS[Math.floorMod((x / 3) * 7 + (z / 3) * 13, CORALS.size)]
            val h = (2.5 * (1 - d / r) + rnd.nextDouble(-0.5, 1.2)).roundToInt().coerceAtLeast(0)
            var top = floorY
            for (k in 1..h) {
                val b = w.getBlockAt(x, floorY + k, z)
                if (b.type != Material.WATER || w.getBlockAt(x, floorY + k + 2, z).type != Material.WATER) break
                ch.set(b, Bukkit.createBlockData("minecraft:${color}_coral_block")); top = floorY + k
            }
            val a = w.getBlockAt(x, top + 1, z)
            if (a.type != Material.WATER && a.type != Material.SEAGRASS) continue
            water += a.location.add(0.5, 0.5, 0.5)
            when (rnd.nextInt(100)) {
                in 0..29 -> ch.set(a, Bukkit.createBlockData("minecraft:${CORALS.random(rnd)}_coral[waterlogged=true]"))
                in 30..49 -> ch.set(a, Bukkit.createBlockData("minecraft:${CORALS.random(rnd)}_coral_fan[waterlogged=true]"))
                in 50..57 -> { val sp = Material.SEA_PICKLE.createBlockData() as SeaPickle; sp.pickles = rnd.nextInt(1, 5); sp.isWaterlogged = true; ch.set(a, sp) }
                in 58..72 -> ch.set(a, Material.SEAGRASS)
                in 73..77 -> {                                         // kelp up towards the surface
                    var k = a
                    while (k.getRelative(BlockFace.UP).type == Material.WATER && k.getRelative(BlockFace.UP, 2).type == Material.WATER) { ch.set(k, Material.KELP_PLANT); k = k.getRelative(BlockFace.UP) }
                    ch.set(k, Material.KELP)
                }
            }
        }
        if (ch.map.isEmpty()) { bar(p, "No sea floor here", false); return null }
        for (i in 0 until minOf(water.size, 8 + r)) {
            w.spawn(water.random(rnd), TropicalFish::class.java) { f ->
                f.pattern = TropicalFish.Pattern.entries.random(rnd)
                f.bodyColor = org.bukkit.DyeColor.entries.random(rnd)
                f.patternColor = org.bukkit.DyeColor.entries.random(rnd)
            }
        }
        w.playSound(hit.location, Sound.AMBIENT_UNDERWATER_LOOP_ADDITIONS_RARE, 1.5f, 1f)
        w.spawnParticle(Particle.BUBBLE_COLUMN_UP, hit.location.add(0.5, 1.0, 0.5), 120, r / 2.0, 1.0, r / 2.0, 0.1)
        bar(p, "A coral reef grows on the bottom. /wand undo takes it away (the fish stay).", true)
        return ch.list()
    }

    private fun tall(m: Material, lower: Block, ch: Terrain.Changes) {
        val up = lower.getRelative(BlockFace.UP)
        if (!up.type.isAir) { ch.set(lower, Material.SHORT_GRASS); return }
        val lo = m.createBlockData() as Bisected; lo.half = Bisected.Half.BOTTOM
        val hi = m.createBlockData() as Bisected; hi.half = Bisected.Half.TOP
        ch.set(lower, lo); ch.set(up, hi)
    }

    private fun meadow(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val w = hit.world
        val ch = Terrain.Changes()
        val flowers = Terrain.FLOWERS + listOfNotNull(mat("PINK_PETALS"), mat("WILDFLOWERS"))
        val grass = ArrayList<Block>()
        for (dx in -r..r) for (dz in -r..r) {
            if (dx * dx + dz * dz > r * r) continue
            val g = terrain.surface(w, hit.x + dx, hit.z + dz, hit.y + 16, hit.y - 16) ?: continue
            if (g.type == Material.DIRT || g.type == Material.COARSE_DIRT) ch.set(g, Material.GRASS_BLOCK)
            if (g.type != Material.GRASS_BLOCK) continue
            val a = g.getRelative(BlockFace.UP)
            if (!a.type.isAir && !(a.isReplaceable && !a.isLiquid)) continue
            grass += g
            when (rnd.nextInt(100)) {
                in 0..34 -> ch.set(a, flowers.random(rnd))
                in 35..59 -> ch.set(a, Material.SHORT_GRASS)
                in 60..67 -> tall(Material.TALL_GRASS, a, ch)
                in 68..72 -> tall(listOf(Material.LILAC, Material.PEONY, Material.ROSE_BUSH, Material.SUNFLOWER).random(rnd), a, ch)
            }
        }
        if (grass.isEmpty()) { bar(p, "No grass here for a meadow", false); return null }
        val hives = minOf(3, 1 + r / 8)
        for (k in 0 until hives) {
            val g = grass.random(rnd)
            val a = g.getRelative(BlockFace.UP)
            val hive = Bukkit.createBlockData("minecraft:beehive[facing=${HORIZONTAL.random(rnd).name.lowercase()},honey_level=${rnd.nextInt(0, 6)}]")
            ch.set(a, hive)
            if (a.getRelative(BlockFace.UP).type != Material.AIR) ch.set(a.getRelative(BlockFace.UP), Material.AIR)
            for (b in 0 until 3) w.spawn(a.location.add(0.5, 1.3, 0.5), Bee::class.java) { bee -> bee.hive = a.location }
        }
        w.playSound(hit.location, Sound.ENTITY_BEE_POLLINATE, 1.5f, 1f)
        w.spawnParticle(Particle.CHERRY_LEAVES, hit.location.add(0.5, 2.0, 0.5), 120, r / 2.0, 1.0, r / 2.0, 0.0)
        bar(p, "A meadow in bloom, with $hives beehive${if (hives > 1) "s" else ""}. /wand undo takes it away (the bees stay).", true)
        return ch.list()
    }

    private fun gravity(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point at a mountain", false); return null }
        val w = hit.world
        val c = hit.location.toVector().add(Vector(0.5, 0.5, 0.5))
        val blocks = ArrayList<Block>()
        for (dx in -r..r) for (dy in -r..r) for (dz in -r..r) {
            if (dx * dx + dy * dy + dz * dz > r * r) continue
            val b = w.getBlockAt(hit.x + dx, hit.y + dy, hit.z + dz)
            if (natural(b.type) || Tag.LOGS.isTagged(b.type) || Tag.LEAVES.isTagged(b.type)) blocks += b
        }
        if (blocks.isEmpty()) { bar(p, "Nothing here to fall", false); return null }
        blocks.sortBy { it.location.toVector().distanceSquared(c) }
        val fall = blocks.take(4000).sortedBy { it.y }
        for (b in fall) {
            val d = b.blockData
            b.setBlockData(Material.AIR.createBlockData(), false)
            @Suppress("DEPRECATION") val fb = w.spawnFallingBlock(b.location.add(0.5, 0.0, 0.5), d)
            fb.dropItem = false
            fb.setHurtEntities(true)
            val out = b.location.toVector().add(Vector(0.5, 0.0, 0.5)).subtract(c).setY(0)
            if (out.lengthSquared() > 1e-6) fb.velocity = out.normalize().multiply(rnd.nextDouble(0.05, 0.25))
        }
        w.playSound(hit.location, Sound.BLOCK_GRAVEL_BREAK, 3f, 0.4f)
        w.playSound(hit.location, Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 0.4f)
        bar(p, "${fall.size} blocks come down! (This one cannot be undone.)", true)
        return emptyList()
    }

    private fun antigravity(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val w = hit.world
        val lift = r + 6
        val blocks = ArrayList<Block>()
        for (dx in -r..r) for (dy in -r..r) for (dz in -r..r) {
            if (dx * dx + dy * dy + dz * dz > r * r) continue
            val b = w.getBlockAt(hit.x + dx, hit.y + dy, hit.z + dz)
            if (b.y + lift >= w.maxHeight - 1) continue
            if (natural(b.type) || Tag.LOGS.isTagged(b.type) || Tag.LEAVES.isTagged(b.type) || (soft(b) && !b.type.isAir)) blocks += b
        }
        if (blocks.isEmpty()) { bar(p, "Nothing here to lift", false); return null }
        val moving = blocks.toHashSet()
        // where they come to rest: only into air and plants (or where another lifted block was)
        val dest = blocks.mapNotNull { b ->
            val t = b.getRelative(0, lift, 0)
            if (t in moving || soft(t) || t.isLiquid) Triple(b, t, b.blockData.clone()) else null
        }
        val ch = Terrain.Changes()
        val out = ArrayList<Array<Any>>()
        val placedAt = HashMap<Block, Array<Any>>()
        for ((_, t, d) in dest) {                                     // recorded now, put in place when they arrive
            val e = arrayOf<Any>(t, t.blockData.clone(), d)            // what was there first (still there now)
            placedAt[t] = e
        }
        val shown = ArrayList<org.bukkit.entity.BlockDisplay>()
        val showAll = dest.size <= 2500
        for ((b, _, d) in dest) {
            if (showAll || !b.getRelative(BlockFace.UP).type.isSolid || rnd.nextInt(4) == 0) shown += w.spawn(b.location, org.bukkit.entity.BlockDisplay::class.java) { x ->
                x.block = d; x.isPersistent = false; x.teleportDuration = 59
            }
        }
        for (b in blocks) ch.set(b, Material.AIR)
        out.addAll(ch.list().filter { it[0] !in placedAt })
        out.addAll(placedAt.values)
        for (e in w.getNearbyEntities(hit.location, r + 1.0, r + 1.0, r + 1.0)) if (e is LivingEntity)
            e.addPotionEffect(org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.LEVITATION, 70, 1, false, true))
        Bukkit.getScheduler().runTaskLater(plugin, Runnable { for (x in shown) if (x.isValid) x.teleport(x.location.add(0.0, lift.toDouble(), 0.0)) }, 2L)
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            for ((_, t, d) in dest) if (soft(t) || t.isLiquid || t.type.isAir) t.setBlockData(d, false)
            for (x in shown) x.remove()
            for (e in w.getNearbyEntities(hit.location.clone().add(0.0, lift.toDouble(), 0.0), r + 2.0, r + 2.0, r + 2.0))
                if (e is LivingEntity) { e.removePotionEffect(org.bukkit.potion.PotionEffectType.LEVITATION); e.addPotionEffect(org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.SLOW_FALLING, 200, 0, false, true)) }
            w.playSound(hit.location.clone().add(0.0, lift.toDouble(), 0.0), Sound.BLOCK_BEACON_POWER_SELECT, 1.5f, 1.4f)
        }, 64L)
        w.playSound(hit.location, Sound.BLOCK_BEACON_ACTIVATE, 2f, 0.5f)
        w.playSound(hit.location, Sound.BLOCK_ROOTED_DIRT_BREAK, 2f, 0.4f)
        w.spawnParticle(Particle.REVERSE_PORTAL, hit.location.add(0.5, 0.0, 0.5), 300, r.toDouble(), r / 2.0, r.toDouble(), 0.05)
        bar(p, "The ground lets go and rises ${lift} blocks… /wand undo puts it back.", true)
        return out
    }

    // --- time, light, animals ----------------------------------------------------------------------------

    private fun saplingTree(m: Material): TreeType? = when (m) {
        Material.OAK_SAPLING -> if (rnd.nextInt(4) == 0) TreeType.BIG_TREE else TreeType.TREE
        Material.BIRCH_SAPLING -> TreeType.BIRCH
        Material.SPRUCE_SAPLING -> TreeType.REDWOOD
        Material.JUNGLE_SAPLING -> TreeType.SMALL_JUNGLE
        Material.ACACIA_SAPLING -> TreeType.ACACIA
        Material.DARK_OAK_SAPLING -> TreeType.DARK_OAK
        Material.CHERRY_SAPLING -> TreeType.CHERRY
        Material.MANGROVE_PROPAGULE -> TreeType.MANGROVE
        else -> tt("PALE_OAK").firstOrNull()?.takeIf { m.name == "PALE_OAK_SAPLING" }
    }

    private fun time(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 96.0)?.hitBlock ?: run { bar(p, "Point at what should grow old", false); return null }
        val w = hit.world
        val ch = Terrain.Changes()
        val saplings = ArrayList<Block>()
        for (dx in -r..r) for (dy in -r..r) for (dz in -r..r) {
            if (dx * dx + dz * dz > r * r) continue
            val b = w.getBlockAt(hit.x + dx, hit.y + dy, hit.z + dz)
            val m = b.type
            if (m.isAir) continue
            val d = b.blockData
            when {
                Tag.SAPLINGS.isTagged(m) || m == Material.MANGROVE_PROPAGULE -> saplings += b
                d is Ageable && d.age < d.maximumAge && m != Material.KELP && m != Material.FIRE && m != Material.SUGAR_CANE && m != Material.CACTUS
                    && m != Material.BAMBOO && m != Material.FROSTED_ICE -> { d.age = d.maximumAge; ch.set(b, d) }
                m == Material.SUGAR_CANE || m == Material.CACTUS -> if (b.getRelative(BlockFace.DOWN).type != m) {
                    var up = b.getRelative(BlockFace.UP)
                    for (k in 0 until 2) { if (!up.type.isAir && up.type != m) break; if (up.type.isAir) ch.set(up, m); up = up.getRelative(BlockFace.UP) }
                }
                m == Material.DIRT && b.getRelative(BlockFace.UP).type.isAir -> ch.set(b, Material.GRASS_BLOCK)
                rnd.nextInt(100) < 35 -> terrain.older(d)?.let { ch.set(b, it) }
            }
            if (natural(m) && b.getRelative(BlockFace.UP).type.isAir && m != Material.GRASS_BLOCK && rnd.nextInt(20) == 0) ch.set(b.getRelative(BlockFace.UP), Material.MOSS_CARPET)
        }
        var trees = 0
        for (s in saplings) {
            val type = saplingTree(s.type) ?: continue
            val old = s.blockData
            ch.set(s, Material.AIR)
            val grew = w.generateTree(s.location, java.util.Random(), type,
                java.util.function.Predicate<org.bukkit.block.BlockState> { st -> if (soft(st.block)) ch.set(st.block, st.blockData); false })
            if (grew) trees++ else ch.set(s, old)
        }
        var grown = 0
        for (e in w.getNearbyEntities(hit.location, r.toDouble(), r.toDouble(), r.toDouble())) {
            if (e is org.bukkit.entity.Ageable && !e.isAdult) { e.setAdult(); grown++ }
        }
        w.playSound(hit.location, Sound.BLOCK_BEACON_POWER_SELECT, 1.2f, 0.5f)
        w.spawnParticle(Particle.ENCHANT, hit.location.add(0.5, 1.5, 0.5), 300, r / 2.0, r / 2.0, r / 2.0, 0.5)
        bar(p, "A hundred years go by… $trees trees, ${ch.map.size} blocks changed, $grown young ones grown up. /wand undo turns time back (not the animals).", true)
        return ch.list()
    }

    private fun glow(p: Player, r: Int, on: Boolean): List<Array<Any>>? {
        val hit = aim(p, 96.0)?.hitBlock ?: run { bar(p, "Point at the place", false); return null }
        val w = hit.world
        val ch = Terrain.Changes()
        for (dx in -r..r) for (dy in -r..r) for (dz in -r..r) {
            if (dx * dx + dy * dy + dz * dz > r * r) continue
            val b = w.getBlockAt(hit.x + dx, hit.y + dy, hit.z + dz)
            if (!on) {
                if (b.type == Material.LIGHT) ch.set(b, if ((b.blockData as Waterlogged).isWaterlogged) Material.WATER else Material.AIR)
                continue
            }
            if (Math.floorMod(b.x, 4) != 0 || Math.floorMod(b.z, 4) != 0) continue
            val inWater = b.type == Material.WATER && (b.blockData as Levelled).level == 0
            if (!b.type.isAir && !inWater) continue
            if (!b.getRelative(BlockFace.DOWN).type.isSolid) continue
            ch.set(b, Bukkit.createBlockData("minecraft:light[level=13,waterlogged=$inWater]"))
        }
        if (ch.map.isEmpty()) { bar(p, if (on) "Nowhere here to put light" else "No glow here to put out", false); return null }
        w.playSound(hit.location, if (on) Sound.BLOCK_AMETHYST_BLOCK_CHIME else Sound.BLOCK_CANDLE_EXTINGUISH, 1.5f, 1f)
        w.spawnParticle(if (on) Particle.GLOW else Particle.SMOKE, hit.location.add(0.5, 1.0, 0.5), 80, r / 2.0, r / 3.0, r / 2.0, 0.0)
        bar(p, if (on) "${ch.map.size} soft lights. /wa unglow (or /wand undo) puts them out." else "${ch.map.size} lights put out.", true)
        return ch.list()
    }

    private fun herd(p: Player, t: LivingEntity?): List<Array<Any>>? {
        val h = herds[p.uniqueId]
        if (t is Mob && t !is org.bukkit.entity.Monster) {
            h?.task?.cancel()
            val petKey = NamespacedKey(plugin, "pet_owner")
            val mine = t.world.getNearbyEntities(t.location, 48.0, 24.0, 48.0)
                .filterIsInstance<Mob>().filter { it.type == t.type && it.isValid }
                .filter { it.persistentDataContainer.get(petKey, PersistentDataType.STRING).let { o -> o == null || o == p.uniqueId.toString() } }
                .sortedBy { it.location.distanceSquared(t.location) }.take(64)
            val herd = Herd(mine.map { it.uniqueId }.toMutableList())
            herd.until = System.currentTimeMillis() + 180_000
            herds[p.uniqueId] = herd
            herd.task = Bukkit.getScheduler().runTaskTimer(plugin, Runnable { lead(p.uniqueId) }, 1L, 10L)
            for (m in mine) m.world.spawnParticle(Particle.NOTE, m.location.add(0.0, m.height + 0.3, 0.0), 1)
            p.playSound(p.location, Sound.ITEM_GOAT_HORN_SOUND_0, 1f, 1f)
            bar(p, "${mine.size} ${t.type.name.lowercase().replace('_', ' ')} follow you. Point at a place and cast to send them there.", true)
            return emptyList()
        }
        if (h == null) { bar(p, "Point at an animal first", false); return null }
        val dest = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point at the place they should go", false); return null }
        h.to = dest.location.add(0.5, 1.0, 0.5)
        h.until = System.currentTimeMillis() + 60_000
        p.playSound(p.location, Sound.ITEM_GOAT_HORN_SOUND_1, 1f, 1f)
        bar(p, "Off they go!", true)
        return emptyList()
    }

    private fun lead(id: UUID) {
        val h = herds[id] ?: return
        val p = Bukkit.getPlayer(id)
        if (p == null || System.currentTimeMillis() > h.until) { h.task?.cancel(); herds.remove(id); return }
        val to = h.to
        var there = 0
        val live = h.mobs.mapNotNull { Bukkit.getEntity(it) as? Mob }.filter { it.isValid }
        for ((i, m) in live.withIndex()) {
            if (to == null) {
                if (m.world != p.world) continue
                if (m.location.distanceSquared(p.location) > 16) m.pathfinder.moveTo(p.location, 1.25)
            } else {
                if (m.world != to.world) continue
                val spot = to.clone().add((i % 5 - 2) * 1.2, 0.0, (i / 5 % 5 - 2) * 1.2)
                if (m.location.distanceSquared(spot) > 4) m.pathfinder.moveTo(spot, 1.25) else there++
            }
        }
        if (to != null && there >= live.size) { h.task?.cancel(); herds.remove(id); p.sendActionBar(Component.text("The herd is there.", NamedTextColor.GOLD)) }
    }

    // --- climate -----------------------------------------------------------------------------------------

    private fun climate(p: Player, r: Int, warm: Boolean): List<Array<Any>>? {
        val hit = p.rayTraceBlocks(320.0, FluidCollisionMode.ALWAYS)?.hitBlock ?: run { bar(p, "Point at the land", false); return null }
        val w = hit.world
        if (w.environment != World.Environment.NORMAL) { bar(p, "There is no weather here", false); return null }
        val big = maxOf(r.toDouble(), p.location.distance(hit.location) / 3).coerceAtMost(64.0).roundToInt()
        val ch = Terrain.Changes()
        val registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME)
        val map = if (warm) WARM else COLD
        val oldBiomes = HashMap<Triple<Int, Int, Int>, Biome>()
        for (dx in -big..big) for (dz in -big..big) {
            if (dx * dx + dz * dz > big * big) continue
            val x = hit.x + dx; val z = hit.z + dz
            val topY = w.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE)
            if (warm) {
                for (y in topY downTo maxOf(w.minHeight, topY - 16)) {
                    val b = w.getBlockAt(x, y, z)
                    when (b.type) {
                        Material.SNOW, Material.POWDER_SNOW -> ch.set(b, Material.AIR)
                        Material.SNOW_BLOCK -> {
                            val below = b.getRelative(BlockFace.DOWN).type
                            ch.set(b, if (Tag.DIRT.isTagged(below)) (if (b.getRelative(BlockFace.UP).type.isAir) Material.GRASS_BLOCK else Material.DIRT) else Material.STONE)
                        }
                        Material.ICE, Material.PACKED_ICE, Material.BLUE_ICE, Material.FROSTED_ICE -> ch.set(b, Material.WATER)
                        else -> {
                            val d = b.blockData
                            if (d is Snowable && d.isSnowy) { d.isSnowy = false; ch.set(b, d) }
                        }
                    }
                }
            } else {
                val b = w.getBlockAt(x, topY, z)
                val above = b.getRelative(BlockFace.UP)
                when {
                    b.type == Material.WATER -> if ((b.blockData as Levelled).level == 0) ch.set(b, Material.ICE)
                    b.type == Material.LAVA -> ch.set(b, if ((b.blockData as Levelled).level == 0) Material.OBSIDIAN else Material.COBBLESTONE)
                    b.type == Material.SNOW -> {}
                    b.isReplaceable && !b.isLiquid -> if (b.getRelative(BlockFace.DOWN).type.isOccluding) ch.set(b, Material.SNOW)
                    (b.type.isOccluding || Tag.LEAVES.isTagged(b.type)) && above.type.isAir -> {
                        ch.set(above, Bukkit.createBlockData("minecraft:snow[layers=${if (rnd.nextInt(3) == 0) 2 else 1}]"))
                        val d = b.blockData
                        if (d is Snowable) { d.isSnowy = true; ch.set(b, d) }
                    }
                }
            }
            // the biome, so that the snow keeps away (or keeps falling)
            var y = maxOf(w.minHeight, topY - 24)
            while (y <= minOf(w.maxHeight - 1, topY + 32)) {
                val now = w.getBiome(x, y, z)
                val to = map[now.key.key]?.let { registry.get(NamespacedKey.minecraft(it)) }
                if (to != null) { oldBiomes.putIfAbsent(Triple(x, y, z), now); w.setBiome(x, y, z, to) }
                y += 4
            }
        }
        refresh(w, hit.x, hit.z, big)
        if (ch.map.isEmpty() && oldBiomes.isEmpty()) { bar(p, if (warm) "Nothing here to melt" else "Nothing here to freeze", false); return null }
        w.spawnParticle(if (warm) Particle.CLOUD else Particle.SNOWFLAKE, hit.location.add(0.5, 3.0, 0.5), 300, big / 2.0, 3.0, big / 2.0, 0.02)
        w.playSound(hit.location, if (warm) Sound.BLOCK_FIRE_EXTINGUISH else Sound.BLOCK_POWDER_SNOW_PLACE, 2f, 0.6f)
        bar(p, (if (warm) "It gets warm" else "It gets cold") + " ${big * 2 + 1} blocks across. /wand undo turns it back.", true)
        val out = ch.list().toMutableList()
        out.add(arrayOf(Runnable {
            for ((k, b) in oldBiomes) w.setBiome(k.first, k.second, k.third, b)
            refresh(w, hit.x, hit.z, big)
        }))
        return out
    }

    private fun refresh(w: World, cx: Int, cz: Int, r: Int) {
        for (x in ((cx - r) shr 4)..((cx + r) shr 4)) for (z in ((cz - r) shr 4)..((cz + r) shr 4))
            @Suppress("DEPRECATION") w.refreshChunk(x, z)
    }
}
