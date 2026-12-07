package dev.etnan.creator

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.FluidCollisionMode
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.TreeType
import org.bukkit.World
import org.bukkit.block.Biome
import org.bukkit.block.Block
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Bisected
import org.bukkit.entity.Player
import java.util.Random
import kotlin.math.max
import kotlin.math.min

/**
 * The nature spells of the Magic Wand.
 *
 *  - biome: the land around where you point (radius [BIOME_R]) becomes the biome chosen with /wa biome <name>: grass,
 *    leaf and water colours, the ground (grass, sand, podzol, nylium, end stone …), snow, and the small plants. Only
 *    ground blocks are changed (never planks, stone or anything built), and trees are left standing.
 *  - grow: around where you point (radius [GROW_R]) plants, flowers and a few trees grow that fit the biome of each
 *    spot, saplings become trees and crops ripen.
 *
 * Both give the Wand a list for /wand undo: [Block, old BlockData, new BlockData] per block, and for biome a last
 * entry [Runnable] that puts the old biomes back.
 */
class WandNature {

    companion object {
        const val BIOME_R = 10
        const val GROW_R = 8
        const val DEFAULT_BIOME = "cherry_grove"

        private fun mats(vararg names: String): List<Material> = names.mapNotNull { Material.matchMaterial(it) }
        private fun trees(vararg names: String): List<TreeType> = names.mapNotNull { n -> TreeType.entries.firstOrNull { it.name == n } }

        /** Blocks that are ground and may be turned into another biome's ground. */
        private val GROUND = mats("grass_block", "dirt", "coarse_dirt", "podzol", "mycelium", "rooted_dirt", "mud", "moss_block",
            "pale_moss_block", "sand", "red_sand", "gravel", "snow_block", "terracotta", "netherrack", "crimson_nylium",
            "warped_nylium", "soul_sand", "soul_soil", "end_stone", "sculk").toSet()

        private val SAPLINGS = mapOf(
            "oak_sapling" to "TREE", "birch_sapling" to "BIRCH", "spruce_sapling" to "REDWOOD", "jungle_sapling" to "SMALL_JUNGLE",
            "acacia_sapling" to "ACACIA", "dark_oak_sapling" to "DARK_OAK", "cherry_sapling" to "CHERRY", "pale_oak_sapling" to "PALE_OAK",
            "mangrove_propagule" to "MANGROVE", "azalea" to "AZALEA", "flowering_azalea" to "AZALEA",
            "crimson_fungus" to "CRIMSON_FUNGUS", "warped_fungus" to "WARPED_FUNGUS",
            "red_mushroom" to "RED_MUSHROOM", "brown_mushroom" to "BROWN_MUSHROOM",
        ).mapNotNull { (m, t) -> val mat = Material.matchMaterial(m); val tt = trees(t).firstOrNull(); if (mat != null && tt != null) mat to tt else null }.toMap()

        private val CROPS = mats("wheat", "carrots", "potatoes", "beetroots", "nether_wart", "sweet_berry_bush", "cocoa",
            "melon_stem", "pumpkin_stem", "torchflower_crop").toSet()
    }

    /** What a biome looks like: ground, plants on land and in water, trees. top == null leaves the ground as it is. */
    private class Theme(
        val top: Material?, val under: Material?,
        val plants: List<Material> = emptyList(), val plantChance: Double = 0.0,
        val trees: List<TreeType> = emptyList(), val treeCount: Int = 0,
        val snow: Boolean = false, val water: List<Material> = emptyList(),
    )

    private val grass = Material.GRASS_BLOCK
    private val dirt = Material.DIRT

