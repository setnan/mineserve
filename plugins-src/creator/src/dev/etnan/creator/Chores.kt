package dev.etnan.creator

import java.util.Locale
import java.util.Random
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.function.Consumer
import java.util.function.Predicate
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Container
import org.bukkit.block.data.Ageable
import org.bukkit.entity.AbstractVillager
import org.bukkit.entity.Animals
import org.bukkit.entity.Cow
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.ItemFrame
import org.bukkit.entity.Player
import org.bukkit.entity.Sheep
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.Recipe
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.inventory.ShapelessRecipe
import org.bukkit.inventory.meta.Damageable
import org.bukkit.scheduler.BukkitTask

/** The work a helper does with you around, and the errands you send it on: mining a vein or a tree, fields and
 *  animals, fishing, crafting, smelting, repairs, tidying the chests, trading, collecting from a place, and looking
 *  for blocks and mobs further away. */
class Chores(@JvmField val core: Helper) {
    companion object {
        const val ORE_RANGE = 1024
        const val ORE_NEW = 400                // how far it looks, and how many chunks of new land it may make on the way

        private val MADE_OF = arrayOf("GOLDEN", "LEATHER", "IRON", "CHAINMAIL", "COPPER", "DIAMOND", "NETHERITE", "STONE", "WOODEN")

        @JvmField val MINE_NB: Map<String, String> = mapOf("jord" to "dirt", "grus" to "gravel", "stein" to "stone", "leire" to "clay",
            "kull" to "coal_ore", "jern" to "iron_ore", "gull" to "gold_ore", "kobber" to "copper_ore", "diamant" to "diamond_ore",
            "diamanter" to "diamond_ore", "snø" to "snow_block", "coal" to "coal_ore", "iron" to "iron_ore", "gold" to "gold_ore",
            "copper" to "copper_ore", "diamond" to "diamond_ore", "diamonds" to "diamond_ore", "redstone" to "redstone_ore", "grass" to "grass_block")

        @JvmField val WOOD_WORDS: Set<String> = setOf("wood", "tree", "trees", "a tree", "log", "logs", "timber", "ved", "tre", "trær", "et tre", "tømmer")

        @JvmField val MOB_FOR: Map<String, EntityType> = mapOf("wool" to EntityType.SHEEP, "mutton" to EntityType.SHEEP, "ull" to EntityType.SHEEP,
            "sau" to EntityType.SHEEP, "sauer" to EntityType.SHEEP, "leather" to EntityType.COW, "beef" to EntityType.COW, "milk" to EntityType.COW,
            "ku" to EntityType.COW, "kyr" to EntityType.COW, "lær" to EntityType.COW, "feather" to EntityType.CHICKEN, "egg" to EntityType.CHICKEN,
            "høne" to EntityType.CHICKEN, "høner" to EntityType.CHICKEN, "fjær" to EntityType.CHICKEN, "pork" to EntityType.PIG, "porkchop" to EntityType.PIG,
            "gris" to EntityType.PIG, "griser" to EntityType.PIG, "hest" to EntityType.HORSE, "hester" to EntityType.HORSE)

        @JvmField val JUNK = arrayOf(Material.LILY_PAD, Material.LILY_PAD, Material.BOWL, Material.LEATHER, Material.LEATHER_BOOTS, Material.ROTTEN_FLESH,
            Material.STICK, Material.STRING, Material.BONE, Material.BONE, Material.INK_SAC, Material.TRIPWIRE_HOOK, Material.BAMBOO)

        private fun things(n: Int): String = if (n == 1) " thing" else " things"

        /** How many of a stack did not fit (what addItem gives back). */
        private fun left(rest: Map<Int, ItemStack>): Int = if (rest.isEmpty()) 0 else rest.values.iterator().next().amount

        /** The wool a sheep gives when it is sheared: one to three of its colour. */
        private fun woolOf(sh: Sheep): ItemStack =
            ItemStack(Helper.mat("${sh.color?.name ?: "WHITE"}_WOOL") ?: Material.WHITE_WOOL, 1 + ThreadLocalRandom.current().nextInt(3))

        private fun woolly(e: Entity): Boolean = e is Sheep && e.isAdult && !e.isSheared

        /** What goes into an empty furnace when nothing is named: ores and raw food. */
        private fun smeltable(it: ItemStack): Boolean {
            val n = it.type.name
            return n.startsWith("RAW_") || n.endsWith("_ORE") || n == "ANCIENT_DEBRIS" || it.type.isEdible
        }

        @JvmStatic
        fun coarse(it: ItemStack): String {
            val m = it.type
            val n = m.name
            if (n.endsWith("_HELMET") || n.endsWith("_CHESTPLATE") || n.endsWith("_LEGGINGS") || n.endsWith("_BOOTS") || m == Material.ELYTRA) return "armour"
            if (n.endsWith("_SWORD") || m == Material.BOW || m == Material.CROSSBOW || m == Material.TRIDENT || m == Material.SHIELD || n == "MACE" || n.endsWith("ARROW")) return "weapons"
            if (m.maxDurability > 0) return "tools"
            if (m == Material.ENCHANTED_BOOK || m == Material.BOOK || m == Material.WRITABLE_BOOK) return "books"
            if (m.isEdible) return "food"
            if (n.contains("INGOT") || n.contains("NUGGET") || n.startsWith("RAW_") || n.endsWith("_ORE") || m == Material.DIAMOND || m == Material.EMERALD || m == Material.COAL || m == Material.CHARCOAL
                || m == Material.REDSTONE || m == Material.LAPIS_LAZULI || m == Material.QUARTZ || m == Material.AMETHYST_SHARD || m == Material.NETHERITE_SCRAP) return "ore and metal"
            if (Helper.lootKind(it) != "other") return "mob loot"
            if (Tag.LOGS.isTagged(m) || Tag.PLANKS.isTagged(m) || Tag.WOODEN_SLABS.isTagged(m) || Tag.WOODEN_STAIRS.isTagged(m) || Tag.WOODEN_FENCES.isTagged(m) || Tag.WOODEN_DOORS.isTagged(m)) return "wood"
            if (Tag.FLOWERS.isTagged(m) || Tag.SAPLINGS.isTagged(m) || Tag.LEAVES.isTagged(m) || n.endsWith("_SEEDS") || m == Material.WHEAT || m == Material.SUGAR_CANE || m == Material.BAMBOO || m == Material.CACTUS) return "plants"
            if (m.isBlock) return "blocks"
            return "other"
        }

        /** The narrow kind of a thing: "golden armour", "iron tools" …; for what is not gear, the same as the broad kind. */
        @JvmStatic
        fun fine(it: ItemStack): String {
            val c = coarse(it)
            val n = it.type.name
            if (c == "armour" || c == "tools" || c == "weapons")
                for (of in MADE_OF) if (n.startsWith(of + "_")) return of.lowercase(Locale.ROOT) + " " + c
            return c
        }

        @JvmStatic
        fun fits(theme: String?, it: ItemStack): Boolean =
            theme == null || (if (theme.startsWith("=")) it.type.name == theme.substring(1) else fine(it) == theme || coarse(it) == theme)

        /** What a chest is for: the thing in an item frame on it, or else what at least six in ten of its stacks are
         *  (first the narrow kind, like golden armour, then the broad one, like armour). Null: a chest for anything. */
        @JvmStatic
        fun theme(inv: Inventory): String? {
            val l = inv.location
            if (l != null) for (e in l.world.getNearbyEntities(l.clone().add(0.5, 0.5, 0.5), 1.6, 1.2, 1.6))
                if (e is ItemFrame && !Helper.empty(e.item)) { val f = fine(e.item); return if (f == coarse(e.item)) "=" + e.item.type.name else f }
            val narrow = HashMap<String, Int>()
            val broad = HashMap<String, Int>()
            var stacks = 0
            for (it in inv.contents) if (it != null && !Helper.empty(it)) { stacks++; narrow.merge(fine(it), 1) { a, b -> a + b }; broad.merge(coarse(it), 1) { a, b -> a + b } }
            if (stacks < 5) return null
            for (kinds in listOf(narrow, broad))
                for ((kind, n) in kinds) if (kind != "other" && n * 10 >= stacks * 6) return kind
            return null
        }

        /** What it takes to mend a thing: one of this. Null = nothing needed. */
        @JvmStatic
        fun mendWith(m: Material): Predicate<Material>? {
            val n = m.name
            val need = if (n.startsWith("IRON_") || n.startsWith("CHAINMAIL_") || n == "SHEARS" || n == "SHIELD" || n == "FLINT_AND_STEEL") Material.IRON_INGOT
                else if (n.startsWith("DIAMOND_") || n.startsWith("NETHERITE_")) Material.DIAMOND
                else if (n.startsWith("GOLDEN_")) Material.GOLD_INGOT
                else if (n.startsWith("COPPER_")) Material.COPPER_INGOT
                else if (n.startsWith("STONE_")) Material.COBBLESTONE
                else if (n.startsWith("LEATHER_")) Material.LEATHER
                else if (n == "BOW" || n == "CROSSBOW" || n == "FISHING_ROD") Material.STRING
                else if (n == "ELYTRA") Material.PHANTOM_MEMBRANE else null
            if (n.startsWith("WOODEN_")) return Predicate { Tag.PLANKS.isTagged(it) }
            return if (need == null) null else Predicate { it == need }
        }

        @JvmStatic
        fun mendName(m: Material): String {
            val n = m.name
            return if (n.startsWith("WOODEN_")) "planks" else if (n.startsWith("IRON_") || n.startsWith("CHAINMAIL_") || n == "SHEARS" || n == "SHIELD" || n == "FLINT_AND_STEEL") "iron ingots"
                else if (n.startsWith("DIAMOND_") || n.startsWith("NETHERITE_")) "diamonds" else if (n.startsWith("GOLDEN_")) "gold ingots" else if (n.startsWith("COPPER_")) "copper ingots"
                else if (n.startsWith("STONE_")) "cobblestone" else if (n.startsWith("LEATHER_")) "leather" else if (n == "ELYTRA") "phantom membranes" else "string"
        }

        @JvmStatic
        fun ingredients(r: Recipe): List<RecipeChoice> {
            val need = ArrayList<RecipeChoice?>()
            if (r is ShapelessRecipe) need.addAll(r.choiceList)
            else if (r is ShapedRecipe)
                for (row in r.shape) for (c in row) need.add(r.choiceMap[c])
            return need.filterNotNull()
        }

        @JvmStatic
        fun describe(need: List<RecipeChoice>): String {
            val n = LinkedHashMap<String, Int>()
            for (c in need) {
                val name = if (c is RecipeChoice.MaterialChoice && c.choices.isNotEmpty()) c.choices[0].name
                    else if (c is RecipeChoice.ExactChoice && c.choices.isNotEmpty()) c.choices[0].type.name else "something"
                n.merge(name.lowercase(Locale.ROOT).replace('_', ' '), 1) { a, b -> a + b }
            }
            return n.map { (k, v) -> "$v $k" }.joinToString(", ")
        }

        /** "sand", "red sand", "grus": the block that is meant, or null. */
        @JvmStatic
        fun mineKind(what: String): Material? {
            var w = what.trim().lowercase(Locale.ROOT).replace(' ', '_')
            if (w.isEmpty()) return null
            w = MINE_NB.getOrDefault(w, w)
            for (t in arrayOf(w, if (w.endsWith("s")) w.substring(0, w.length - 1) else w, w + "_block")) {
                val m = Material.matchMaterial(t)
                if (m != null && m.isBlock && !m.isAir) return m
            }
            return null
        }

        @JvmStatic
        fun mobFor(term: String): EntityType? {
            MOB_FOR[term]?.let { return it }
            val t = try { EntityType.valueOf(term.uppercase(Locale.ROOT)) } catch (e: IllegalArgumentException) { return null }
            return if (t.isAlive && t != EntityType.PLAYER) t else null
        }
    }

