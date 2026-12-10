package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack

/**
 * The wand's spell menu (sneak + right-click with the wand in hand, or /wa menu). It starts with your stars (up to 9
 * spells or choices, top row) and the five kinds: Build, Mobs, Land, Nature and You. A kind opens with a row per part
 * of it (Structures, Home and light, Farming …), the part's name first and then its spells, always in the same order,
 * and the kinds as tabs at the bottom. "All spells A–Z" lists everything in order of the alphabet. Click a spell and
 * the wand is set to it; right-click for its options; shift-click to star it. The spell the wand is on glows.
 *
 * spells: the wand's spells in order with what they do; current: the spell of the wand in hand; choose: sets it;
 * uses: how often the player has cast each spell.
 */
class SpellMenu(
    private val spells: () -> Map<String, String>,
    private val current: (Player) -> String?,
    private val choose: (Player, String) -> Unit,
    private val uses: (Player) -> Map<String, Int>,
    /** The choices of a spell for p: [value, the /wa arguments that choose it, "1" if it is the wand's now]. */
    private val options: (Player, String) -> List<Array<String>>,
    /** Chooses one: sets the wand to the spell, then runs /wa <arguments>. */
    private val apply: (Player, String, String) -> Unit,
    /** Where p's stars are kept (on the player, over restarts). */
    private val starKey: org.bukkit.NamespacedKey,
) : Listener {

    companion object { const val MAX_STARS = 9; private const val SUB = 1000 }

    // --- stars: up to 9 spells or spell choices, always on the grid's top row ----------------------------

    /** p's stars: spell to the /wa arguments of the choice ("" = the spell as it is). */
    private fun stars(p: Player): List<Pair<String, String>> {
        val s = p.persistentDataContainer.get(starKey, org.bukkit.persistence.PersistentDataType.STRING) ?: return emptyList()
        return s.split('|').filter { it.isNotEmpty() }.map { val i = it.indexOf('\t'); if (i < 0) it to "" else it.substring(0, i) to it.substring(i + 1) }
    }

    private fun saveStars(p: Player, list: List<Pair<String, String>>) =
        p.persistentDataContainer.set(starKey, org.bukkit.persistence.PersistentDataType.STRING, list.joinToString("|") { it.first + "\t" + it.second })

    private fun starred(p: Player, spell: String, args: String) = stars(p).contains(spell to args)

    /** Stars or unstars; false (with a message) when the top row is full. */
    private fun toggleStar(p: Player, spell: String, args: String): Boolean {
        val list = stars(p).toMutableList()
        if (list.remove(spell to args)) { saveStars(p, list); p.playSound(p.location, Sound.BLOCK_AMETHYST_BLOCK_HIT, 0.7f, 0.7f); return true }
        if (list.size >= MAX_STARS) {
            p.sendMessage(Component.text("The top row is full ($MAX_STARS stars). Shift-click a star there to take it away first.", NamedTextColor.RED))
            p.playSound(p.location, Sound.ENTITY_VILLAGER_NO, 0.7f, 1f)
            return false
        }
        list += spell to args
        saveStars(p, list)
        p.playSound(p.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.8f, 1.8f)
        return true
    }

    private fun starLabel(spell: String, args: String): String =
        if (args.isEmpty()) spell else spell + ": " + args.removePrefix("$spell ").replace('_', ' ')

    private class Sub(val name: String, val icon: Material, val spells: List<String>)
    private class Group(val name: String, val icon: Material, val color: NamedTextColor, val about: String, val subs: List<Sub>)

    /** The five kinds of spells and what is in each, in a fixed order so every spell is always in the same place. */
    private val groups = listOf(
        Group("Build", Material.BRICKS, NamedTextColor.GOLD, "Walls, roofs, homes, light and farms", listOf(
            Sub("Structures", Material.STONE_BRICKS, listOf("floor", "wall", "roof", "stairs", "bridge", "path")),
            Sub("Home and light", Material.LANTERN, listOf("cozy", "open", "light", "glow", "unglow", "repair")),
            Sub("Copy and carry", Material.STRUCTURE_VOID, listOf("duplicate", "pocket")),
            Sub("Farming", Material.WHEAT, listOf("garden", "sow", "harvest")))),
        Group("Mobs", Material.ZOMBIE_HEAD, NamedTextColor.LIGHT_PURPLE, "Friends, fun, control and new looks", listOf(
            Sub("Friends", Material.BONE, listOf("friendly", "hostile", "tame", "pet", "ally", "guardian", "ride", "herd")),
            Sub("Fun", Material.FIREWORK_STAR, listOf("scare", "dance", "conga", "bounce", "pinata")),
            Sub("Control", Material.LEAD, listOf("fetch", "apport", "lift", "freeze", "disarm", "possess")),
            Sub("Looks", Material.LEATHER_CHESTPLATE, listOf("skin", "outfit", "variant", "gold")),
            Sub("Size", Material.SLIME_BALL, listOf("big", "small", "normal")),
            Sub("Turn into", Material.ARMOR_STAND, listOf("morph", "zombify", "statue", "element", "egg", "item", "tree", "land")))),
        Group("Land", Material.GRASS_BLOCK, NamedTextColor.DARK_GREEN, "Shape the ground", listOf(
            Sub("Shape", Material.PISTON, listOf("flatten", "raise", "lower", "split", "erode")),
            Sub("Landforms", Material.MAGMA_BLOCK, listOf("canyon", "cave", "crater", "river", "island", "volcano", "ore")),
            Sub("Physics", Material.ANVIL, listOf("gravity", "antigravity", "time")),
            Sub("Turn back", Material.RECOVERY_COMPASS, listOf("rewind")))),
        Group("Nature", Material.OAK_SAPLING, NamedTextColor.GREEN, "Plants, climate, water and sky", listOf(
            Sub("Plants", Material.BONE_MEAL, listOf("grow", "forest", "meadow", "reef")),
            Sub("Climate", Material.FILLED_MAP, listOf("biome", "season", "warm", "cold")),
            Sub("Water and fire", Material.WATER_BUCKET, listOf("water", "drain", "flood", "waterfall", "fire")),
            Sub("Sky", Material.LIGHTNING_ROD, listOf("day", "weather", "storm", "aurora", "foodrain")))),
        Group("You", Material.ELYTRA, NamedTextColor.AQUA, "Travel, guard yourself and see", listOf(
            Sub("Travel", Material.ENDER_PEARL, listOf("soar", "blink", "home", "rift")),
            Sub("Guard and see", Material.SPYGLASS, listOf("shield", "invisible", "radar", "reveal")))),
    )

    private val icons = mapOf(
        "floor" to Material.OAK_PLANKS, "roof" to Material.SPRUCE_STAIRS, "scare" to Material.GHAST_TEAR, "dance" to Material.MUSIC_DISC_CAT, "conga" to Material.STRING, "bounce" to Material.SLIME_BLOCK, "pinata" to Material.FIREWORK_STAR, "normal" to Material.MILK_BUCKET, "rewind" to Material.RECOVERY_COMPASS, "cozy" to Material.LANTERN, "skin" to Material.PLAYER_HEAD, "pocket" to Material.HEART_OF_THE_SEA, "path" to Material.DIRT_PATH, "harvest" to Material.IRON_HOE, "wall" to Material.STONE_BRICK_WALL, "stairs" to Material.STONE_STAIRS, "bridge" to Material.STONE_BRICK_SLAB,
        "garden" to Material.WHEAT, "sow" to Material.WHEAT_SEEDS, "duplicate" to Material.STRUCTURE_VOID, "repair" to Material.ANVIL,
        "open" to Material.OAK_DOOR, "light" to Material.LANTERN, "glow" to Material.GLOWSTONE_DUST, "unglow" to Material.BLACK_DYE,
        "water" to Material.WATER_BUCKET, "fire" to Material.FLINT_AND_STEEL, "friendly" to Material.POPPY, "hostile" to Material.ROTTEN_FLESH,
        "tame" to Material.BONE, "pet" to Material.LEAD, "ally" to Material.IRON_SWORD, "guardian" to Material.SHIELD, "ride" to Material.SADDLE,
        "herd" to Material.GOAT_HORN, "fetch" to Material.FISHING_ROD, "apport" to Material.ENDER_PEARL, "lift" to Material.FEATHER,
        "freeze" to Material.ICE, "disarm" to Material.STICK, "big" to Material.SLIME_BALL, "small" to Material.GLASS_BOTTLE,
        "outfit" to Material.LEATHER_CHESTPLATE, "variant" to Material.PAINTING, "gold" to Material.GOLD_INGOT, "zombify" to Material.ZOMBIE_HEAD,
        "possess" to Material.CARVED_PUMPKIN, "statue" to Material.CHISELED_STONE_BRICKS, "element" to Material.BLAZE_POWDER, "egg" to Material.EGG,
        "morph" to Material.PIG_SPAWN_EGG, "foodrain" to Material.COOKIE, "weather" to Material.WATER_BUCKET, "item" to Material.DIAMOND, "tree" to Material.OAK_LOG, "land" to Material.DIRT, "flatten" to Material.SMOOTH_STONE_SLAB,
        "raise" to Material.PISTON, "lower" to Material.STICKY_PISTON, "canyon" to Material.RED_SANDSTONE, "cave" to Material.POINTED_DRIPSTONE,
        "crater" to Material.FIRE_CHARGE, "river" to Material.KELP, "split" to Material.SHEARS, "island" to Material.MOSS_BLOCK,
        "volcano" to Material.MAGMA_BLOCK, "gravity" to Material.ANVIL, "antigravity" to Material.PHANTOM_MEMBRANE, "ore" to Material.DIAMOND_ORE,
        "erode" to Material.MOSSY_COBBLESTONE, "time" to Material.CLOCK, "biome" to Material.FILLED_MAP, "grow" to Material.BONE_MEAL,
        "forest" to Material.SPRUCE_SAPLING, "meadow" to Material.SUNFLOWER, "reef" to Material.BRAIN_CORAL, "season" to Material.SNOWBALL,
        "warm" to Material.CAMPFIRE, "cold" to Material.BLUE_ICE, "drain" to Material.SPONGE, "flood" to Material.WATER_BUCKET,
        "waterfall" to Material.PRISMARINE_SHARD, "day" to Material.SUNFLOWER, "storm" to Material.LIGHTNING_ROD, "aurora" to Material.LIME_STAINED_GLASS,
        "soar" to Material.ELYTRA, "blink" to Material.ENDER_EYE, "home" to Material.RED_BED, "rift" to Material.OBSIDIAN,
        "shield" to Material.SHIELD, "invisible" to Material.GLASS, "radar" to Material.COMPASS, "reveal" to Material.SPYGLASS,
    )

    private class Page(val kind: Int, val grid: Int = 0, val spell: String? = null, val from: Int = -1) : InventoryHolder {   // kind -1: start, -2: A–Z, -3: options, 0..: a kind
        lateinit var inv: Inventory
        val slots = HashMap<Int, String>()
        override fun getInventory() = inv
    }

    private fun item(m: Material, name: Component, lore: List<Component>, glow: Boolean = false): ItemStack {
        val it = ItemStack(m)
        it.editMeta { meta ->
            meta.displayName(name.decoration(TextDecoration.ITALIC, false))
            meta.lore(lore.map { l -> l.decoration(TextDecoration.ITALIC, false) })
            if (glow) meta.setEnchantmentGlintOverride(true)
            meta.addItemFlags(*org.bukkit.inventory.ItemFlag.entries.toTypedArray())
        }
        return it
    }

    /** Lines of at most ~40 characters. */
    private fun wrap(text: String): List<Component> {
        val out = ArrayList<Component>(); var line = StringBuilder()
        for (w in text.split(' ')) {
            if (line.length + w.length > 40 && line.isNotEmpty()) { out += Component.text(line.toString(), NamedTextColor.GRAY); line = StringBuilder() }
            if (line.isNotEmpty()) line.append(' ')
            line.append(w)
        }
        if (line.isNotEmpty()) out += Component.text(line.toString(), NamedTextColor.GRAY)
        return out
    }

    /** The groups with only the spells the wand has; spells sorted nowhere go to "Other" under the last group. */
    private fun allGroups(): List<Group> {
        val known = spells().keys
        val sorted = groups.flatMap { g -> g.subs.flatMap { it.spells } }.toSet()
        val rest = known.filter { it !in sorted }
        return groups.mapIndexed { i, g ->
            val subs = g.subs.map { Sub(it.name, it.icon, it.spells.filter { s -> s in known }) }.filter { it.spells.isNotEmpty() }
            Group(g.name, g.icon, g.color, g.about, if (i == groups.size - 1 && rest.isNotEmpty()) subs + Sub("Other", Material.ENCHANTED_BOOK, rest) else subs)
        }
    }

    private fun whereIs(gs: List<Group>, sp: String): Pair<Group, Sub>? {
        for (g in gs) for (s in g.subs) if (sp in s.spells) return g to s
        return null
    }

    /** A spell on a page: what it does, its options, its star. */
    private fun spellItem(p: Player, sp: String, desc: Map<String, String>, cur: String?, colour: NamedTextColor, icon: Material, extra: List<Component>): ItemStack =
        item(icons[sp] ?: icon, Component.text(sp, if (sp == cur) NamedTextColor.GOLD else colour),
            wrap(desc[sp] ?: "") + extra +
                (if (options(p, sp).isNotEmpty()) listOf(Component.text("Right-click: choose its options", NamedTextColor.AQUA), Component.text("…or sneak + scroll with the wand in hand", NamedTextColor.DARK_AQUA)) else emptyList()) +
                listOf(Component.text(if (starred(p, sp, "")) "★ starred · Shift-click: take the star away" else "Shift-click: star it", NamedTextColor.YELLOW)) +
                (if (sp == cur) listOf(Component.text("The wand is on this one", NamedTextColor.GOLD)) else emptyList()), sp == cur)

    private fun nowItem(p: Player, page: Page, slot: Int, cur: String?, desc: Map<String, String>) {
        if (cur == null) return
        val has = options(p, cur).isNotEmpty()
        page.inv.setItem(slot, item(icons[cur] ?: Material.BLAZE_ROD, Component.text("Now: $cur", NamedTextColor.GOLD),
            wrap(desc[cur] ?: "") + (if (has) listOf(Component.text("Click: choose its options", NamedTextColor.AQUA)) else emptyList()), true))
        if (has) page.slots[slot] = "<opts>$cur"
    }

    fun open(p: Player) = openMain(p)

    /** The part of the menu a spell is in and the spells in it (sneak + scroll goes through them): "Size" to big, small, normal. */
    fun siblings(spell: String): Pair<String, List<String>>? = whereIs(allGroups(), spell)?.second?.let { it.name to it.spells }

    /** The start: your stars on top, the five kinds in the middle, the spell the wand is on and all spells A–Z below. */
    private fun openMain(p: Player) {
        val desc = spells()
        val cur = current(p)
        val gs = allGroups()
        val page = Page(-1)
        page.inv = Bukkit.createInventory(page, 45, Component.text("Magic Wand"))
        val st = stars(p)
        for (i in 0 until MAX_STARS) {
            val star = st.getOrNull(i)
            if (star == null) {
                page.inv.setItem(i, item(Material.GRAY_STAINED_GLASS_PANE, Component.text("☆ free star place", NamedTextColor.DARK_GRAY),
                    listOf(Component.text("Shift-click a spell or a choice to star it", NamedTextColor.GRAY))))
                continue
            }
            val (sp, args) = star
            val (m, amount) = if (args.isEmpty()) (icons[sp] ?: whereIs(gs, sp)?.first?.icon ?: Material.ENCHANTED_BOOK) to 1 else optionIcon(sp, args.removePrefix("$sp "))
            val it = item(m, Component.text("★ " + starLabel(sp, args), NamedTextColor.YELLOW),
                wrap(desc[sp] ?: "") + listOf(Component.text("Click: use it · Shift-click: take the star away", NamedTextColor.AQUA)), sp == cur && args.isEmpty())
            it.amount = amount
            page.inv.setItem(i, it)
            page.slots[i] = "<star>$sp\t$args"
        }
        val start = 22 - gs.size / 2
        for ((i, g) in gs.withIndex()) {
            val slot = start + i
            val has = cur != null && g.subs.any { cur in it.spells }
            page.inv.setItem(slot, item(g.icon, Component.text(g.name, g.color).decoration(TextDecoration.BOLD, true),
                listOf(Component.text(g.about, NamedTextColor.GRAY)) +
                    g.subs.map { Component.text("• ${it.name} (${it.spells.size})", NamedTextColor.DARK_GRAY) } +
                    (if (has) listOf(Component.text("Now: $cur", NamedTextColor.GOLD)) else emptyList()), has))
            page.slots[slot] = "<group>$i"
        }
        nowItem(p, page, 39, cur, desc)
        page.inv.setItem(41, item(Material.BOOK, Component.text("All spells A–Z", NamedTextColor.AQUA),
            listOf(Component.text("${desc.size} spells in order of the alphabet", NamedTextColor.GRAY))))
        page.slots[41] = "<az>"
        p.openInventory(page.inv)
        p.playSound(p.location, Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.2f)
    }

    /** One kind: a row per part of it, the part's name first in the row, then its spells; the kinds as tabs below. */
    private fun openGroup(p: Player, idx: Int) {
        val gs = allGroups()
        val g = gs.getOrNull(idx) ?: return openMain(p)
        val desc = spells()
        val cur = current(p)
        // One part per row. When that makes more rows than the chest has (five and the bottom row), short parts share a row.
        val rows = ArrayList<MutableList<Pair<Sub?, List<String>>>>()
        for (s in g.subs) s.spells.chunked(8).forEachIndexed { j, c -> rows.add(mutableListOf((if (j == 0) s else null) to c)) }
        var i = 1
        while (rows.size > 5 && i < rows.size) {
            if (rows[i].size == 1 && rows[i - 1].sumOf { it.second.size + 1 } + rows[i][0].second.size + 1 <= 9) rows[i - 1].addAll(rows.removeAt(i)) else i++
        }
        while (rows.size > 5) rows.removeAt(rows.size - 1)
        val page = Page(idx)
        page.inv = Bukkit.createInventory(page, (rows.size + 1) * 9, Component.text("Magic Wand – ${g.name}"))
        for ((r, row) in rows.withIndex()) {
          var at = r * 9
          for ((s, chunk) in row) {
            if (s != null) {
                page.inv.setItem(at, item(s.icon, Component.text(s.name, g.color).decoration(TextDecoration.BOLD, true),
                    listOf(Component.text("${s.spells.size} spells →", NamedTextColor.GRAY), Component.text("Click: only these, with what they do", NamedTextColor.AQUA))))
                page.slots[at] = "<sub>$idx:${g.subs.indexOf(s)}"
            }
            for ((j, sp) in chunk.withIndex()) {
                page.inv.setItem(at + 1 + j, spellItem(p, sp, desc, cur, NamedTextColor.WHITE, s?.icon ?: g.icon, emptyList()))
                page.slots[at + 1 + j] = sp
            }
            at += chunk.size + 1
          }
        }
        val base = rows.size * 9
        page.inv.setItem(base, item(Material.ARROW, Component.text("◀ Back", NamedTextColor.YELLOW), emptyList()))
        page.slots[base] = "<main>"
        val start = base + 4 - gs.size / 2
        for ((i, o) in gs.withIndex()) {
            page.inv.setItem(start + i, item(o.icon, Component.text(o.name, o.color), listOf(Component.text(o.about, NamedTextColor.GRAY)) +
                listOf(Component.text(if (i == idx) "You are here" else "Click: open it", if (i == idx) NamedTextColor.GOLD else NamedTextColor.AQUA)), i == idx))
            if (i != idx) page.slots[start + i] = "<group>$i"
        }
        nowItem(p, page, base + 8, cur, desc)
        p.openInventory(page.inv)
        p.playSound(p.location, Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.4f)
    }

    /** One part of a kind: its spells spread out with what they do, the other parts as tabs below. */
    private fun openSub(p: Player, gi: Int, si: Int) {
        val g = allGroups().getOrNull(gi) ?: return openMain(p)
        val sub = g.subs.getOrNull(si) ?: return openGroup(p, gi)
        val desc = spells()
        val cur = current(p)
        val page = Page(SUB + gi * 100 + si)
        val rows = (sub.spells.size + 8) / 9
        page.inv = Bukkit.createInventory(page, (rows + 2) * 9, Component.text("${g.name} › ${sub.name}"))
        for ((j, sp) in sub.spells.withIndex()) {
            val row = j / 9
            val inRow = minOf(9, sub.spells.size - row * 9)
            val slot = 9 + row * 9 + (9 - inRow) / 2 + j % 9
            page.inv.setItem(slot, spellItem(p, sp, desc, cur, g.color, sub.icon, emptyList()))
            page.slots[slot] = sp
        }
        val base = (rows + 1) * 9
        page.inv.setItem(base, item(Material.ARROW, Component.text("◀ ${g.name}", NamedTextColor.YELLOW), emptyList()))
        page.slots[base] = "<group>$gi"
        val tabs = g.subs.take(7)
        for ((i, o) in tabs.withIndex()) {
            val slot = base + 1 + i
            page.inv.setItem(slot, item(o.icon, Component.text(o.name, g.color), listOf(Component.text(
                if (i == si) "You are here" else "Click: open it", if (i == si) NamedTextColor.GOLD else NamedTextColor.AQUA)), i == si))
            if (i != si) page.slots[slot] = "<sub>$gi:$i"
        }
        nowItem(p, page, base + 8, cur, desc)
        p.openInventory(page.inv)
        p.playSound(p.location, Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.5f)
    }

    /** All the spells in order of the alphabet, with the kind they are in. */
    private fun openAll(p: Player, n: Int) {
        val desc = spells()
        val cur = current(p)
        val gs = allGroups()
        val count = uses(p)
        val order = desc.keys.sorted()
        val pages = maxOf(1, (order.size + 44) / 45)
        val pg = n.coerceIn(0, pages - 1)
        val page = Page(-2, pg)
        page.inv = Bukkit.createInventory(page, 54, Component.text("All spells A–Z" + if (pages > 1) " (${pg + 1}/$pages)" else ""))
        for ((i, sp) in order.drop(pg * 45).take(45).withIndex()) {
            val w = whereIs(gs, sp)
            val used = count[sp] ?: 0
            page.inv.setItem(i, spellItem(p, sp, desc, cur, w?.first?.color ?: NamedTextColor.WHITE, w?.second?.icon ?: Material.ENCHANTED_BOOK,
                listOf(Component.text((w?.let { "${it.first.name} › ${it.second.name}" } ?: "Other") + (if (used > 0) " · used $used×" else ""), NamedTextColor.DARK_GRAY))))
            page.slots[i] = sp
        }
        if (pg > 0) { page.inv.setItem(45, item(Material.ARROW, Component.text("◀ Page $pg", NamedTextColor.YELLOW), emptyList())); page.slots[45] = "<prev>" }
        if (pg < pages - 1) { page.inv.setItem(53, item(Material.ARROW, Component.text("Page ${pg + 2} ▶", NamedTextColor.YELLOW), emptyList())); page.slots[53] = "<next>" }
        page.inv.setItem(49, item(Material.BARRIER, Component.text("Back", NamedTextColor.YELLOW), emptyList()))
        page.slots[49] = "<main>"
        nowItem(p, page, 47, cur, desc)
        p.openInventory(page.inv)
        p.playSound(p.location, Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.2f)
    }

    /** Back to where p came from: a kind, the A–Z list or the start. */
    private fun back(p: Player, from: Int, grid: Int = 0) = when {
        from == -2 -> openAll(p, grid)
        from >= SUB -> openSub(p, (from - SUB) / 100, (from - SUB) % 100)
        from >= 0 -> openGroup(p, from)
        else -> openMain(p)
    }

    private fun reopen(p: Player, page: Page) = when (page.kind) {
        -3 -> openOptions(p, page.spell!!, page.grid, page.from)
        else -> back(p, page.kind, page.grid)
    }

    /** An icon for a choice of a spell. */
    private fun optionIcon(spell: String, value: String): Pair<Material, Int> {
        val words = value.split(' ')
        val num = words.lastOrNull()?.toIntOrNull()
        val v = if (num != null && words.size > 1) words.dropLast(1).joinToString("_") else value
        if (spell == "radius" || words[0] == "radius") return Material.SLIME_BALL to (num ?: 1).coerceIn(1, 64)
        val amount = (num ?: 1).coerceIn(1, 64)
        if (spell == "skin") return Material.PLAYER_HEAD to 1
        if (spell == "morph")                                         // before the items: "chicken" and "cod" are food too
            return (Material.matchMaterial(v + "_spawn_egg") ?: if (WandMobs.evilMorph(v)) Material.ZOMBIE_HEAD else Material.EGG) to 1
        Material.matchMaterial(v)?.let { if (it.isItem && !it.isAir) return it to amount }
        val m: Material = when (spell) {
            "tree" -> when (v) {
                "auto" -> Material.COMPASS; "crimson" -> Material.CRIMSON_FUNGUS; "warped" -> Material.WARPED_FUNGUS; "chorus" -> Material.CHORUS_FLOWER
                "swamp" -> Material.VINE; "mangrove" -> Material.MANGROVE_PROPAGULE; "azalea" -> Material.AZALEA
                else -> Material.matchMaterial(v.removePrefix("big_") + "_sapling") ?: Material.OAK_SAPLING
            }
            "biome" -> when {
                "deep_dark" in v -> Material.SCULK; "frozen" in v || "snowy" in v || "ice" in v || "grove" in v -> Material.SNOW_BLOCK
                "desert" in v || "beach" in v -> Material.SAND; "badlands" in v -> Material.RED_SAND; "ocean" in v || "river" in v -> Material.WATER_BUCKET
                "birch" in v -> Material.BIRCH_LOG; "dark_forest" in v -> Material.DARK_OAK_LOG; "pale" in v -> Material.PALE_OAK_LOG
                "taiga" in v -> Material.SPRUCE_LOG; "jungle" in v || "bamboo" in v -> Material.JUNGLE_LOG; "savanna" in v -> Material.ACACIA_LOG
                "cherry" in v -> Material.CHERRY_LEAVES; "mangrove" in v -> Material.MANGROVE_ROOTS; "swamp" in v -> Material.LILY_PAD
                "mushroom" in v -> Material.RED_MUSHROOM_BLOCK; "crimson" in v -> Material.CRIMSON_NYLIUM; "warped" in v -> Material.WARPED_NYLIUM
                "soul" in v -> Material.SOUL_SAND; "basalt" in v -> Material.BASALT; "nether" in v -> Material.NETHERRACK; "end" in v -> Material.END_STONE
                "void" in v -> Material.BARRIER; "peaks" in v || "slopes" in v || "stony" in v || "windswept" in v -> Material.STONE
                "cave" in v -> Material.DRIPSTONE_BLOCK; "meadow" in v || "flower" in v || "sunflower" in v -> Material.POPPY
                "forest" in v -> Material.OAK_LOG; else -> Material.GRASS_BLOCK
            }
            "element" -> when (v) { "water" -> Material.WATER_BUCKET; "fire" -> Material.BLAZE_POWDER; "wood" -> Material.OAK_LOG; "ice" -> Material.ICE
                "earth" -> Material.DIRT; else -> Material.FEATHER }
            "rift" -> when (v) { "nether" -> Material.NETHERRACK; "end" -> Material.END_STONE; "haven" -> Material.QUARTZ_BLOCK; else -> Material.GRASS_BLOCK }
            "land" -> when (v) { "earth" -> Material.GRASS_BLOCK; "stone" -> Material.STONE; else -> Material.WATER_BUCKET }
            "season" -> if (v == "winter") Material.SNOWBALL else Material.POPPY
            "bridge" -> if (v == "wood") Material.SPRUCE_PLANKS else Material.STONE_BRICKS
            "waterfall" -> if (v == "lava") Material.LAVA_BUCKET else Material.WATER_BUCKET
            "weather" -> when (v) { "clear" -> Material.SUNFLOWER; "rain" -> Material.WATER_BUCKET; else -> Material.LIGHTNING_ROD }
            "light" -> if (v == "on") Material.LANTERN else Material.BLACK_DYE
            "apport" -> Material.ENDER_PEARL
            "rewind" -> Material.CLOCK
            else -> Material.PAPER
        }
        return m to amount
    }

    private fun openOptions(p: Player, spell: String, n: Int, from: Int) {
        val opts = options(p, spell)
        if (opts.isEmpty()) return
        val pages = maxOf(1, (opts.size + 44) / 45)
        val pg = n.coerceIn(0, pages - 1)
        val page = Page(-3, pg, spell, from)
        page.inv = Bukkit.createInventory(page, 54, Component.text("$spell – choose" + (if (pages > 1) " (${pg + 1}/$pages)" else "")))
        for ((i, o) in opts.drop(pg * 45).take(45).withIndex()) {
            val (m, amount) = optionIcon(spell, o[0])
            val now = o.getOrNull(2) == "1"
            val it = item(m, Component.text(o[0].replace('_', ' '), if (now) NamedTextColor.GOLD else NamedTextColor.WHITE),
                (if (now) listOf(Component.text("Chosen now", NamedTextColor.GOLD)) else emptyList()) +
                    listOf(Component.text(if (starred(p, spell, o[1])) "★ starred · Shift-click: take the star away" else "Shift-click: star it (top row)", NamedTextColor.YELLOW)), now)
            it.amount = amount
            page.inv.setItem(i, it)
            page.slots[i] = "<pick>" + o[1]
        }
        if (pg > 0) { page.inv.setItem(45, item(Material.ARROW, Component.text("◀ Page $pg", NamedTextColor.YELLOW), emptyList())); page.slots[45] = "<oprev>" }
        if (pg < pages - 1) { page.inv.setItem(53, item(Material.ARROW, Component.text("Page ${pg + 2} ▶", NamedTextColor.YELLOW), emptyList())); page.slots[53] = "<onext>" }
        page.inv.setItem(49, item(Material.BARRIER, Component.text("Back", NamedTextColor.YELLOW), emptyList()))
        page.slots[49] = "<oback>"
        p.openInventory(page.inv)
        p.playSound(p.location, Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.6f)
    }

    @EventHandler
    fun onClick(e: InventoryClickEvent) {
        val page = e.view.topInventory.holder as? Page ?: return
        e.isCancelled = true
        val p = e.whoClicked as? Player ?: return
        if (e.clickedInventory != e.view.topInventory) return
        val what = page.slots[e.rawSlot] ?: return
        val shift = e.isShiftClick
        val right = e.isRightClick
        Bukkit.getScheduler().runTask(org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(SpellMenu::class.java), Runnable { click(p, page, what, shift, right) })
    }

    private fun click(p: Player, page: Page, what: String, shift: Boolean, right: Boolean) {
        if (what.startsWith("<star>")) {
            val t = what.removePrefix("<star>"); val i = t.indexOf('\t')
            val sp = t.substring(0, i); val args = t.substring(i + 1)
            if (shift) { toggleStar(p, sp, args); reopen(p, page) }
            else { p.closeInventory(); if (args.isEmpty()) choose(p, sp) else apply(p, sp, args) }
            return
        }
        if (shift) {                                          // star the spell or the choice
            val star = when {
                what.startsWith("<pick>") -> page.spell!! to what.removePrefix("<pick>")
                !what.startsWith("<") -> what to ""
                else -> null
            }
            if (star != null) { toggleStar(p, star.first, star.second); reopen(p, page); return }
        }
        when {
            what.startsWith("<group>") -> openGroup(p, what.removePrefix("<group>").toInt())
            what.startsWith("<sub>") -> what.removePrefix("<sub>").split(':').let { openSub(p, it[0].toInt(), it[1].toInt()) }
            what == "<main>" -> openMain(p)
            what == "<az>" -> openAll(p, 0)
            what == "<prev>" -> openAll(p, page.grid - 1)
            what == "<next>" -> openAll(p, page.grid + 1)
            what == "<oprev>" -> openOptions(p, page.spell!!, page.grid - 1, page.from)
            what == "<onext>" -> openOptions(p, page.spell!!, page.grid + 1, page.from)
            what == "<oback>" -> back(p, page.from)
            what.startsWith("<opts>") -> openOptions(p, what.removePrefix("<opts>"), 0, page.kind)
            what.startsWith("<pick>") -> { p.closeInventory(); apply(p, page.spell!!, what.removePrefix("<pick>")) }
            right && options(p, what).isNotEmpty() -> openOptions(p, what, 0, page.kind)
            else -> { p.closeInventory(); choose(p, what) }
        }
    }

    @EventHandler
    fun onDrag(e: InventoryDragEvent) { if (e.view.topInventory.holder is Page) e.isCancelled = true }
}
