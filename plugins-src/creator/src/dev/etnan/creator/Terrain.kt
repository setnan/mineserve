package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.TreeType
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.Waterlogged
import org.bukkit.block.data.type.Wall
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The wand's terrain spells. All of them only dig natural ground (stone, dirt, sand, ores …) and plants, leaves and
 * trunks, and only build into air, plants and water: what is built is left alone. All but split can be undone with
 * /wand undo. Not in the pure worlds, lava or winter. The size of most of them is /wa radius <3-24> (default 8).
 *
 *  flatten  point at the ground: a round building plot at that height (radius), hills cut away (and the trees on
 *           them), holes filled, grass on top, the edge blended into the land around
 *  canyon   a long, deep ravine where you look from the block you point at, with a river in the bottom (lava in the nether)
 *  cave     a winding cave into the mountain you point at, with dripstone, glow lichen and some ore in the walls
 *  crater   a meteor strike (radius): a round bowl, a raised rim, burnt ground, magma in the middle, a few rare blocks
 *  river    cast at where it begins, then at where it ends (up to 192 blocks): a winding river with sand banks between
 *  island   a floating island rises above the place you point at (radius), with grass, stone, some ore and a tree
 *  volcano  a mountain (twice the radius) with a lava lake in its crater, lava running down and smoke for 2.5 minutes
 *  erode    makes what you point at old and natural (radius): bricks mossy and cracked, copper weathered, sharp natural
 *           corners worn, vines on walls, grass and moss on top
 *  season   /wa season winter: snow on the ground, ice on the water. /wa season spring: the snow and ice melt, and grass
 *           and flowers come up (radius)
 *  ore      the stone around what you point at gets ore (radius), the rarer the deeper (quartz, gold, debris in the nether)
 *  raise    the ground you point at rises 2 blocks in the middle, softly to the edge (radius), each time you cast
 *  lower    the same, down
 *  bridge   stand at the edge and point at the other side (up to 128 blocks): an arched bridge 5 wide with a railing and
 *           lanterns over to it, of stone or wood (/wa bridge stone|wood)
 *  split    point at a mountain: a narrow path 3 wide right through it, open to the sky. Point at water: it parts in a
 *           path 5 wide across the lake or sea, the water standing as walls on each side, for 10 seconds
 */
class Terrain(private val plugin: JavaPlugin) {

    companion object {
        val SPELLS = listOf("flatten", "canyon", "cave", "crater", "river", "island", "volcano", "erode", "season", "ore", "raise", "lower", "bridge", "split")
        val SIZED = setOf("flatten", "crater", "island", "volcano", "erode", "season", "ore", "raise", "lower")
        val SEASONS = listOf("winter", "spring")
        val BRIDGES = listOf("stone", "wood")
        const val DEFAULT_RADIUS = 8
        const val SPLIT_TICKS = 200
        private val EXTRA = setOf("GRAVEL", "CLAY", "SNOW_BLOCK", "POWDER_SNOW", "ICE", "PACKED_ICE", "BLUE_ICE", "SANDSTONE", "RED_SANDSTONE",
            "TERRACOTTA", "END_STONE", "CALCITE", "DRIPSTONE_BLOCK", "MAGMA_BLOCK", "SOUL_SAND", "SOUL_SOIL", "DIRT_PATH", "FARMLAND",
            "SMOOTH_BASALT", "MOSS_BLOCK", "COARSE_DIRT", "MUD").mapNotNull { Material.matchMaterial(it) }.toSet()
        private val PLANTS = setOf("SUGAR_CANE", "CACTUS", "BAMBOO", "BROWN_MUSHROOM", "RED_MUSHROOM", "SWEET_BERRY_BUSH", "MOSS_CARPET",
            "PINK_PETALS", "DEAD_BUSH", "BIG_DRIPLEAF", "BIG_DRIPLEAF_STEM", "SMALL_DRIPLEAF", "SPORE_BLOSSOM", "AZALEA", "FLOWERING_AZALEA",
            "BROWN_MUSHROOM_BLOCK", "RED_MUSHROOM_BLOCK", "MUSHROOM_STEM", "VINE", "COCOA", "GLOW_LICHEN", "POINTED_DRIPSTONE",
            "LEAF_LITTER", "WILDFLOWERS", "BUSH", "FIREFLY_BUSH", "SHORT_DRY_GRASS", "TALL_DRY_GRASS").mapNotNull { Material.matchMaterial(it) }.toSet()
        internal val FLOWERS = listOf(Material.DANDELION, Material.POPPY, Material.CORNFLOWER, Material.AZURE_BLUET, Material.OXEYE_DAISY,
            Material.ALLIUM, Material.LILY_OF_THE_VALLEY, Material.PINK_TULIP, Material.RED_TULIP, Material.WHITE_TULIP, Material.ORANGE_TULIP)
        private val HORIZONTAL = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
        private val SIX = HORIZONTAL + listOf(BlockFace.UP, BlockFace.DOWN)
    }

    private val rnd = Random.Default
    private val riverStart = HashMap<UUID, Location>()

    /** Changed blocks, one entry per block: the first old state and the last new one (as /wand undo wants them). */
    internal class Changes {
        val map = LinkedHashMap<Block, Array<Any>>()
        fun set(b: Block, d: BlockData, physics: Boolean = false) {
            val e = map[b]
            if (e == null) map[b] = arrayOf(b, b.blockData.clone(), d.clone()) else e[2] = d.clone()
            b.setBlockData(d, physics)
        }
        fun set(b: Block, m: Material) = set(b, m.createBlockData())
        fun list(): List<Array<Any>> = map.values.toList()
    }

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    private fun allowed(w: World) = !Pure.isPure(w) && !LavaRise.isLava(w) && !WinterGame.isWinter(w)

    private fun nether(w: World) = w.environment == World.Environment.NETHER

    internal fun natural(m: Material) = Tag.BASE_STONE_OVERWORLD.isTagged(m) || Tag.BASE_STONE_NETHER.isTagged(m) || Tag.DIRT.isTagged(m)
        || Tag.SAND.isTagged(m) || Tag.NYLIUM.isTagged(m) || m.name.endsWith("_ORE") || m == Material.ANCIENT_DEBRIS || m in EXTRA
        || (m.name.endsWith("_TERRACOTTA") && !m.name.endsWith("GLAZED_TERRACOTTA"))

    private fun plant(m: Material) = Tag.FLOWERS.isTagged(m) || Tag.SAPLINGS.isTagged(m) || m in PLANTS

