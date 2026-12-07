package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.FluidCollisionMode
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Waterlogged
import org.bukkit.entity.Player

/**
 * The wand's water spells, like a bucket for lakes and seas:
 *
 *  drain  point at water (or lava): all of it that hangs together within [RADIUS] blocks goes, with seagrass, kelp and
 *         bubble columns, and waterlogged blocks dry out. At sea the water outside the circle stays and may run back in
 *         a little at the edge.
 *  flood  point at the bottom of a hole (a pond you dug, a valley, a drained lake) and it fills with water up to its
 *         rim; point at a side and it fills up to that block. Only as far as it is closed in within [RADIUS] blocks:
 *         where the water would run out over the land you get one bucket of water where you point instead.
 *         In the nether it is lava.
 *
 * Both can be undone with /wand undo. Not in the pure worlds, lava or winter.
 */
class WaterMagic {

    companion object {
        const val RADIUS = 48
        const val MAX = 120_000
        private val WEEDS = setOf(Material.SEAGRASS, Material.TALL_SEAGRASS, Material.KELP, Material.KELP_PLANT, Material.BUBBLE_COLUMN)
        private val SIDES = listOf(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.DOWN)
    }

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    private fun allowed(w: World) = !Pure.isPure(w) && !LavaRise.isLava(w) && !WinterGame.isWinter(w)

    /** The springs of waterfalls (until a restart): what was there before, so drain dries the mountain up as it was. */
    private val springs = HashMap<Block, BlockData>()

    private class Changes {
        val list = mutableListOf<Array<Any>>()
        fun set(b: Block, d: BlockData) { list.add(arrayOf(b, b.blockData.clone(), d.clone())); b.setBlockData(d, false) }
    }

    private fun wet(b: Block, lava: Boolean): Boolean =
        if (lava) b.type == Material.LAVA
        else b.type == Material.WATER || b.type in WEEDS || (b.blockData as? Waterlogged)?.isWaterlogged == true

    fun drain(p: Player): List<Array<Any>>? {
        if (!allowed(p.world)) { bar(p, "The water does not listen here", false); return null }
        val hit = p.rayTraceBlocks(320.0, FluidCollisionMode.ALWAYS)?.hitBlock          // as far as a waterfall can be made
        if (hit == null || !(hit.isLiquid || wet(hit, false))) { bar(p, "Point at water or lava", false); return null }
        val lava = hit.type == Material.LAVA
        val ch = Changes()
        val seen = HashSet<Block>()
        val queue = ArrayDeque<Block>()
        queue.add(hit); seen.add(hit)
        while (queue.isNotEmpty() && ch.list.size < MAX) {
            val b = queue.removeFirst()
            val d = b.blockData
            if (d is Waterlogged && d.isWaterlogged && !lava) {
                val dry = d.clone() as Waterlogged
                dry.isWaterlogged = false
                ch.set(b, dry)
            } else ch.set(b, springs.remove(b) ?: Material.AIR.createBlockData())   // a waterfall's spring: the mountain back
            for (f in listOf(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN)) {
                val n = b.getRelative(f)
                if (n in seen || n.y < n.world.minHeight || n.y >= n.world.maxHeight) continue
                if ((n.x - hit.x) * (n.x - hit.x) + (n.z - hit.z) * (n.z - hit.z) > RADIUS * RADIUS) continue
                if (!wet(n, lava)) continue
                seen.add(n); queue.add(n)
            }
        }
        hit.world.playSound(hit.location, Sound.ITEM_BUCKET_FILL, 1.2f, 0.6f)
        hit.world.spawnParticle(Particle.SPLASH, hit.location.add(0.5, 1.0, 0.5), 80, 2.0, 0.5, 2.0, 0.1)
        bar(p, "Drained ${ch.list.size} blocks of ${if (lava) "lava" else "water"}. /wand undo puts it back.", true)
        return ch.list
    }

    /** The air (and plants) that water poured at start would fill up to [level], or null if it is not closed in. */
    private fun basin(start: Block, level: Int, nether: Boolean): List<Block>? {
        fun free(b: Block) = b.type.isAir || b.isReplaceable && !b.isLiquid || b.type == Material.WATER && !nether
        if (!free(start) || start.y > level) return null
        val seen = HashSet<Block>()
        val fill = ArrayList<Block>()
        val queue = ArrayDeque<Block>()
        queue.add(start); seen.add(start)
        while (queue.isNotEmpty()) {
            val b = queue.removeFirst()
            fill.add(b)
            if (fill.size > MAX) return null
            for (f in SIDES) {
                val n = b.getRelative(f)
                if (n in seen || n.y < n.world.minHeight || !free(n)) continue
                if ((n.x - start.x) * (n.x - start.x) + (n.z - start.z) * (n.z - start.z) > RADIUS * RADIUS) return null
                seen.add(n); queue.add(n)
            }
            val up = b.getRelative(BlockFace.UP)                       // up as far as the level (a bowl wider higher up)
            if (up.y <= level && up !in seen && free(up)) { seen.add(up); queue.add(up) }
        }
        return fill
    }

