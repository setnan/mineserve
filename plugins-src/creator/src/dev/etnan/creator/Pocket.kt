package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.BlockData
import org.bukkit.block.structure.Mirror
import org.bukkit.block.structure.StructureRotation
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.BlockTransformer
import org.bukkit.util.BlockVector
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.io.File
import java.util.Random
import java.util.UUID
import kotlin.math.roundToInt

/**
 * pocket: point at a place and everything around it (/wa radius) from the ground up shrinks and flies into your hand:
 * houses, trees, chests with what is in them, animals. You get a pocket (a heart of the sea) to carry. Right-click the
 * ground with it and the place grows up there again, turned the way you look. Where it had open air, what is at the
 * new spot (hills, trees) stays; its rooms are cleared.
 *
 * The place is kept as a structure file in plugins/Creator/pockets/ (not in the item, which would get too big),
 * and the file is gone once it is set up, so a copied pocket is empty. No /wand undo: pocket it again.
 */
class Pocket(private val plugin: JavaPlugin, private val terrain: Terrain) : Listener {

    companion object { const val MAX_HEIGHT = 64; const val SHOW = 2500 }

    private val idKey = NamespacedKey(plugin, "pocket_id")
    private val yawKey = NamespacedKey(plugin, "pocket_yaw")
    private val dir = File(plugin.dataFolder, "pockets")
    private val rnd = Random()

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))
    private fun allowed(w: World) = !Pure.isPure(w) && !LavaRise.isLava(w) && !WinterGame.isWinter(w)
    private fun isPocket(it: ItemStack?) = it != null && it.hasItemMeta() && it.itemMeta.persistentDataContainer.has(idKey)
    private fun file(id: String) = File(dir, "$id.nbt")

    // --- taking a place up -------------------------------------------------------------------------------

    fun cast(p: Player, radius: Int): Boolean {
        val w = p.world
        if (!allowed(w)) { bar(p, "The land does not listen here", false); return false }
        val hit = p.rayTraceBlocks(96.0, FluidCollisionMode.NEVER)?.hitBlock ?: run { bar(p, "Point at the place to take", false); return false }
        // the ground: down from what you point at (a wall) to the first natural block
        var g = hit
        while (!terrain.natural(g.type) && g.y > hit.y - 32 && g.y > w.minHeight) g = g.getRelative(BlockFace.DOWN)
        if (!terrain.natural(g.type)) g = hit
        val r = radius.coerceIn(2, 24)
        val x0 = hit.x - r; val z0 = hit.z - r; val gy = g.y; val side = 2 * r + 1
        var top = gy
        for (x in x0 until x0 + side) for (z in z0 until z0 + side) {
            for (y in minOf(w.maxHeight - 1, gy + MAX_HEIGHT) downTo top + 1) if (!w.getBlockAt(x, y, z).type.isAir) { top = y; break }
        }
        if (top == gy) { bar(p, "There is nothing above the ground here to take", false); return false }
        val height = top - gy + 1

        val sm = Bukkit.getStructureManager()
        val s = sm.createStructure()
        s.fill(Location(w, x0.toDouble(), gy.toDouble(), z0.toDouble()), BlockVector(side, height, side), true)
        val id = UUID.randomUUID().toString()
        try { dir.mkdirs(); sm.saveStructure(file(id), s) } catch (e: Exception) {
            plugin.logger.warning("pocket: could not save $id: $e"); bar(p, "The pocket would not close", false); return false
        }

        // what it is mostly made of, for the name
        val count = HashMap<Material, Int>()
        var blocks = 0
        val shown = ArrayList<BlockDisplay>()
        val hand = p.location.add(0.0, 1.0, 0.0)
        for (y in gy..top) for (x in x0 until x0 + side) for (z in z0 until z0 + side) {
            val b = w.getBlockAt(x, y, z)
            if (b.type.isAir) continue
            blocks++
            if (!terrain.natural(b.type) && !b.isLiquid) count.merge(b.type, 1, Int::plus)
            if (seen(b) && (shown.size < SHOW || rnd.nextInt(8) == 0) && shown.size < SHOW * 2) shown += display(w, b.location, b.blockData)
        }
        // the copies fly into your hand, shrinking
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            for (d in shown) if (d.isValid) {
                val to = hand.toVector().subtract(d.location.toVector())
                d.interpolationDelay = 0; d.interpolationDuration = 24
                d.transformation = Transformation(Vector3f(to.x.toFloat(), to.y.toFloat(), to.z.toFloat()), Quaternionf(), Vector3f(0.02f), Quaternionf())
            }
        }, 2L)
        Bukkit.getScheduler().runTaskLater(plugin, Runnable { for (d in shown) d.remove() }, 28L)

        // and the place itself is gone: the animals, then everything above the ground; the ground stays, built floors become ground
        for (e in w.getNearbyEntities(org.bukkit.util.BoundingBox(x0.toDouble(), gy.toDouble(), z0.toDouble(), (x0 + side).toDouble(), (top + 1).toDouble(), (z0 + side).toDouble())))
            if (e !is Player && e !is BlockDisplay) e.remove()
        for (y in top downTo gy + 1) for (x in x0 until x0 + side) for (z in z0 until z0 + side) {
            val b = w.getBlockAt(x, y, z)
            if (!b.type.isAir) b.setType(Material.AIR, false)
        }
        for (x in x0 until x0 + side) for (z in z0 until z0 + side) {
            val b = w.getBlockAt(x, gy, z)
            if (b.type.isAir || terrain.natural(b.type)) continue
            val below = b.getRelative(BlockFace.DOWN).type
            b.setType(when {
                below == Material.DIRT || below == Material.GRASS_BLOCK -> Material.GRASS_BLOCK
                below.isAir || !below.isSolid -> Material.AIR
                else -> below
            }, false)
        }

        val what = count.maxByOrNull { it.value }?.key?.name?.lowercase()?.replace('_', ' ')
        val item = ItemStack(Material.HEART_OF_THE_SEA)
        val m = item.itemMeta
        m.displayName(Component.text("Pocket: " + (what?.let { "a place of $it" } ?: "a piece of land") + " ($side×$height×$side)", NamedTextColor.AQUA)
            .decoration(TextDecoration.ITALIC, false))
        m.lore(listOf(
            Component.text("$blocks blocks, from ${w.name}", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("Right-click the ground to set it up there", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("It faces the way you look", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)))
        m.setMaxStackSize(1)
        m.setEnchantmentGlintOverride(true)
        m.persistentDataContainer.set(idKey, PersistentDataType.STRING, id)
        m.persistentDataContainer.set(yawKey, PersistentDataType.FLOAT, p.location.yaw)
        item.itemMeta = m
        for (left in p.inventory.addItem(item).values) w.dropItem(p.location, left)

        w.playSound(hit.location, Sound.BLOCK_BEACON_DEACTIVATE, 2f, 1.4f)
        w.playSound(p.location, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1.6f)
        w.spawnParticle(Particle.REVERSE_PORTAL, hit.location.add(0.5, 1.0, 0.5), 400, r.toDouble(), height / 2.0, r.toDouble(), 0.05)
        bar(p, "In your pocket: $side×$height×$side, $blocks blocks. Right-click the ground with it to set it up.", true)
        return true
    }

    /** A block that can be seen: something beside it is open. */
    private fun seen(b: Block) = BlockFace.entries.take(6).any { !b.getRelative(it).type.isOccluding }

    private fun display(w: World, at: Location, d: BlockData): BlockDisplay =
        w.spawn(at, BlockDisplay::class.java) { x -> x.block = d; x.isPersistent = false }

    // --- setting it up -----------------------------------------------------------------------------------

    private fun rot(r: StructureRotation, x: Int, z: Int): Pair<Int, Int> = when (r) {
        StructureRotation.CLOCKWISE_90 -> -z to x
        StructureRotation.CLOCKWISE_180 -> -x to -z
        StructureRotation.COUNTERCLOCKWISE_90 -> z to -x
        else -> x to z
    }

    private fun place(p: Player, item: ItemStack, ground: Block): Boolean {
        val w = ground.world
        if (!allowed(w)) { bar(p, "The land does not listen here", false); return false }
        val pdc = item.itemMeta.persistentDataContainer
        val id = pdc.get(idKey, PersistentDataType.STRING) ?: return false
        val f = file(id)
        if (!f.exists()) { bar(p, "This pocket is empty", false); return true }
        val s = try { Bukkit.getStructureManager().loadStructure(f) } catch (e: Exception) {
            plugin.logger.warning("pocket: could not read $id: $e"); bar(p, "The pocket would not open", false); return false
        }
        val steps = Math.floorMod(((p.location.yaw - (pdc.get(yawKey, PersistentDataType.FLOAT) ?: 0f)) / 90f).roundToInt(), 4)
        val rotation = listOf(StructureRotation.NONE, StructureRotation.CLOCKWISE_90, StructureRotation.CLOCKWISE_180, StructureRotation.COUNTERCLOCKWISE_90)[steps]
        val size = s.size
        val sx = size.blockX; val sy = size.blockY; val sz = size.blockZ
        if (ground.y + sy > w.maxHeight) { bar(p, "Too high up for it here", false); return false }
        // its middle where you click: the ground layer of the place takes the place of the ground there
        val (cx, cz) = rot(rotation, (sx - 1) / 2, (sz - 1) / 2)
        val ox = ground.x - cx; val oz = ground.z - cz; val oy = ground.y

        // its open air, from the sides and the top: there what is at the new spot stays; its rooms are cleared
        val states = s.palettes.firstOrNull()?.blocks ?: emptyList()
        val solid = BooleanArray(sx * sy * sz)
        fun idx(x: Int, y: Int, z: Int) = (y * sz + z) * sx + x
        for (b in states) if (!b.type.isAir && b.x in 0 until sx && b.y in 0 until sy && b.z in 0 until sz) solid[idx(b.x, b.y, b.z)] = b.type.isSolid || b.type == Material.WATER
        val open = BooleanArray(solid.size)
        val queue = ArrayDeque<Int>()
        fun reach(x: Int, y: Int, z: Int) { if (x !in 0 until sx || y !in 1 until sy || z !in 0 until sz) return; val i = idx(x, y, z); if (!open[i] && !solid[i]) { open[i] = true; queue.add(i) } }
        for (y in 1 until sy) for (x in 0 until sx) { reach(x, y, 0); reach(x, y, sz - 1) }
        for (y in 1 until sy) for (z in 0 until sz) { reach(0, y, z); reach(sx - 1, y, z) }
        for (x in 0 until sx) for (z in 0 until sz) reach(x, sy - 1, z)
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            val x = i % sx; val z = (i / sx) % sz; val y = i / (sx * sz)
            reach(x + 1, y, z); reach(x - 1, y, z); reach(x, y + 1, z); reach(x, y - 1, z); reach(x, y, z + 1); reach(x, y, z - 1)
        }
        val keep = HashSet<Long>()
        for (y in 0 until sy) for (x in 0 until sx) for (z in 0 until sz) if (open[idx(x, y, z)]) {
            val (rx, rz) = rot(rotation, x, z)
            keep += pack(ox + rx, oy + y, oz + rz)
        }
        val transformer = BlockTransformer { _, x, y, z, current, state ->
            if (current.type.isAir && pack(x, y, z) in keep) state.world else current
        }

        // the place grows up out of where you clicked
        val shown = ArrayList<BlockDisplay>()
        val from = ground.location.add(0.5, 1.0, 0.5).toVector()
        for (b in states) {
            if (b.type.isAir || shown.size >= SHOW) continue
            if (b.y > 0 && b.x in 1 until sx - 1 && b.z in 1 until sz - 1 && b.y < sy - 1 && rnd.nextInt(3) != 0) continue
            val (rx, rz) = rot(rotation, b.x, b.z)
            val at = Location(w, (ox + rx).toDouble(), (oy + b.y).toDouble(), (oz + rz).toDouble())
            val d = b.blockData.clone(); d.rotate(rotation)
            val back = from.clone().subtract(at.toVector())
            shown += w.spawn(at, BlockDisplay::class.java) { x ->
                x.block = d; x.isPersistent = false
                x.transformation = Transformation(Vector3f(back.x.toFloat(), back.y.toFloat(), back.z.toFloat()), Quaternionf(), Vector3f(0.02f), Quaternionf())
            }
        }
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            for (d in shown) if (d.isValid) {
                d.interpolationDelay = 0; d.interpolationDuration = 30
                d.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(1f), Quaternionf())
            }
        }, 2L)
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            s.place(Location(w, ox.toDouble(), oy.toDouble(), oz.toDouble()), true, rotation, Mirror.NONE, 0, 1f, rnd, listOf(transformer), emptyList())
            for (d in shown) d.remove()
            w.playSound(ground.location, Sound.BLOCK_BEACON_POWER_SELECT, 2f, 0.8f)
        }, 34L)
        f.delete()
        w.playSound(ground.location, Sound.BLOCK_BEACON_ACTIVATE, 2f, 1.2f)
        w.spawnParticle(Particle.PORTAL, ground.location.add(0.5, 1.0, 0.5), 300, sx / 3.0, sy / 3.0, sz / 3.0, 0.5)
        bar(p, "It grows up out of the ground… Pocket it again to move it.", true)
        return true
    }

    private fun pack(x: Int, y: Int, z: Int): Long = (x.toLong() and 0x3FFFFFF shl 38) or (z.toLong() and 0x3FFFFFF shl 12) or (y.toLong() and 0xFFF)

    /** Right-click a block with a pocket: the place is set up there. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onUse(e: PlayerInteractEvent) {
        if (!isPocket(e.item)) return
        e.setUseItemInHand(org.bukkit.event.Event.Result.DENY)
        e.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY)
        if (e.action != Action.RIGHT_CLICK_BLOCK || e.hand == null) return
        val p = e.player
        val item = e.item!!
        if (place(p, item, e.clickedBlock!!)) {
            if (e.hand == EquipmentSlot.OFF_HAND) p.inventory.setItemInOffHand(null) else p.inventory.setItemInMainHand(null)
        }
    }
}