    /** Air, plants, leaves, trunks: what may be cut or built over. */
    internal fun soft(b: Block): Boolean {
        val m = b.type
        return m.isAir || (b.isReplaceable && !b.isLiquid) || Tag.LEAVES.isTagged(m) || Tag.LOGS.isTagged(m) || plant(m)
    }

    internal fun diggable(b: Block) = natural(b.type) || soft(b)

    private fun wet(b: Block) = b.type == Material.WATER || b.type == Material.SEAGRASS || b.type == Material.TALL_SEAGRASS
        || b.type == Material.KELP || b.type == Material.KELP_PLANT || b.type == Material.BUBBLE_COLUMN
        || (b.blockData as? Waterlogged)?.isWaterlogged == true

    /** The top solid block of a column between [from] and [to] (through air, plants, trees and water). */
    internal fun surface(w: World, x: Int, z: Int, from: Int, to: Int): Block? {
        for (y in minOf(w.maxHeight - 1, from) downTo maxOf(w.minHeight, to)) {
            val b = w.getBlockAt(x, y, z)
            if (soft(b) || b.isLiquid) continue
            return b
        }
        return null
    }

    private fun aim(p: Player, range: Double): org.bukkit.util.RayTraceResult? = p.rayTraceBlocks(range, FluidCollisionMode.NEVER)

    private fun flat(p: Player): Vector? {
        val d = p.location.direction.setY(0)
        return if (d.lengthSquared() < 1e-6) null else d.normalize()
    }

    /** The spell [spell]; the undo list (empty: nothing to undo) or null when it did nothing. */
    fun cast(p: Player, spell: String, radius: Int, season: String, bridge: String): List<Array<Any>>? {
        if (!allowed(p.world)) { bar(p, "The land does not listen here", false); return null }
        val r = radius.coerceIn(3, 24)
        return when (spell) {
            "flatten" -> flatten(p, r)
            "canyon" -> canyon(p)
            "cave" -> cave(p)
            "crater" -> crater(p, r)
            "river" -> river(p)
            "island" -> island(p, r)
            "volcano" -> volcano(p, r)
            "erode" -> erode(p, r)
            "season" -> season(p, r, season)
            "ore" -> ore(p, r)
            "raise" -> raise(p, r, 1)
            "lower" -> raise(p, r, -1)
            "bridge" -> bridge(p, bridge)
            "split" -> split(p)
            else -> null
        }
    }

    // --- shaping the ground ------------------------------------------------------------------------------

    private fun topOf(m: Material) = when (m) {
        Material.GRASS_BLOCK, Material.PODZOL, Material.MYCELIUM -> m
        Material.DIRT, Material.COARSE_DIRT, Material.ROOTED_DIRT, Material.DIRT_PATH, Material.FARMLAND -> Material.GRASS_BLOCK
        else -> m
    }

    private fun underOf(top: Material) = when (top) {
        Material.GRASS_BLOCK, Material.PODZOL, Material.MYCELIUM -> Material.DIRT
        Material.CRIMSON_NYLIUM, Material.WARPED_NYLIUM -> Material.NETHERRACK
        else -> top
    }

    /** Sets a natural column's top to [target]: fills up or cuts down, and clears [clearAbove] blocks above it. */
    private fun setColumn(ch: Changes, w: World, x: Int, z: Int, target: Int, around: Int, clearAbove: Int) {
        if (target <= w.minHeight || target >= w.maxHeight - 2) return
        val s = surface(w, x, z, maxOf(around, target) + 48, minOf(around, target) - 48) ?: return
        if (!natural(s.type)) return                                    // something built: leave it
        val top = topOf(s.type)
        val under = underOf(top)
        if (target > s.y) {
            for (y in s.y..target) {
                val b = w.getBlockAt(x, y, z)
                if (y != s.y && !(soft(b) || b.isLiquid)) break
                ch.set(b, if (y == target) top else under)
            }
        } else if (target < s.y) {
            val pl = w.getBlockAt(x, s.y + 1, z)
            if (!pl.type.isAir && soft(pl) && !Tag.LOGS.isTagged(pl.type) && !Tag.LEAVES.isTagged(pl.type)) ch.set(pl, Material.AIR)
            for (y in target + 1..s.y) { val b = w.getBlockAt(x, y, z); if (diggable(b)) ch.set(b, Material.AIR) }
            val t = w.getBlockAt(x, target, z)
            if (diggable(t)) ch.set(t, top)
        }
        for (y in target + 1..minOf(w.maxHeight - 1, target + clearAbove)) {
            val b = w.getBlockAt(x, y, z)
            if (!b.type.isAir && diggable(b)) ch.set(b, Material.AIR)
        }
    }

