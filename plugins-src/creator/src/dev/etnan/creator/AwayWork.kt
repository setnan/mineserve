package dev.etnan.creator

import java.util.Locale
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.function.Consumer
import java.util.function.Predicate
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.CreatureSpawner
import org.bukkit.block.DoubleChest
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.Openable
import org.bukkit.block.data.type.Hopper
import org.bukkit.entity.Animals
import org.bukkit.entity.Chicken
import org.bukkit.entity.Cow
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.Item
import org.bukkit.entity.Monster
import org.bukkit.entity.Player
import org.bukkit.entity.Sheep
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.scheduler.BukkitTask

/** The work a helper does at home (or at a saved place) while its owner is logged out: the ten-second round in
 *  away(), and the jobs it runs: fields, fishing, smelting, animals, mob farms, the farm sorting, the routines, and
 *  the summary you get when you come back. */
class AwayWork(@JvmField val core: Helper) {
    companion object {
        /** The counters that start again each time the owner logs out, and the words for them in the ten-minute line. */
        private val COUNTED = listOf("fish" to "fish", "crops" to "crops", "sown" to "sown", "meal" to "bone meal used", "wool" to "sheep sheared",
            "fed" to "animals fed", "chicks" to "chicks hatched", "mobs" to "monsters killed", "goldchicks" to "golden chicks", "meat" to "slaughtered",
            "smelted" to "smelted", "xp" to "experience for you", "mined" to "ore blocks", "explored" to "new chunks", "maps" to "treasure maps")
        private val HOPPER_SIDES = arrayOf(BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)
        private val ORDER_SPLIT = Regex("\\s*(?:,|;|\\band\\b|\\bog\\b|\\bthen\\b|\\bså\\b)\\s*")

        private fun only(m: Material): Predicate<Material> = Predicate { it == m }
        private val PLANKS: Predicate<Material> = Predicate { Tag.PLANKS.isTagged(it) }
        private val LOGS: Predicate<Material> = Predicate { Tag.LOGS.isTagged(it) }

        /** A free spot for a chest: air with air over it and something solid under it. */
        private fun room(b: Block): Boolean = b.type.isAir && b.getRelative(BlockFace.UP).type.isAir && b.getRelative(BlockFace.DOWN).type.isSolid

        /** True when a hopper empties into this chest: it is where the farm delivers, not a place to keep things. */
        @JvmStatic
        fun fed(chest: Block): Boolean {
            for (f in HOPPER_SIDES) {
                val n = chest.getRelative(f)
                val hp = n.blockData
                if (hp is Hopper && n.getRelative(hp.facing) == chest) return true
            }
            return false
        }
    }

    @JvmField val awayHeld = HashMap<UUID, List<LongArray>>()           // home chunks kept loaded for work while the owner is away
    @JvmField val awayWorld = HashMap<UUID, World>()
    @JvmField val awayTime = HashMap<UUID, Long>()                      // routines while away: the world time at the last look
    @JvmField val awayRan = HashMap<String, Long>()
    @JvmField val awaySeen = HashMap<UUID, MutableMap<String, Int>>()   // the counters at the last ten-minute line
    @JvmField val awayMinute = HashMap<UUID, Int>()                     // what it got since the last line in the log
    @JvmField val awayIdle = HashMap<UUID, Int>()                       // ten-second rounds in a row with nothing to do in the field

    private fun text(id: UUID, k: String, def: String): String = core.conf.getString(core.path(id, k), def) ?: def
    private fun yes(id: UUID, k: String): Boolean = core.conf.getBoolean(core.path(id, k), false)
    private fun num(id: UUID, k: String): Int = core.conf.getInt(core.path(id, k), 0)
    private fun put(id: UUID, k: String, v: Any?) = core.conf.set(core.path(id, k), v)

    /** Other players near the helper (or near home, when it works there without its figure): in the log at once,
     *  and then not again for ten minutes. */
    fun awayMeet(id: UUID, around: Location) {
        val now = System.currentTimeMillis()
        for (other in around.getNearbyPlayers(16.0)) {
            if (other.uniqueId == id || other.gameMode == GameMode.SPECTATOR) continue
            val key = "$id:met:${other.uniqueId}"
            val last = core.awayTold[key]
            if (last != null && now - last < 600_000) continue
            core.awayTold[key] = now
            val l = other.location
            core.awayLog(id, "met ${other.name} at ${l.world.name} ${l.blockX} ${l.blockY} ${l.blockZ}")
        }
    }

    fun awayLet(id: UUID) {
        val held = awayHeld.remove(id)
        val w = awayWorld.remove(id)
        if (held != null && w != null) for (c in held) w.removePluginChunkTicket(c[0].toInt(), c[1].toInt(), core.plugin)
    }