    private fun theme(b: Biome): Theme {
        val k = b.key.key
        val meadowFlowers = mats("short_grass", "tall_grass", "cornflower", "allium", "poppy", "oxeye_daisy", "dandelion", "azure_bluet")
        return when {
            k == "the_void" -> Theme(null, null)
            k == "warm_ocean" -> Theme(Material.SAND, Material.SAND, water = mats("seagrass", "tube_coral", "brain_coral", "bubble_coral", "fire_coral", "horn_coral", "sea_pickle"))
            k.contains("ocean") -> Theme(null, null, water = mats("seagrass", "seagrass", "kelp"), snow = k.contains("frozen"))
            k.contains("river") -> Theme(null, null, mats("short_grass"), 0.1, water = mats("seagrass"), snow = k.contains("frozen"))
            k.contains("mushroom") -> Theme(Material.MYCELIUM, dirt, mats("red_mushroom", "brown_mushroom"), 0.08, trees("RED_MUSHROOM", "BROWN_MUSHROOM"), 2)
            k == "ice_spikes" -> Theme(Material.SNOW_BLOCK, Material.SNOW_BLOCK, snow = true)
            k == "snowy_beach" -> Theme(Material.SAND, Material.SAND, snow = true)
            k == "beach" -> Theme(Material.SAND, Material.SAND)
            k == "stony_shore" -> Theme(null, null)
            k.contains("desert") -> Theme(Material.SAND, Material.SAND, mats("dead_bush", "cactus", "short_dry_grass", "tall_dry_grass"), 0.05)
            k.contains("badlands") -> Theme(Material.RED_SAND, Material.TERRACOTTA, mats("dead_bush", "cactus", "short_dry_grass"), 0.04,
                if (k.startsWith("wooded")) trees("TREE") else emptyList(), if (k.startsWith("wooded")) 2 else 0)
            k.contains("cherry") -> Theme(grass, dirt, mats("pink_petals", "pink_petals", "pink_petals", "short_grass"), 0.3, trees("CHERRY"), 3)
            k.contains("pale_garden") -> Theme(grass, dirt, mats("pale_moss_carpet", "pale_moss_carpet", "closed_eyeblossom", "short_grass"), 0.25, trees("PALE_OAK"), 3)
            k.contains("mangrove") -> Theme(Material.MUD, Material.MUD, mats("short_grass"), 0.05, trees("MANGROVE", "TALL_MANGROVE"), 3)
            k.contains("swamp") -> Theme(grass, dirt, mats("blue_orchid", "short_grass", "short_grass", "brown_mushroom"), 0.15, trees("SWAMP"), 2)
            k.contains("bamboo") -> Theme(Material.PODZOL, dirt, mats("bamboo", "bamboo", "fern"), 0.25, trees("JUNGLE_BUSH", "SMALL_JUNGLE"), 2)
            k.contains("jungle") -> Theme(grass, dirt, mats("fern", "short_grass", "melon"), 0.2, trees("JUNGLE", "SMALL_JUNGLE", "COCOA_TREE", "JUNGLE_BUSH"), 4)
            k.contains("savanna") -> Theme(grass, dirt, mats("short_grass", "short_grass", "tall_grass"), 0.25, trees("ACACIA"), 2)
            k.contains("dark_forest") -> Theme(grass, dirt, mats("short_grass", "red_mushroom", "brown_mushroom"), 0.12, trees("DARK_OAK", "DARK_OAK", "RED_MUSHROOM", "BROWN_MUSHROOM"), 4)
            k.contains("old_growth") && k.contains("taiga") ->
                Theme(Material.PODZOL, dirt, mats("fern", "large_fern", "sweet_berry_bush", "brown_mushroom"), 0.2, trees("MEGA_REDWOOD", "MEGA_PINE", "REDWOOD"), 3)
            k == "old_growth_birch_forest" -> Theme(grass, dirt, meadowFlowers, 0.15, trees("TALL_BIRCH"), 4)
            k.contains("taiga") -> Theme(grass, dirt, mats("fern", "large_fern", "sweet_berry_bush", "short_grass"), 0.15, trees("REDWOOD", "TALL_REDWOOD"), 3, snow = k.contains("snowy"))
            k == "grove" -> Theme(grass, dirt, emptyList(), 0.0, trees("REDWOOD", "TALL_REDWOOD"), 3, snow = true)
            k == "snowy_plains" -> Theme(grass, dirt, emptyList(), 0.0, trees("REDWOOD"), 1, snow = true)
            k == "snowy_slopes" || k.contains("peaks") -> Theme(Material.SNOW_BLOCK, Material.SNOW_BLOCK, snow = true)
            k.contains("birch") -> Theme(grass, dirt, meadowFlowers, 0.15, trees("BIRCH"), 4)
            k == "flower_forest" -> Theme(grass, dirt, mats("poppy", "dandelion", "allium", "azure_bluet", "red_tulip", "orange_tulip",
                "white_tulip", "pink_tulip", "oxeye_daisy", "cornflower", "lily_of_the_valley", "lilac", "rose_bush", "peony"), 0.4, trees("TREE", "BIRCH"), 3)
            k == "sunflower_plains" -> Theme(grass, dirt, mats("sunflower", "sunflower", "short_grass", "tall_grass"), 0.3, trees("TREE"), 1)
            k == "meadow" -> Theme(grass, dirt, meadowFlowers, 0.4, trees("TREE", "BIRCH"), 1)
            k == "lush_caves" -> Theme(Material.MOSS_BLOCK, Material.MOSS_BLOCK, mats("moss_carpet", "moss_carpet", "azalea", "flowering_azalea"), 0.3, trees("AZALEA"), 2)
            k == "deep_dark" -> Theme(Material.SCULK, Material.SCULK)
            k == "dripstone_caves" -> Theme(null, null)
            k.contains("windswept") -> Theme(null, null, mats("short_grass"), 0.1, trees("REDWOOD", "TREE"), 2)
            k.contains("forest") -> Theme(grass, dirt, mats("short_grass", "short_grass", "poppy", "dandelion", "lily_of_the_valley"), 0.15, trees("TREE", "TREE", "BIRCH", "BIG_TREE"), 4)
            k == "crimson_forest" -> Theme(Material.CRIMSON_NYLIUM, Material.NETHERRACK, mats("crimson_roots", "crimson_roots", "crimson_fungus"), 0.3, trees("CRIMSON_FUNGUS"), 3)
            k == "warped_forest" -> Theme(Material.WARPED_NYLIUM, Material.NETHERRACK, mats("warped_roots", "nether_sprouts", "warped_fungus"), 0.3, trees("WARPED_FUNGUS"), 3)
            k == "soul_sand_valley" -> Theme(Material.SOUL_SOIL, Material.SOUL_SAND)
            k == "basalt_deltas" -> Theme(Material.BASALT, Material.BLACKSTONE)
            k == "nether_wastes" -> Theme(Material.NETHERRACK, Material.NETHERRACK, mats("red_mushroom", "brown_mushroom"), 0.02)
            k == "end_highlands" -> Theme(Material.END_STONE, Material.END_STONE, trees = trees("CHORUS_PLANT"), treeCount = 2)
            k.startsWith("end_") || k == "the_end" || k == "small_end_islands" -> Theme(Material.END_STONE, Material.END_STONE)
            else -> Theme(grass, dirt, mats("short_grass", "short_grass", "tall_grass", "dandelion", "poppy", "oxeye_daisy", "azure_bluet"), 0.2, trees("TREE"), 1)
        }
    }

