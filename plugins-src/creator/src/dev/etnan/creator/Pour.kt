package dev.etnan.creator

import java.util.ArrayDeque
import java.util.Base64
import java.util.BitSet
import java.util.EnumSet
import java.util.UUID
import java.util.function.Consumer
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Levelled
import org.bukkit.block.data.Waterlogged
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockDispenseEvent
import org.bukkit.event.inventory.FurnaceBurnEvent
import org.bukkit.event.player.PlayerBucketEmptyEvent
import org.bukkit.event.player.PlayerBucketEntityEvent
import org.bukkit.event.player.PlayerBucketFillEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.persistence.PersistentDataType
import org.bukkit.scheduler.BukkitRunnable
import org.bukkit.scheduler.BukkitTask

/**
 * "fill water here" / "fill lava here": the owner looks at a hole, a pool or a moat and the helper fills it, one
 * block at a time, up to the rim. It carries a magic bucket: once it has scooped water or lava (from the nearest
 * source within 64 blocks, or from a bucket in the owner's inventory) the bucket never runs out for the helper.
 * In the player's own hands one touch fills the whole hole and leaves the bucket empty (open ground: one block, and it
 * stays full); sneaking and using it drains the whole pool looked at and leaves the bucket holding it. It holds one thing
 * at a time; "empty the bucket" pours it out so it can be filled with the other. What is in it is kept per player in
 * helpers.yml (bucket: water | lava).
 */
class Pour(@JvmField val core: Helper) : Listener {
    companion object {
        val FILL = Regex("(?:fill|pour|fyll|hell)\\b(.*)")
        val EMPTY = Regex("(?:empty|pour out|tøm|tom)\\b.*\\b(?:bucket|bøtte|bøtta|bøtten)\\b.*")
        val WHERE = Regex(".*\\b(?:here|her|this|that|there|hole|pool|pond|moat|pit|basin|dette|denne|der|hull|hullet|dam|dammen|basseng|bassenget|vollgrav|grop|gropa)\\b.*")
        private val LAVA_WORD = Regex(".*\\blava\\b.*")
        private val WATER_WORD = Regex(".*\\b(?:water|vann)\\b.*")
        const val WIDE = 24
        const val DEEP = 24
        const val MOST = 6000
        const val SEEK = 64
        const val BIG = 64                              // the bucket in the player's own hands takes far more at a touch
        const val BIG_MOST = 60000
        const val SIDE = 25
        const val AHEAD = 200
        private val AROUND = arrayOf(BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP)
        val WET: Set<Material> = EnumSet.of(Material.WATER, Material.BUBBLE_COLUMN, Material.KELP, Material.KELP_PLANT, Material.SEAGRASS, Material.TALL_SEAGRASS)

        fun word(m: Material): String = if (m == Material.LAVA) "lava" else "water"

        private fun blocks(n: Int): String = "$n ${if (n == 1) "block" else "blocks"}"

        private fun fillSound(liquid: Material): Sound = if (liquid == Material.LAVA) Sound.ITEM_BUCKET_FILL_LAVA else Sound.ITEM_BUCKET_FILL

        private fun emptySound(liquid: Material): Sound = if (liquid == Material.LAVA) Sound.ITEM_BUCKET_EMPTY_LAVA else Sound.ITEM_BUCKET_EMPTY

        fun liquidIn(b: Block): Material? {
            val t = b.type
            if (t == Material.LAVA) return Material.LAVA
            val d = b.blockData
            if (WET.contains(t) || d is Waterlogged && d.isWaterlogged) return Material.WATER
            return null
        }

        fun dry(b: Block) {
            val d = b.blockData
            if (d is Waterlogged) { d.isWaterlogged = false; b.setBlockData(d, false) }
            else b.setType(Material.AIR, false)
        }

        /** Room for the liquid: air, plants and the like, running water or lava. */
        fun open(b: Block, liquid: Material): Boolean {
            val t = b.type
            if (t.isAir) return true
            if (t == Material.WATER || t == Material.LAVA) return !full(b, liquid)
            return b.isReplaceable || !t.isSolid && b.isPassable && t.hardness == 0f
        }

        fun full(b: Block, liquid: Material): Boolean {
            val d = b.blockData
            return b.type == liquid && d is Levelled && d.level == 0
        }

        /** Dry ground with headroom within five blocks of a block, as near as there is. */
        fun standBy(b: Block): Location? {
            var best: Location? = null
            var bd = Double.MAX_VALUE
            for (dx in -5..5) for (dz in -5..5) for (dy in -3..6) {
                val f = b.getRelative(dx, dy, dz)
                val over = f.getRelative(0, 1, 0)
                val head = f.getRelative(0, 2, 0)
                if (!f.type.isSolid || !over.isPassable || over.isLiquid || !head.isPassable || head.isLiquid) continue
                val d = (dx * dx + dz * dz + dy * dy).toDouble()
                if (d < bd) { bd = d; best = f.location.add(0.5, 1.0, 0.5) }
            }
            return best
        }

        fun swing(h: Helper.H) { try { h.m.swingMainHand() } catch (e: RuntimeException) { } }
    }