    @JvmField var tidyStuck = 0                                       // after tidy(): things left in a chest they do not belong in
    @JvmField val oreSeek = HashSet<UUID>()
    @JvmField val mobSeek = HashSet<UUID>()
    @JvmField val woolTried = HashSet<UUID>()

    fun hand(id: UUID, p: Player?, it: ItemStack) {
        if (p != null) { Helper.give(p, it); return }
        var rest: Map<Int, ItemStack> = core.bag(id).addItem(it)
        core.dirty.add(id)
        for (inv in Helper.stores(core.homeNow(id), Helper.HOME)) {
            if (rest.isEmpty()) return
            rest = inv.addItem(rest.values.iterator().next())
        }
        val hm = core.homeNow(id)
        if (rest.isNotEmpty() && hm != null) hm.world.dropItem(hm, rest.values.iterator().next())
    }

    /** Every kind of thing ends up in the home chest that already has the most of it. Returns how many things were
     *  moved, or -1 when there are not two chests at home. */
    fun tidy(id: UUID): Int {
        val hm = core.homeNow(id) ?: return -1
        return tidy(Helper.stores(hm, Helper.HOME))
    }

    /** Tidies a set of chests. Every kind of thing ends up in the chest that already has the most of it, and what does
     *  not belong in a chest (leather boots among the golden armour) moves to a chest for its kind, or else to a chest
     *  for anything. Returns how many things were moved, or -1 when there are not two chests. */
    fun tidy(invs: List<Inventory>): Int {
        tidyStuck = 0
        if (invs.size < 2) return -1
        val size = invs.size
        val theme = Array(size) { theme(invs[it]) }
        val have = HashMap<Material, IntArray>()
        for (i in 0 until size)
            for (it in invs[i].contents) if (it != null && !Helper.empty(it) && fits(theme[i], it)) have.computeIfAbsent(it.type) { IntArray(size) }[i] += it.amount
        var moved = 0
        for (i in 0 until size) {
            val inv = invs[i]
            for (j in 0 until inv.size) {
                val it = inv.getItem(j)
                if (it == null || Helper.empty(it)) continue
                val n = have[it.type] ?: continue
                var best = 0
                for (k in 1 until n.size) if (n[k] > n[best]) best = k
                if (best == i || n[best] == n[i] || n[best] == 0) continue
                val left = left(invs[best].addItem(it.clone()))
                moved += it.amount - left
                it.amount = left
                inv.setItem(j, if (left > 0) it else null)
            }
        }
        for (i in 0 until size) {                                         // what still sits where it does not belong
            val mine = theme[i] ?: continue
            val inv = invs[i]
            for (j in 0 until inv.size) {
                val it = inv.getItem(j)
                if (it == null || Helper.empty(it) || fits(mine, it)) continue
                val f = fine(it)
                val to = ArrayList<Pair<Int, Int>>()                        // chest, how well it suits
                for (k in 0 until size) {
                    if (k == i || !fits(theme[k], it)) continue
                    val th = theme[k]
                    val score = if (th != null) (if (th == f || th.startsWith("=")) 4 else 3)
                        else if (invs[k].contents.any { c -> c != null && !Helper.empty(c) && fine(c) == f }) 2 else 1
                    to.add(k to score)
                }
                to.sortByDescending { it.second }
                var rest: ItemStack? = it.clone()
                for ((k, _) in to) {
                    val over = invs[k].addItem(rest!!)
                    if (over.isEmpty()) { rest = null; break }
                    rest = over.values.iterator().next()
                }
                moved += it.amount - (rest?.amount ?: 0)
                inv.setItem(j, rest)
                if (rest != null) tidyStuck++
            }
        }
        return moved
    }

