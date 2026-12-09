package dev.etnan.creator

import java.util.UUID
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Item
import org.bukkit.entity.Mannequin
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType

/**
 * The Magic Wand spells that set blocks by hand: floor, wall, sow and duplicate, and /wand undo for the last change of
 * every spell. A change is a list of [block, data before] (floor and wall: the blocks are refunded),
 * [block, data before, data after] (only blocks that still are the copy go back) or [Runnable] (the biomes back).
 */
class WandBuild(
    private val aim: WandAim,
    private val rewinder: Rewind,
    /** On the wolf and figure of a helper: those are not duplicated. */
    private val helperKey: NamespacedKey,
) {
    private val undo = HashMap<UUID, List<Array<Any>>>()

    /** The last change of p for /wand undo, and written in the journal for rewind (and its land made safe). */
    fun remember(p: Player, u: List<Array<Any>>) {
        undo[p.uniqueId] = u
        if (u.isNotEmpty() && u[0].size >= 2) rewinder.record(u)
    }

    /** The last change of p for /wand undo only: what rewind did is not a change to rewind. */
    fun rememberUnwritten(p: Player, u: List<Array<Any>>) {
        undo[p.uniqueId] = u
    }

    fun undo(p: Player) {
        val u = undo.remove(p.uniqueId)
        if (u.isNullOrEmpty()) { p.sendMessage("Nothing to undo."); return }
        var back = 0
        if (u[0].size != 2) {                              // from duplicate, biome, grow: no refund, only blocks that are still the copy
            for (o in u) {
                if (o.size == 1) { (o[0] as Runnable).run(); continue }      // the biomes back
                val b = o[0] as Block
                if (b.type == (o[2] as BlockData).material) { b.blockData = o[1] as BlockData; back++ }
            }
            p.sendMessage("Undid $back blocks.")
            return
        }
        val m = (u[0][0] as Block).type
        for (o in u) {
            val b = o[0] as Block
            if (b.type == m) { b.blockData = o[1] as BlockData; back++ }
        }
        val refund = p.gameMode != GameMode.CREATIVE
        if (refund && back > 0) for (left in p.inventory.addItem(ItemStack(m, back)).values) p.world.dropItemNaturally(p.location, left)
        p.sendMessage("Undid $back blocks" + if (refund) " (the blocks are back in your inventory)." else ".")
    }

    // --- Building -----------------------------------------------------------------------------------

    /** Floor (click the ground: the air layer above, enclosed by walls, decides the shape) or ceiling/layer (click a side). */
    fun floor(p: Player): Boolean {
        val mat = p.inventory.itemInOffHand.type
        if (mat.isAir || !mat.isBlock || !mat.isSolid) {
            p.sendActionBar(Component.text("Hold the block you want to use in your off hand (F swaps hands)", NamedTextColor.RED))
            return false
        }
        val r = aim.blockHit(p, 48.0)
        val hit = r?.hitBlock
        val face = r?.hitBlockFace
        if (hit == null || face == null) return aim.miss(p)
        val start = hit.getRelative(face)
        if (face == BlockFace.DOWN || !start.isEmpty) {
            p.sendActionBar(Component.text("Point at the ground inside the room (floor) or at the wall from inside (ceiling)", NamedTextColor.RED))
            return false
        }
        // flood the air layer at start.y, bounded by anything solid
        val region = ArrayList<Block>()
        val seen = hashSetOf(start)
        val q = java.util.ArrayDeque(listOf(start))
        while (!q.isEmpty()) {
            val c = q.poll()
            region.add(c)
            if (region.size > MAX_FLOOR) {
                p.sendMessage("The frame is not closed (or over $MAX_FLOOR blocks). Fill holes in the walls at that height and try again.")
                return false
            }
            for (f in AROUND) {
                val n = c.getRelative(f)
                if (seen.add(n) && free(n)) q.add(n)
            }
        }
        val up = face == BlockFace.UP
        return place(p, region.map { if (up) it.getRelative(BlockFace.DOWN) else it }, mat, if (up) "Floor" else "Ceiling")
    }

    /** Extends the clicked surface: every connected block of the same type on that plane gets a copy in front of it. */
    fun wall(p: Player): Boolean {
        val r = aim.blockHit(p, 32.0)
        val hit = r?.hitBlock
        val face = r?.hitBlockFace
        if (hit == null || face == null) return aim.miss(p)
        val m = hit.type
        val targets = ArrayList<Block>()
        val seen = hashSetOf(hit)
        val q = java.util.ArrayDeque(listOf(hit))
        val sides = (AROUND + listOf(BlockFace.UP, BlockFace.DOWN)).filter { it != face && it != face.oppositeFace }
        while (!q.isEmpty() && targets.size < 64) {
            val c = q.poll()
            val front = c.getRelative(face)
            if (!free(front)) continue
            targets.add(front)
            for (f in sides) {
                val n = c.getRelative(f)
                if (seen.add(n) && n.type == m) q.add(n)
            }
        }
        if (targets.isEmpty()) return aim.miss(p)
        return place(p, targets, m, "Wall")
    }

    private fun place(p: Player, targets: List<Block>, m: Material, what: String): Boolean {
        val free = p.gameMode == GameMode.CREATIVE
        val have = if (free) Int.MAX_VALUE else count(p, m)
        if (have < targets.size) {
            p.sendMessage("$what: needs ${targets.size} ${m.key.key}, you have $have.")
            return false
        }
        val u = ArrayList<Array<Any>>()
        for (b in targets) {
            u.add(arrayOf(b, b.blockData.clone()))
            b.type = m
        }
        if (!free) p.inventory.removeItem(ItemStack(m, targets.size))
        remember(p, u)
        p.sendActionBar(Component.text("$what: ${targets.size} blocks. /wand undo undoes it.", NamedTextColor.GOLD))
        return true
    }

    // --- Duplicate ----------------------------------------------------------------------------------

    /**
     * Doubles what the player points at: the nearest entity (mob, item, armour stand …), otherwise a tree or a
     * block; pointing at nothing doubles the item in the off hand.
     */
    fun duplicate(p: Player): Boolean {
        val eye = p.eyeLocation
        val er = p.world.rayTraceEntities(eye, eye.direction, 32.0, 0.3) { e ->
            e !== p && e !is Player && e !is Mannequin && !e.persistentDataContainer.has(helperKey, PersistentDataType.STRING)
        }
        val br = aim.blockHit(p, 32.0)
        val e = er?.hitEntity
        if (er != null && e != null && (br == null || er.hitPosition.distanceSquared(eye.toVector()) < br.hitPosition.distanceSquared(eye.toVector()))) {
            if (aim.beyond(p, e)) return false
            if (e is Item) {
                val copy = e.itemStack.clone()
                e.world.dropItem(e.location, copy)
                p.sendActionBar(Component.text("Duplicated ${copy.amount} ${named(copy.type)}", NamedTextColor.GOLD))
            } else {
                // copy() gives null for what cannot be copied, whatever its signature says
                val c: org.bukkit.entity.Entity? = e.copy(e.location.add(0.3, 0.0, 0.3))
                if (c == null) { p.sendActionBar(Component.text("That cannot be duplicated", NamedTextColor.RED)); return false }
                p.sendActionBar(Component.text("Duplicated " + e.type.key.key.replace('_', ' '), NamedTextColor.GOLD))
            }
            e.world.spawnParticle(Particle.END_ROD, e.location.add(0.0, e.height / 2, 0.0), 25, 0.4, 0.5, 0.4, 0.02)
            return true
        }
        val b = br?.hitBlock
        if (br != null && b != null) {
            if (Tag.LOGS.isTagged(b.type)) return duplicateTree(p, b)
            if (b.type.hardness < 0) { p.sendActionBar(Component.text("That block cannot be duplicated", NamedTextColor.RED)); return false }
            val to = b.getRelative(br.hitBlockFace ?: BlockFace.UP)
            if (!(to.isEmpty || to.isReplaceable)) { p.sendActionBar(Component.text("No room next to it", NamedTextColor.RED)); return false }
            val old = to.blockData.clone()
            b.state.copy(to.location).update(true, false)
            remember(p, arrayListOf(arrayOf(to, old, to.blockData.clone())))
            to.world.spawnParticle(Particle.END_ROD, to.location.add(0.5, 0.5, 0.5), 15, 0.3, 0.3, 0.3, 0.02)
            p.sendActionBar(Component.text("Duplicated " + named(b.type), NamedTextColor.GOLD))
            return true
        }
        val off = p.inventory.itemInOffHand
        if (off.type.isAir) {
            p.sendActionBar(Component.text("Point at a mob, an item, a tree or a block (or hold an item in your off hand)", NamedTextColor.RED))
            return false
        }
        for (left in p.inventory.addItem(off.clone()).values) p.world.dropItemNaturally(p.location, left)
        p.sendActionBar(Component.text("Duplicated ${off.amount} ${named(off.type)}", NamedTextColor.GOLD))
        return true
    }

    /** Copies the whole tree (connected logs, then the leaves around them) and plants the copy beside it. */
    private fun duplicateTree(p: Player, start: Block): Boolean {
        val logs = HashSet<Block>()
        val q = java.util.ArrayDeque(listOf(start))
        while (!q.isEmpty() && logs.size < 600) {
            val b = q.poll()
            if (!logs.add(b)) continue
            for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
                val n = b.getRelative(dx, dy, dz)
                if (n !in logs && Tag.LOGS.isTagged(n.type) && Math.abs(n.x - start.x) <= 12 && Math.abs(n.z - start.z) <= 12) q.add(n)
            }
        }
        val x0 = logs.minOf { it.x }
        val x1 = logs.maxOf { it.x }
        val y0 = logs.minOf { it.y }
        val y1 = logs.maxOf { it.y }
        val z0 = logs.minOf { it.z }
        val z1 = logs.maxOf { it.z }
        val parts = ArrayList(logs)
        val w = start.world
        for (x in x0 - 4..x1 + 4) for (y in y0..y1 + 4) for (z in z0 - 4..z1 + 4) {
            val b = w.getBlockAt(x, y, z)
            if (Tag.LEAVES.isTagged(b.type) || b.type == Material.VINE || b.type == Material.BEE_NEST || b.type == Material.COCOA) parts.add(b)
            if (parts.size > TREE_MAX) break
        }
        // beside the tree, to the side the player is not looking along
        val dir = p.location.direction
        val alongX = Math.abs(dir.x) > Math.abs(dir.z)
        val dx = if (alongX) 0 else (x1 - x0 + 9) * (if (dir.z > 0) -1 else 1)
        val dz = if (alongX) (z1 - z0 + 9) * (if (dir.x > 0) 1 else -1) else 0
        // put the copy on the ground there
        val base = logs.first { it.y == y0 }
        val bx = base.x + dx
        val bz = base.z + dz
        val ground = (y0 + 6 downTo y0 - 12).firstOrNull {
            val m = w.getBlockAt(bx, it, bz).type
            m.isSolid && !Tag.LEAVES.isTagged(m) && !Tag.LOGS.isTagged(m)
        }
        val dy = if (ground == null) 0 else ground + 1 - y0
        val u = ArrayList<Array<Any>>()
        for (b in parts) {
            val to = b.getRelative(dx, dy, dz)
            if (!(to.isEmpty || to.isReplaceable || Tag.LEAVES.isTagged(to.type))) continue
            val old = to.blockData.clone()
            to.setBlockData(b.blockData.clone(), false)
            u.add(arrayOf(to, old, to.blockData.clone()))
        }
        if (u.isEmpty()) { p.sendActionBar(Component.text("No room for a copy of the tree", NamedTextColor.RED)); return false }
        remember(p, u)
        val at = w.getBlockAt(bx, y0 + dy, bz).location.add(0.5, 1.0, 0.5)
        w.spawnParticle(Particle.HAPPY_VILLAGER, at, 60, 1.5, 2.0, 1.5, 0.0)
        p.sendActionBar(Component.text("Duplicated the tree (${u.size} blocks). /wand undo removes the copy.", NamedTextColor.GOLD))
        return true
    }

    // --- Seeds --------------------------------------------------------------------------------------

    fun sow(p: Player): Boolean {
        var c = aim.blockHit(p, 16.0)?.hitBlock ?: return aim.miss(p)
        if (c.type != Material.FARMLAND && c.type != Material.SOUL_SAND) c = c.getRelative(BlockFace.DOWN)
        val off = p.inventory.itemInOffHand.type
        val seed = if (CROPS.containsKey(off)) off else CROPS.keys.firstOrNull { p.inventory.contains(it) }
        if (seed == null) { p.sendActionBar(Component.text("No seeds in your inventory", NamedTextColor.RED)); return false }
        val soil = if (seed == Material.NETHER_WART) Material.SOUL_SAND else Material.FARMLAND
        val free = p.gameMode == GameMode.CREATIVE
        var planted = 0
        for (dx in -2..2) for (dz in -2..2) {
            val s = c.getRelative(dx, 0, dz)
            val above = s.getRelative(BlockFace.UP)
            if (s.type != soil || !above.isEmpty) continue
            if (!free && !p.inventory.containsAtLeast(ItemStack(seed), 1)) break     // out of seeds: on to the next row, which ends the same way
            above.type = CROPS.getValue(seed)
            val a = above.blockData
            if (a is Ageable) { a.age = 0; above.blockData = a }
            if (!free) p.inventory.removeItem(ItemStack(seed, 1))
            planted++
        }
        if (planted == 0) { p.sendActionBar(Component.text("No free farmland here", NamedTextColor.GRAY)); return false }
        p.sendActionBar(Component.text("Sowed $planted", NamedTextColor.GREEN))
        return true
    }

    companion object {
        private const val MAX_FLOOR = 4096
        private const val TREE_MAX = 4000
        private val AROUND = listOf(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)

        private val CROPS: Map<Material, Material> = mapOf(Material.WHEAT_SEEDS to Material.WHEAT, Material.CARROT to Material.CARROTS,
            Material.POTATO to Material.POTATOES, Material.BEETROOT_SEEDS to Material.BEETROOTS, Material.NETHER_WART to Material.NETHER_WART)

        /** Air, or grass and the like that a block may take the place of. */
        private fun free(b: Block): Boolean = b.isEmpty || b.isReplaceable && !b.isLiquid

        private fun named(m: Material): String = m.key.key.replace('_', ' ')

        private fun count(p: Player, m: Material): Int {
            var n = 0
            for (it in p.inventory.contents) if (it != null && it.type == m && !it.hasItemMeta()) n += it.amount
            return n
        }
    }
}