    /** Every ten seconds, for everyone who is logged out with a job for their helper. */
    fun away() {
        if (core.paused()) { for (id in ArrayList(awayHeld.keys)) { core.awayLog(id, "paused"); awayLet(id) }; return }
        val hrs = core.conf.getDouble("settings.away-hours", 0.0)             // 0 or less: no limit
        val max = if (hrs <= 0) Long.MAX_VALUE else (hrs * 3_600_000L).toLong()
        var changed = false
        for (k in core.conf.getKeys(false)) {
            val id = try { UUID.fromString(k) } catch (e: IllegalArgumentException) { continue }
            var job = text(id, "away.job", "")
            val active = core.conf.getBoolean(core.path(id, "active"))
            if (job.isEmpty() && !yes(id, "away.rest") && active && core.home(id) != null) {
                job = "home"                                               // nothing to do: the chores at home
                put(id, "away.job", job)
                put(id, "watch", true)
                changed = true
            }
            if (yes(id, "away.full") && !core.conf.contains(core.path(id, "away.why")) && core.home(id) != null && core.myBarrel(id, core.home(id)!!.world) != null) {
                put(id, "away.full", null)                                 // stopped because the chests were full, but there is a magic barrel now
                changed = true
            }
            val ms = core.conf.getLong(core.path(id, "away.ms"), 0)
            val online = Bukkit.getPlayer(id) != null
            if (!online && active && core.conf.contains(core.path(id, "routines"))) core.home(id)?.let { awayRoutines(id, it) }
            val hm0: Location? = if (job.isEmpty() || online || !core.flag(id, "watch", false) || !active || ms >= max || yes(id, "away.full")) null else core.home(id)
            val hm: Location? = if (hm0 != null && job == "place") core.placeNamed(id, text(id, "away.place", "")) else hm0   // that job is done at the saved place, not at home
            val site = core.builder.sites[id]
            if (hm != null && site != null) {                              // still building: that is finished first, then the job
                core.awayWarn(id, "building", "finishes the ${site.name} at ${site.where} first, then starts the job")
                continue
            }
            if (hm0 != null && hm == null) core.awayWarn(id, "nofarm", "no place called ${text(id, "away.place", "?")} yet (remember <name> <x> <y> <z> [world])")
            if (hm == null) {
                if (awayHeld.containsKey(id)) {
                    val did = awayDid(id)
                    val why = if (online) "the owner is back" else if (ms >= max) "the time is up"
                        else if (yes(id, "away.full")) text(id, "away.why", "bag and chests are full, no wood for a new chest") else "called off"
                    core.awayLog(id, "stopped ($why) after ${ms / 60_000} min" + if (did.isEmpty()) ", nothing done" else ": $did")
                }
                awayLet(id)
                continue
            }
            val hw = hm.world
            if (!awayHeld.containsKey(id)) {                               // keep home loaded (crops, furnaces)
                awaySeen[id] = COUNTED.associateTo(HashMap()) { it.first to num(id, "away.${it.first}") }
                core.awayTold.keys.removeIf { it.startsWith("$id:warn:") }
                val what = if (job == "place") "work at ${text(id, "away.place", "the place")} (" else (if (job == "home") "work" else job) + " at home ("
                core.awayLog(id, "starts to $what${hw.name} ${hm.blockX} ${hm.blockY} ${hm.blockZ}), ${ms / 60_000} min worked so far")
                val held = ArrayList<LongArray>()
                for (cx in (hm.blockX - Helper.HOME shr 4)..(hm.blockX + Helper.HOME shr 4)) for (cz in (hm.blockZ - Helper.HOME shr 4)..(hm.blockZ + Helper.HOME shr 4)) {
                    hw.addPluginChunkTicket(cx, cz, core.plugin)
                    held.add(longArrayOf(cx.toLong(), cz.toLong()))
                }
                awayHeld[id] = held
                awayWorld[id] = hw
            }
            var got = 0
            when (job) {
                "fish" -> got = awayFish(id, hm)
                "farm" -> got = awayFarm(id, hm)
                "home" -> {                                                // a bit of everything, and the gates stay shut
                    val field = awayFarm(id, hm)
                    got = awayFish(id, hm) + field
                    val idle = if (field > 0) 0 else awayIdle.merge(id, 1) { a, b -> a + b }!!
                    if (field > 0) awayIdle[id] = 0
                    if (idle >= 3) core.bump(id, "explored", core.explorer.awayExplore(id, hm, true))   // the field is done: out exploring
                    if (ms % 60_000 == 0L) {
                        got += awayAnimals(id, hm)
                        val out = awaySmelt(id, hm)
                        core.bump(id, "smelted", out)
                        got += out
                    }
                    shutYard(yard(id, hm))
                }
                "place" -> got = awayPlace(id, hm)
                "smelt" -> { got = awaySmelt(id, hm); core.bump(id, "smelted", got) }
                "mine" -> { got = core.explorer.awayMine(id, hm); core.bump(id, "mined", got) }
                "explore" -> { got = core.explorer.awayExplore(id, hm, false); core.bump(id, "explored", got) }
            }
            val bag = core.bag(id)
            val free = bag.storageContents.count { Helper.empty(it) }
            if (free < 6 && job != "smelt" && core.myBarrel(id, hw) != null) {      // nearly full, and you have a magic barrel: all of it in your own store
                val moved = core.storage!!.putMine(id, hw, bag)
                core.dirty.add(id)
                if (moved > 0) core.awayLog(id, "put $moved things in your own store in the magic barrel")
            } else if (free < 6 && job != "smelt") {                       // nearly full: into the chests at home
                var moved = 0
                val to = Helper.stores(hm, Helper.HOME)
                for (i in 0 until bag.size) {
                    val it = bag.getItem(i)
                    if (it == null || Helper.empty(it)) continue
                    val before = it.amount
                    var pass = 0
                    while (pass < 2 && it.amount > 0) {
                        for (inv in to) {
                            if (pass == 0 && !inv.contains(it.type)) continue
                            val rest = inv.addItem(it.clone())
                            it.amount = if (rest.isEmpty()) 0 else rest.values.iterator().next().amount
                            if (it.amount == 0) break
                        }
                        pass++
                    }
                    moved += before - it.amount
                    bag.setItem(i, if (it.amount > 0) it else null)
                }
                core.dirty.add(id)
                if (moved == 0 && free == 0 && !moreRoom(id, hm)) put(id, "away.full", true)       // bag and chests full: it stops
            }
            awayMeet(id, hm)
            if ((ms + 10_000) % 600_000 == 0L) {                           // a line every ten minutes: what was done since the last one
                val was = awaySeen.computeIfAbsent(id) { HashMap() }
                val did = ArrayList<String>()
                for ((key, word) in COUNTED) {
                    val now = num(id, "away.$key")
                    val d = now - (was[key] ?: 0)
                    was[key] = now
                    if (d > 0) did.add("$word $d")
                }
                core.awayLog(id, "last 10 min (${if (job == "home") "work" else job}): ${if (did.isEmpty()) "nothing done" else did.joinToString(", ")}. ${(ms + 10_000) / 60_000} min in all")
            }
            if (ms % 300_000 == 0L && ms > 0) core.chores.tidy(id)
            put(id, "away.ms", ms + 10_000)
            changed = true
        }
        if (changed && core.tick % 1200 == 0) { core.flushBags(); core.save() }         // once a minute; shutdown() and pause save too
    }