    fun repair(p: Player, h: Helper.H) {
        val pay = listOf(core.bag(p.uniqueId), p.inventory)
        val inv = p.inventory
        val worn = inv.armorContents
        val main = inv.itemInMainHand
        val off = inv.itemInOffHand
        var fixed = 0
        val missing = LinkedHashSet<String>()
        for (it in worn.toList() + main + off) {
            if (it == null || Helper.empty(it)) continue
            val d = it.itemMeta as? Damageable ?: continue
            if (!d.hasDamage()) continue
            val need = mendWith(it.type)
            if (need != null) {
                if (Helper.count(pay, need) < 1) { missing.add(mendName(it.type)); continue }
                Helper.take(pay, need, 1)
            }
            d.damage = 0
            it.itemMeta = d
            fixed++
        }
        inv.setArmorContents(worn)
        inv.setItemInMainHand(main)
        inv.setItemInOffHand(off)
        if (fixed > 0) {
            core.dirty.add(p.uniqueId)
            core.swing(p, h)
            p.playSound(p.location, Sound.BLOCK_ANVIL_USE, 0.5f, 1.3f)
        }
        core.say(p, (if (fixed == 0 && missing.isEmpty()) "Nothing you hold or wear needs mending." else if (fixed == 0) "I could not mend anything." else "I mended $fixed${things(fixed)}.") +
            if (missing.isEmpty()) "" else " For the rest I need ${missing.joinToString(" and ")}.")
    }

    /** An errand: everything in the chests at a remembered place comes back in the bag (as much as fits). */
    fun collect(p: Player, h: Helper.H, where: String) {
        val l = core.placeNamed(p.uniqueId, where)
        if (l == null) { core.say(p, "I don't know a place called $where."); return }
        val from = Helper.stores(l)
        if (from.isEmpty()) { core.say(p, "There are no chests within eight blocks of $where."); return }
        val bag = core.bag(p.uniqueId)
        var moved = 0
        var more = false
        for (inv in from)
            for (j in 0 until inv.size) {
                val it = inv.getItem(j)
                if (it == null || Helper.empty(it)) continue
                val left = left(bag.addItem(it.clone()))
                moved += it.amount - left
                more = more || left > 0
                it.amount = left
                inv.setItem(j, if (left > 0) it else null)
            }
        core.dirty.add(p.uniqueId)
        core.zip(p, h)
        core.say(p, if (moved == 0) (if (more) "My bag is full, I could not bring anything." else "The chests at $where are empty.")
            else "I went to $where and brought back $moved${things(moved)}." + if (more) " There is more, but my bag is full." else "")
    }

    /** Buys from a villager within 16 blocks, as many times as asked and affordable. False when nobody sells it. */
    fun trade(p: Player, h: Helper.H, what: String, quiet: Boolean): Boolean =
        trade(p.uniqueId, p, p.location, what, quiet) { core.say(p, it) }