    fun flood(p: Player): List<Array<Any>>? {
        if (!allowed(p.world)) { bar(p, "The water does not listen here", false); return null }
        val r = p.rayTraceBlocks(64.0, FluidCollisionMode.NEVER)
        val hit = r?.hitBlock
        val face = r?.hitBlockFace
        if (hit == null || face == null) { bar(p, "Point at the side or bottom of a hole", false); return null }
        val nether = p.world.environment == World.Environment.NETHER
        val fluid = (if (nether) Material.LAVA else Material.WATER).createBlockData()
        val start = hit.getRelative(face)
        var fill: List<Block>? = null
        if (face == BlockFace.UP) {
            // the bottom of a hole: fill as high as it stays closed in, up to the rim
            var level = start.y
            while (level < start.y + 48) { val f = basin(start, level, nether) ?: break; fill = f; level++ }
        } else fill = basin(start, hit.y, nether)                       // a side: up to the block you point at
        val ch = Changes()
        if (fill == null) {
            if (!(start.type.isAir || start.isReplaceable && !start.isLiquid)) { bar(p, "No room for water there", false); return null }
            ch.set(start, fluid)                                       // not closed in: one bucket
            p.world.playSound(start.location, Sound.ITEM_BUCKET_EMPTY, 1f, 1f)
            bar(p, "One bucket (nothing closed in to fill here). Point at the bottom or side of a hole to fill it.", true)
            return ch.list
        }
        for (b in fill) {
            val d = b.blockData
            if (d is Waterlogged && !nether) { val wd = d.clone() as Waterlogged; wd.isWaterlogged = true; ch.set(b, wd) }
            else if (b.type != fluid.material) ch.set(b, fluid)
        }
        p.world.playSound(start.location, Sound.ITEM_BUCKET_EMPTY, 1.2f, 0.6f)
        p.world.spawnParticle(Particle.SPLASH, start.location.add(0.5, 1.0, 0.5), 80, 2.0, 0.5, 2.0, 0.1)
        bar(p, "Filled ${ch.list.size} blocks with ${if (nether) "lava" else "water"}. /wand undo takes it away.", true)
        return ch.list
    }

    /**
     * waterfall: point at a mountain or hill (up to 320 blocks away). Along its top edge, [width] blocks wide, springs
     * open (a notch of water in the top and a curtain over the edge) and the water (or lava) falls down that side.
     * Taking it away with /wand undo, or drain pointed at the fall or its pool, dries it up and puts the top of the
 * mountain back as it was (drain remembers that until a restart); what has run down dries up by itself.
     */
    fun waterfall(p: Player, lava: Boolean, width: Int): List<Array<Any>>? {
        if (!allowed(p.world)) { bar(p, "The water does not listen here", false); return null }
        if (lava && Haven.isHaven(p.world)) { bar(p, "No lava in Haven", false); return null }
        val w = p.world
        val r = p.rayTraceBlocks(320.0, FluidCollisionMode.NEVER)
        val hit = r?.hitBlock ?: run { bar(p, "Point at a mountain or a hill", false); return null }
        // which way the side faces: the face you hit, or (on top) back towards you
        var n = r.hitBlockFace ?: BlockFace.UP
        if (n == BlockFace.UP || n == BlockFace.DOWN) {
            val d = p.location.direction.multiply(-1)
            n = if (Math.abs(d.x) > Math.abs(d.z)) (if (d.x > 0) BlockFace.EAST else BlockFace.WEST) else (if (d.z > 0) BlockFace.SOUTH else BlockFace.NORTH)
        }
        val side = when (n) { BlockFace.NORTH, BlockFace.SOUTH -> BlockFace.EAST; else -> BlockFace.SOUTH }
        val fluid = (if (lava) Material.LAVA else Material.WATER).createBlockData()
        val ch = Changes()
        var drop = 0
        for (i in -(width / 2)..(width - 1 - width / 2)) {
            val col = hit.getRelative(side, i)
            val topY = w.getHighestBlockYAt(col.x, col.z, org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES)
            if (topY < hit.y - 1) continue                                     // no cliff here
            val top = w.getBlockAt(col.x, topY, col.z)
            // follow the top towards the edge: the outermost column at this height
            var edge = top
            for (k in 0 until 24) {
                val out = edge.getRelative(n)
                val outTop = w.getHighestBlockYAt(out.x, out.z, org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES)
                if (outTop < topY - 1) break
                edge = w.getBlockAt(out.x, outTop, out.z)
            }
            val over = edge.getRelative(n).getRelative(BlockFace.UP, 0).let { w.getBlockAt(it.x, edge.y, it.z) }
            val notch = edge
            if (notch.type.isSolid && notch.type != Material.BEDROCK) ch.set(notch, fluid)
            val back = notch.getRelative(n.oppositeFace)
            if (back.type.isSolid && back.type != Material.BEDROCK && back.getRelative(BlockFace.UP).type.isAir) ch.set(back, fluid)
            if (over.type.isAir || over.isReplaceable && !over.isLiquid) ch.set(over, fluid)
            val ground = w.getHighestBlockYAt(over.x, over.z, org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES)
            drop = maxOf(drop, edge.y - ground)
        }
        if (ch.list.isEmpty()) { bar(p, "No edge to fall over here: point at the side of a mountain or hill", false); return null }
        for (e in ch.list) springs.putIfAbsent(e[0] as Block, e[1] as BlockData)
        w.playSound(hit.location, if (lava) Sound.BLOCK_LAVA_AMBIENT else Sound.WEATHER_RAIN_ABOVE, 2f, 0.6f)
        p.playSound(p.location, Sound.ITEM_BUCKET_EMPTY, 1f, 0.5f)
        bar(p, "A ${if (lava) "lava fall" else "waterfall"} $width wide${if (drop > 0) ", $drop blocks high" else ""}. /wand undo stops it.", true)
        return ch.list
    }
}