    /** Done things out of the furnaces at home into the chests there; ores and raw food from the bag and the chests
     *  into empty furnaces (raw iron, gold and copper also from your magic barrel), and fuel the same way. Returns how many things came out. */
    fun awaySmelt(id: UUID, hm: Location): Int {
        val from = ArrayList<Inventory>(listOf(core.bag(id)))
        val chests = Helper.stores(hm, Helper.HOME)
        from.addAll(chests)
        var took = 0
        for (f in Helper.furnaces(hm, Helper.HOME)) {
            val done = f.result
            if (done != null && !Helper.empty(done)) {
                val before = done.amount
                var left = before
                for (inv in chests) {
                    val rest = done.clone()
                    rest.amount = left
                    val over = inv.addItem(rest)
                    left = if (over.isEmpty()) 0 else over.values.iterator().next().amount
                    if (left == 0) break
                }
                done.amount = left
                f.result = if (left > 0) done else null
                took += before - left
            }
            if (Helper.empty(f.smelting))
                load@ for (inv in from) for (i in 0 until inv.size) {
                    val it = inv.getItem(i)
                    if (it == null || Helper.empty(it) || !f.canSmelt(it)) continue
                    val n = it.type.name
                    if (!(n.startsWith("RAW_") || n.endsWith("_ORE") || n == "ANCIENT_DEBRIS" || it.type.isEdible)) continue
                    f.smelting = it.clone()
                    inv.setItem(i, null)
                    break@load
                }
            val fw = f.location?.world
            if (Helper.empty(f.smelting) && Helper.empty(f.result) && core.storage != null && fw != null)    // nothing in the bag or the chests: raw ore from your own store in the magic barrel
                core.storage!!.takeMine(id, fw, Predicate { Helper.RAW_ORES.contains(it) }, 64)?.let { f.smelting = it }
            if (!Helper.empty(f.smelting) && Helper.empty(f.fuel))
                fuel@ for (inv in from) for (i in 0 until inv.size) {
                    val it = inv.getItem(i)
                    if (it == null || Helper.empty(it) || !Helper.FUELS.contains(it.type)) continue
                    val one = it.clone()
                    if (it.type != Material.LAVA_BUCKET) { one.amount = Math.min(it.amount, 8); it.amount -= one.amount; inv.setItem(i, if (it.amount > 0) it else null) }
                    else inv.setItem(i, null)
                    f.fuel = one
                    break@fuel
                }
            if (!Helper.empty(f.smelting) && Helper.empty(f.fuel) && core.storage != null && fw != null)      // none in the bag or the chests: from your own store in the magic barrel
                core.storage!!.takeMine(id, fw, Predicate { Helper.FUELS.contains(it) && it != Material.LAVA_BUCKET }, 8)?.let { f.fuel = it }
            if (!Helper.empty(f.smelting) && Helper.empty(f.fuel)) core.awayWarn(id, "fuel", "a furnace at home has no fuel (coal, charcoal, blaze rods, a lava bucket or dried kelp blocks in a chest or your magic barrel)")
        }
        core.dirty.add(id)
        core.xp(id, Math.round(took * 0.35).toInt())                         // about what a furnace gives per thing
        return took
    }

    /** What there is to tend within 100 blocks of home: looked up once every five minutes (a look through every
     *  block there is too much to do every ten seconds). */
    class Yard(@JvmField val at: Long) {
        @JvmField val soil = ArrayList<Block>()
        @JvmField val doors = ArrayList<Block>()
        @JvmField var water: Block? = null
    }

    @JvmField val yards = HashMap<UUID, Yard>()

    fun yard(id: UUID, hm: Location): Yard {
        val now = System.currentTimeMillis()
        yards[id]?.let { if (now - it.at < 300_000) return it }
        val y = Yard(now)
        val w = hm.world
        val hx = hm.blockX
        val hy = hm.blockY
        val hz = hm.blockZ
        val lo = Math.max(w.minHeight, hy - 16)
        val hi = Math.min(w.maxHeight - 2, hy + 16)
        var best = Double.MAX_VALUE
        for (cx in (hx - Helper.HOME shr 4)..(hx + Helper.HOME shr 4)) for (cz in (hz - Helper.HOME shr 4)..(hz + Helper.HOME shr 4)) {
            if (!w.isChunkGenerated(cx, cz)) continue
            val snap = w.getChunkAt(cx, cz).chunkSnapshot
            for (x in 0 until 16) for (z in 0 until 16) {
                val bx = cx * 16 + x
                val bz = cz * 16 + z
                if (Math.abs(bx - hx) > Helper.HOME || Math.abs(bz - hz) > Helper.HOME) continue
                for (yy in lo..hi) {
                    val t = snap.getBlockType(x, yy, z)
                    if (t.isAir || t == Material.STONE || t == Material.DIRT || t == Material.GRASS_BLOCK || t == Material.DEEPSLATE) continue
                    if (t == Material.FARMLAND || t == Material.SOUL_SAND && snap.getBlockType(x, yy + 1, z) == Material.NETHER_WART) y.soil.add(w.getBlockAt(bx, yy, bz))
                    else if (Tag.FENCE_GATES.isTagged(t) || Tag.DOORS.isTagged(t) && t != Material.IRON_DOOR) y.doors.add(w.getBlockAt(bx, yy, bz))
                    else if (t == Material.WATER && snap.getBlockType(x, yy + 1, z).isAir) {
                        val d = (bx - hx) * (bx - hx).toDouble() + (bz - hz) * (bz - hz).toDouble()
                        if (d < best) { best = d; y.water = w.getBlockAt(bx, yy, bz) }
                    }
                }
            }
        }
        yards[id] = y
        return y
    }