    /** {@code p} is null when the owner is logged out: then the villagers at home, paid from the bag and the chests there. */
    fun trade(id: UUID, p: Player?, at: Location, said: String, quiet: Boolean, tell: Consumer<String>): Boolean {
        var what = said
        var times = 1
        val num = Helper.NUMBER.matcher(what)
        if (num.find()) { times = Math.max(1, Math.min(64, num.group(1).toInt())); what = what.substring(0, num.start()) + what.substring(num.end()) }
        var term = Helper.slug(what).uppercase(Locale.ROOT)
        if (term.isEmpty()) { if (!quiet) tell.accept("Trade for what? Say trade and an item, like trade bread 3."); return false }
        if (term.endsWith("S") && term.length > 3) term = term.substring(0, term.length - 1)
        val pay = ArrayList<Inventory>(listOf(core.bag(id)))
        if (p != null) pay.add(p.inventory) else pay.addAll(Helper.stores(core.homeNow(id), Helper.HOME))
        var price: String? = null
        val reach = if (p != null) 16.0 else Helper.HOME.toDouble()
        for (e in at.world.getNearbyEntities(at, reach, 8.0, reach)) {
            if (e !is AbstractVillager) continue
            for (r in e.recipes) {
                val out = r.result
                val spell = Helper.magic(out)                                    // "trade mending" finds the book with mending
                if (!out.type.name.contains(term) && (spell == null || !spell.uppercase(Locale.ROOT).replace(' ', '_').contains(term))) continue
                val cost = r.ingredients.filter { !Helper.empty(it) }
                var can = Math.min(times, r.maxUses - r.uses)
                for (c in cost) can = Math.min(can, Helper.count(pay, Predicate { it == c.type }) / c.amount)
                val parts = cost.joinToString(" and ") { "${it.amount} ${Helper.word(it.type)}" }
                if (price == null) price = parts
                if (can <= 0) continue
                for (c in cost) Helper.take(pay, Predicate { it == c.type }, c.amount * can)
                for (i in 0 until can) hand(id, p, out.clone())
                r.uses = r.uses + can
                core.xp(id, can * (3 + ThreadLocalRandom.current().nextInt(4)))
                core.dirty.add(id)
                if (p != null) core.helpers[id]?.let { core.swing(p, it) }
                e.world.playSound(e.location, Sound.ENTITY_VILLAGER_YES, 0.8f, 1f)
                tell.accept("Deal! ${out.amount * can} ${Helper.word(out.type)} for $parts" + if (can > 1) ", $can times." else ".")
                return true
            }
        }
        if (price == null) { if (!quiet) tell.accept("No villager close by sells ${term.lowercase(Locale.ROOT).replace('_', ' ')}."); return false }
        tell.accept("I can't pay for that, or the villager is sold out. It costs $price.")
        return true
    }

    /** "torch 16", "iron pickaxe": made from the bag, the chests here and at home and the owner's own inventory,
     *  one crafting step (it does not make the planks for the sticks). False when the word is not an item. */
    fun craft(p: Player, h: Helper.H, what: String, quiet: Boolean): Boolean =
        craft(p.uniqueId, p, h.w.location, what, quiet) { core.say(p, it) }

    /** Where the things for crafting come from: the bag, the owner's inventory, the chests here and those at home. */
    private fun sources(id: UUID, p: Player?, here: Location?): MutableList<Inventory> {
        val from = ArrayList<Inventory>(listOf(core.bag(id)))
        if (p != null) from.add(p.inventory)
        if (here != null) from.addAll(Helper.stores(here))
        from.addAll(Helper.stores(core.homeNow(id), Helper.HOME))
        return from
    }

    /** The bed there is wool for (three of one colour). When there is too little, the sheep within 48 blocks are sheared. */
    fun bedFor(id: UUID, p: Player?, here: Location?): Material? {
        val from = sources(id, p, here)
        val c = here ?: p?.location ?: core.homeNow(id)
        val flock = ArrayList<Sheep>()
        if (c != null) for (e in c.world.getNearbyEntities(c, 48.0, 24.0, 48.0)) if (e is Sheep && woolly(e)) flock.add(e)
        var round = 0
        while (true) {
            for (w in Material.values()) {
                if (!Tag.WOOL.isTagged(w) || Helper.count(from, Predicate { it == w }) < 3) continue
                Helper.mat(w.name.replace("_WOOL", "_BED"))?.let { return it }
            }
            if (round >= flock.size) return null
            val sh = flock[round]
            sh.isSheared = true
            core.bag(id).addItem(woolOf(sh))
            core.dirty.add(id)
            sh.world.playSound(sh.location, Sound.ENTITY_SHEEP_SHEAR, 1f, 1f)
            round++
        }
    }

    /** {@code p} is null when the owner is logged out: then from the bag and the chests at home, and into them. */
    fun craft(id: UUID, p: Player?, here: Location?, said: String, quiet: Boolean, tell: Consumer<String>): Boolean {
        var what = said
        var amount = 1
        val num = Helper.NUMBER.matcher(what)
        if (num.find()) { amount = Math.max(1, Math.min(2304, num.group(1).toInt())); what = what.substring(0, num.start()) + what.substring(num.end()) }
        var term = Helper.ARTICLE.matcher(what.trim().lowercase(Locale.ROOT)).replaceFirst("").trim().uppercase(Locale.ROOT).replace(Regex("[\\s-]+"), "_")
        if (term == "BED" || term == "SENG") {                               // any colour: the wool there is, or what the sheep close by give
            val bed = bedFor(id, p, here)
            if (bed == null && p != null && woolTried.add(id)) {             // no wool, no sheep close by: she goes and finds some
                woolTrip(p) { try { craft(id, p, here, "bed", quiet, tell) } finally { woolTried.remove(id) } }
                return true
            }
            if (bed == null) { if (!quiet) tell.accept("A bed takes three wool of one colour and three planks, and I could not get three wool of one colour."); return false }
            term = bed.name
        }
        var m = if (term.isEmpty()) null else Material.matchMaterial(term)
        if (m == null && term.endsWith("S")) m = Material.matchMaterial(term.substring(0, term.length - 1))
        if (m == null && term.endsWith("ES")) m = Material.matchMaterial(term.substring(0, term.length - 2))
        if (m == null || !m.isItem) { if (!quiet) tell.accept("I don't know what ${what.trim()} is."); return false }
        val word = m.name.lowercase(Locale.ROOT).replace('_', ' ')
        val from = sources(id, p, here)
        var needs: String? = null
        for (r in Bukkit.getRecipesFor(ItemStack(m))) {
            val need = ingredients(r)
            if (need.isEmpty()) continue
            if (needs == null) needs = describe(need)
            val per = r.result.amount
            val times = (amount + per - 1) / per
            val have = Array(from.size) { from[it].storageContents }
            var left = Array(from.size) { i -> IntArray(have[i].size) { j -> have[i][j].let { if (it == null || Helper.empty(it)) 0 else it.amount } } }
            var made = 0
            rounds@ while (made < times) {
                val trial = Array(left.size) { left[it].clone() }
                for (c in need) {
                    var got = false
                    find@ for (i in have.indices) for (j in have[i].indices)
                        if (trial[i][j] > 0 && c.test(have[i][j]!!)) { trial[i][j]--; got = true; break@find }
                    if (!got) break@rounds
                }
                left = trial
                made++
            }
            if (made == 0) continue
            for (i in have.indices) for (j in have[i].indices) {
                val it = have[i][j]
                if (it == null || Helper.empty(it) || left[i][j] == it.amount) continue
                it.amount = left[i][j]
                from[i].setItem(j, if (left[i][j] > 0) it else null)
            }
            val out = r.result
            val total = made * per
            var n = total
            while (n > 0) { val g = out.clone(); g.amount = Math.min(n, out.maxStackSize); hand(id, p, g); n -= out.maxStackSize }
            core.dirty.add(id)
            if (p != null) { core.helpers[id]?.let { core.swing(p, it) }; p.playSound(p.location, Sound.BLOCK_SMITHING_TABLE_USE, 0.6f, 1.2f) }
            tell.accept("I made $total $word." + if (made < times) " That is all I had enough for." else "")
            return true
        }
        tell.accept(if (needs == null) "I don't know how to make $word." else "I don't have what it takes to make $word. One needs $needs.")
        return true
    }