    /** A hole being filled by the helper of the player `id`. */
    inner class Job(val id: UUID, val w: World, val liquid: Material, val all: Int) {
        var source: Block? = null
        var far = 0
        var put = 0
        val cells = ArrayDeque<Block>()
        var stance: Helper.Stance? = null
        var anchor: Location? = null
        var aim: Block? = null
        var stand: Location? = null
        var task: BukkitTask? = null
    }

    @JvmField
    val jobs = HashMap<UUID, Job>()

    private val key by lazy { NamespacedKey(core.plugin, "magic_bucket") }

    fun holds(id: UUID): Material? = when (core.conf.getString(core.path(id, "bucket"), "")) {
        "lava" -> Material.LAVA
        "water" -> Material.WATER
        else -> null
    }

    /** Remembers what the bucket holds (null: nothing), without touching the buckets the player carries. */
    private fun keep(id: UUID, m: Material?) {
        core.conf.set(core.path(id, "bucket"), m?.let { word(it) })
        core.save()
    }

    // --- The magic bucket as a thing to hold: crafted from a bucket and four diamonds. It shares what is in it with the
    // helper's (one bucket per player, really): scoop water or lava once and it never runs out, for either of you. ---

    fun item(holds: Material?): ItemStack {
        val it = ItemStack(when (holds) { Material.LAVA -> Material.LAVA_BUCKET; Material.WATER -> Material.WATER_BUCKET; else -> Material.BUCKET })
        val m = it.itemMeta
        m.displayName(Component.text(if (holds == null) "Magic bucket" else "Magic bucket of ${word(holds)}", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false))
        m.lore(listOf(Component.text(if (holds == null) "Scoop water or lava with it" else "One touch fills a whole hole. Sneak and use: drains a pool", NamedTextColor.GRAY)
            .decoration(TextDecoration.ITALIC, false)))
        m.setItemModel(NamespacedKey("supermann", if (holds == null) "magic_bucket" else "magic_bucket_${word(holds)}"))      // a bucket of diamond (magic_bucket_pack.py)
        m.setMaxStackSize(1)
        m.persistentDataContainer.set(key, PersistentDataType.BYTE, 1.toByte())
        it.itemMeta = m
        return it
    }

    fun magic(it: ItemStack?): Boolean = it != null && it.hasItemMeta() && it.itemMeta.persistentDataContainer.has(key, PersistentDataType.BYTE)

    fun recipe() {
        val r = ShapedRecipe(key, item(null))
        r.shape(" D ", "DBD", " D ")
        r.setIngredient('D', Material.DIAMOND)
        r.setIngredient('B', Material.BUCKET)
        Bukkit.removeRecipe(key)
        Bukkit.addRecipe(r)
    }

    /** What the bucket holds now (null: nothing); the magic buckets the player carries are made to show it. */
    fun setHolds(id: UUID, m: Material?) {
        keep(id, m)
        Bukkit.getPlayer(id)?.let { sync(it) }
    }

    fun sync(p: Player) {
        val want = item(holds(p.uniqueId)).type
        val inv = p.inventory
        for (i in 0 until inv.size) {
            val it = inv.getItem(i)
            if (it != null && magic(it) && it.type != want) inv.setItem(i, item(holds(p.uniqueId)))
        }
    }

    /** The client guesses what a bucket turns into, and guesses wrong for this one: show it what it really holds. */
    fun show(p: Player) { Bukkit.getScheduler().runTask(core.plugin, Runnable { sync(p); p.updateInventory() }) }

