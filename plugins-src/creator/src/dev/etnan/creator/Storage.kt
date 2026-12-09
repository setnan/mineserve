package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.function.BiConsumer
import java.util.function.Predicate
import java.util.regex.PatternSyntaxException
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Barrel
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin

/**
 * Magic storage barrel. /storagebarrel [name] places a barrel in front of you. Right-click opens a sorted view
 * with two tabs: Mine (private, the same in every barrel, the default) and Shared (shared by everyone, per barrel name).
 * Both belong to the group of worlds that share inventories (Multiverse-Inventories: hope with its nether, end and
 * haven is one group), so nothing stored in one world can be taken out in another.
 * Click an item in your inventory to put it in, click a stored item to take it out (left = stack, right = 1,
 * shift = 8). Hoppers into the barrel fill the shared store. /fetch <item> [amount] takes from the shared store
 * of a barrel within 6 blocks, otherwise from your own; /fetch mine|shared ... chooses.
 * Items are keyed by their full serialized form (amount 1), so enchanted and named items stay intact.
 * Data from the old Skaper plugin (lager.yml, store ids "felles:"/"mitt:", barrel key skaper:lager) is converted.
 */
class Storage(private val plugin: JavaPlugin) : Listener {
    companion object {
        private const val PAGE = 45
        private const val SHARED = "shared"
        private val OLD_KEY = NamespacedKey("skaper", "lager")

        /** Old Norwegian names: store "felles:x" -> "shared:x", "mitt:u" -> "mine:u", barrel name "felles" -> "shared". */
        private fun newStoreId(id: String): String = when {
            id.startsWith("felles:") -> "shared:" + newBarrelName(id.substring(7))
            id.startsWith("mitt:") -> "mine:" + id.substring(5)
            else -> id
        }

        private fun newBarrelName(name: String): String = if (name == "felles") SHARED else name

        private fun keyOf(it: ItemStack): String {
            val one = it.clone()
            one.amount = 1
            return Base64.getEncoder().encodeToString(one.serializeAsBytes())
        }

        private fun button(m: Material, name: String, c: NamedTextColor, vararg lore: String): ItemStack {
            val it = ItemStack(m)
            val meta = it.itemMeta
            meta.displayName(Component.text(name, c).decoration(TextDecoration.ITALIC, false))
            meta.lore(lore.map { Component.text(it, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false) })
            it.itemMeta = meta
            return it
        }

        private fun count(n: Long): String = String.format(Locale.ROOT, "%,d", n)

        private fun real(it: ItemStack?): Boolean = it != null && !it.type.isAir
    }

    /** A barrel that is remembered: "world x y z name" in storage.yml. */
    private class Spot(line: String) {
        private val a = line.split(" ", limit = 5)
        val world: String get() = a[0]
        val x: Int get() = a[1].toInt()
        val y: Int get() = a[2].toInt()
        val z: Int get() = a[3].toInt()
        val name: String get() = a[4]

        /** The distance from the middle of the barrel, squared. */
        fun dist2(l: Location): Double {
            val dx = x + 0.5 - l.x
            val dy = y + 0.5 - l.y
            val dz = z + 0.5 - l.z
            return dx * dx + dy * dy + dz * dz
        }
    }

    private val key = NamespacedKey(plugin, "storage")
    private val file = File(plugin.dataFolder, "storage.yml")
    private val stores = HashMap<String, MutableMap<String, Long>>()        // "shared:<group>:<name>" | "mine:<group>:<uuid>" -> item -> count
    private val decoded = HashMap<String, ItemStack>()
    private val barrels = ArrayList<String>()                               // "world x y z name"
    private var dirty = false
    @JvmField
    var onUse: BiConsumer<Player, Block>? = null                            // a player placed or opened a barrel: their helper remembers it

    private var groups: Map<String, List<String>> = emptyMap()              // inventory group -> its worlds (a name, or r=<regex>)
    private var groupsRead = 0L
    private var groupsAsked = 0L