    /** Takes what is done out of the furnaces (here, or else at home), and loads the empty ones from the bag: ores
     *  and raw food, or only the item named. Fuel from the bag too, but only real fuel, never planks or tools. */
    fun smelt(p: Player, h: Helper.H, only: String) {
        val id = p.uniqueId
        var fs = Helper.furnaces(h.w.location)
        if (fs.isEmpty()) fs = Helper.furnaces(core.home(id), Helper.HOME)
        if (fs.isEmpty()) { core.say(p, "There is no furnace here or at home."); return }
        val term = Helper.slug(only).uppercase(Locale.ROOT)
        val bag = core.bag(id)
        var took = 0
        var put = 0
        var noFuel = false
        for (f in fs) {
            val done = f.result
            if (done != null && !Helper.empty(done)) {
                val before = done.amount
                val left = left(bag.addItem(done.clone()))
                done.amount = left
                f.result = if (left > 0) done else null
                took += before - left
            }
            if (Helper.empty(f.smelting))
                for (i in 0 until bag.size) {
                    val it = bag.getItem(i)
                    if (it == null || Helper.empty(it) || !f.canSmelt(it)) continue
                    if (if (term.isEmpty()) !smeltable(it) else !it.type.name.contains(term)) continue
                    f.smelting = it.clone()
                    bag.setItem(i, null)
                    put += it.amount
                    break
                }
            val fw = f.location?.world
            if (Helper.empty(f.smelting) && Helper.empty(f.result) && core.storage != null && fw != null) {   // raw ore from your own store in the magic barrel
                val ore = core.storage!!.takeMine(id, fw, Predicate { Helper.RAW_ORES.contains(it) && (term.isEmpty() || it.name.contains(term)) }, 64)
                if (ore != null) { f.smelting = ore; put += ore.amount }
            }
            if (!Helper.empty(f.smelting) && Helper.empty(f.fuel)) {
                noFuel = true
                for (i in 0 until bag.size) {
                    val it = bag.getItem(i)
                    if (it == null || Helper.empty(it) || !Helper.FUELS.contains(it.type)) continue
                    f.fuel = it.clone()
                    bag.setItem(i, null)
                    noFuel = false
                    break
                }
                if (noFuel && core.storage != null && fw != null) {         // from your own store in the magic barrel
                    val one = core.storage!!.takeMine(id, fw, Predicate { Helper.FUELS.contains(it) && it != Material.LAVA_BUCKET }, 8)
                    if (one != null) { f.fuel = one; noFuel = false }
                }
            }
        }
        core.dirty.add(id)
        core.zip(p, h)
        core.say(p, (if (took + put == 0) "Nothing was done yet, and I have nothing to put in." else "I took out $took and put in $put.") +
            if (noFuel) " A furnace has no fuel: give me coal, charcoal, blaze rods or a lava bucket, or put some in your magic barrel." else "")
    }

    /** While farming: one sheep sheared, one cow milked (with a bucket from the bag) or one animal fed (with food
     *  from the bag) every other second. No feeding when there are already twelve of that animal around. */
    fun animals(p: Player, h: Helper.H) {
        val bag = core.bag(p.uniqueId)
        val range = Helper.FARM_RANGE.toDouble()
        val around = h.anchor!!.let { it.world.getNearbyEntities(it, range, 4.0, range) }
        for (e in around) {
            if (e !is Animals || !e.isAdult || core.ownerOf(e) != null) continue
            if (e is Sheep && e.readyToBeSheared()) { e.shear(); core.swing(p, h); return }
            if (e is Cow && bag.contains(Material.BUCKET) && System.currentTimeMillis() - h.said.getOrDefault("milk", 0L) > 60_000) {
                h.said["milk"] = System.currentTimeMillis()
                bag.removeItem(ItemStack(Material.BUCKET))
                core.keep(p, h, listOf(ItemStack(Material.MILK_BUCKET)))
                e.world.playSound(e.location, Sound.ENTITY_COW_MILK, 0.8f, 1f)
                core.swing(p, h)
                return
            }
            if (!e.canBreed() || e.isLoveMode || around.count { it.type == e.type } >= 12) continue
            for (i in 0 until bag.size) {
                val it = bag.getItem(i)
                if (it == null || Helper.empty(it) || !e.isBreedItem(it)) continue
                it.amount -= 1
                bag.setItem(i, if (it.amount > 0) it else null)
                core.dirty.add(p.uniqueId)
                e.loveModeTicks = 600
                e.breedCause = p.uniqueId
                e.world.spawnParticle(Particle.HEART, e.location.add(0.0, e.height, 0.0), 5, 0.3, 0.3, 0.3)
                core.swing(p, h)
                return
            }
        }
    }

    /** The nearest block around the owner that is the right kind, or null. Height counts double. */
    private fun nearest(p: Player, wide: Int, down: Int, up: Int, right: (Block) -> Boolean): Block? {
        var t: Block? = null
        var bd = Double.MAX_VALUE
        val c = p.location.block
        for (x in -wide..wide) for (y in -down..up) for (z in -wide..wide) {
            val b = c.getRelative(x, y, z)
            val d = (x * x + y * y * 4 + z * z).toDouble()
            if (d < bd && right(b)) { bd = d; t = b }
        }
        return t
    }