    /** Shuts the open doors and gates of the yard that no player stands by. */
    fun shutYard(y: Yard): Int {
        var n = 0
        for (b in y.doors) {
            val o = b.blockData
            if (o !is Openable || !o.isOpen) continue
            val at = b.location.add(0.5, 0.5, 0.5)
            if (at.getNearbyPlayers(5.0).isNotEmpty()) continue
            o.isOpen = false
            b.blockData = o
            val door = Tag.DOORS.isTagged(b.type)
            b.world.playSound(at, if (door) Sound.BLOCK_WOODEN_DOOR_CLOSE else Sound.BLOCK_FENCE_GATE_CLOSE, 0.7f, 1f)
            if (!door || o !is Bisected || o.half == Bisected.Half.BOTTOM) n++
        }
        return n
    }

    fun awayFish(id: UUID, hm: Location): Int {
        val b = yard(id, hm).water
        if (b == null || b.type != Material.WATER) { core.awayWarn(id, "water", "no open water within 100 blocks of home, so no fishing"); return 0 }
        val loot = core.chores.fishLoot(b.location)
        core.awayNote(id, loot)
        val n = core.addToBag(id, loot)
        core.bump(id, "fish", n)
        core.xp(id, 1 + ThreadLocalRandom.current().nextInt(6))
        return n
    }

    /** One bone meal from the bag or the chests; when there is none, a bone is ground into three. */
    fun boneMeal(id: UUID, from: List<Inventory>): Boolean {
        if (Helper.count(from, only(Material.BONE_MEAL)) < 1) {
            if (Helper.count(from, only(Material.BONE)) < 1) return false
            Helper.take(from, only(Material.BONE), 1)
            core.chores.hand(id, null, ItemStack(Material.BONE_MEAL, 3))
        }
        Helper.take(from, only(Material.BONE_MEAL), 1)
        core.dirty.add(id)
        return true
    }

    /** The fields within 100 blocks of home: ripe plants are harvested and set again, empty farmland is sown with what
     *  there is in the bag and the chests, and what is still growing gets bone meal (made from bones when needed). */
    fun awayFarm(id: UUID, hm: Location): Int {
        val from = ArrayList<Inventory>(listOf(core.bag(id)))
        from.addAll(Helper.stores(hm, Helper.HOME))
        var n = 0
        var sown = 0
        var meal = 0
        for (soil in yard(id, hm).soil) {
            if (n >= 24 && sown >= 16 && meal >= 8) break
            val b = soil.getRelative(BlockFace.UP)
            val t = b.type
            val a = b.blockData
            if (Helper.SEEDS.containsKey(t) && a is Ageable) {
                if (a.age >= a.maximumAge) {
                    if (n >= 24) continue
                    val crop = core.chores.harvest(b)
                    core.awayNote(id, crop)
                    core.addToBag(id, crop)
                    n++
                } else if (meal < 8 && t != Material.NETHER_WART) {
                    if (!boneMeal(id, from)) { core.awayWarn(id, "meal", "out of bone meal and bones, the fields grow at their own speed now"); meal = 8; continue }
                    b.applyBoneMeal(BlockFace.UP)
                    meal++
                }
            } else if (soil.type == Material.FARMLAND && sown < 16 && t.isAir) {
                for ((plant, seed) in Helper.SEEDS) {
                    if (plant == Material.NETHER_WART || Helper.count(from, only(seed)) < 1) continue
                    Helper.take(from, only(seed), 1)
                    b.type = plant
                    core.dirty.add(id)
                    sown++
                    break
                }
                if (b.type.isAir) core.awayWarn(id, "seed", "there is empty farmland and nothing to sow in the bag or the chests")
            }
        }
        core.bump(id, "crops", n)
        core.bump(id, "sown", sown)
        core.bump(id, "meal", meal)
        return n + sown
    }

    /** Work at a saved place: it looks at what is there. Farmland within 32 blocks: the fields are tended as at home.
     *  Else a spawner or dark, roofed floors: the mob farm is run. Else open water within 32 blocks: it fishes. */
    fun awayPlace(id: UUID, at: Location): Int {
        fun near(b: Block): Boolean = Math.abs(b.x - at.blockX) <= 32 && Math.abs(b.z - at.blockZ) <= 32
        val y = yard(id, at)
        val name = text(id, "away.place", "the place")
        var see: String? = null
        var got: Int
        if (core.farms(id).contains(Helper.slug(name))) { see = "my mob farm"; got = Math.max(0, awayMobs(id, at, true)) }
        else if (y.soil.any { near(it) }) { see = "fields"; got = awayFarm(id, at) }
        else {
            got = awayMobs(id, at, false)
            if (got >= 0) see = "a mob farm"
            else {
                got = 0
                val water = y.water
                if (water != null && near(water)) { see = "water to fish in"; got = awayFish(id, at) }
            }
        }
        if (core.awayTold.putIfAbsent("$id:warn:see", System.currentTimeMillis()) == null)
            core.awayLog(id, if (see == null) "NOTE: I see nothing to do at $name: no fields, no mob farm and no water" else "at $name I see $see, so that is my job here")
        return got
    }

