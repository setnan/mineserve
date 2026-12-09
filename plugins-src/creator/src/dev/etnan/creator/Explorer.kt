package dev.etnan.creator

import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.MapDecorations
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import java.util.ArrayDeque
import java.util.EnumMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.function.Predicate
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.ChunkSnapshot
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.type.Leaves
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.MapMeta
import org.bukkit.loot.Lootable
import org.bukkit.map.MapCursor
import org.bukkit.map.MapView

/** What a helper does out in the land while its owner is away: digging for one kind of ore near home, exploring
 *  further and further out, picking up the ore it is looking for on the way (the kind you have least of, or what
 *  you asked for with "find") and making treasure maps for chests nobody has opened. */
class Explorer(@JvmField val core: Helper) {
    companion object {
        const val EXPLORE_STEPS = 94                                // two chunks a step: about 3000 blocks out

        /** What it digs for while exploring, in this order: the first kind you have less than the limit of (in your own
         *  store, its bag and the chests at home). "find <ore or wood>" puts one kind first, however much you have. */
        @JvmField
        val SEEK = arrayOf(   // name, what it yields, limit
            arrayOf("diamond", "DIAMOND", "640"), arrayOf("gold", "RAW_GOLD GOLD_INGOT", "640"), arrayOf("iron", "RAW_IRON IRON_INGOT", "640"),
            arrayOf("coal", "COAL", "640"), arrayOf("lapis", "LAPIS_LAZULI", "640"), arrayOf("redstone", "REDSTONE", "640"))

        private fun rnd(n: Int): Int = ThreadLocalRandom.current().nextInt(n)

        /** The n-th chunk of a square spiral around 0,0. */
        @JvmStatic
        fun spiral(n: Int): IntArray {
            var x = 0
            var z = 0
            var dx = 0
            var dz = -1
            for (i in 0 until n) {
                if (x == z || (x < 0 && x == -z) || (x > 0 && x == 1 - z)) { val t = dx; dx = -dz; dz = t }
                x += dx
                z += dz
            }
            return intArrayOf(x, z)
        }

        @JvmStatic
        fun oreFor(m: Material, target: String): Boolean {
            val n = m.name
            return n.contains(target) && (n.endsWith("_ORE") || m == Material.ANCIENT_DEBRIS || m == Material.OBSIDIAN)
        }

        /** "diamonds", "kull", "iron ore" -> DIAMOND, COAL, IRON; null when it is not something it digs for. */
        @JvmStatic
        fun oreTarget(words: String): String? {
            val w = Helper.ARTICLE.matcher(words.trim().lowercase(Locale.ROOT)).replaceFirst("").replace(Regex("\\s+(?:ore|malm)\$"), "").trim()
            val t = Helper.ORE_WORDS[w] ?: w.uppercase(Locale.ROOT).replace(Regex("[\\s-]+"), "_")
            if (t.endsWith("S") && t.length > 4) {
                val one = t.substring(0, t.length - 1)
                if (Material.entries.any { oreFor(it, one) }) return one
            }
            return if (Material.entries.any { oreFor(it, t) }) t else null
        }

        /** "redstone", "gold ore", "oak", "birch logs", "wood" -> ORE:REDSTONE, ORE:GOLD, LOG:OAK, LOG:BIRCH, LOG:; null if it is neither. */
        @JvmStatic
        fun seekSpec(words: String): String? {
            val w = Helper.ARTICLE.matcher(words.trim().lowercase(Locale.ROOT)).replaceFirst("").trim()
            if (w.matches(Regex("wood|woods|log|logs|tree|trees|tre|ved|stokker"))) return "LOG:"
            val t = w.replace(Regex("\\s+(?:logs?|wood|trees?|tre|stokker)\$"), "").uppercase(Locale.ROOT).replace(Regex("[\\s-]+"), "_")
            if (Helper.mat(t + "_LOG") != null) return "LOG:$t"
            if (Helper.mat(t + "_STEM") != null && !t.contains("MUSHROOM")) return "LOG:$t"
            val ore = oreTarget(w)
            return if (ore == null) null else "ORE:$ore"
        }

        @JvmStatic
        fun wanted(m: Material, spec: String): Boolean {
            val t = spec.substring(4)
            val n = m.name
            if (spec.startsWith("ORE:"))
                return oreFor(m, t) && (t != "IRON" || n.endsWith("IRON_ORE")) && (t != "GOLD" || n.endsWith("GOLD_ORE"))
            val log = Tag.LOGS.isTagged(m) && !n.startsWith("STRIPPED_") && (n.endsWith("_LOG") || n.endsWith("_STEM"))
            return log && (t.isEmpty() || n == t + "_LOG" || n == t + "_STEM")
        }

        @JvmStatic
        fun seekWord(spec: String): String {
            val t = spec.substring(4).lowercase(Locale.ROOT).replace('_', ' ')
            return if (spec.startsWith("LOG:")) (if (t.isEmpty()) "wood" else "$t wood") else t
        }

        /** A log that belongs to a tree: leaves that grew there (not placed) within a few blocks above or beside it.
         *  So the walls of a log cabin are left alone. */
        @JvmStatic
        fun wildLog(snap: ChunkSnapshot, x: Int, y: Int, z: Int, top: Int): Boolean {
            var dy = 0
            while (dy <= 8 && y + dy < top) {
                for (dx in -1..1) for (dz in -1..1) {
                    val ax = x + dx
                    val az = z + dz
                    if (ax < 0 || ax > 15 || az < 0 || az > 15) continue
                    val l = snap.getBlockData(ax, y + dy, az)
                    if (l is Leaves && !l.isPersistent) return true
                }
                dy++
            }
            return false
        }

        @JvmStatic
        fun treasureMap(w: World, x: Int, y: Int, z: Int, what: String): ItemStack {
            val v = Bukkit.createMap(w)
            v.centerX = x
            v.centerZ = z
            v.scale = MapView.Scale.NORMAL
            v.isTrackingPosition = true
            v.isUnlimitedTracking = true
            val it = ItemStack(Material.FILLED_MAP)
            val mm = it.itemMeta
            if (mm is MapMeta) {
                mm.mapView = v
                mm.customName(Component.text("Treasure map: $what", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false))
                mm.lore(listOf(Component.text("$x $y $z in ${w.name}", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false),
                    Component.text("Dig where the red cross is.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)))
                it.itemMeta = mm
            }
            it.setData(DataComponentTypes.MAP_DECORATIONS, MapDecorations.mapDecorations(
                mapOf("treasure" to MapDecorations.decorationEntry(MapCursor.Type.RED_X, x.toDouble(), z.toDouble(), 180f))))
            return it
        }

        /** XP for digging out one block of ore. */
        private fun oreXp(ore: String, quartz: Boolean): Int = when {
            ore.contains("DIAMOND") || ore.contains("EMERALD") -> 3 + rnd(5)
            ore.contains("LAPIS") || (quartz && ore.contains("QUARTZ")) || ore.contains("REDSTONE") -> 2 + rnd(4)
            ore.contains("COAL") -> rnd(3)
            else -> 0
        }
    }

    @JvmField
    val seekNow = HashMap<UUID, Pair<String?, Long>>()             // the kind chosen from the stock, and when

    /** Digs out one kind of ore within 128 blocks of home (all heights), where the land already exists: looks
     *  through up to four chunks every ten seconds, and takes three blocks at a time, with fortune III. */
    fun awayMine(id: UUID, hm: Location): Int {
        val target = core.conf.getString(core.path(id, "away.target"), "") ?: ""
        if (target.isEmpty()) return 0
        val q = core.awayOre.computeIfAbsent(id) { ArrayDeque() }
        val w = hm.world
        var tries = 0
        while (q.isEmpty() && tries < 4) {
            tries++
            val i = core.awayScan.merge(id, 1) { a, b -> a + b }!! - 1
            val c = spiral(i)
            if (Math.max(Math.abs(c[0]), Math.abs(c[1])) > 8) {
                core.awayScan.remove(id)
                core.conf.set(core.path(id, "away.why"), "there is no more ${target.lowercase(Locale.ROOT).replace('_', ' ')} within 128 blocks of home")
                core.conf.set(core.path(id, "away.full"), true)
                return 0
            }
            val cx = (hm.blockX shr 4) + c[0]
            val cz = (hm.blockZ shr 4) + c[1]
            if (!w.isChunkGenerated(cx, cz)) continue
            val snap = w.getChunkAt(cx, cz).chunkSnapshot
            for (y in w.minHeight until w.maxHeight) for (x in 0 until 16) for (z in 0 until 16)
                if (oreFor(snap.getBlockType(x, y, z), target)) q.add(w.getBlockAt(cx * 16 + x, y, cz * 16 + z))
        }
        var n = 0
        while (n < 3 && !q.isEmpty()) {
            val b: Block = q.poll()
            if (!oreFor(b.type, target)) continue
            val d = Helper.drops(b)
            core.awayNote(id, d)
            core.addToBag(id, d)
            core.xp(id, oreXp(b.type.name, true))
            b.type = Material.AIR
            n++
        }
        return n
    }

    /** Goes further and further out from home (to 3000 blocks), one new piece of land every ten seconds, also where
     *  nobody has been. Buildings it finds are remembered as places (goto <name>) and told about afterwards. On the
     *  way it digs out what it is looking for (see SEEK), and for every treasure chest nobody has opened it makes
     *  a treasure map with a red cross and puts it in a chest at home. From the home chores (side) it never stops
     *  the work when there is no more land to see. */
    fun awayExplore(id: UUID, hm: Location, side: Boolean): Int {
        val i = core.conf.getInt(core.path(id, "away.scan"), 0)
        val c = spiral(i)
        if (Math.max(Math.abs(c[0]), Math.abs(c[1])) > EXPLORE_STEPS) {
            if (side) return 0
            core.conf.set(core.path(id, "away.why"), "I have seen everything within 3000 blocks of home")
            core.conf.set(core.path(id, "away.full"), true)
            return 0
        }
        core.conf.set(core.path(id, "away.scan"), i + 1)
        val w = hm.world
        val cx = (hm.blockX shr 4) + c[0] * 2
        val cz = (hm.blockZ shr 4) + c[1] * 2
        w.getChunkAtAsync(cx, cz, true).thenAccept { ch ->
            passOres(id, ch)
            treasures(id, hm, ch)
            val reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.STRUCTURE)
            for (gs in w.getStructures(cx, cz)) {
                val k = reg.getKey(gs.structure) ?: continue
                val mid = gs.boundingBox.center
                val x = mid.blockX
                val z = mid.blockZ
                val at = Location(w, x + 0.5, (if (w.environment == World.Environment.NORMAL) w.getHighestBlockYAt(x, z) + 1 else mid.blockY).toDouble(), z + 0.5)
                val sec = core.conf.getConfigurationSection(core.path(id, "places"))
                if (known(sec, k.key, w, at, 200.0)) continue
                val name = freeName(sec, k.key, 50)
                core.conf.set(core.path(id, "places.$name"), Helper.spot(at))
                found(id, "a ", "${k.key.replace('_', ' ')} at $x $z (goto ${name.replace('_', ' ')})")
            }
        }
        return 1
    }

    /** A place whose name starts like this is already remembered within so many blocks. */
    private fun known(sec: ConfigurationSection?, start: String, w: World, at: Location, within: Double): Boolean {
        if (sec == null) return false
        for (name in sec.getKeys(false)) {
            val l = Helper.place(sec.getString(name))
            if (name.startsWith(start) && l != null && l.world === w && l.distanceSquared(at) < within * within) return true
        }
        return false
    }

    /** The first of base, base_2, base_3 … that no place is called yet. */
    private fun freeName(sec: ConfigurationSection?, base: String, max: Int): String {
        var name = base
        var n = 2
        while (sec != null && sec.contains(name) && n < max) { name = "${base}_$n"; n++ }
        return name
    }

    /** Written to the log, and kept (up to 30) to tell the owner about when they are back. */
    private fun found(id: UUID, article: String, told: String) {
        core.awayLog(id, "found $article$told")
        val finds = core.conf.getStringList(core.path(id, "away.finds"))
        if (finds.size < 30) { finds.add(told); core.conf.set(core.path(id, "away.finds"), finds) }
    }

    /** What it digs for now: your order, else the first kind below its limit, else nothing. Looked at once a minute. */
    fun digFor(id: UUID): String? {
        val asked = core.conf.getString(core.path(id, "seek"))
        if (asked != null) return asked
        val was = seekNow[id]
        if (was != null && System.currentTimeMillis() - was.second < 60_000) return was.first
        val inv = ArrayList<Inventory>(listOf(core.bag(id)))
        val hm = core.home(id)
        val hw = hm?.world
        if (hm != null && hw != null) inv.addAll(Helper.stores(hm, Helper.HOME))
        var pick: String? = null
        for (k in SEEK) {
            val yields = k[1].split(" ").map { Material.valueOf(it) }.toHashSet()
            val have = Helper.count(inv, Predicate { yields.contains(it) }) + (if (core.storage == null || hw == null) 0L else core.storage!!.countMine(id, hw, yields))
            if (have < core.conf.getLong("settings.seek-limit." + k[0], k[2].toLong())) { pick = "ORE:" + k[0].uppercase(Locale.ROOT); break }
        }
        val before = was?.first
        if (before != pick) core.awayLog(id, if (pick == null) "has plenty of every ore now, so it digs for none while exploring"
            else "looks for ${seekWord(pick)} while exploring" + (if (before == null) "" else " (enough ${seekWord(before)} now)"))
        seekNow[id] = Pair(pick, System.currentTimeMillis())
        return pick
    }

    /** What it is looking for in a piece of land it passes: up to 64 blocks of it.
     *  Ore turns to stone (no holes in the land), a felled log to air. */
    fun passOres(id: UUID, ch: Chunk) {
        val spec = digFor(id) ?: return
        val w = ch.world
        val snap = ch.chunkSnapshot
        var n = 0
        val top = w.maxHeight
        val log = spec.startsWith("LOG:")
        val got = EnumMap<Material, Int>(Material::class.java)
        outer@ for (y in w.minHeight until top) for (x in 0 until 16) for (z in 0 until 16) {
            val m = snap.getBlockType(x, y, z)
            if (!wanted(m, spec)) continue
            if (log && !wildLog(snap, x, y, z, top)) continue
            val b = ch.getBlock(x, y, z)
            for (d in Helper.drops(b)) if (!Helper.empty(d)) got.merge(d.type, d.amount) { a, c -> a + c }
            val k = m.name
            if (!log) core.xp(id, oreXp(k, false))
            b.type = if (log) Material.AIR else if (k.startsWith("DEEPSLATE")) Material.DEEPSLATE else if (k.startsWith("NETHER")) Material.NETHERRACK else Material.STONE
            if (++n >= 64) break@outer
        }
        if (n == 0) return
        core.bump(id, "mined", n)
        val stacks = ArrayList<ItemStack>()                                  // one line in the log per kind (per stack), not per block
        for ((m, a) in got) {
            var left = a
            while (left > 0) { stacks.add(ItemStack(m, Math.min(left, m.maxStackSize))); left -= m.maxStackSize }
        }
        core.awayNote(id, stacks)
        core.addToBag(id, stacks)
    }

    /** Chests nobody has opened yet (buried treasure, shipwrecks, temples, dungeons …, not villages): a treasure map. */
    fun treasures(id: UUID, hm: Location, ch: Chunk) {
        val w = ch.world
        for (st in ch.getTileEntities({ b: Block -> b.type == Material.CHEST || b.type == Material.BARREL }, false)) {
            val lt = st as? Lootable ?: continue
            if (!lt.hasLootTable()) continue
            val table = (lt.lootTable ?: continue).key.key                   // chests/buried_treasure …
            if (table.contains("village")) continue
            val x = st.x
            val y = st.y
            val z = st.z
            val sec = core.conf.getConfigurationSection(core.path(id, "places"))
            if (known(sec, "treasure", w, Location(w, x.toDouble(), y.toDouble(), z.toDouble()), 48.0)) continue
            val what = table.replaceFirst(Regex("^chests/"), "").replace('/', ' ').replace('_', ' ')
            val name = freeName(sec, "treasure", 200)
            core.conf.set(core.path(id, "places.$name"), Helper.spot(Location(w, x + 0.5, y + 1.0, z + 0.5)))
            val map = treasureMap(w, x, y, z, what)
            val inBarrel = core.myBarrel(id, hm.world) != null
            if (inBarrel) core.storage!!.putMine(id, hm.world, listOf(map))
            else {
                var rest: Map<Int, ItemStack> = mapOf(0 to map)
                for (inv in Helper.stores(hm, Helper.HOME)) { if (rest.isEmpty()) break; rest = inv.addItem(map.clone()) }
                if (rest.isNotEmpty()) core.bag(id).addItem(map)
            }
            core.dirty.add(id)
            core.bump(id, "maps", 1)
            found(id, "", "a treasure ($what) at $x $y $z: a map is in ${if (inBarrel) "your magic barrel" else "the chests at home"} (goto ${name.replace('_', ' ')})")
        }
    }
}