    /** The hole, pool or walled place around a block, up to its rim. Null: open or too big. Empty: full already. */
    fun hole(start: Block, liquid: Material, wide: Int, most: Int): MutableList<Block>? {
        if (!open(start, liquid) && !full(start, liquid)) return null
        var best = flood(start, start.y, liquid, wide, most) ?: return null
        var lo = start.y
        var hi = start.y + DEEP                                              // the liquid rises to the rim: the highest level that still holds
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            val got = flood(start, mid, liquid, wide, most)
            if (got == null) hi = mid - 1 else { lo = mid; best = got }
        }
        return best
    }

    /** Does `each` for 0 until count without stopping the game: so many a tick, then `done`. */
    private fun spread(count: Int, perTick: Int, each: (Int) -> Unit, done: () -> Unit) {
        var at = 0
        object : BukkitRunnable() {
            override fun run() {
                var n = 0
                while (n < perTick && at < count) { each(at++); n++ }
                if (at >= count) { cancel(); done() }
            }
        }.runTaskTimer(core.plugin, 0L, 1L)
    }

    /** Sets many blocks without stopping the game: 4000 a tick. */
    fun lay(cells: List<Block>, each: (Block) -> Unit) = spread(cells.size, 4000, { each(cells[it]) }, { })

    @EventHandler(ignoreCancelled = true)
    fun onEmpty(e: PlayerBucketEmptyEvent) {                                 // one touch fills the whole hole, and the bucket is empty
        val p = e.player
        val held = p.inventory.getItem(e.hand)
        if (!magic(held)) return
        val liquid = if (held.type == Material.LAVA_BUCKET) Material.LAVA else Material.WATER
        if (refill(p, e.block, liquid)) {
            keep(p.uniqueId, null)
            e.itemStack = item(null)
            show(p)
            return
        }
        val hole = if (liquid == Material.WATER && p.world.isUltraWarm) null else hole(e.block, liquid, BIG, BIG_MOST)
        if (hole == null || hole.isEmpty()) {                                // open ground: one bucketful as always, and it is as full as before
            e.itemStack = held.clone()
            Helper.bar(p, if (hole == null) "Open, or wider than $BIG blocks: one block only" else "It is full already")
            show(p)
            return
        }
        lay(hole) { it.setType(liquid, false) }
        p.world.playSound(e.block.location, emptySound(liquid), 1f, 0.8f)
        keep(p.uniqueId, null)
        e.itemStack = item(null)
        Helper.bar(p, "Filled: ${blocks(hole.size)} of ${word(liquid)}. Sneak + use drains")
        show(p)
    }

    @EventHandler(ignoreCancelled = true)
    fun onFill(e: PlayerBucketFillEvent) {
        val p = e.player
        if (!magic(p.inventory.getItem(e.hand))) return
        val m = when (e.itemStack?.type) { Material.WATER_BUCKET -> Material.WATER; Material.LAVA_BUCKET -> Material.LAVA; else -> null }
        if (m == null) { e.isCancelled = true; return }                      // milk, powder snow: not for this bucket
        keep(p.uniqueId, m)
        e.itemStack = item(m)
        Helper.bar(p, "The magic bucket holds ${word(m)}: one touch fills a whole hole")
        show(p)
    }

    /** All the water (or lava) that hangs together with a block. Null: more than the bucket can take (a sea, a river); with `near` over 0 it takes only what is that near instead. */
    fun pool(start: Block, liquid: Material, near: Int): List<Block>? {
        val out = ArrayList<Block>()
        val seen = hashSetOf(start)
        val todo = ArrayDeque(listOf(start))
        while (!todo.isEmpty()) {
            val b = todo.poll()
            if (liquidIn(b) != liquid) continue
            val reach = if (near > 0) near else BIG
            val beyond = Math.abs(b.x - start.x) > reach || Math.abs(b.z - start.z) > reach || Math.abs(b.y - start.y) > reach || out.size >= BIG_MOST
            if (beyond) { if (near > 0) continue else return null }          // a part of something bigger: only what is this near
            out.add(b)
            for (f in AROUND) {
                val n = b.getRelative(f)
                if (seen.add(n)) todo.add(n)
            }
        }
        return out
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onDrain(e: PlayerInteractEvent) {                                    // sneaking: the bucket takes all of it, the whole pool
        if (e.action != Action.RIGHT_CLICK_AIR && e.action != Action.RIGHT_CLICK_BLOCK) return
        val p = e.player
        if (!p.isSneaking || !magic(e.item)) return
        e.isCancelled = true
        show(p)
        val eye = p.eyeLocation
        val hit = p.world.rayTraceBlocks(eye, eye.direction, 6.0, FluidCollisionMode.ALWAYS, false)
        var at = hit?.hitBlock
        val face = hit?.hitBlockFace
        if (at != null && liquidIn(at) == null && face != null && liquidIn(at.getRelative(face)) != null) at = at.getRelative(face)
        val liquid = at?.let { liquidIn(it) }
        if (at == null || liquid == null) { Helper.bar(p, "Sneaking drains: look at the water or the lava"); return }
        val pool = pool(at, liquid, 0)
        if (pool == null) { sea(p, at, liquid); return }                     // a sea, a river: a lane straight ahead
        lay(pool) { dry(it) }
        p.world.playSound(at.location, fillSound(liquid), 1f, 0.8f)
        keep(p.uniqueId, liquid)
        Helper.bar(p, "Drained: ${blocks(pool.size)} of ${word(liquid)}")
    }

    // --- A sea: the bucket takes a lane through it, 25 blocks to each side and 200 ahead, down to the bottom. The walls
    // of water stand (nothing is told to flow). The lane is remembered (helpers.yml, seas:) with the columns that held
    // water, so a touch of the full bucket inside it puts exactly that water back. ---

    class Sea(val world: String, val x1: Int, val z1: Int, val x2: Int, val z2: Int, val top: Int, val liquid: Material, val wet: BitSet) {
        val nx: Int get() = x2 - x1 + 1
        val nz: Int get() = z2 - z1 + 1

        fun holds(b: Block): Boolean = b.world.name == world && b.x >= x1 - 1 && b.x <= x2 + 1 && b.z >= z1 - 1 && b.z <= z2 + 1 && b.y <= top + 2

        fun text(): String = "$world;$x1;$z1;$x2;$z2;$top;${word(liquid)};${Base64.getEncoder().encodeToString(wet.toByteArray())}"

        companion object {
            fun of(t: String): Sea? = try {
                val a = t.split(";")
                Sea(a[0], a[1].toInt(), a[2].toInt(), a[3].toInt(), a[4].toInt(), a[5].toInt(),
                    if (a[6] == "lava") Material.LAVA else Material.WATER, BitSet.valueOf(Base64.getDecoder().decode(a[7])))
            } catch (e: RuntimeException) {
                null
            }
        }
    }

    @JvmField
    val atSea = HashSet<UUID>()                                              // a lane is being drained or filled for them right now

    fun seas(id: UUID): MutableList<Sea> = core.conf.getStringList(core.path(id, "seas")).mapNotNull { Sea.of(it) }.toMutableList()

    fun saveSeas(id: UUID, all: List<Sea>) {
        core.conf.set(core.path(id, "seas"), if (all.isEmpty()) null else all.map { it.text() })
        core.save()
    }

    /** The columns of a lane, the nearest to a place first, a hundred a tick. */
    fun columns(s: Sea, from: Location, each: (Int) -> Unit, done: () -> Unit) {
        val nx = s.nx
        val fx = from.blockX
        val fz = from.blockZ
        val order = (0 until nx * s.nz).sortedBy { val dx = s.x1 + it % nx - fx; val dz = s.z1 + it / nx - fz; dx * dx + dz * dz }
        spread(order.size, 100, { each(order[it]) }, done)
    }

    fun sea(p: Player, at: Block, liquid: Material) {
        val id = p.uniqueId
        if (!atSea.add(id)) { Helper.bar(p, "The bucket is busy with the last lane"); return }
        val w = at.world
        var top = at.y
        while (top < w.maxHeight - 1 && liquidIn(w.getBlockAt(at.x, top + 1, at.z)) == liquid) top++
        val f = p.facing
        val ax = at.x
        val az = at.z
        val bx = ax + f.modX * (AHEAD - 1)
        val bz = az + f.modZ * (AHEAD - 1)
        val sx = if (f.modX == 0) SIDE else 0
        val sz = if (f.modZ == 0) SIDE else 0
        val s = Sea(w.name, Math.min(ax, bx) - sx, Math.min(az, bz) - sz, Math.max(ax, bx) + sx, Math.max(az, bz) + sz, top, liquid, BitSet())
        var took = 0
        val low = w.minHeight
        val nx = s.nx
        Helper.bar(p, "The bucket takes a lane through it: ${SIDE * 2 + 1} wide, $AHEAD ahead")
        w.playSound(at.location, fillSound(liquid), 1f, 0.6f)
        columns(s, at.location, { i ->
            val x = s.x1 + i % nx
            val z = s.z1 + i / nx
            for (y in s.top downTo low) {
                val b = w.getBlockAt(x, y, z)
                if (liquidIn(b) == liquid) { dry(b); took++; s.wet.set(i) }
                else if (!b.type.isAir) break                                // the bottom
            }
        }, {
            atSea.remove(id)
            val all = seas(id)
            all.add(s)
            while (all.size > 8) all.removeAt(0)
            saveSeas(id, all)
            keep(id, liquid)
            Bukkit.getPlayer(id)?.let { q -> sync(q); Helper.bar(q, "Drained a lane: $took blocks of ${word(liquid)}. A touch of the bucket in it fills it again") }
        })
    }

    /** The full bucket is used inside a drained lane: all of it comes back. */
    fun refill(p: Player, at: Block, liquid: Material): Boolean {
        val id = p.uniqueId
        val s = seas(id).lastOrNull { it.liquid == liquid && it.holds(at) } ?: return false
        if (!atSea.add(id)) return false
        val w = at.world
        val low = w.minHeight
        val nx = s.nx
        var put = 0
        columns(s, at.location, { i ->
            if (s.wet.get(i)) {
                val x = s.x1 + i % nx
                val z = s.z1 + i / nx
                for (y in s.top downTo low) {
                    val b = w.getBlockAt(x, y, z)
                    if (full(b, liquid)) continue
                    if (!open(b, liquid)) break
                    b.setType(liquid, false)
                    put++
                }
            }
        }, {
            atSea.remove(id)
            saveSeas(id, seas(id).filter { it.text() != s.text() })
            Bukkit.getPlayer(id)?.let { Helper.bar(it, "The lane is full again: $put blocks of ${word(liquid)}") }
        })
        return true
    }

    @EventHandler(ignoreCancelled = true)
    fun onFish(e: PlayerBucketEntityEvent) { if (magic(e.originalBucket)) e.isCancelled = true }

    @EventHandler(ignoreCancelled = true)
    fun onCauldron(e: PlayerInteractEvent) {                                 // a cauldron would hand back a plain bucket
        if (e.action == Action.RIGHT_CLICK_BLOCK && e.clickedBlock?.type?.name?.endsWith("CAULDRON") == true && magic(e.item)) e.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onBurn(e: FurnaceBurnEvent) { if (magic(e.fuel)) e.isCancelled = true }

    @EventHandler(ignoreCancelled = true)
    fun onDispense(e: BlockDispenseEvent) { if (magic(e.item)) e.isCancelled = true }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) { sync(e.player) }

    @EventHandler
    fun onHeld(e: PlayerItemHeldEvent) { sync(e.player) }

    /** True when the words were about filling or the bucket (answered here), false when they mean something else. */
    fun order(p: Player, t: String, tell: Consumer<String>): Boolean {
        val id = p.uniqueId
        if (EMPTY.matches(t)) {
            val was = holds(id)
            cancel(id)
            setHolds(id, null)
            val h = core.helpers[id]
            if (was != null && h != null) h.w.world.playSound(h.w.location, emptySound(was), 1f, 1f)
            tell.accept(if (was == null) "The magic bucket is empty already." else "I poured the ${word(was)} out. The magic bucket is empty: tell me what to fill it with.")
            return true
        }
        val rest = (FILL.matchEntire(t) ?: return false).groupValues[1]
        val asked = if (LAVA_WORD.matches(rest)) Material.LAVA else if (WATER_WORD.matches(rest)) Material.WATER else null
        if (asked == null && !WHERE.matches(rest) && rest.isNotBlank()) return false      // "fill the chest": not for the bucket
        val has = holds(id)
        val liquid = asked ?: has
        if (liquid == null) { tell.accept("With what? Say fill water here or fill lava here."); return true }
        val h = core.helpers[id]
        if (h == null) { tell.accept("I am not here right now."); return true }
        if (has != null && has != liquid) { tell.accept("My magic bucket holds ${word(has)} and never runs out. Say empty the bucket and I fetch ${word(liquid)} instead."); return true }
        val w = p.world
        if (liquid == Material.WATER && w.isUltraWarm) { tell.accept("Water boils away here."); return true }
        val eye = p.eyeLocation
        val hit = w.rayTraceBlocks(eye, eye.direction, 48.0, FluidCollisionMode.NEVER, true)
        val hitBlock = hit?.hitBlock
        val hitFace = hit?.hitBlockFace
        if (hitBlock == null || hitFace == null) { tell.accept("Look at the hole I should fill, then say it again."); return true }
        var start = hitBlock.getRelative(hitFace)
        if (!open(start, liquid)) start = hitBlock.getRelative(BlockFace.UP)
        if (!open(start, liquid) && !full(start, liquid)) { tell.accept("There is no room there. Look at the bottom or the side of the hole."); return true }
        val best = hole(start, liquid, WIDE, MOST)
        if (best == null) { tell.accept("That place is open or too big: the ${word(liquid)} would run away. I fill holes and walled places up to $WIDE blocks from where you point."); return true }
        if (best.isEmpty()) { tell.accept("It is full already."); return true }
        cancel(id)
        val j = Job(id, w, liquid, best.size)
        val near = h.w.location
        best.sortWith(compareBy<Block> { it.y }.thenBy { it.location.distanceSquared(near) })
        j.cells.addAll(best)
        var first = ""
        if (has == null) {
            val slot = p.inventory.first(if (liquid == Material.LAVA) Material.LAVA_BUCKET else Material.WATER_BUCKET)
            if (slot >= 0) {                                                 // a bucket of it in the owner's hands will do
                p.inventory.setItem(slot, ItemStack(Material.BUCKET))
                scooped(j, h, null)
                first = " I took the ${word(liquid)} from your bucket: the magic bucket never runs out now."
            } else {
                val source = nearest(near, liquid)
                if (source == null) { tell.accept("I see no ${word(liquid)} within $SEEK blocks to fill the magic bucket with. Take me to some, or carry a bucket of it."); return true }
                j.source = source
                first = " First I fetch ${word(liquid)} in the magic bucket, ${Math.sqrt(source.location.distanceSquared(near)).toInt()} blocks away."
            }
        }
        j.stance = h.stance
        j.anchor = h.anchor
        jobs[id] = j
        j.task = Bukkit.getScheduler().runTaskTimer(core.plugin, Runnable {
            try { step(j) } catch (e: RuntimeException) { core.plugin.logger.warning("Filling stopped: $e"); end(j) }
        }, 4L, 4L)
        tell.accept("I fill it with ${word(liquid)}: ${blocks(j.all)}, up to the rim.$first Say stop if you change your mind.")
        return true
    }

    /** Everything the liquid reaches from the start without rising over `top`. Null: it runs out or is too big. */
    fun flood(start: Block, top: Int, liquid: Material, wide: Int, most: Int): MutableList<Block>? {
        val out = ArrayList<Block>()
        val seen = hashSetOf(start)
        val todo = ArrayDeque(listOf(start))
        val floor = Math.max(start.world.minHeight, start.y - DEEP)
        while (!todo.isEmpty()) {
            val b = todo.poll()
            val full = full(b, liquid)
            if (!full && !open(b, liquid)) continue
            if (Math.abs(b.x - start.x) > wide || Math.abs(b.z - start.z) > wide || b.y < floor || seen.size > most * 2) return null
            if (!full) out.add(b)
            if (out.size > most) return null
            for (f in AROUND) {
                val n = b.getRelative(f)
                if (n.y <= top && seen.add(n)) todo.add(n)
            }
        }
        return out
    }

    /** The nearest still water or lava (a source block with air over it first) in the land that is loaded around. */
    fun nearest(from: Location, liquid: Material): Block? {
        val w = from.world
        val fx = from.blockX
        val fy = from.blockY
        val fz = from.blockZ
        val lo = Math.max(w.minHeight, fy - 48)
        val hi = Math.min(w.maxHeight - 2, fy + 32)
        var best: Block? = null
        var bd = Double.MAX_VALUE
        for (cx in (fx - SEEK shr 4)..(fx + SEEK shr 4)) for (cz in (fz - SEEK shr 4)..(fz + SEEK shr 4)) {
            if (!w.isChunkLoaded(cx, cz)) continue
            val snap = w.getChunkAt(cx, cz).chunkSnapshot
            for (bx in 0 until 16) for (bz in 0 until 16) for (y in lo..hi) {
                if (snap.getBlockType(bx, y, bz) != liquid) continue
                val l = snap.getBlockData(bx, y, bz)
                if (l !is Levelled || l.level != 0) continue
                val dx = (cx * 16 + bx - fx).toDouble()
                val dy = (y - fy).toDouble()
                val dz = (cz * 16 + bz - fz).toDouble()
                val d = dx * dx + dy * dy * 4 + dz * dz + (if (snap.getBlockType(bx, y + 1, bz).isAir) 0 else 400)      // open to the air beats deep down
                if (d < bd) { bd = d; best = w.getBlockAt(cx * 16 + bx, y, cz * 16 + bz) }
            }
        }
        return best
    }

    fun scooped(j: Job, h: Helper.H, from: Block?) {
        setHolds(j.id, j.liquid)
        if (from != null && j.liquid == Material.LAVA) from.setType(Material.AIR, true)       // a bucketful of lava is gone from where it lay
        val at = from?.location ?: h.w.location
        at.world.playSound(at, fillSound(j.liquid), 1f, 1f)
        j.source = null
    }

    /** The figure goes to the block. False while it is on its way (after five seconds it is fetched). */
    fun reach(j: Job, h: Helper.H, b: Block): Boolean {
        if (h.merged) return true
        val l = b.location.add(0.5, 0.0, 0.5)
        if (j.aim != b) { j.aim = b; j.stand = standBy(b) }
        val stand = j.stand
        h.stance = Helper.Stance.GUARD
        h.anchor = stand ?: l                                                // beside it, not in it
        val at = h.w.location
        if (at.world === j.w && Math.abs(at.x - l.x) <= 7 && Math.abs(at.z - l.z) <= 7 && Math.abs(at.y - l.y) <= 14) { j.far = 0; return true }
        if (++j.far > 25) {
            j.far = 0
            val p = Bukkit.getPlayer(j.id)
            h.w.teleport(stand ?: if (p != null && p.world === j.w) p.location else at)
            return stand == null                                             // nowhere to stand: it reaches from where it is
        }
        return false
    }

    fun step(j: Job) {
        val h = core.helpers[j.id]
        if (h == null || h.w == null || h.w.isDead || h.w.world !== j.w || jobs[j.id] !== j) { end(j); return }
        if (core.paused()) return
        val source = j.source
        core.wield(h, if (source != null) Material.BUCKET else if (j.liquid == Material.LAVA) Material.LAVA_BUCKET else Material.WATER_BUCKET)
        if (source != null) {                                                // the magic bucket is empty: to the water or the lava first
            if (!full(source, j.liquid)) {
                j.source = nearest(h.w.location, j.liquid)
                if (j.source == null) { note(j, "The ${word(j.liquid)} I was going for is gone, and I see no other."); end(j) }
                return
            }
            if (!reach(j, h, source)) return
            scooped(j, h, source)
            swing(h)
            note(j, "The magic bucket is full of ${word(j.liquid)}. It never runs out now. Say empty the bucket when you want something else in it.")
            return
        }
        for (n in 0 until 2) {                                               // ten blocks a second
            var b = j.cells.peek()
            while (b != null && !open(b, j.liquid)) { j.cells.poll(); b = j.cells.peek() }
            if (b == null) {
                note(j, "Done: ${blocks(j.put)} of ${word(j.liquid)}.")
                end(j)
                return
            }
            if (!reach(j, h, b)) return
            j.cells.poll()
            b.setType(j.liquid, true)
            j.put++
            if (j.put % 4 == 1) { b.world.playSound(b.location, emptySound(j.liquid), 0.7f, 1f); swing(h) }
        }
        Bukkit.getPlayer(j.id)?.let { Helper.bar(it, "Your helper pours ${word(j.liquid)}: ${j.put} of ${j.all}") }
    }

    fun note(j: Job, text: String) {
        Bukkit.getPlayer(j.id)?.let { core.say(it, text) }
    }

    fun end(j: Job) {
        j.task?.cancel()
        if (jobs[j.id] !== j) return
        jobs.remove(j.id)
        val h = core.helpers[j.id]
        if (h != null && h.stance == Helper.Stance.GUARD) { h.stance = j.stance ?: Helper.Stance.FOLLOW; h.anchor = j.anchor }
    }

    fun cancel(id: UUID): Boolean {
        val j = jobs.remove(id) ?: return false
        j.task?.cancel()
        return true
    }

    /** The helper was called off (stop, come, follow, a new job): the filling ends where it is. */
    fun cancel(h: Helper.H) {
        for (id in ArrayList(jobs.keys)) if (core.helpers[id] === h) cancel(id)
    }
}