    private fun flatten(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 96.0)?.hitBlock ?: run { bar(p, "Point at the ground, at the height you want", false); return null }
        val w = hit.world
        val h = hit.y
        val ch = Changes()
        val blend = 4
        for (dx in -r - blend..r + blend) for (dz in -r - blend..r + blend) {
            val d = sqrt((dx * dx + dz * dz).toDouble())
            if (d > r + blend) continue
            val x = hit.x + dx; val z = hit.z + dz
            if (d <= r) setColumn(ch, w, x, z, h, h, 48)
            else {
                val s = surface(w, x, z, h + 48, h - 48) ?: continue
                val target = (h + (s.y - h) * (d - r) / blend).roundToInt()
                setColumn(ch, w, x, z, target, h, 0)
            }
        }
        w.playSound(hit.location, Sound.BLOCK_ROOTED_DIRT_BREAK, 1.2f, 0.6f)
        w.spawnParticle(Particle.CLOUD, hit.location.add(0.5, 1.5, 0.5), 60, r / 2.0, 0.5, r / 2.0, 0.02)
        bar(p, "Flattened ${r * 2 + 1} wide at height $h. /wand undo puts it back.", true)
        return ch.list()
    }

    private fun raise(p: Player, r: Int, sign: Int): List<Array<Any>>? {
        val hit = aim(p, 96.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val w = hit.world
        val ch = Changes()
        for (dx in -r..r) for (dz in -r..r) {
            val d = sqrt((dx * dx + dz * dz).toDouble())
            if (d > r) continue
            val dy = (2.0 * (1 - (d / r).pow(2))).roundToInt()
            if (dy == 0) continue
            val s = surface(w, hit.x + dx, hit.z + dz, hit.y + 24, hit.y - 24) ?: continue
            setColumn(ch, w, hit.x + dx, hit.z + dz, s.y + sign * dy, s.y, 0)
        }
        w.playSound(hit.location, if (sign > 0) Sound.BLOCK_ROOTED_DIRT_PLACE else Sound.BLOCK_ROOTED_DIRT_BREAK, 1f, 0.7f)
        w.spawnParticle(Particle.BLOCK, hit.location.add(0.5, 1.0, 0.5), 40, r / 2.0, 0.3, r / 2.0, 0.0, hit.blockData)
        bar(p, if (sign > 0) "The ground rises. Cast again for more." else "The ground sinks. Cast again for more.", true)
        return ch.list()
    }

    // --- carving -----------------------------------------------------------------------------------------

    private fun canyon(p: Player): List<Array<Any>>? {
        val hit = aim(p, 96.0)?.hitBlock ?: run { bar(p, "Point at the ground where it should begin", false); return null }
        val dir = flat(p) ?: run { bar(p, "Look ahead, not straight down", false); return null }
        val w = hit.world
        val perp = Vector(-dir.z, 0.0, dir.x)
        val len = 56
        val depth = 22
        val ramp = 8
        val base = hit.y
        val bottom = maxOf(w.minHeight + 2, base - depth)
        val fluid = if (nether(w)) Material.LAVA else Material.WATER
        val ch = Changes()
        val wide = 3.0 + rnd.nextDouble(0.0, 2.0)
        var i = 0.0
        while (i <= len) {
            val t = i / len
            val halfW = wide + 1.5 * sin(t * PI)
            val ends = minOf(i, len - i)
            val floorY = if (ends < ramp) (base - (base - bottom) * ends / ramp).roundToInt() else bottom
            val c = hit.location.toVector().add(dir.clone().multiply(i)).add(perp.clone().multiply(sin(i / 7.0) * 2.5))
            var o = -ceil(halfW)
            while (o <= ceil(halfW)) {
                val x = floor(c.x + perp.x * o).toInt(); val z = floor(c.z + perp.z * o).toInt()
                val top = surface(w, x, z, base + 40, floorY)?.y ?: base
                for (y in floorY..top + 12) {
                    val k = if (base == floorY) 1.0 else ((y - floorY).toDouble() / (base - floorY)).coerceIn(0.0, 1.0)
                    if (abs(o) > halfW * (0.35 + 0.65 * k)) continue
                    val b = w.getBlockAt(x, y, z)
                    if (!diggable(b) || b.type.isAir) continue
                    ch.set(b, if (ends >= ramp && y <= floorY + 1) fluid else Material.AIR)
                }
                if (ends >= ramp && abs(o) <= halfW * 0.35) for (y in floorY..floorY + 1) {
                    val b = w.getBlockAt(x, y, z)
                    if (b.type.isAir) ch.set(b, fluid)
                }
                o += 1.0
            }
            i += 0.5
        }
        w.playSound(hit.location, Sound.ENTITY_GENERIC_EXPLODE, 1f, 0.5f)
        w.spawnParticle(Particle.BLOCK, hit.location.add(0.5, 1.0, 0.5), 120, 3.0, 2.0, 3.0, 0.0, hit.blockData)
        bar(p, "A canyon $len long and ${base - bottom} deep. /wand undo fills it again.", true)
        return ch.list()
    }

    private fun cave(p: Player): List<Array<Any>>? {
        val res = aim(p, 64.0)
        val hit = res?.hitBlock ?: run { bar(p, "Point at a mountain or the ground", false); return null }
        val w = hit.world
        val ch = Changes()
        val carved = LinkedHashSet<Block>()
        val pos = hit.location.add(0.5, 0.5, 0.5).toVector()
        val dir = p.location.direction.clone().apply { y = y.coerceIn(-0.5, 0.15) }.normalize()
        var rad = 2.5
        for (step in 0 until 70) {
            rad = (rad + rnd.nextDouble(-0.3, 0.3)).coerceIn(1.8, 3.4)
            val ri = ceil(rad).toInt()
            for (dx in -ri..ri) for (dy in -ri..ri) for (dz in -ri..ri) {
                if (dx * dx + dy * dy * 1.6 + dz * dz > rad * rad) continue
                val b = w.getBlockAt(floor(pos.x).toInt() + dx, floor(pos.y).toInt() + dy, floor(pos.z).toInt() + dz)
                if (b.y <= w.minHeight + 1) continue
                if (natural(b.type) || (soft(b) && !b.type.isAir)) { ch.set(b, Material.AIR); carved += b }
            }
            pos.add(dir)
            val yaw = rnd.nextDouble(-0.25, 0.25)
            val nx = dir.x * cos(yaw) - dir.z * sin(yaw); val nz = dir.x * sin(yaw) + dir.z * cos(yaw)
            dir.x = nx; dir.z = nz
            dir.y = (dir.y + rnd.nextDouble(-0.12, 0.12)).coerceIn(-0.4, 0.2)
            dir.normalize()
            if (pos.y < w.minHeight + 8) break
        }
        // dressing: dripstone from the ceiling and floor, lichen and ore on the walls
        for (b in carved) {
            if (!b.type.isAir) continue
            val up = b.getRelative(BlockFace.UP); val down = b.getRelative(BlockFace.DOWN)
            if (natural(up.type) && rnd.nextInt(14) == 0) { ch.set(b, Bukkit.createBlockData("minecraft:pointed_dripstone[vertical_direction=down,thickness=tip]")); continue }
            if (natural(down.type) && rnd.nextInt(22) == 0) { ch.set(b, Bukkit.createBlockData("minecraft:pointed_dripstone[vertical_direction=up,thickness=tip]")); continue }
            for (f in HORIZONTAL) {
                val wall = b.getRelative(f)
                if (!natural(wall.type)) continue
                if (rnd.nextInt(18) == 0 && b.type.isAir) {
                    val d = Material.GLOW_LICHEN.createBlockData() as MultipleFacing
                    d.setFace(f, true)
                    ch.set(b, d)
                }
                if (rnd.nextInt(16) == 0) oreFor(wall)?.let { ch.set(wall, it) }
            }
        }
        w.playSound(hit.location, Sound.BLOCK_STONE_BREAK, 1.2f, 0.5f)
        w.playSound(hit.location, Sound.AMBIENT_CAVE, 1f, 1f)
        bar(p, "A cave opens. /wand undo closes it.", true)
        return ch.list()
    }

    private fun crater(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val w = hit.world
        val gy = hit.y
        val depth = maxOf(3.0, r * 0.6)
        val ch = Changes()
        val nether = nether(w)
        val haven = Haven.isHaven(w)
        val floors = ArrayList<Block>()
        for (dx in -r - 3..r + 3) for (dz in -r - 3..r + 3) {
            val d = sqrt((dx * dx + dz * dz).toDouble())
            if (d > r + 3) continue
            val x = hit.x + dx; val z = hit.z + dz
            val s = surface(w, x, z, gy + 16, gy - 32) ?: continue
            if (!natural(s.type)) continue
            if (d <= r) {
                val floorY = minOf(s.y, gy - (depth * (1 - (d / r).pow(2))).roundToInt())
                for (y in floorY + 1..s.y + 12) { val b = w.getBlockAt(x, y, z); if (!b.type.isAir && diggable(b)) ch.set(b, Material.AIR) }
                val f = w.getBlockAt(x, floorY, z)
                if (!diggable(f)) continue
                ch.set(f, when {
                    d < 1.8 -> Material.MAGMA_BLOCK
                    nether -> listOf(Material.BLACKSTONE, Material.BASALT, Material.NETHERRACK).random(rnd)
                    else -> when (rnd.nextInt(10)) { in 0..3 -> Material.COARSE_DIRT; in 4..5 -> Material.BLACKSTONE; 6 -> Material.BASALT; 7 -> Material.GRAVEL; 8 -> Material.MAGMA_BLOCK; else -> Material.TUFF }
                })
                floors += f
            } else {
                val k = if (d <= r + 1.5) 2 else 1                          // the rim, thrown out
                for (y in 1..k) {
                    val b = s.getRelative(0, y, 0)
                    if (!soft(b) || Tag.LOGS.isTagged(b.type)) break
                    ch.set(b, if (y == k) (if (nether) Material.NETHERRACK else Material.COARSE_DIRT) else s.type.let { if (natural(it)) it else Material.DIRT })
                }
            }
        }
        // the meteor itself, in the middle
        val rare = listOf(Material.OBSIDIAN, Material.CRYING_OBSIDIAN, Material.RAW_IRON_BLOCK, Material.AMETHYST_BLOCK, Material.DIAMOND_ORE, Material.GILDED_BLACKSTONE)
        floors.filter { it.location.distance(hit.location) <= maxOf(2.0, r / 3.0) }.shuffled(rnd).take(3 + rnd.nextInt(4)).forEach {
            ch.set(it, if (rnd.nextInt(30) == 0) Material.ANCIENT_DEBRIS else rare.random(rnd))
        }
        if (!haven) floors.filter { rnd.nextInt(12) == 0 }.forEach { f ->
            val a = f.getRelative(BlockFace.UP)
            if (a.type.isAir) ch.set(a, Material.FIRE)
        }
        val at = hit.location.add(0.5, 1.0, 0.5)
        for (k in 0 until 20) w.spawnParticle(Particle.FLAME, at.clone().add(0.0, 40.0 - k * 2.0, 0.0), 6, 0.3, 0.3, 0.3, 0.02)
        w.spawnParticle(Particle.EXPLOSION_EMITTER, at, 3, r / 3.0, 1.0, r / 3.0)
        w.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 3f, 0.5f)
        w.playSound(at, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 2f, 0.6f)
        bar(p, "A meteor struck! A crater ${r * 2 + 1} wide. /wand undo heals it.", true)
        return ch.list()
    }

    private fun river(p: Player): List<Array<Any>>? {
        val hit = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val start = riverStart[p.uniqueId]
        if (start == null || start.world != hit.world || start.distance(hit.location) > 192 || start.distance(hit.location) < 6) {
            riverStart[p.uniqueId] = hit.location
            bar(p, "The river begins here. Now cast where it should end (up to 192 blocks).", true)
            p.world.spawnParticle(Particle.SPLASH, hit.location.add(0.5, 1.2, 0.5), 40, 0.4, 0.3, 0.4, 0.1)
            return emptyList()
        }
        riverStart.remove(p.uniqueId)
        val w = hit.world
        val a = start.toVector(); val b = hit.location.toVector()
        val along = b.clone().subtract(a).setY(0)
        val dist = along.length()
        along.normalize()
        val perp = Vector(-along.z, 0.0, along.x)
        val bends = maxOf(1, (dist / 30).roundToInt())
        val amp = minOf(6.0, dist / 12)
        val nether = nether(w)
        val fluid = if (nether) Material.LAVA else Material.WATER
        fun centre(t: Double): Vector = a.clone().add(along.clone().multiply(dist * t)).add(perp.clone().multiply(sin(t * PI * bends) * amp))
        // one level for the whole river: the lowest ground along it (cut through what is higher)
        val steps = (dist * 2).toInt()
        var level = Int.MAX_VALUE
        for (i in 0..steps) {
            val c = centre(i.toDouble() / steps)
            val s = surface(w, floor(c.x).toInt(), floor(c.z).toInt(), start.blockY + 40, start.blockY - 40) ?: continue
            level = minOf(level, s.y)
        }
        if (level == Int.MAX_VALUE) { bar(p, "No ground for a river here", false); return null }
        val ch = Changes()
        for (i in 0..steps) {
            val c = centre(i.toDouble() / steps)
            for (o in -3..3) {
                val x = floor(c.x + perp.x * o).toInt(); val z = floor(c.z + perp.z * o).toInt()
                val s = surface(w, x, z, level + 40, level - 8)
                val top = s?.y ?: level
                for (y in level + 1..minOf(top + 8, level + 30)) { val bl = w.getBlockAt(x, y, z); if (!bl.type.isAir && diggable(bl)) ch.set(bl, Material.AIR) }
                if (abs(o) == 3) {                                     // the bank holds the water in
                    for (y in level - 3..level) {
                        val bl = w.getBlockAt(x, y, z)
                        if (bl.type == fluid) continue
                        if (soft(bl) || bl.isLiquid || (y == level && natural(bl.type))) ch.set(bl, if (y == level) (if (nether) Material.BASALT else Material.SAND) else Material.DIRT)
                    }
                    continue
                }
                val deep = if (abs(o) == 2) 2 else 3
                for (y in level - deep + 1..level) { val bl = w.getBlockAt(x, y, z); if (diggable(bl) || bl.isLiquid) ch.set(bl, fluid) }
                val bed = w.getBlockAt(x, level - deep, z)
                if (diggable(bed)) ch.set(bed, if (nether) Material.BASALT else when (rnd.nextInt(5)) { 0 -> Material.CLAY; 1, 2 -> Material.GRAVEL; else -> Material.SAND })
            }
        }
        w.playSound(hit.location, Sound.ITEM_BUCKET_EMPTY, 1.5f, 0.5f)
        bar(p, "A river ${dist.roundToInt()} blocks long. /wand undo takes it away.", true)
        return ch.list()
    }

    // --- building land -----------------------------------------------------------------------------------

    private fun island(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 128.0)?.hitBlock ?: run { bar(p, "Point at the ground under where it should float", false); return null }
        val w = hit.world
        val r0 = r.coerceIn(3, 16)
        val top = hit.y + 12 + r0
        if (top + 12 >= w.maxHeight) { bar(p, "Too high: no room for an island", false); return null }
        val depth = (r0 * 1.3).roundToInt()
        val ch = Changes()
        val nether = nether(w)
        for (k in 0..depth) {
            val rk = r0 * (1 - k.toDouble() / (depth + 1)).pow(0.8)
            val ri = ceil(rk + 1).toInt()
            for (dx in -ri..ri) for (dz in -ri..ri) {
                if (sqrt((dx * dx + dz * dz).toDouble()) > rk + rnd.nextDouble(-0.6, 0.6)) continue
                val b = w.getBlockAt(hit.x + dx, top - k, hit.z + dz)
                if (!soft(b)) continue
                ch.set(b, when {
                    k == 0 -> if (nether) Material.CRIMSON_NYLIUM else Material.GRASS_BLOCK
                    k <= 2 -> if (nether) Material.NETHERRACK else Material.DIRT
                    rnd.nextInt(25) == 0 -> if (nether) Material.NETHER_QUARTZ_ORE else listOf(Material.COAL_ORE, Material.IRON_ORE, Material.COPPER_ORE).random(rnd)
                    rnd.nextInt(8) == 0 -> if (nether) Material.BLACKSTONE else Material.ANDESITE
                    else -> if (nether) Material.NETHERRACK else Material.STONE
                })
            }
        }
        if (!nether) for (dx in -r0..r0) for (dz in -r0..r0) {
            if (dx * dx + dz * dz > r0 * r0 || rnd.nextInt(4) != 0) continue
            val g = w.getBlockAt(hit.x + dx, top, hit.z + dz)
            val a = g.getRelative(BlockFace.UP)
            if (g.type == Material.GRASS_BLOCK && a.type.isAir) ch.set(a, if (rnd.nextInt(4) == 0) FLOWERS.random(rnd) else Material.SHORT_GRASS)
        }
        val treeAt = Location(w, hit.x + 0.0, top + 1.0, hit.z + 0.0)
        ch.set(treeAt.block, Material.AIR)
        w.generateTree(treeAt, java.util.Random(), if (nether) TreeType.CRIMSON_FUNGUS else TreeType.TREE,
            java.util.function.Predicate<org.bukkit.block.BlockState> { st -> if (soft(st.block)) ch.set(st.block, st.blockData); false })
        w.spawnParticle(Particle.BLOCK, hit.location.add(0.5, 1.0, 0.5), 80, r0 / 2.0, 0.5, r0 / 2.0, 0.0, Material.DIRT.createBlockData())
        for (k in 0 until 12) w.spawnParticle(Particle.END_ROD, hit.location.add(0.5, 1.0 + k * (top - hit.y) / 12.0, 0.5), 3, 0.5, 0.2, 0.5, 0.0)
        w.playSound(hit.location, Sound.BLOCK_BEACON_ACTIVATE, 1f, 0.6f)
        bar(p, "An island rises ${top - hit.y} blocks up. /wand undo brings it down.", true)
        return ch.list()
    }

    private fun volcano(p: Player, r: Int): List<Array<Any>>? {
        if (Haven.isHaven(p.world)) { bar(p, "No volcanoes in Haven", false); return null }
        val hit = aim(p, 160.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val w = hit.world
        val big = (r * 2).coerceIn(8, 40)
        val height = minOf(48, (big * 1.1).roundToInt())
        val gy = hit.y
        if (gy + height + 4 >= w.maxHeight) { bar(p, "Too high: no room for a volcano", false); return null }
        val cr = maxOf(2, big / 5)
        val rimTop = gy + (height * (1 - cr.toDouble() / big)).roundToInt()
        val lavaTop = rimTop - 1
        val ch = Changes()
        val rock = listOf(Material.STONE, Material.STONE, Material.BASALT, Material.BLACKSTONE, Material.TUFF, Material.ANDESITE, Material.COBBLESTONE)
        for (dx in -big..big) for (dz in -big..big) {
            val d = sqrt((dx * dx + dz * dz).toDouble())
            if (d > big) continue
            val x = hit.x + dx; val z = hit.z + dz
            val s = surface(w, x, z, gy + 16, gy - 24) ?: continue
            val crater = d < cr
            val target = if (crater) lavaTop else gy + (height * (1 - d / big) + rnd.nextDouble(-1.0, 1.0)).roundToInt()
            for (y in s.y + 1..target) {
                val b = w.getBlockAt(x, y, z)
                if (!soft(b) && !b.isLiquid) continue
                val nearTop = target - y < 2 && d < big * 0.45
                ch.set(b, when {
                    crater && y >= lavaTop - 1 -> Material.LAVA
                    nearTop && rnd.nextInt(3) == 0 -> Material.MAGMA_BLOCK
                    y == target && d > big * 0.7 && rnd.nextInt(3) == 0 -> Material.COARSE_DIRT
                    else -> rock.random(rnd)
                })
            }
        }
        // lava running over the rim, three ways
        val ways = rnd.nextInt(2, 4)
        val crest = HashSet<Block>()
        for (k in 0 until ways) {
            val ang = rnd.nextDouble(0.0, 2 * PI)
            val x = hit.x + ((cr + 0.6) * cos(ang)).roundToInt(); val z = hit.z + ((cr + 0.6) * sin(ang)).roundToInt()
            val top = w.getHighestBlockAt(x, z)
            if (top.y >= lavaTop - 2 && top.y <= rimTop + 2 && crest.add(top)) ch.set(top, Material.LAVA)
        }
        val at = Location(w, hit.x + 0.5, lavaTop + 1.0, hit.z + 0.5)
        w.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 3f, 0.4f)
        w.playSound(at, Sound.BLOCK_LAVA_AMBIENT, 3f, 0.5f)
        var t = 0
        Bukkit.getScheduler().runTaskTimer(plugin, { task ->
            t += 10
            if (t > 150 * 20 || at.block.type != Material.LAVA && at.clone().add(0.0, -1.0, 0.0).block.type != Material.LAVA) { task.cancel(); return@runTaskTimer }
            w.spawnParticle(Particle.CAMPFIRE_SIGNAL_SMOKE, at, 6, cr / 2.0, 0.3, cr / 2.0, 0.03)
            if (t % 40 == 0) { w.spawnParticle(Particle.LAVA, at, 12, cr / 2.0, 0.3, cr / 2.0, 0.0); w.playSound(at, Sound.BLOCK_LAVA_POP, 2f, 0.6f) }
        }, 10L, 10L)
        bar(p, "A volcano ${big * 2 + 1} wide and $height high. /wand undo puts it out.", true)
        return ch.list()
    }

    // --- changing what is there --------------------------------------------------------------------------

    /** An older, more weathered form of d, or null. */
    internal fun older(d: BlockData): BlockData? {
        val s = d.asString
        val cand = when {
            s.startsWith("minecraft:waxed_") || s.startsWith("minecraft:mossy_") || s.startsWith("minecraft:cracked_") -> null
            s == "minecraft:stone_bricks" -> if (rnd.nextBoolean()) "minecraft:mossy_stone_bricks" else "minecraft:cracked_stone_bricks"
            s.startsWith("minecraft:stone_brick") -> s.replace("minecraft:stone_brick", "minecraft:mossy_stone_brick")
            s.startsWith("minecraft:cobblestone") -> s.replace("minecraft:cobblestone", "minecraft:mossy_cobblestone")
            s == "minecraft:deepslate_bricks" || s == "minecraft:deepslate_tiles" || s == "minecraft:polished_blackstone_bricks"
                || s == "minecraft:nether_bricks" -> s.replace("minecraft:", "minecraft:cracked_")
            s == "minecraft:copper_block" -> "minecraft:exposed_copper"
            s.startsWith("minecraft:exposed_") -> s.replace("minecraft:exposed_", "minecraft:weathered_")
            s.startsWith("minecraft:weathered_") -> s.replace("minecraft:weathered_", "minecraft:oxidized_")
            s.startsWith("minecraft:cut_copper") || s.startsWith("minecraft:copper_") || s.startsWith("minecraft:chiseled_copper") ->
                s.replace("minecraft:", "minecraft:exposed_")
            else -> null
        } ?: return null
        return try { Bukkit.createBlockData(cand) } catch (_: IllegalArgumentException) { null }
    }

    private fun erode(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 96.0)?.hitBlock ?: run { bar(p, "Point at what should grow old", false); return null }
        val w = hit.world
        val ch = Changes()
        val wear = ArrayList<Block>()
        for (dx in -r..r) for (dy in -r..r) for (dz in -r..r) {
            if (dx * dx + dy * dy + dz * dz > r * r) continue
            val b = w.getBlockAt(hit.x + dx, hit.y + dy, hit.z + dz)
            if (b.type.isAir) continue
            if (rnd.nextInt(100) < 45) older(b.blockData)?.let { ch.set(b, it) }
            if (natural(b.type)) {
                val open = SIX.count { b.getRelative(it).type.isAir }
                if (open >= 4 && b.getRelative(BlockFace.UP).type.isAir) wear += b
            }
        }
        for (b in wear) if (rnd.nextBoolean()) ch.set(b, Material.AIR)                    // worn corners
        for (dx in -r..r) for (dy in -r..r) for (dz in -r..r) {
            if (dx * dx + dy * dy + dz * dz > r * r) continue
            val b = w.getBlockAt(hit.x + dx, hit.y + dy, hit.z + dz)
            if (!b.type.isAir) continue
            val below = b.getRelative(BlockFace.DOWN)
            if (below.type.isOccluding) {
                when {
                    below.type == Material.GRASS_BLOCK && rnd.nextInt(3) == 0 -> ch.set(b, if (rnd.nextInt(6) == 0) FLOWERS.random(rnd) else Material.SHORT_GRASS)
                    !natural(below.type) || rnd.nextInt(5) == 0 -> if (rnd.nextInt(5) == 0) ch.set(b, Material.MOSS_CARPET)
                }
                if (!b.type.isAir) continue
            }
            if (rnd.nextInt(7) != 0) continue
            val f = HORIZONTAL.firstOrNull { b.getRelative(it).type.isOccluding } ?: continue
            val v = Material.VINE.createBlockData() as MultipleFacing
            v.setFace(f, true)
            ch.set(b, v)
            var down = b.getRelative(BlockFace.DOWN)                        // let it hang a little
            for (k in 0 until rnd.nextInt(0, 4)) {
                if (!down.type.isAir || !down.getRelative(f).type.isOccluding) break
                ch.set(down, v); down = down.getRelative(BlockFace.DOWN)
            }
        }
        w.playSound(hit.location, Sound.BLOCK_MOSS_PLACE, 1.2f, 0.6f)
        w.spawnParticle(Particle.SPORE_BLOSSOM_AIR, hit.location.add(0.5, 1.0, 0.5), 80, r / 2.0, r / 2.0, r / 2.0, 0.0)
        bar(p, "Years go by… ${ch.map.size} blocks changed. /wand undo makes it new again.", true)
        return ch.list()
    }

    private fun season(p: Player, r: Int, kind: String): List<Array<Any>>? {
        val hit = aim(p, 96.0)?.hitBlock ?: run { bar(p, "Point at the ground", false); return null }
        val w = hit.world
        if (nether(w)) { bar(p, "There are no seasons in the nether", false); return null }
        val ch = Changes()
        val winter = kind != "spring"
        for (dx in -r..r) for (dz in -r..r) {
            if (dx * dx + dz * dz > r * r) continue
            val x = hit.x + dx; val z = hit.z + dz
            var t: Block? = null
            for (y in hit.y + 20 downTo hit.y - 20) { val b = w.getBlockAt(x, y, z); if (!b.type.isAir) { t = b; break } }
            if (t == null) continue
            if (winter) {
                when {
                    t.type == Material.WATER -> if ((t.blockData as? org.bukkit.block.data.Levelled)?.level == 0) ch.set(t, Material.ICE)
                    t.type == Material.SNOW || t.isLiquid -> {}
                    soft(t) && !Tag.LEAVES.isTagged(t.type) && !Tag.LOGS.isTagged(t.type) -> {
                        if (t.getRelative(BlockFace.DOWN).type.isOccluding) ch.set(t, Material.SNOW)
                    }
                    t.type.isOccluding || Tag.LEAVES.isTagged(t.type) -> {
                        val a = t.getRelative(BlockFace.UP)
                        ch.set(a, Bukkit.createBlockData("minecraft:snow[layers=${if (rnd.nextInt(3) == 0) 2 else 1}]"))
                        if (t.type == Material.GRASS_BLOCK) ch.set(t, Bukkit.createBlockData("minecraft:grass_block[snowy=true]"))
                    }
                }
            } else {
                var g = t
                when (t.type) {
                    Material.SNOW, Material.POWDER_SNOW -> { ch.set(t, Material.AIR); g = t.getRelative(BlockFace.DOWN) }
                    Material.SNOW_BLOCK -> { ch.set(t, Material.GRASS_BLOCK); g = t }
                    Material.ICE, Material.PACKED_ICE -> { ch.set(t, Material.WATER); continue }
                    Material.DEAD_BUSH -> { ch.set(t, Material.FERN); continue }
                    else -> {}
                }
                if (g.type == Material.GRASS_BLOCK) {
                    ch.set(g, Bukkit.createBlockData("minecraft:grass_block[snowy=false]"))
                    val a = g.getRelative(BlockFace.UP)
                    if (a.type.isAir && rnd.nextInt(100) < 35) ch.set(a, if (rnd.nextInt(3) == 0) FLOWERS.random(rnd) else Material.SHORT_GRASS)
                }
                if (g.type == Material.DIRT && g.getRelative(BlockFace.UP).type.isAir) ch.set(g, Material.GRASS_BLOCK)
            }
        }
        w.spawnParticle(if (winter) Particle.SNOWFLAKE else Particle.CHERRY_LEAVES, hit.location.add(0.5, 3.0, 0.5), 150, r / 2.0, 2.0, r / 2.0, 0.02)
        w.playSound(hit.location, if (winter) Sound.BLOCK_POWDER_SNOW_PLACE else Sound.BLOCK_AZALEA_LEAVES_PLACE, 1.2f, 0.8f)
        bar(p, if (winter) "Winter comes. /wand undo brings the spring back." else "Spring comes. /wand undo brings the winter back.", true)
        return ch.list()
    }

    /** An ore for the stone b, by depth (rarer deeper), or null if b is not stone. */
    private fun oreFor(b: Block): Material? {
        val m = b.type
        if (m == Material.NETHERRACK) return when (rnd.nextInt(100)) { in 0..69 -> Material.NETHER_QUARTZ_ORE; in 70..96 -> Material.NETHER_GOLD_ORE; else -> Material.ANCIENT_DEBRIS }
        if (!Tag.BASE_STONE_OVERWORLD.isTagged(m)) return null
        val deep = m == Material.DEEPSLATE || m == Material.TUFF || b.y < 0
        val table = when {
            b.y < -32 -> listOf("DIAMOND" to 18, "REDSTONE" to 22, "GOLD" to 14, "IRON" to 16, "LAPIS" to 12, "COPPER" to 6, "COAL" to 4, "EMERALD" to 3)
            b.y < 0 -> listOf("DIAMOND" to 8, "REDSTONE" to 20, "GOLD" to 14, "IRON" to 24, "LAPIS" to 14, "COPPER" to 10, "COAL" to 8, "EMERALD" to 2)
            b.y < 48 -> listOf("IRON" to 30, "COPPER" to 20, "GOLD" to 10, "REDSTONE" to 10, "LAPIS" to 10, "COAL" to 18, "DIAMOND" to 2)
            else -> listOf("COAL" to 40, "COPPER" to 22, "IRON" to 30, "EMERALD" to 6, "GOLD" to 2)
        }
        var n = rnd.nextInt(table.sumOf { it.second })
        val kind = table.first { n -= it.second; n < 0 }.first
        return Material.matchMaterial((if (deep) "DEEPSLATE_" else "") + kind + "_ORE")
    }

    private fun ore(p: Player, r: Int): List<Array<Any>>? {
        val hit = aim(p, 64.0)?.hitBlock ?: run { bar(p, "Point at stone", false); return null }
        val w = hit.world
        val ch = Changes()
        for (dx in -r..r) for (dy in -r..r) for (dz in -r..r) {
            if (dx * dx + dy * dy + dz * dz > r * r || rnd.nextInt(100) >= 22) continue
            val b = w.getBlockAt(hit.x + dx, hit.y + dy, hit.z + dz)
            oreFor(b)?.let { ch.set(b, it) }
        }
        if (ch.map.isEmpty()) { bar(p, "No stone here to hold ore", false); return null }
        w.playSound(hit.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.5f, 0.8f)
        w.spawnParticle(Particle.WAX_OFF, hit.location.add(0.5, 0.5, 0.5), 80, r / 2.0, r / 2.0, r / 2.0, 0.0)
        bar(p, "${ch.map.size} blocks of ore in the stone. /wand undo takes them back.", true)
        return ch.list()
    }

    // --- crossing ----------------------------------------------------------------------------------------

    private fun bridge(p: Player, kind: String): List<Array<Any>>? {
        val stand = p.location.block.getRelative(BlockFace.DOWN)
        if (!stand.type.isSolid) { bar(p, "Stand on the edge where the bridge begins", false); return null }
        val res = p.rayTraceBlocks(128.0, FluidCollisionMode.NEVER)
        val hit = res?.hitBlock ?: run { bar(p, "Point at the other side", false); return null }
        val w = hit.world
        val end = if (res.hitBlockFace == BlockFace.UP) hit else (surface(w, hit.x, hit.z, hit.y + 4, hit.y - 4) ?: hit)
        val a = Vector(stand.x + 0.5, stand.y.toDouble(), stand.z + 0.5)
        val b = Vector(end.x + 0.5, end.y.toDouble(), end.z + 0.5)
        val along = b.clone().subtract(a).setY(0)
        val len = along.length()
        if (len < 3 || len > 128) { bar(p, "The other side must be 3 to 128 blocks away", false); return null }
        along.normalize()
        val perp = Vector(-along.z, 0.0, along.x)
        val wood = kind == "wood"
        val deck = if (wood) Material.SPRUCE_PLANKS else Material.STONE_BRICKS
        val rail = if (wood) Material.SPRUCE_FENCE else Material.STONE_BRICK_WALL
        val arch = minOf(len / 5, 10.0)
        val ch = Changes()
        val rails = LinkedHashSet<Block>()
        val steps = ceil(len * 3).toInt()
        var lastLantern = -99.0
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val c = a.clone().add(along.clone().multiply(len * t))
            val y = floor(a.y + (b.y - a.y) * t + arch * sin(PI * t)).toInt()
            for (o in -2..2) {
                val x = floor(c.x + perp.x * o).toInt(); val z = floor(c.z + perp.z * o).toInt()
                val d = w.getBlockAt(x, y, z)
                if (soft(d) || d.isLiquid) ch.set(d, deck)
                if (abs(o) == 2) {
                    val rb = w.getBlockAt(x, y + 1, z)
                    if (soft(rb) && rb !in ch.map) { ch.set(rb, rail); rails += rb }
                    if (len * t - lastLantern >= 8 && o == 2 && t > 0.05 && t < 0.95) {
                        lastLantern = len * t
                        for (side in listOf(-2, 2)) {
                            val lx = floor(c.x + perp.x * side).toInt(); val lz = floor(c.z + perp.z * side).toInt()
                            val lt = w.getBlockAt(lx, y + 2, lz)
                            if (lt.type.isAir) ch.set(lt, Material.LANTERN)
                        }
                    }
                } else for (h in 1..3) {                                   // headroom over the deck
                    val hb = w.getBlockAt(x, y + h, z)
                    if (!hb.type.isAir && soft(hb)) ch.set(hb, Material.AIR)
                }
            }
        }
        // join the railing up (blocks placed without physics do not connect by themselves)
        for (rb in rails) {
            val d = rb.blockData
            for (f in HORIZONTAL) {
                val n = rb.getRelative(f)
                val joined = n.type == rail
                if (d is Wall) d.setHeight(f, if (joined) Wall.Height.LOW else Wall.Height.NONE)
                else if (d is MultipleFacing && f in d.allowedFaces) d.setFace(f, joined)
            }
            if (d is Wall) d.isUp = HORIZONTAL.count { d.getHeight(it) != Wall.Height.NONE } != 2
                || rb.getRelative(BlockFace.UP).type == Material.LANTERN
            ch.set(rb, d)
        }
        w.playSound(p.location, if (wood) Sound.BLOCK_WOOD_PLACE else Sound.BLOCK_STONE_PLACE, 1.5f, 0.6f)
        bar(p, "A ${if (wood) "wooden" else "stone"} bridge ${len.roundToInt()} blocks long. /wand undo takes it down.", true)
        return ch.list()
    }

    private fun split(p: Player): List<Array<Any>>? {
        val dir = flat(p) ?: run { bar(p, "Look ahead, not straight down", false); return null }
        val wres = p.rayTraceBlocks(96.0, FluidCollisionMode.SOURCE_ONLY)
        if (wres?.hitBlock?.type == Material.WATER) return splitWater(p, wres.hitBlock!!, dir)
        val res = aim(p, 96.0)
        val hit = res?.hitBlock ?: run { bar(p, "Point at a mountain or at water", false); return null }
        val w = hit.world
        val front = hit.getRelative(res.hitBlockFace ?: BlockFace.UP)
        var floorY = front.y
        for (k in 0 until 30) { if (!soft(w.getBlockAt(front.x, floorY - 1, front.z))) break; floorY-- }
        val perp = Vector(-dir.z, 0.0, dir.x)
        val ch = Changes()
        val start = Vector(front.x + 0.5, floorY.toDouble(), front.z + 0.5)
        var entered = false
        var quiet = 0
        var i = 0.0
        while (i <= 128) {
            val c = start.clone().add(dir.clone().multiply(i))
            var cut = 0
            for (o in -1..1) {
                val x = floor(c.x + perp.x * o).toInt(); val z = floor(c.z + perp.z * o).toInt()
                val top = surface(w, x, z, floorY + 120, floorY)?.y ?: continue
                for (y in floorY..top + 8) {
                    val b = w.getBlockAt(x, y, z)
                    if (!b.type.isAir && diggable(b) && !b.isLiquid) { ch.set(b, Material.AIR); cut++ }
                }
            }
            if (cut > 0) { entered = true; quiet = 0 } else if (entered && ++quiet > 6) break
            i += 0.5
        }
        if (ch.map.isEmpty()) { bar(p, "Nothing to split here: point at the side of a mountain", false); return null }
        w.playSound(hit.location, Sound.ENTITY_WARDEN_SONIC_BOOM, 1.2f, 0.5f)
        w.spawnParticle(Particle.BLOCK, hit.location.add(0.5, 1.0, 0.5), 150, 1.5, 3.0, 1.5, 0.0, hit.blockData)
        bar(p, "The mountain splits. /wand undo closes it.", true)
        return ch.list()
    }

    /** The water parts: a dry path 5 wide across it, the water standing as walls, for [SPLIT_TICKS] ticks. */
    private fun splitWater(p: Player, hit: Block, dir: Vector): List<Array<Any>> {
        val w = hit.world
        val perp = Vector(-dir.z, 0.0, dir.x)
        val cols = LinkedHashMap<Long, IntArray>()                      // x,z -> [x, z, bottom, top]
        val saved = HashMap<Block, BlockData>()
        fun column(x: Int, z: Int): Boolean {
            var top = -1
            for (y in hit.y + 2 downTo hit.y - 2) if (wet(w.getBlockAt(x, y, z))) { top = y; break }
            if (top < 0) return false
            var y = top
            while (y > w.minHeight && wet(w.getBlockAt(x, y - 1, z))) y--
            cols.putIfAbsent((x.toLong() shl 32) or (z.toLong() and 0xffffffffL), intArrayOf(x, z, y, top))
            return true
        }
        for (sign in listOf(-1.0, 1.0)) {                               // from the point both ways, to the shores
            var dry = 0
            var i = 0.0
            while (i <= 128 && dry < 3) {
                val c = Vector(hit.x + 0.5, 0.0, hit.z + 0.5).add(dir.clone().multiply(i * sign))
                var any = false
                for (o in -2..2) if (column(floor(c.x + perp.x * o).toInt(), floor(c.z + perp.z * o).toInt())) any = true
                if (any) dry = 0 else dry++
                i += 0.5
            }
        }
        fun dryUp(first: Boolean) {
            for (c in cols.values) for (y in c[2]..c[3]) {
                val b = w.getBlockAt(c[0], y, c[1])
                if (!wet(b)) continue
                if (first) saved.putIfAbsent(b, b.blockData.clone())
                val d = b.blockData
                if (d is Waterlogged && b.type != Material.WATER) { d.isWaterlogged = false; b.setBlockData(d, false) }
                else b.setBlockData(Material.AIR.createBlockData(), false)
            }
        }
        dryUp(true)
        w.playSound(hit.location, Sound.ENTITY_ELDER_GUARDIAN_CURSE, 1f, 0.5f)
        w.playSound(hit.location, Sound.ITEM_BUCKET_FILL, 2f, 0.4f)
        var t = 0
        Bukkit.getScheduler().runTaskTimer(plugin, { task ->
            t++
            if (t >= SPLIT_TICKS) {
                for ((b, d) in saved) if (b.type.isAir || b.type == Material.WATER || b.blockData.let { it is Waterlogged && !it.isWaterlogged && b.type == d.material }) b.setBlockData(d, false)
                w.playSound(hit.location, Sound.ENTITY_GENERIC_SPLASH, 2f, 0.4f)
                task.cancel(); return@runTaskTimer
            }
            dryUp(false)
            if (t % 5 == 0) for (c in cols.values) if (rnd.nextInt(10) == 0)
                w.spawnParticle(Particle.SPLASH, c[0] + 0.5, c[3] + 1.0, c[1] + 0.5, 4, 0.3, 0.1, 0.3, 0.05)
        }, 1L, 1L)
        bar(p, "The water parts! Walk across – it closes again in ${SPLIT_TICKS / 20} s.", true)
        return emptyList()
    }
}