    /** Mine what its owner looks at, or, with a word ("mine sand"), the nearest of that kind and nothing else. */
    @JvmOverloads
    fun startMine(p: Player, h: Helper.H, what: String = "") {
        var t = p.getTargetBlockExact(6)
        val wood = WOOD_WORDS.contains(what.trim().lowercase(Locale.ROOT))
        val want = if (wood) null else mineKind(what)
        if (wood && (t == null || !Tag.LOGS.isTagged(t.type))) {             // any tree: the nearest log within 24 blocks
            t = nearest(p, 24, 8, 16) { Tag.LOGS.isTagged(it.type) }
            if (t == null) { core.say(p, "I see no trees within 24 blocks."); return }
        }
        if (!what.isBlank() && !wood && want == null) { core.say(p, "I do not know what ${what.trim()} is. Look at a block and say mine, or say mine sand, mine gravel, mine clay…"); return }
        if (want != null && (t == null || Helper.vein(t.type) != Helper.vein(want))) {       // not looking at it: the nearest one
            val vein = Helper.vein(want)
            t = nearest(p, 16, 8, 8) { Helper.vein(it.type) == vein }
            if (t == null) {                                                 // none close by: as far as it takes
                val same = Material.values().filterTo(HashSet()) { !it.isLegacy && it.isBlock && Helper.vein(it) == vein }
                seekBlock(p, same, Helper.word(want)) { b -> if (core.helpers[p.uniqueId] === h) mineFrom(p, h, b) }
                return
            }
        }
        mineFrom(p, h, t)
    }

    /** The chunks within reach of a spot, nearest first. */
    private fun chunksAround(px: Int, pz: Int, wanted: (Int, Int) -> Boolean): List<IntArray> {
        val chunks = ArrayList<IntArray>()
        for (cx in (px - ORE_RANGE shr 4)..(px + ORE_RANGE shr 4)) for (cz in (pz - ORE_RANGE shr 4)..(pz + ORE_RANGE shr 4)) if (wanted(cx, cz)) chunks.add(intArrayOf(cx, cz))
        chunks.sortBy { Math.hypot((it[0] * 16 + 8 - px).toDouble(), (it[1] * 16 + 8 - pz).toDouble()) }
        return chunks
    }

    /** No ore close by: the land around is searched, nearest first and a little at a time; new land is made when needed. */
    fun seekBlock(p: Player, kinds: Set<Material>, name: String, then: Consumer<Block>) {
        val id = p.uniqueId
        if (!oreSeek.add(id)) { core.say(p, "I am still looking."); return }
        core.say(p, "I see no $name close by. I look further away. One moment.")
        var made = 0
        val w = p.world
        val from = p.location
        val px = from.blockX
        val pz = from.blockZ
        val chunks = chunksAround(px, pz) { _, _ -> true }
        var at = 0
        var best: Block? = null
        var bd = Double.MAX_VALUE
        Bukkit.getScheduler().runTaskTimer(core.plugin, Consumer<BukkitTask> { task ->
            try {
                var n = 0
                while (n < 4 && at < chunks.size) {
                    val c = chunks[at++]
                    val near = Math.hypot((c[0] * 16 + 8 - px).toDouble(), (c[1] * 16 + 8 - pz).toDouble()) - 12
                    if (near > ORE_RANGE || near * near > bd) { at = chunks.size; break }      // nothing nearer can come now
                    if (!w.isChunkGenerated(c[0], c[1])) { if (made++ >= ORE_NEW) { n++; continue }; n = 4 }       // new land: one chunk a tick
                    val snap = w.getChunkAt(c[0], c[1]).chunkSnapshot
                    for (bx in 0 until 16) for (bz in 0 until 16) {
                        val top = snap.getHighestBlockYAt(bx, bz)
                        for (y in w.minHeight..top) {
                            if (!kinds.contains(snap.getBlockType(bx, y, bz))) continue
                            val dx = (c[0] * 16 + bx - px).toDouble()
                            val dy = y - from.y
                            val dz = (c[1] * 16 + bz - pz).toDouble()
                            val d = dx * dx + dy * dy + dz * dz
                            if (d < bd && dx * dx + dz * dz <= ORE_RANGE * ORE_RANGE) { bd = d; best = w.getBlockAt(c[0] * 16 + bx, y, c[1] * 16 + bz) }
                        }
                    }
                    n++
                }
                if (at < chunks.size) return@Consumer
                task.cancel()
                oreSeek.remove(id)
                if (!p.isOnline) return@Consumer
                val hit = best
                if (hit == null) { core.say(p, "I find no $name within $ORE_RANGE blocks. It may not exist in this world."); return@Consumer }
                core.say(p, "The nearest $name is ${Math.sqrt(bd).toInt()} blocks away, at ${hit.x} ${hit.y} ${hit.z}.")
                then.accept(hit)
            } catch (e: RuntimeException) {
                core.plugin.logger.warning("Ore search stopped: $e")
                task.cancel()
                oreSeek.remove(id)
            }
        }, 1L, 1L)
    }

    /** The nearest living thing of a kind: those already around first, then the land outwards, a few chunks at a time
     *  (their animals have to be read in before they can be seen). {@code then} gets null when there is none. */
    fun seekMob(p: Player, type: EntityType, ok: Predicate<Entity>, then: Consumer<Entity?>) {
        val id = p.uniqueId
        val w = p.world
        val from = p.location
        fun nearer(e: Entity, than: Entity?): Boolean =
            e.type == type && e.isValid && ok.test(e) && (than == null || e.location.distanceSquared(from) < than.location.distanceSquared(from))
        var near: Entity? = null
        for (e in w.entities) if (nearer(e, near)) near = e
        if (near != null) { then.accept(near); return }
        if (!mobSeek.add(id)) { core.say(p, "I am still looking."); return }
        val name = type.name.lowercase(Locale.ROOT).replace('_', ' ')
        core.say(p, "I see no $name around here. I look further away. This can take a few minutes.")
        val chunks = chunksAround(from.blockX, from.blockZ) { cx, cz -> !w.isChunkLoaded(cx, cz) }
        var at = 0                                                         // next chunk
        var waited = 0                                                     // ticks waited
        var fresh = 0                                                      // new land made
        val batch = ArrayList<IntArray>()
        Bukkit.getScheduler().runTaskTimer(core.plugin, Consumer<BukkitTask> { task ->
            try {
                if (batch.isEmpty()) {
                    while (batch.size < 9 && at < chunks.size) {
                        val c = chunks[at++]
                        if (!w.isChunkGenerated(c[0], c[1]) && fresh++ >= ORE_NEW) continue
                        w.addPluginChunkTicket(c[0], c[1], core.plugin)
                        batch.add(c)
                    }
                    waited = 0
                    if (batch.isEmpty()) { task.cancel(); mobSeek.remove(id); if (p.isOnline) then.accept(null) }
                    return@Consumer
                }
                val ready = batch.all { w.isChunkLoaded(it[0], it[1]) && w.getChunkAt(it[0], it[1]).isEntitiesLoaded }
                if (!ready && waited++ < 30) return@Consumer
                var hit: Entity? = null
                for (c in batch) for (e in w.getChunkAt(c[0], c[1]).entities) if (nearer(e, hit)) hit = e
                val found = hit
                for (c in batch) {
                    if (found != null && found.location.blockX shr 4 == c[0] && found.location.blockZ shr 4 == c[1]) {       // it stays loaded for a minute, for what comes next
                        Bukkit.getScheduler().runTaskLater(core.plugin, Runnable { w.removePluginChunkTicket(c[0], c[1], core.plugin) }, 1200L)
                    } else w.removePluginChunkTicket(c[0], c[1], core.plugin)
                }
                batch.clear()
                if (found == null) return@Consumer
                task.cancel()
                mobSeek.remove(id)
                if (p.isOnline) then.accept(found)
            } catch (e: RuntimeException) {
                core.plugin.logger.warning("Search for $name stopped: $e")
                for (c in batch) w.removePluginChunkTicket(c[0], c[1], core.plugin)
                task.cancel()
                mobSeek.remove(id)
            }
        }, 2L, 2L)
    }