    /** Once a minute at the mob farm: what the hoppers have delivered (and the loot in the bag) goes into the other
     *  chests within 16 blocks, each kind of loot in chests of its own; when there is no room, a new chest is made
     *  (eight planks or two logs) and set down next to them. Returns how many things were moved. */
    fun sortFarm(id: UUID, at: Location): Int {
        val inbox = ArrayList<Inventory>()
        val keep = ArrayList<Inventory>()
        for (inv in Helper.stores(at, 16)) {
            var into = false
            val holder = inv.holder
            if (holder is DoubleChest) {
                val a = holder.leftSide
                val b = holder.rightSide
                if (a is Chest && fed(a.block)) into = true
                if (b is Chest && fed(b.block)) into = true
            } else inv.location?.let { into = fed(it.block) }
            (if (into) inbox else keep).add(inv)
        }
        val sources = ArrayList(inbox)
        val bag = core.bag(id)
        sources.add(bag)
        var moved = 0
        for (src in sources) for (i in 0 until src.size) {
            val it = src.getItem(i)
            if (it == null || Helper.empty(it)) continue
            val kind = Helper.lootKind(it)
            if (src === bag && kind == "other") continue                     // its own things stay in the bag
            val before = it.amount
            var rest: ItemStack? = it.clone()
            var pass = 0
            passes@ while (pass < 3 && rest != null) {
                if (pass == 2) { val fresh = farmChest(id, at, keep, inbox) ?: break@passes; keep.add(fresh) }
                for (to in keep) {
                    var same = false
                    var bare = true
                    for (c in to.contents) if (c != null && !Helper.empty(c)) { bare = false; if (Helper.lootKind(c) == kind) { same = true; break } }
                    if (if (pass == 0) !same else !bare) continue
                    val left = to.addItem(rest!!)
                    rest = if (left.isEmpty()) null else left.values.iterator().next()
                    if (rest == null) break
                }
                pass++
            }
            val gone = before - (rest?.amount ?: 0)
            if (gone > 0) { src.setItem(i, rest); moved += gone; if (src === bag) core.dirty.add(id) }
            if (rest != null) {
                core.awayWarn(id, "farmfull", "the chests at the mob farm are full and I have no wood for a new one (eight planks or two logs in a chest there)")
                core.bump(id, "sorted", moved)
                return moved
            }
        }
        core.bump(id, "sorted", moved)
        return moved
    }

    /** Pays for a new chest (eight planks or two logs), sets it down and tells about it. False when there is no wood. */
    private fun hasWood(from: List<Inventory>): Boolean = Helper.count(from, PLANKS) >= 8 || Helper.count(from, LOGS) >= 2

    private fun setChest(id: UUID, from: List<Inventory>, spot: Block, log: String, find: String) {
        if (Helper.count(from, PLANKS) >= 8) Helper.take(from, PLANKS, 8) else Helper.take(from, LOGS, 2)
        core.dirty.add(id)
        spot.type = Material.CHEST
        spot.world.playSound(spot.location, Sound.BLOCK_WOOD_PLACE, 0.8f, 1f)
        val where = "${spot.x} ${spot.y} ${spot.z}"
        core.awayLog(id, "$log $where")
        val finds = core.conf.getStringList(core.path(id, "away.finds"))
        if (finds.size < 30) { finds.add("$find $where"); put(id, "away.finds", finds) }
    }

    /** A new chest by the storage chests of the mob farm. Null when there is no wood or no free spot. */
    fun farmChest(id: UUID, at: Location, keep: List<Inventory>, inbox: List<Inventory>): Inventory? {
        val from = ArrayList<Inventory>(listOf(core.bag(id)))
        from.addAll(keep)
        from.addAll(inbox)
        if (!hasWood(from)) return null
        var spot: Block? = null
        find@ for (inv in keep + inbox) {
            val l = inv.location ?: continue
            for (up in 0..1) for (f in Helper.SIDES) {
                val b = l.block.getRelative(f).getRelative(0, up, 0)
                val under = b.getRelative(BlockFace.DOWN).type
                if (b.type.isAir && b.getRelative(BlockFace.UP).type.isAir && (under.isSolid || up == 1 && under == Material.CHEST)
                    && !fed(b) && b.location.getNearbyPlayers(1.5).isEmpty()) { spot = b; break@find }
            }
        }
        val here = spot ?: return null
        setChest(id, from, here, "made a new chest at the mob farm at", "a new chest I made at the mob farm at")
        return (here.state as? Chest)?.inventory
    }

    class MobYard(@JvmField val at: Long) {
        @JvmField val floors = ArrayList<Block>()
        @JvmField var kind: EntityType? = null
        @JvmField var rounds = 0
    }

    @JvmField val mobYards = HashMap<UUID, MobYard>()