    init {
        load()
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { sweep() }, 40L, 10L)
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { if (dirty) save() }, 200L, 200L)
    }

    // --- Storage ------------------------------------------------------------------------------------

    /** The group of worlds this world shares inventories with, as Multiverse-Inventories has them in groups.yml.
     *  A world in no group stands alone with its own nether, end and haven. */
    fun group(world: String): String {
        val now = System.currentTimeMillis()
        if (now - groupsAsked > 5000) {
            groupsAsked = now
            val f = File(plugin.dataFolder.parentFile, "Multiverse-Inventories/groups.yml")
            if (f.lastModified() != groupsRead) {
                groupsRead = f.lastModified()
                val m = LinkedHashMap<String, List<String>>()
                val g = YamlConfiguration.loadConfiguration(f).getConfigurationSection("groups")
                if (g != null) for (name in g.getKeys(false)) m[name] = g.getStringList("$name.worlds")
                groups = m
            }
        }
        for ((name, worlds) in groups)
            for (w in worlds)
                try {
                    if (if (w.startsWith("r=")) Regex(w.substring(2)).matches(world) else w.equals(world, ignoreCase = true)) return name.replace('.', '_')
                } catch (e: PatternSyntaxException) { }
        return world.replaceFirst(Regex("_(nether|the_end|haven)\$"), "").replace('.', '_')
    }

    fun group(w: World): String = group(w.name)

    private fun mine(id: UUID, w: World): String = "mine:${group(w)}:$id"

    private fun shared(w: World, barrel: String): String = "shared:${group(w)}:$barrel"

    private fun load() {
        val source = if (file.exists()) file else File(plugin.dataFolder, "lager.yml")
        val y = YamlConfiguration.loadConfiguration(source)
        for (b in if (y.isList("barrels")) y.getStringList("barrels") else y.getStringList("tonner")) {
            val a = b.split(" ", limit = 5)
            barrels.add(if (a.size == 5) "${a[0]} ${a[1]} ${a[2]} ${a[3]} ${newBarrelName(a[4])}" else b)
        }
        // stores from before they were kept per world group belong where the oldest barrel stands
        val first = if (barrels.isEmpty()) "default" else group(barrels[0].split(" ", limit = 2)[0])
        val s = y.getConfigurationSection("storage") ?: y.getConfigurationSection("lager")
        if (s != null)
            for (store in s.getKeys(false)) {
                var id = newStoreId(store.replace('~', ':'))
                if (id.indexOf(':') == id.lastIndexOf(':')) { id = id.replaceFirst(":", ":$first:"); dirty = true }
                val m = store(id)
                val items = s.getConfigurationSection(store) ?: continue
                for (k in items.getKeys(false))
                    m.merge(k.replace('-', '/').replace('_', '+').replace('~', '='), items.getLong(k)) { a, b -> a + b }
            }
        if (source !== file) dirty = true      // write storage.yml with the new names on the next save
    }

    fun save() {
        val y = YamlConfiguration()
        for ((store, items) in stores)
            for ((item, n) in items)
                if (n > 0)   // base64 has / + = which YAML keys and paths dislike
                    y.set("storage." + store.replace(':', '~') + "." + item.replace('/', '-').replace('+', '_').replace('=', '~'), n)
        y.set("barrels", barrels)
        try { y.save(file); dirty = false } catch (ex: IOException) { plugin.logger.warning("Could not save storage.yml: ${ex.message}") }
    }

    private fun store(id: String): MutableMap<String, Long> = stores.computeIfAbsent(id) { LinkedHashMap() }

    private fun itemOf(k: String): ItemStack = decoded.computeIfAbsent(k) { ItemStack.deserializeBytes(Base64.getDecoder().decode(it)) }.clone()

    /** The Minecraft id of a stored item: diamond, oak_log … */
    private fun idOf(k: String): String = itemOf(k).type.key.key

    private fun put(store: String, it: ItemStack?) {
        if (it == null || it.type.isAir) return
        store(store).merge(keyOf(it), it.amount.toLong()) { a, b -> a + b }
        dirty = true
    }

    /** Gives up to n of item k from the store to the player; what doesn't fit stays in the store. Returns the number given. */
    private fun take(p: Player, store: String, k: String, n: Long): Long {
        val m = store(store)
        val have = m[k] ?: 0L
        val want = Math.min(n, have)
        if (want <= 0) return 0
        val proto = itemOf(k)
        var given = 0L
        while (given < want) {
            val chunk = Math.min(proto.maxStackSize.toLong(), want - given).toInt()
            val s = proto.clone()
            s.amount = chunk
            val back = p.inventory.addItem(s).values.sumOf { it.amount }
            given += chunk - back
            if (back > 0) break
        }
        if (have - given <= 0) m.remove(k) else m[k] = have - given
        dirty = true
        return given
    }

    // --- Barrels ------------------------------------------------------------------------------------

    private fun nameOf(b: Block?): String? {
        if (b == null || b.type != Material.BARREL) return null
        val br = b.state as? Barrel ?: return null
        val pdc = br.persistentDataContainer
        val name = pdc.get(key, PersistentDataType.STRING)
        if (name != null) return name
        val old = pdc.get(OLD_KEY, PersistentDataType.STRING) ?: return null   // barrel from the old plugin
        val now = newBarrelName(old)
        pdc.remove(OLD_KEY)
        pdc.set(key, PersistentDataType.STRING, now)
        br.customName(Component.text("Storage: $now"))
        br.update()
        return now
    }

    /** The name of the first storage barrel within 6 blocks of the player, or null. */
    private fun nearbyBarrel(p: Player): String? {
        val l = p.location
        return barrels.map { Spot(it) }.firstOrNull { it.world == l.world.name && it.dist2(l) <= 36 }?.name
    }

    /** Is there a storage barrel in this world or one it shares inventories with? Your own store is the same in all of them. */
    fun barrelIn(w: World?): Boolean {
        if (w == null) return false
        val g = group(w)
        return barrels.any { group(Spot(it).world) == g }
    }

    /** Is there a storage barrel within r blocks of l? */
    fun barrelNear(l: Location?, r: Int): Boolean {
        val w = l?.world ?: return false
        return barrels.map { Spot(it) }.any { it.world == w.name && it.dist2(l) <= r.toDouble() * r }
    }

    /** Is this block a magic storage barrel? */
    fun isBarrel(b: Block?): Boolean = nameOf(b) != null

    /** Takes up to n of the first item in the player's own store for this world that ok accepts (plain items only, nothing named
     *  or enchanted), or null when there is none. */
    fun takeMine(id: UUID, w: World, ok: Predicate<Material>, n: Int): ItemStack? {
        val st = store(mine(id, w))
        for (e in st.entries) {
            val it = itemOf(e.key)
            if (!ok.test(it.type) || it.hasItemMeta() && it.itemMeta != ItemStack(it.type).itemMeta) continue
            val got = Math.min(n.toLong(), Math.min(e.value, it.maxStackSize.toLong())).toInt()
            if (got <= 0) continue
            if (e.value - got <= 0) st.remove(e.key) else e.setValue(e.value - got)
            dirty = true
            it.amount = got
            return it
        }
        return null
    }

    /** How many of these kinds of item the player has in their own store for this world. */
    fun countMine(id: UUID, w: World, kinds: Set<Material>): Long =
        store(mine(id, w)).entries.filter { kinds.contains(itemOf(it.key).type) }.sumOf { it.value }

    /** Puts these things in the player's own store for this world (the Mine tab), and returns how many things that was. */
    fun putMine(id: UUID, w: World, items: Collection<ItemStack?>): Int {
        var n = 0
        for (it in items) if (it != null && !it.type.isAir) { n += it.amount; put(mine(id, w), it) }
        return n
    }

    /** Puts the whole inventory in the player's own store for this world (the Mine tab), and returns how many things that was. */
    fun putMine(id: UUID, w: World, from: Inventory): Int = empty(from, 0 until from.size, mine(id, w)).first

    /** Moves what is in these slots into a store. Returns how many things and how many stacks that was. */
    private fun empty(from: Inventory, slots: IntRange, store: String): Pair<Int, Int> {
        var n = 0
        var stacks = 0
        for (i in slots) {
            val it = from.getItem(i)
            if (it == null || it.type.isAir) continue
            n += it.amount
            stacks++
            put(store, it)
            from.setItem(i, null)
        }
        return Pair(n, stacks)
    }

    fun place(p: Entity, name: String) {
        var b = p.location.block.getRelative(p.facing)
        if (!(b.isEmpty || b.isReplaceable)) b = b.getRelative(BlockFace.UP)
        if (!(b.isEmpty || b.isReplaceable)) { p.sendMessage("No room in front of you. Stand in front of a free block."); return }
        b.type = Material.BARREL
        val d = b.blockData
        if (d is Directional) { d.facing = BlockFace.UP; b.blockData = d }
        val br = b.state as Barrel
        br.persistentDataContainer.set(key, PersistentDataType.STRING, name)
        br.customName(Component.text("Storage: $name"))
        br.update()
        barrels.add("${b.world.name} ${b.x} ${b.y} ${b.z} $name")
        dirty = true
        if (p is Player) onUse?.accept(p, b)
        p.sendMessage("Storage barrel \"$name\" placed. Right-click to put things in and take them out. The Shared tab is for everyone, Mine is just yours.")
    }

    /** Moves anything hoppers put into storage barrels into the shared store, and forgets barrels that are gone. */
    private fun sweep() {
        barrels.removeIf { line ->
            val s = Spot(line)
            val w = Bukkit.getWorld(s.world) ?: return@removeIf false
            if (!w.isChunkLoaded(s.x shr 4, s.z shr 4)) return@removeIf false
            val b = w.getBlockAt(s.x, s.y, s.z)
            if (s.name != nameOf(b)) { dirty = true; return@removeIf true }
            val inv = (b.state as Barrel).inventory
            empty(inv, 0 until inv.size, "shared:${group(s.world)}:${s.name}")
            false
        }
    }

    // --- View ---------------------------------------------------------------------------------------

    /** group: the world group the view was opened in. */
    private class View(val barrel: String, val group: String, var mine: Boolean) : InventoryHolder {
        var page = 0
        var byCount = false
        var keys: List<String> = emptyList()
        lateinit var inv: Inventory

        override fun getInventory(): Inventory = inv
    }

    private fun storeId(v: View, p: Player): String = if (v.mine) "mine:${v.group}:${p.uniqueId}" else "shared:${v.group}:${v.barrel}"

    /** Your own tab first (mine); Shared is one click away. */
    private fun open(p: Player, barrel: String, mine: Boolean = true) {
        val v = View(barrel, group(p.world), mine)
        v.inv = Bukkit.createInventory(v, 54, Component.text("Storage"))
        render(v, p)
        p.openInventory(v.inv)
    }

    private fun render(v: View, p: Player) {
        val m = store(storeId(v, p))
        val byName = compareBy<String> { idOf(it) }
        val keys = m.keys.sortedWith(if (v.byCount) compareBy<String> { -(m[it] ?: 0L) }.then(byName) else byName)
        v.keys = keys
        val pages = Math.max(1, (keys.size + PAGE - 1) / PAGE)
        v.page = Math.min(v.page, pages - 1)
        v.inv.clear()
        var i = 0
        while (i < PAGE && v.page * PAGE + i < keys.size) {
            val k = keys[v.page * PAGE + i]
            val shown = itemOf(k)
            val n = m[k] ?: 0L
            shown.amount = Math.max(1L, Math.min(n, shown.maxStackSize.toLong())).toInt()
            val meta = shown.itemMeta
            val lore = ArrayList(meta.lore() ?: emptyList())
            lore.add(Component.text("Amount: ${count(n)}", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false))
            lore.add(Component.text("Left-click: stack · Right-click: 1 · Shift: 8", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
            meta.lore(lore)
            shown.itemMeta = meta
            v.inv.setItem(i, shown)
            i++
        }
        val total = m.values.sum()
        v.inv.setItem(45, button(Material.ARROW, "◀ Previous page", NamedTextColor.WHITE, "Page ${v.page + 1} of $pages"))
        v.inv.setItem(46, button(if (v.mine) Material.CHEST else Material.ENDER_CHEST, if (v.mine) "Shared \"${v.barrel}\"" else "▶ Shared \"${v.barrel}\" (open)",
            if (v.mine) NamedTextColor.GRAY else NamedTextColor.GREEN, "Shared with all players in this world"))
        v.inv.setItem(47, button(if (v.mine) Material.ENDER_CHEST else Material.CHEST, if (v.mine) "▶ My storage (open)" else "My storage",
            if (v.mine) NamedTextColor.GREEN else NamedTextColor.GRAY, "Just yours, the same in every storage barrel", "in this world"))
        v.inv.setItem(49, button(Material.HOPPER, "Put everything in", NamedTextColor.AQUA, "Your whole inventory except the hotbar", "goes into the open storage"))
        v.inv.setItem(51, button(Material.COMPARATOR, "Sort: " + (if (v.byCount) "amount" else "name"), NamedTextColor.WHITE, "Click to switch"))
        v.inv.setItem(52, button(Material.PAPER, "${keys.size} kinds, ${count(total)} items", NamedTextColor.WHITE,
            "Click an item in your inventory to put it in", "Shift-click puts in all of the same kind"))
        v.inv.setItem(53, button(Material.ARROW, "Next page ▶", NamedTextColor.WHITE, "Page ${v.page + 1} of $pages"))
    }

    @EventHandler
    fun onInteract(e: PlayerInteractEvent) {
        if (e.action != Action.RIGHT_CLICK_BLOCK || e.hand != EquipmentSlot.HAND) return
        val block = e.clickedBlock ?: return
        val name = nameOf(block)
        if (name == null || e.player.isSneaking && e.item != null) return   // sneak + item = place blocks against it
        e.isCancelled = true
        onUse?.accept(e.player, block)
        open(e.player, name)
    }

    @EventHandler
    fun onDrag(e: InventoryDragEvent) {
        if (e.view.topInventory.holder is View) e.isCancelled = true
    }

    @EventHandler
    fun onClick(e: InventoryClickEvent) {
        val v = e.view.topInventory.holder as? View ?: return
        val p = e.whoClicked as? Player ?: return
        e.isCancelled = true
        val store = storeId(v, p)
        val clicked = e.clickedInventory ?: return
        if (clicked !== v.inv) {                     // player's own inventory: put in
            val it = e.currentItem
            if (it == null || it.type.isAir) return
            if (e.isShiftClick) {
                for (i in p.inventory.storageContents.indices) {
                    val s = p.inventory.getItem(i)
                    if (s != null && s.isSimilar(it)) { put(store, s); p.inventory.setItem(i, null) }
                }
            } else {
                put(store, it)
                clicked.setItem(e.slot, null)
            }
        } else {
            val slot = e.rawSlot
            if (slot < PAGE) {
                val idx = v.page * PAGE + slot
                if (idx >= v.keys.size) return
                val k = v.keys[idx]
                val n = if (e.isShiftClick) 8L else if (e.click == ClickType.RIGHT) 1L else itemOf(k).maxStackSize.toLong()
                if (take(p, store, k, n) == 0L) p.sendMessage("No room in your inventory.")
            } else when (slot) {
                45 -> v.page = Math.max(0, v.page - 1)
                53 -> v.page++
                46 -> { v.mine = false; v.page = 0 }
                47 -> { v.mine = true; v.page = 0 }
                49 -> empty(p.inventory, 9 until 36, store)
                51 -> v.byCount = !v.byCount
            }
        }
        render(v, p)
    }

    // --- Commands -----------------------------------------------------------------------------------

    /** The player a command was run as, or null after telling the sender that it takes one. */
    private fun player(src: CommandSourceStack): Player? {
        val p = src.executor as? Player
        if (p == null) src.sender.sendMessage("Must be run by a player")
        return p
    }

    fun register(r: Commands) {
        r.register("storagebarrel", "Places a magic storage barrel in front of you: /storagebarrel [name]", BasicCommand { src, args ->
            val p = src.executor
            if (p == null) { src.sender.sendMessage("Must be run by a player"); return@BasicCommand }
            val name = if (args.isNotEmpty()) args[0].lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_-]"), "") else SHARED
            place(p, name.ifEmpty { SHARED })
        })
        r.register("dump", "Empties your inventory (except the hotbar) into the shared storage: the barrel next to you, else \"shared\"", listOf("deposit"),
            BasicCommand { src, args -> dump(src, args.isNotEmpty() && args[0].equals("mine", ignoreCase = true)) })
        // /pc = personal chest, /cc = common chest: without arguments the view opens anywhere, with arguments they fetch
        r.register("pc", "Opens your own storage anywhere, /pc <item> [amount] fetches from it", BasicCommand { src, args ->
            val p = player(src) ?: return@BasicCommand
            if (args.isEmpty()) open(p, nearbyBarrel(p) ?: SHARED, true) else fetch(src, arrayOf("mine", *args))
        })
        r.register("cc", "Opens the shared storage (the barrel next to you, else \"shared\") anywhere, /cc <item> [amount] fetches from it", BasicCommand { src, args ->
            val p = player(src) ?: return@BasicCommand
            if (args.isEmpty()) open(p, nearbyBarrel(p) ?: SHARED, false) else fetch(src, arrayOf(SHARED, *args))
        })
        r.register("dumpmine", "Empties your inventory (except the hotbar) into your own storage", BasicCommand { src, _ -> dump(src, true) })
        r.register("fetch", "Fetches from storage: /fetch [mine|shared] <item> [amount]", object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) { fetch(src, args) }

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> {
                val p = src.executor as? Player ?: return emptyList()
                val out = LinkedHashSet<String>()
                if (args.size <= 1) { out.add("mine"); out.add(SHARED) }
                val bar = nearbyBarrel(p)
                for (store in listOfNotNull(mine(p.uniqueId, p.world), bar?.let { shared(p.world, it) }))
                    for (k in store(store).keys) out.add(idOf(k))
                val last = if (args.isEmpty()) "" else args[args.size - 1].lowercase(Locale.ROOT)
                return out.filter { it.startsWith(last) }
            }
        })
    }

    /** Slots 9-35 into your own store (mine) or the shared store of a barrel within 6 blocks, else the store "shared". */
    private fun dump(src: CommandSourceStack, mine: Boolean) {
        val p = player(src) ?: return
        val bar = nearbyBarrel(p) ?: SHARED
        val (n, stacks) = empty(p.inventory, 9 until 36, if (mine) mine(p.uniqueId, p.world) else shared(p.world, bar))
        val where = if (mine) "your storage" else "the shared storage \"$bar\""
        p.sendMessage(if (n == 0) "Your inventory is already empty (the hotbar is left alone)."
            else "Put $n items ($stacks stacks) in $where. The hotbar is left alone." + (if (mine) "" else " /dumpmine uses your own storage."))
    }

    private fun fetch(src: CommandSourceStack, args: Array<String>) {
        val p = player(src) ?: return
        val a = args.toMutableList()
        var bar = nearbyBarrel(p)
        val store: String
        if (a.isNotEmpty() && a[0].equals("mine", ignoreCase = true)) { a.removeAt(0); store = mine(p.uniqueId, p.world) }
        else if (a.isNotEmpty() && a[0].equals(SHARED, ignoreCase = true)) {
            a.removeAt(0)
            if (bar == null) bar = SHARED
            store = shared(p.world, bar)
        } else store = if (bar != null) shared(p.world, bar) else mine(p.uniqueId, p.world)
        if (a.isEmpty()) { p.sendMessage("Usage: /fetch [mine|shared] <item> [amount], e.g. /fetch diamond 32"); return }
        var n = 64L
        if (a.size > 1) a[a.size - 1].toLongOrNull()?.let { n = it; a.removeAt(a.size - 1) }
        val q = a.joinToString("_").lowercase(Locale.ROOT).replace("minecraft:", "")
        val keys = store(store).keys
        val best = keys.firstOrNull { idOf(it) == q } ?: keys.firstOrNull { idOf(it).contains(q) }
        val where = if (store.startsWith("mine")) "your storage" else "the shared storage \"$bar\""
        if (best == null) { p.sendMessage("Could not find \"$q\" in $where. Press Tab for suggestions."); return }
        val got = take(p, store, best, n)
        p.sendMessage(if (got == 0L) "No room in your inventory." else "Fetched $got ${idOf(best)} from $where.")
    }
}