    /** No wool: she finds the nearest sheep, goes there, shears the flock and comes back. */
    fun woolTrip(p: Player, then: Runnable) {
        val id = p.uniqueId
        seekMob(p, EntityType.SHEEP, Predicate { woolly(it) }) { e ->
            if (e == null) { core.say(p, "I found no sheep with wool on within $ORE_RANGE blocks."); then.run(); return@seekMob }
            val h = core.helpers[id]
            val at = e.location
            val goes = h != null && !h.merged && h.w != null && !h.w.isDead && at.distanceSquared(p.location) > 24 * 24
            if (goes) h!!.w.teleport(at)
            var n = 0
            for (o in at.world.getNearbyEntities(at, 24.0, 12.0, 24.0)) if (o is Sheep && woolly(o) && n < 8) {
                o.isSheared = true
                core.bag(id).addItem(woolOf(o))
                o.world.playSound(o.location, Sound.ENTITY_SHEEP_SHEAR, 1f, 1f)
                n++
            }
            core.dirty.add(id)
            core.say(p, "I found sheep ${at.distance(p.location).toInt()} blocks away, at ${at.blockX} ${at.blockY} ${at.blockZ}, and sheared $n. The wool is in my bag.")
            Bukkit.getScheduler().runTaskLater(core.plugin, Runnable {
                val back = core.helpers[id]
                if (goes && p.isOnline && back != null && back.w != null && !back.w.isDead) back.w.teleport(p.location)
                then.run()
            }, if (goes) 60L else 1L)
        }
    }

    fun mineFrom(p: Player, h: Helper.H, t: Block?) {
        if (t == null || t.type.isAir) { p.sendMessage("Look at the block your helper should mine (within 6 blocks), or name it: mine sand."); return }
        if (t.type.hardness < 0 || t.state is Container) { core.say(p, "I can't mine that."); return }
        val kind = Helper.vein(t.type)
        core.release(h)
        val seen = hashSetOf(t)
        val open = java.util.ArrayDeque(listOf(t))
        while (open.isNotEmpty() && h.queue.size < Helper.VEIN_MAX) {         // the connected blocks of the same kind, nearest first
            val b = open.poll()
            h.queue.add(b)
            for (x in -1..1) for (y in -1..1) for (z in -1..1) {
                val n = b.getRelative(x, y, z)
                if (seen.add(n) && Helper.vein(n.type) == kind && n.location.distanceSquared(t.location) < 24 * 24) open.add(n)
            }
        }
        if (!Tag.LOGS.isTagged(t.type))                                      // tidy work: layer by layer from the top, row by row, back and forth
            h.queue = java.util.ArrayDeque(h.queue.sortedWith(compareBy<Block>({ -it.y }, { it.x }, { if (it.x and 1 == 0) it.z else -it.z })))
        h.job = Helper.Job.MINE
        h.done = 0
        h.stuck = 0
        core.say(p, "On it: ${h.queue.size} ${if (h.queue.size == 1) "block" else "blocks"} of ${Helper.word(t.type)}, and nothing else.")
    }

    fun startFarm(p: Player, h: Helper.H) {
        core.release(h)
        h.job = Helper.Job.FARM
        h.anchor = h.w.location
        h.done = 0
        h.stuck = 0
        core.say(p, "I will harvest and replant around here. Say stop when you want me back.")
    }

    fun startFish(p: Player, h: Helper.H) {
        val c = h.w.location.block
        var water: Block? = null
        var best = Double.MAX_VALUE
        for (x in -8..8) for (y in -4..1) for (z in -8..8) {
            val b = c.getRelative(x, y, z)
            val d = (x * x + y * y + z * z).toDouble()
            if (d < best && b.type == Material.WATER && b.getRelative(BlockFace.UP).type.isAir) { best = d; water = b }
        }
        if (water == null) { core.say(p, "I need water close by to fish."); return }
        core.release(h)
        h.job = Helper.Job.FISH
        h.anchor = water.location.add(0.5, 0.9, 0.5)
        h.done = 0
        h.stuck = 0
        h.cast = 0
        core.say(p, "Gone fishing! Say stop when you want me back.")
    }

    /** One catch, with the odds of a rod with luck of the sea III: 11.3 % treasure (an enchanted book, bow or rod,
     *  a name tag, a saddle or a nautilus shell), 4.2 % junk, the rest fish. Rolled here: the game's own fishing
     *  tables want the rod that was cast, and there is no way to hand them one. */
    fun fishLoot(at: Location): Collection<ItemStack> {
        val r = ThreadLocalRandom.current()
        val roll = r.nextInt(1000)
        if (roll < 113) {
            val rnd = Random()
            return try {
                when (r.nextInt(6)) {
                    0 -> listOf(ItemStack(Material.BOOK).enchantWithLevels(30, true, rnd))
                    1 -> listOf(ItemStack(Material.BOW).enchantWithLevels(22 + r.nextInt(9), true, rnd))
                    2 -> listOf(ItemStack(Material.FISHING_ROD).enchantWithLevels(22 + r.nextInt(9), true, rnd))
                    3 -> listOf(ItemStack(Material.NAME_TAG))
                    4 -> listOf(ItemStack(Material.SADDLE))
                    else -> listOf(ItemStack(Material.NAUTILUS_SHELL))
                }
            } catch (ex: RuntimeException) {
                listOf(ItemStack(Material.NAME_TAG))
            }
        }
        if (roll < 155) return listOf(ItemStack(JUNK[r.nextInt(JUNK.size)]))
        val f = r.nextInt(100)
        return listOf(ItemStack(if (f < 60) Material.COD else if (f < 85) Material.SALMON else if (f < 98) Material.PUFFERFISH else Material.TROPICAL_FISH))
    }