    /** The mob farm at the saved place "mobfarm". No monsters come while nobody is logged in, so the helper calls
     *  them itself: three every ten seconds on the dark, roofed floors within 24 blocks (from the level of the place
     *  and 48 blocks up), the kind of a spawner when there is one within 24 blocks. The farm does the rest; what gets
     *  within 8 blocks of the place is killed, the drops go in the bag and the experience to the owner. */
    fun awayMobs(id: UUID, at: Location, sure: Boolean): Int {
        val w = at.world
        val now = System.currentTimeMillis()
        var y = mobYards[id]
        if (y == null || now - y.at > 300_000) {
            y = MobYard(now)
            val hx = at.blockX
            val hy = at.blockY
            val hz = at.blockZ
            val lo = Math.max(w.minHeight + 1, hy - 1)
            val hi = Math.min(w.maxHeight - 3, hy + 48)
            for (cx in (hx - 24 shr 4)..(hx + 24 shr 4)) for (cz in (hz - 24 shr 4)..(hz + 24 shr 4)) {
                if (!w.isChunkGenerated(cx, cz)) continue
                val ch = w.getChunkAt(cx, cz)
                for (st in ch.tileEntities) if (st is CreatureSpawner && st.spawnedType != null && Math.abs(st.x - hx) <= 24 && Math.abs(st.z - hz) <= 24) y.kind = st.spawnedType
                val snap = ch.chunkSnapshot
                for (x in 0 until 16) for (z in 0 until 16) {
                    val bx = cx * 16 + x
                    val bz = cz * 16 + z
                    if (Math.abs(bx - hx) > 24 || Math.abs(bz - hz) > 24 || Math.abs(bx - hx) <= 8 && Math.abs(bz - hz) <= 8) continue
                    for (yy in lo..hi)
                        if (snap.getBlockType(x, yy, z).isAir && snap.getBlockType(x, yy + 1, z).isAir && snap.getBlockType(x, yy - 1, z).isOccluding
                            && snap.getBlockEmittedLight(x, yy, z) == 0 && snap.getBlockSkyLight(x, yy, z) == 0) y.floors.add(w.getBlockAt(bx, yy, bz))
                }
            }
            mobYards[id] = y
        }
        if (!sure && y.kind == null && y.floors.size < 64) return -1                // no spawner and no dark floors to speak of: not a mob farm
        fun inRoom(l: Location): Boolean = Math.abs(l.x - at.x) <= 8 && Math.abs(l.z - at.z) <= 8 && Math.abs(l.y - at.y) <= 6
        var got = 0
        var alive = 0
        val r = ThreadLocalRandom.current()
        val prey = ArrayList<Monster>()
        for (e in w.getNearbyEntities(at, 32.0, 56.0, 32.0)) {
            if (e is Item && e.ticksLived > 20 && inRoom(e.location)) {
                val one = listOf(e.itemStack)
                if (core.addToBag(id, one) == e.itemStack.amount) { core.awayNote(id, one); e.remove(); got++ }
                continue
            }
            if (e !is Monster || e.customName() != null) continue
            if (inRoom(e.location)) {
                if (prey.size < 12) prey.add(e)
            } else if (e.scoreboardTags.contains("helper_farm") && e.ticksLived > 6000) e.remove()   // never got to the killing room
            else alive++
        }
        if (prey.isNotEmpty()) {                                             // the sword: a blow every 0.6 s for the next nine seconds, until they are dead
            var blows = 0
            Bukkit.getScheduler().runTaskTimer(core.plugin, Consumer<BukkitTask> { task ->
                prey.removeIf { it.isDead || !it.isValid }
                if (blows++ >= 15 || prey.isEmpty() || Bukkit.getPlayer(id) != null || core.paused()) { task.cancel(); return@Consumer }
                val m = prey[0]
                m.addScoreboardTag("helper_farm")
                val hh = core.helpers[id]
                if (hh != null && !hh.merged && hh.w != null && hh.w.isValid && hh.w.world === m.world) {
                    m.damage(10.0, hh.w)                                     // onKill counts it and gives the experience
                } else {
                    m.damage(10.0)
                    if (m.isDead) { core.xp(id, 5); core.bump(id, "mobs", 1) }
                }
                m.world.playSound(m.location, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.7f, 1f)
            }, 4L, 12L)
        }
        if (y.rounds++ % 6 == 0) got += sortFarm(id, at)
        if (y.floors.isEmpty()) core.awayWarn(id, "nofloor", "no dark, roofed floors within 24 blocks of the mob farm (from its level and up), so I cannot call any monsters there")
        else if (alive < 40) for (i in 0 until 3) {
            val b = y.floors[r.nextInt(y.floors.size)]
            if (!b.type.isAir || !b.getRelative(BlockFace.DOWN).type.isOccluding) continue
            w.spawnEntity(b.location.add(0.5, 0.0, 0.5), y.kind ?: Helper.MOBS[r.nextInt(Helper.MOBS.size)]).addScoreboardTag("helper_farm")
        }
        return got + prey.size
    }

    /** Two grown animals that can have young are fed two of something they like from the bag or the chests. */
    private fun breed(id: UUID, from: List<Inventory>, ready: List<Animals>): Boolean {
        val food = Helper.FODDER.firstOrNull { ready[0].isBreedItem(it) && Helper.count(from, only(it)) >= 2 } ?: return false
        Helper.take(from, only(food), 2)
        core.dirty.add(id)
        for (a in ready) a.loveModeTicks = 600
        return true
    }