    // --- Biomes by name -----------------------------------------------------------------------------

    private val registry get() = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME)

    private fun nameOf(b: Biome): String = if (b.key.namespace == NamespacedKey.MINECRAFT) b.key.key else b.key.toString()

    /** Every biome the server knows (Haven's too), by the name /wa biome takes. */
    fun biomeNames(): List<String> = registry.map { nameOf(it) }.sorted()

    fun biome(name: String?): Biome? {
        if (name == null) return null
        val n = name.lowercase()
        return registry.firstOrNull { nameOf(it) == n || it.key.toString() == n }
    }

    // --- Where the spells land ----------------------------------------------------------------------

    private fun aim(p: Player): Block? {
        val r = p.rayTraceBlocks(64.0, FluidCollisionMode.ALWAYS) ?: return null
        return r.hitBlock
    }

    private fun isPlant(b: Block) = !b.type.isAir && !b.isLiquid && b.isReplaceable

    private fun passThrough(b: Block) = b.type.isAir || isPlant(b) || Tag.LEAVES.isTagged(b.type) || Tag.LOGS.isTagged(b.type)

    /** The highest solid block of the column x,z near y (looking through air, plants, leaves and trunks), or null. */
    private fun surface(w: World, x: Int, y: Int, z: Int): Block? {
        val hi = min(w.maxHeight - 1, y + 12)
        val lo = max(w.minHeight, y - 12)
        for (yy in hi downTo lo) {
            val b = w.getBlockAt(x, yy, z)
            if (passThrough(b) || b.isLiquid) continue
            return b
        }
        return null
    }

    /** Collects what the spell changes, for /wand undo. */
    private class Changes {
        val list = mutableListOf<Array<Any>>()
        fun set(b: Block, data: BlockData) {
            list.add(arrayOf(b, b.blockData.clone(), data.clone()))
            b.setBlockData(data, false)
        }
        fun set(b: Block, m: Material) = set(b, m.createBlockData())
    }

    /** Puts a plant on top of ground (both halves of a tall one, water plants in water). False if it cannot stand there. */
    private fun plant(at: Block, m: Material, ch: Changes, inWater: Boolean): Boolean {
        val data = m.createBlockData()
        if (!data.isSupported(at)) return false
        if (m == Material.CACTUS) for (f in listOf(at.getRelative(1, 0, 0), at.getRelative(-1, 0, 0), at.getRelative(0, 0, 1), at.getRelative(0, 0, -1)))
            if (!f.type.isAir) return false
        if (data is Bisected) {
            val top = at.getRelative(0, 1, 0)
            if (!(if (inWater) top.type == Material.WATER else top.type.isAir)) return false
            data.half = Bisected.Half.BOTTOM
            ch.set(at, data)
            val up = m.createBlockData() as Bisected
            up.half = Bisected.Half.TOP
            ch.set(top, up)
            return true
        }
        if (data is org.bukkit.block.data.Waterlogged) data.isWaterlogged = inWater
        ch.set(at, data)
        return true
    }

    private fun refresh(w: World, cx: Int, cz: Int, r: Int) {
        for (x in ((cx - r) shr 4)..((cx + r) shr 4)) for (z in ((cz - r) shr 4)..((cz + r) shr 4))
            @Suppress("DEPRECATION") w.refreshChunk(x, z)
    }

    // --- biome --------------------------------------------------------------------------------------

    /** Turns the land around where p points into [biome]. Returns the undo list, or null when nothing was hit. */
    fun changeBiome(p: Player, biome: Biome): List<Array<Any>>? {
        val hit = aim(p) ?: run { p.sendActionBar(Component.text("Point at the ground", NamedTextColor.RED)); return null }
        val w = hit.world
        val th = theme(biome)
        val rnd = Random()
        val ch = Changes()
        val oldBiomes = mutableMapOf<Triple<Int, Int, Int>, Biome>()
        val cx = hit.x; val cz = hit.z
        for (dx in -BIOME_R..BIOME_R) for (dz in -BIOME_R..BIOME_R) {
            if (dx * dx + dz * dz > BIOME_R * BIOME_R) continue
            val x = cx + dx; val z = cz + dz
            val ground = surface(w, x, hit.y, z)
            val gy = ground?.y ?: hit.y
            // the biome, a good way up and down (biomes are stored in cells of 4x4x4)
            var y = max(w.minHeight, gy - 16)
            while (y <= min(w.maxHeight - 1, gy + 48)) {
                val key = Triple(x, y, z)
                if (key !in oldBiomes) oldBiomes[key] = w.getBiome(x, y, z)
                w.setBiome(x, y, z, biome)
                y += 4
            }
            if (ground == null) continue
            val above = ground.getRelative(0, 1, 0)
            val wet = above.type == Material.WATER
            // the ground
            if (th.top != null && ground.type in GROUND && (!wet || th.water.isNotEmpty())) {
                val top = if (wet && th.top == grass) dirt else th.top
                if (ground.type != top) ch.set(ground, top)
                val under = ground.getRelative(0, -1, 0)
                if (th.under != null && under.type in GROUND && under.type != th.under) ch.set(under, th.under)
            }
            // old plants and snow go, new ones may come
            if (wet) {
                if (th.water.isNotEmpty() && above.type == Material.WATER && rnd.nextDouble() < 0.15)
                    plant(above, th.water[rnd.nextInt(th.water.size)], ch, true)
                continue
            }
            if (isPlant(above)) {
                val up = above.getRelative(0, 1, 0)
                if (isPlant(up)) ch.set(up, Material.AIR)
                ch.set(above, Material.AIR)
            }
            if (!above.type.isAir) continue
            if (th.plants.isNotEmpty() && rnd.nextDouble() < th.plantChance * 0.6) {
                if (plant(above, th.plants[rnd.nextInt(th.plants.size)], ch, false)) continue
            }
            if (th.snow && ground.type.isSolid && Material.SNOW.createBlockData().isSupported(above)) ch.set(above, Material.SNOW)
        }
        refresh(w, cx, cz, BIOME_R)
        w.spawnParticle(Particle.COMPOSTER, hit.location.add(0.5, 1.5, 0.5), 200, BIOME_R / 2.0, 1.5, BIOME_R / 2.0, 0.0)
        w.playSound(hit.location, Sound.BLOCK_AMETHYST_BLOCK_RESONATE, 1f, 1.2f)
        p.sendActionBar(Component.text("The land became ${nameOf(biome).replace('_', ' ')}. /wand undo turns it back.", NamedTextColor.GOLD))
        val out = ch.list.toMutableList()
        val restore = Runnable {
            for ((k, b) in oldBiomes) w.setBiome(k.first, k.second, k.third, b)
            refresh(w, cx, cz, BIOME_R)
        }
        out.add(arrayOf(restore))
        return out
    }

    // --- grow ---------------------------------------------------------------------------------------

    /** Plants, flowers and trees grow around where p points, as the biome of each spot has them. Returns the undo list or null. */
    fun grow(p: Player): List<Array<Any>>? {
        val hit = aim(p) ?: run { p.sendActionBar(Component.text("Point at the ground", NamedTextColor.RED)); return null }
        val w = hit.world
        val rnd = Random()
        val ch = Changes()
        var plants = 0; var trees = 0; var ripe = 0
        // crops ripen, saplings become trees
        for (dx in -GROW_R..GROW_R) for (dy in -6..6) for (dz in -GROW_R..GROW_R) {
            if (dx * dx + dz * dz > GROW_R * GROW_R) continue
            val y = hit.y + dy
            if (y < w.minHeight || y >= w.maxHeight) continue
            val b = w.getBlockAt(hit.x + dx, y, hit.z + dz)
            val d = b.blockData
            if (b.type in CROPS && d is Ageable && d.age < d.maximumAge) {
                val nd = d.clone() as Ageable
                nd.age = nd.maximumAge
                ch.set(b, nd); ripe++
            } else {
                val tt = SAPLINGS[b.type] ?: continue
                if (b.type == Material.RED_MUSHROOM || b.type == Material.BROWN_MUSHROOM) continue   // loose mushrooms stay small
                val old = b.blockData.clone()
                b.setType(Material.AIR, false)
                if (tree(w, b, tt, rnd, ch)) { ch.list.add(arrayOf(b, old, Material.AIR.createBlockData())); trees++ }   // after the tree: undo clears the trunk first
                else b.setBlockData(old, false)
            }
        }
        // new plants
        val spots = mutableListOf<Block>()
        for (dx in -GROW_R..GROW_R) for (dz in -GROW_R..GROW_R) {
            if (dx * dx + dz * dz > GROW_R * GROW_R) continue
            val ground = surface(w, hit.x + dx, hit.y, hit.z + dz) ?: continue
            val above = ground.getRelative(0, 1, 0)
            val th = theme(above.biome)
            if (above.type == Material.WATER) {
                if (th.water.isNotEmpty() && rnd.nextDouble() < 0.3 && plant(above, th.water[rnd.nextInt(th.water.size)], ch, true)) plants++
                continue
            }
            if (!above.type.isAir) continue
            spots.add(above)
            if (th.plants.isNotEmpty() && rnd.nextDouble() < th.plantChance && plant(above, th.plants[rnd.nextInt(th.plants.size)], ch, false)) plants++
        }
        // a few trees, not too close together
        spots.shuffle(rnd)
        val planted = mutableListOf<Block>()
        val want = theme(hit.getRelative(0, 1, 0).biome).treeCount
        for (s in spots) {
            if (trees >= want) break
            if (!s.type.isAir || planted.any { it.location.distanceSquared(s.location) < 25.0 }) continue
            val th = theme(s.biome)
            if (th.trees.isEmpty() || !s.getRelative(0, -1, 0).type.isSolid) continue
            if (tree(w, s, th.trees[rnd.nextInt(th.trees.size)], rnd, ch)) { planted.add(s); trees++ }
        }
        if (plants + trees + ripe == 0) { p.sendActionBar(Component.text("Nothing would grow here", NamedTextColor.GRAY)); return null }
        w.spawnParticle(Particle.HAPPY_VILLAGER, hit.location.add(0.5, 1.5, 0.5), 120, GROW_R / 2.0, 1.5, GROW_R / 2.0, 0.0)
        w.playSound(hit.location, Sound.ITEM_BONE_MEAL_USE, 1f, 0.9f)
        val parts = listOfNotNull(
            if (plants > 0) "$plants plants" else null, if (trees > 0) "$trees trees" else null, if (ripe > 0) "$ripe crops ripened" else null)
        p.sendActionBar(Component.text("It grew: ${parts.joinToString(", ")}. /wand undo takes it away.", NamedTextColor.GOLD))
        return ch.list
    }

    /** Grows a tree at b, recording every block it places. */
    private fun tree(w: World, b: Block, t: TreeType, rnd: Random, ch: Changes): Boolean {
        val placed = mutableListOf<Array<Any>>()
        val ok = w.generateTree(b.location, rnd, t, java.util.function.Predicate<org.bukkit.block.BlockState> { state ->
            placed.add(arrayOf(state.block, state.block.blockData.clone(), state.blockData.clone()))
            true
        })
        if (ok) ch.list.addAll(placed)
        return ok
    }
}