    fun fish(p: Player, h: Helper.H) {
        val w = h.w
        val water = h.anchor!!
        if (water.block.type != Material.WATER) { core.release(h); core.say(p, "The water is gone, so I stopped fishing."); return }
        val dx = water.x - w.x
        val dz = water.z - w.z
        if (dx * dx + dz * dz > 3.5 * 3.5 && h.stuck < 8) {                // walk to the shore; after four seconds it casts from where it is
            core.go(h, water, 1.2)
            h.stuck++
            h.cast = 0
            return
        }
        if (h.cast == 0) {
            w.pathfinder.stopPathfinding()
            h.cast = 10 + ThreadLocalRandom.current().nextInt(21)          // a bite after 5 to 15 seconds
            core.swing(p, h)
            p.playSound(w.location, Sound.ENTITY_FISHING_BOBBER_THROW, 0.5f, 1f)
            return
        }
        if (core.tick % 20 == 0) p.spawnParticle(Particle.FISHING, water, 3, 0.15, 0.0, 0.15, 0.01)
        h.cast--
        if (h.cast > 0) return
        h.stuck = 0
        core.swing(p, h)
        p.spawnParticle(Particle.SPLASH, water, 15, 0.2, 0.05, 0.2, 0.05)
        p.playSound(water, Sound.ENTITY_FISHING_BOBBER_SPLASH, 0.4f, 1f)
        val loot = fishLoot(water)
        for (i in loot) {
            Helper.bar(p, "${core.name(p.uniqueId)} caught ${i.type.name.lowercase(Locale.ROOT).replace('_', ' ')}")
            val magic = Helper.magic(i)
            if (magic != null) { core.say(p, "Look what I caught: ${Helper.word(i.type)} with $magic!"); core.awayLog(p.uniqueId, "FOUND ${Helper.word(i.type).uppercase(Locale.ROOT)}: $magic") }
        }
        core.keep(p, h, loot)
        core.xp(p.uniqueId, 1 + ThreadLocalRandom.current().nextInt(6))
        h.done++
        if (core.bag(p.uniqueId).firstEmpty() == -1 && !core.unload(p, h, true)) {
            val n = h.done
            core.release(h)
            core.say(p, "My bag is full, so I stopped fishing. I caught $n${things(n)}.")
        }
    }

    fun harvest(b: Block): Collection<ItemStack> {
        val t = b.type
        val a = b.blockData
        if (a is Ageable && Helper.SEEDS.containsKey(t)) {
            val d = ArrayList(b.getDrops(Helper.ench(Material.NETHERITE_HOE)))     // fortune III
            for (i in d) if (i.type == Helper.SEEDS[t]) { i.amount -= 1; break }   // one goes back in the ground
            d.removeIf { Helper.empty(it) }
            Helper.crack(b)
            a.age = 0
            b.blockData = a
            return d
        }
        if (t == Material.SUGAR_CANE) {
            val canes = ArrayList<Block>()
            var c = b
            while (c.type == Material.SUGAR_CANE) { canes.add(c); c = c.getRelative(BlockFace.UP) }
            Helper.crack(b)
            for (cane in canes.asReversed()) cane.type = Material.AIR
            return listOf(ItemStack(Material.SUGAR_CANE, canes.size))
        }
        val d = Helper.drops(b)
        Helper.crack(b)
        b.type = Material.AIR
        return d
    }

    fun work(p: Player, h: Helper.H) {
        val w = h.w
        if (h.job == Helper.Job.FISH) { fish(p, h); return }
        if (h.job == Helper.Job.FARM && h.queue.isEmpty() && core.tick % 40 == 0) {
            val found = ArrayList<Block>()
            val c = h.anchor!!.block
            for (x in -Helper.FARM_RANGE..Helper.FARM_RANGE) for (y in -2..3) for (z in -Helper.FARM_RANGE..Helper.FARM_RANGE) {
                val b = c.getRelative(x, y, z)
                if (Helper.ripe(b)) found.add(b)
            }
            val at = w.location
            found.sortBy { it.location.distanceSquared(at) }
            h.queue.addAll(found)
            animals(p, h)
        }
        for (n in 0 until 2) {                                             // up to four blocks a second
            var b = h.queue.peek()
            while (b != null && (if (h.job == Helper.Job.FARM) !Helper.ripe(b) else b.type.isAir)) { h.queue.poll(); b = h.queue.peek() }
            if (b == null) break
            val l = b.location.add(0.5, 0.0, 0.5)
            val dx = l.x - w.x
            val dz = l.z - w.z
            val reach = dx * dx + dz * dz <= 3.5 * 3.5 && Math.abs(l.y - w.y) <= 12
            if (!reach && h.stuck < 8) {                                    // walk there; after four seconds it reaches anyway
                core.go(h, l, 1.3)
                h.stuck++
                return
            }
            val gone = !reach && h.job == Helper.Job.MINE && !h.merged && (dx * dx + dz * dz > 12 * 12 || Math.abs(l.y - w.y) > 12)   // far away or deep down: she goes there
            h.queue.poll()
            h.stuck = 0
            if (h.job == Helper.Job.MINE) Helper.toolFor(b.type)?.let { core.wield(h, it) }
            core.swing(p, h)
            core.keep(p, h, if (h.job == Helper.Job.FARM) harvest(b) else Helper.mineBlock(b))
            h.done++
            if (gone) { w.teleport(l); h.anchor = l }                       // into the hole she just made, and on from there
        }
        if (!h.queue.isEmpty()) return
        if (h.job == Helper.Job.MINE) {
            val n = h.done
            core.release(h)
            val away = !h.merged && (w.world !== p.world || w.location.distanceSquared(p.location) > 20 * 20)
            if (away) w.teleport(p.location)                                // back from the mine
            core.say(p, "Done! $n${if (n == 1) " block" else " blocks"}." + if (away) " I am back." else "")
        } else if (!h.merged) h.anchor!!.let { core.walk(h, it, Helper.dist2(w, it), 5.0, 1.0) }
    }
}