    /** Once a minute for the cows, pigs, sheep and chickens within 100 blocks of home: sheep are shorn, a herd under
     *  twelve gets fed two and two (so there are young), a herd over twelve grown ones loses up to two (meat, leather
     *  and feathers into the bag; never the young, the named or the leashed), and what lies on the ground is picked up. */
    fun awayAnimals(id: UUID, hm: Location): Int {
        val from = ArrayList<Inventory>(listOf(core.bag(id)))
        from.addAll(Helper.stores(hm, Helper.HOME))
        val herds = HashMap<EntityType, MutableList<Animals>>()
        var got = 0
        val r = ThreadLocalRandom.current()
        val gc = GoldenChicken.instance
        val home = Helper.HOME.toDouble()
        val near = hm.world.getNearbyEntities(hm, home, 16.0, home)
        val gold = ArrayList<Chicken>()
        var hens = 0
        for (e in near) if (e is Chicken) {
            hens++
            if (gc != null && gc.isGolden(e)) { gold.add(e); core.goldSeen(id, e, null) }
        }
        for (e in near) {
            if (e is Item && e.ticksLived > 100 && hens < 300 && (e.itemStack.type == Material.EGG || e.itemStack.type == Material.BLUE_EGG || e.itemStack.type == Material.BROWN_EGG)) {
                val golden = gc != null && gc.isEgg(e.itemStack)
                if (!golden || gold.size < 12) {                             // cracked where it lies: one in eight hatches, now and then four
                    var chicks = 0
                    for (i in 0 until e.itemStack.amount) if (r.nextInt(8) == 0) chicks += if (r.nextInt(32) == 0) 4 else 1
                    val at = e.location
                    for (i in 0 until chicks) {
                        val c = at.world.spawn(at, Chicken::class.java)
                        c.setBaby()
                        if (golden && gc != null) { gc.makeGolden(c); gold.add(c); core.goldSeen(id, c, "hatched") }
                    }
                    at.world.playSound(at, Sound.ENTITY_EGG_THROW, 0.6f, 1f)
                    core.bump(id, "eggs", e.itemStack.amount)
                    core.bump(id, if (golden) "goldchicks" else "chicks", chicks)
                    hens += chicks
                    got++
                    e.remove()
                    continue
                }
            }
            if (e is Item && e.ticksLived > 100) {                           // what the animals dropped (golden eggs too, once there are twelve golden chickens)
                val one = listOf(e.itemStack)
                if (core.addToBag(id, one) == e.itemStack.amount) { core.awayNote(id, one); e.remove(); got++ }
                continue
            }
            if (e is Animals && Helper.MEAT.containsKey(e.type) && e.customName() == null && !e.isLeashed) herds.computeIfAbsent(e.type) { ArrayList() }.add(e)
        }
        if (gold.size < 30) {                                                // golden chickens are never slaughtered, and two golden parents give a golden chick
            val ready = gold.filter { it.isAdult && it.canBreed() && !it.isLoveMode }.take(2)
            if (ready.size == 2) {
                if (breed(id, from, ready)) { core.bump(id, "fed", 2); got += 2 }
                else core.awayWarn(id, "goldfood", "no seeds for the golden chickens (wheat, beetroot, melon or pumpkin seeds in a chest and I will breed them)")
            }
        }
        for ((kind, herd) in herds) {
            val grown = herd.filter { it.isAdult }
            for (a in grown) if (a is Sheep && !a.isSheared) {
                a.isSheared = true
                val wool = Material.matchMaterial("${a.color?.name ?: "WHITE"}_WOOL")
                val w = listOf(ItemStack(wool ?: Material.WHITE_WOOL, 1 + r.nextInt(3)))
                core.awayNote(id, w)
                core.addToBag(id, w)
                core.bump(id, "wool", 1)
                got++
            }
            if (grown.size > 12) {
                val gone = Math.min(2, grown.size - 12)
                for (i in 0 until gone) {
                    val a = grown[grown.size - 1 - i]
                    val meat = arrayListOf(ItemStack(Helper.MEAT[kind]!!, 2 + r.nextInt(3)))
                    if (a is Cow) meat.add(ItemStack(Material.LEATHER, 1 + r.nextInt(2)))
                    if (kind == EntityType.CHICKEN) meat.add(ItemStack(Material.FEATHER, 1 + r.nextInt(2)))
                    core.awayNote(id, meat)
                    core.addToBag(id, meat)
                    a.remove()
                    core.xp(id, 1 + r.nextInt(3))
                    core.bump(id, "meat", 1)
                    got++
                }
                core.awayLog(id, "slaughtered $gone ${kind.key.key}, ${grown.size - gone} grown left")
            } else if (herd.size < 12) {
                val ready = grown.filter { it.canBreed() && !it.isLoveMode }.take(2)
                if (ready.size < 2 || !breed(id, from, ready)) continue
                core.xp(id, 1 + r.nextInt(7))
                core.bump(id, "fed", 2)
                got += 2
            }
        }
        return got
    }

    /** Bag and chests full: a new chest from eight planks (or two logs) out of the chests, set down next to one of
     *  the chests at home. False when there is no wood or no free spot. */
    fun moreRoom(id: UUID, hm: Location): Boolean {
        val from = ArrayList<Inventory>(listOf(core.bag(id)))
        val chests = Helper.stores(hm, Helper.HOME)
        from.addAll(chests)
        if (!hasWood(from)) return false
        var spot: Block? = null
        find@ for (inv in chests) {
            val l = inv.location ?: continue
            for (f in Helper.SIDES) {
                val b = l.block.getRelative(f)
                if (room(b)) { spot = b; break@find }
            }
        }
        if (spot == null)
            find@ for (r in 1..4) for (x in -r..r) for (z in -r..r) {
                val b = hm.block.getRelative(x, 0, z)
                if (room(b) && b.location.getNearbyPlayers(1.5).isEmpty()) { spot = b; break@find }
            }
        setChest(id, from, spot ?: return false, "everything was full, so it made a new chest at", "a new chest I made at")
        return true
    }

    fun awayDid(id: UUID): String {
        fun n(k: String): Int = num(id, "away.$k")
        fun s(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"
        val did = ArrayList<String>()
        val fish = n("fish")
        val crops = n("crops")
        val smelted = n("smelted")
        if (fish > 0) did.add("caught ${s(fish, "thing", "things")} fishing")
        if (crops > 0) did.add("harvested ${s(crops, "plant", "plants")}")
        if (smelted > 0) did.add("took ${s(smelted, "thing", "things")} out of the furnaces")
        val sown = n("sown")
        val meal = n("meal")
        val fed = n("fed")
        val meat = n("meat")
        val wool = n("wool")
        if (sown > 0) did.add("sowed ${s(sown, "plant", "plants")}")
        if (meal > 0) did.add("used $meal bone meal")
        if (fed > 0) did.add("fed $fed animals")
        if (wool > 0) did.add("sheared $wool sheep")
        if (meat > 0) did.add("slaughtered ${s(meat, "animal", "animals")}")
        val mined = n("mined")
        val explored = n("explored")
        if (mined > 0) did.add("dug out $mined blocks of ${text(id, "away.target", "ore").lowercase(Locale.ROOT).replace('_', ' ')}")
        val eggs = n("eggs")
        val chicks = n("chicks")
        val goldchicks = n("goldchicks")
        if (eggs > 0) did.add("cracked ${s(eggs, "egg", "eggs")} (${s(chicks, "chick", "chicks")})")
        if (goldchicks > 0) did.add("hatched $goldchicks golden ${if (goldchicks == 1) "chick" else "chicks"}")
        val sorted = n("sorted")
        if (sorted > 0) did.add("sorted $sorted things into the chests at the mob farm")
        val mobs = n("mobs")
        if (mobs > 0) did.add("killed ${s(mobs, "monster", "monsters")} at the mob farm")
        val earned = n("xp")
        if (earned > 0) did.add("earned you $earned experience points")
        if (explored > 0) did.add("explored ${explored * 32 * 32 / 1000} thousand square blocks of land")
        return did.joinToString(", ")
    }

    /** "sum": everything done since the job began (the counters start again each time the owner logs out). */
    fun sum(id: UUID): String {
        val did = awayDid(id)
        val job = text(id, "away.job", "")
        val min = core.conf.getLong(core.path(id, "away.ms"), 0) / 60_000
        val finds = core.conf.getStringList(core.path(id, "away.finds"))
        if (did.isEmpty() && min == 0L) {
            val last = core.conf.getString(core.path(id, "away.last"))
            return if (last == null) "I have not done any work on my own yet." else "Last time you were away: $last"
        }
        return "Since I began ($min min of work" + (if (job.isEmpty()) "" else ", job: " + (if (job == "home") "work at home" else job)) + "): " + (if (did.isEmpty()) "nothing yet" else did) + "." +
            (if (finds.isEmpty()) "" else " Special finds: ${finds.joinToString("; ")}.") +
            (if (!yes(id, "away.full")) "" else " I have stopped: ${text(id, "away.why", "bag and chests are full")}.")
    }

    /** "Did you find anything special?": the enchanted things, treasure, buildings and new chests of this time away,
     *  or of the last one when the owner is back. */
    fun finds(id: UUID): String {
        val now = core.conf.getStringList(core.path(id, "away.finds"))
        val last = core.conf.getStringList(core.path(id, "away.lastfinds"))
        if (now.isNotEmpty()) return "Yes! So far: ${now.joinToString("; ")}."
        if (core.conf.getLong(core.path(id, "away.ms"), 0) > 0) return "Nothing special yet this time. I will tell you when I do."
        return if (last.isEmpty()) "No, nothing special last time." else "Yes! Last time you were away: ${last.joinToString("; ")}."
    }

    fun awayReport(p: Player) {
        val id = p.uniqueId
        if (core.conf.getBoolean(core.path(id, "away.auto"))) {              // it ran a mob farm on its own: the job from before counts again
            put(id, "away.job", core.conf.getString(core.path(id, "away.prevjob")))
            put(id, "away.place", core.conf.getString(core.path(id, "away.prevplace")))
            if (core.conf.getBoolean(core.path(id, "away.autowatch"))) put(id, "watch", null)
            for (k in listOf("auto", "autowatch", "prevjob", "prevplace")) put(id, "away.$k", null)
        }
        awayLet(id)
        val did = awayDid(id)
        val saved = num(id, "xp")
        if (saved > 0) { p.giveExp(saved); put(id, "xp", null); core.save(); p.playSound(p.location, Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.2f) }
        val min = core.conf.getLong(core.path(id, "away.ms"), 0) / 60_000
        val full = yes(id, "away.full")
        val finds = core.conf.getStringList(core.path(id, "away.finds"))
        if (did.isNotEmpty()) {
            put(id, "away.lastfinds", if (finds.isEmpty()) null else finds)
            put(id, "away.last", "$did ($min min of work)" + (if (finds.isEmpty()) "" else ". Special finds: ${finds.joinToString("; ")}") + ".")
        }
        val why = core.conf.getString(core.path(id, "away.why"))
        for (k in listOf("ms", "fish", "crops", "sown", "meal", "fed", "meat", "wool", "smelted", "mined", "explored", "xp", "eggs", "chicks", "goldchicks", "mobs", "sorted", "full", "why", "finds")) put(id, "away.$k", null)
        if (did.isEmpty() && !full) return
        core.save()
        val stopped = if (!full) "" else if (why != null) " I stopped because $why." else " My bag and the chests are full and I had no wood for a new chest, so I had to stop."
        put(id, "away.report", (if (did.isEmpty()) "" else "While you were away I $did ($min minutes of work). It is in the chests at home and in my bag." +
            (if (finds.isEmpty()) "" else " The best of it: ${finds.joinToString("; ")}.")) + stopped)
        core.save()
        core.say(p, "Welcome back, ${core.nick(p)}!" + (if (did.isEmpty()) "" else " $min min of work" + (if (saved > 0) ", $saved experience for you" else "") +
            (if (finds.isEmpty()) "" else ", ${finds.size}" + (if (finds.size == 1) " special find" else " special finds")) + ".") +
            (if (full) " I had to stop early." else "") + " Say log for the details.")
    }

    /** The owner's routines also run while they are away, for the orders offline() knows. */
    fun awayRoutines(id: UUID, hm: Location) {
        val rs = core.conf.getStringList(core.path(id, "routines"))
        if (rs.isEmpty()) return
        val t = hm.world.time
        val now = System.currentTimeMillis()
        val last = awayTime.put(id, t) ?: -1L
        for (r in rs) {
            val a = r.split("|", limit = 2)
            if (a.size < 2) continue
            val at = Helper.TIMES[a[0]]
            val due: Boolean
            if (at != null) due = last >= 0 && last != t && (if (last < t) last < at && at <= t else at > last || at <= t)
            else {
                val every = a[0].replace(Regex("\\D"), "").toLong() * 60_000L
                val ranAt = awayRan.putIfAbsent(id.toString() + r, now)
                due = ranAt != null && now - ranAt >= every
                if (due) awayRan[id.toString() + r] = now
            }
            if (!due) continue
            for (order in a[1].split(ORDER_SPLIT)) {
                if (order.isBlank()) continue
                val o = order.trim()
                if (!core.orders.offline(id, o) { said -> core.awayLog(id, "routine \"$o\": $said") }) core.awayLog(id, "routine \"$o\": not something I can do while you are away")
            }
        }
    }
}
