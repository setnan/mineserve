package dev.etnan.creator

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import net.kyori.adventure.resource.ResourcePackInfo
import net.kyori.adventure.resource.ResourcePackRequest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Registry
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Container
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.Levelled
import org.bukkit.entity.AbstractArrow
import org.bukkit.entity.Arrow
import org.bukkit.entity.Egg
import org.bukkit.entity.Enemy
import org.bukkit.entity.Entity
import org.bukkit.entity.Explosive
import org.bukkit.entity.Item
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.SmallFireball
import org.bukkit.entity.Snowball
import org.bukkit.entity.SpectralArrow
import org.bukkit.entity.WindCharge
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.ProjectileHitEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.inventory.FurnaceRecipe
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.inventory.meta.ItemMeta
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType

/**
 * BigBench: a 5x5 crafting bench (/bigbench, /bb, needs creator power) for super tools that can only be made there.
 * The tools are defined in the .json files in plugins/Creator/supers (written by hand or by chatbro "claude make supertool …")
 * and are built from a fixed set of safe abilities (ABILITIES below), so a definition can never run code.
 * The five builtin tools ship inside the jar (supers/) and are copied out when the folder has no definitions.
 * /superreload reloads the files and sends the rebuilt resource pack to everyone online, no restart needed.
 * The items are netherite tools with custom_model_data ["super_<id>"]; super_pack.py draws them.
 */
class BigBench(private val plugin: JavaPlugin) : Listener {

    class Ability(val trigger: String, val type: String, val strength: Double, val seconds: Double, val name: String, val cooldown: Double)

    /** One craftable tool. A definition with "materials" becomes one Super per material (id <family>_<material>). */
    class Super(
        val id: String, val family: String, val tier: String?, val name: String, val color: TextColor, val base: Material,
        val shape: Array<String>, val keys: Map<Char, Material>, val lore: List<String>, val damage: Double, val speed: Double,
        val reach: Double, val blockReach: Double, val abilities: List<Ability>, val approved: Boolean, val madeBy: String,
    ) {
        fun has(type: String): Boolean = abilities.any { it.type == type }

        /** The name without the material in brackets. */
        val plain: String get() = name.replace(TIER_SUFFIX, "")
    }

    private class Holder : InventoryHolder {
        lateinit var inv: Inventory
        var page = 0

        override fun getInventory(): Inventory = inv
    }

    /** What an ability works on: the player, an entity that was hit or looked at, and a place. */
    private class Ctx(val p: Player, val target: Entity?, val at: Location?, val block: Block?)

    private val supers = LinkedHashMap<String, Super>()
    private val tag = NamespacedKey(plugin, "super")
    private val filler = NamespacedKey(plugin, "bigbench_filler")
    private val dir = File(plugin.dataFolder, "supers")
    private val lastFace = HashMap<UUID, BlockFace>()
    private val cooldown = HashMap<String, Long>()
    private val noFall = HashMap<UUID, Long>()
    private val busy = HashSet<UUID>()
    private val smeltCache = HashMap<Material, ItemStack?>()

    init {
        load()
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { holdTick() }, 40L, 10L)
    }

    // --- Definitions --------------------------------------------------------------------------------

    private fun definitions(): Array<File>? = dir.listFiles { _, n -> n.endsWith(".json") }

    /** Reads the .json files in supers/. A broken file is skipped with a warning; the others still load. */
    fun load(): String {
        supers.clear()
        dir.mkdirs()
        if (definitions().isNullOrEmpty()) for (id in BUILTIN) {
            try {
                plugin.getResource("supers/$id.json").use { input ->
                    if (input != null) Files.copy(input, File(dir, "$id.json").toPath())
                }
            } catch (ex: IOException) {
                plugin.logger.warning("Could not copy builtin super tool $id: ${ex.message}")
            }
        }
        val bad = ArrayList<String>()
        val files = definitions()
        if (files != null) {
            files.sort()
            for (f in files) {
                try {
                    for (s in parse(JsonParser.parseString(Files.readString(f.toPath(), StandardCharsets.UTF_8)).asJsonObject))
                        supers[s.id] = s
                } catch (ex: Exception) {
                    bad.add(f.name)
                    plugin.logger.warning("Super tool ${f.name} could not be read: ${ex.message}")
                }
            }
        }
        // the builtin five first, then the rest in file order
        val sorted = LinkedHashMap<String, Super>()
        for (id in BUILTIN) for (s in supers.values) if (s.family == id) sorted[s.id] = s
        sorted.putAll(supers)
        supers.clear()
        supers.putAll(sorted)
        return "${families().size} super tools (${supers.size} with materials) loaded" +
            if (bad.isEmpty()) "" else ", errors in " + bad.joinToString(", ")
    }

    /** One Super per definition file (the strongest material), in order. */
    private fun families(): List<Super> {
        val f = LinkedHashMap<String, Super>()
        for (s in supers.values) f[s.family] = s
        return ArrayList(f.values)
    }

    private fun family(id: String): Super? = families().firstOrNull { it.family == id }

    private fun approved(): List<Super> = supers.values.filter { it.approved }

    private fun approvedFamilies(): List<Super> = families().filter { it.approved }

    // --- Items --------------------------------------------------------------------------------------

    fun item(s: Super): ItemStack {
        val it = ItemStack(s.base)
        val m = it.itemMeta
        m.displayName(title(s.name, s.color))
        val lore = ArrayList<Component>()
        for (l in s.lore) lore.add(plainText(l, NamedTextColor.GRAY))
        lore.add(plainText(if (s.tier == null) "Super tool from the Big Bench · never breaks"
            else "Super tool from the Big Bench · twice as durable", NamedTextColor.DARK_GRAY))
        m.lore(lore)
        if (s.tier == null) m.isUnbreakable = true
        else (m as? Damageable)?.setMaxDamage(s.base.maxDurability * 2)
        m.persistentDataContainer.set(tag, PersistentDataType.STRING, s.id)
        val c = m.customModelDataComponent
        c.strings = listOf("super_" + s.id)
        m.setCustomModelDataComponent(c)
        // Setting any attribute replaces the vanilla ones, so damage and speed are always given.
        if (s.tier == null) {
            stat(m, Attribute.ATTACK_DAMAGE, s.damage - 1, "base_attack_damage")
            stat(m, Attribute.ATTACK_SPEED, s.speed - 4, "base_attack_speed")
        } else {
            var dmg = 0.0
            var spd = 0.0
            for (e in s.base.getDefaultAttributeModifiers(EquipmentSlot.HAND).entries()) {
                if (e.key == Attribute.ATTACK_DAMAGE) dmg += e.value.amount
                if (e.key == Attribute.ATTACK_SPEED) spd += e.value.amount
            }
            stat(m, Attribute.ATTACK_DAMAGE, maxOf(0.0, dmg + s.damage), "base_attack_damage")
            stat(m, Attribute.ATTACK_SPEED, maxOf(-3.5, spd + s.speed), "base_attack_speed")
        }
        if (s.reach > 0) stat(m, Attribute.ENTITY_INTERACTION_RANGE, s.reach, null)
        if (s.blockReach > 0) stat(m, Attribute.BLOCK_INTERACTION_RANGE, s.blockReach, null)
        it.itemMeta = m
        return it
    }

    private fun stat(m: ItemMeta, a: Attribute, v: Double, vanillaKey: String?) {
        val key = if (vanillaKey != null) NamespacedKey.minecraft(vanillaKey) else NamespacedKey(plugin, "super_" + a.key.key)
        m.addAttributeModifier(a, AttributeModifier(key, v, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND))
    }

    private fun superOf(it: ItemStack?): String? {
        if (it == null || !it.hasItemMeta()) return null
        return it.itemMeta.persistentDataContainer.get(tag, PersistentDataType.STRING)
    }

    private fun held(p: Player): Super? = superOf(p.inventory.itemInMainHand)?.let { supers[it] }

    /** Brings tools in the inventory up to date with their definition (name, lore, stats), keeping enchantments. */
    private fun refreshItems(p: Player) {
        val inv = p.inventory.contents
        for (i in inv.indices) {
            val old = inv[i] ?: continue
            val s = superOf(old)?.let { supers[it] } ?: continue
            val fresh = item(s)
            val m = fresh.itemMeta
            for ((ench, level) in old.enchantments) m.addEnchant(ench, level, true)
            fresh.itemMeta = m
            if (!fresh.isSimilar(old)) p.inventory.setItem(i, fresh)
        }
    }

    // --- Resource pack without restart --------------------------------------------------------------

    /** Sends the pack on disk (same id and url as server.properties) when it differs from what the server started with. */
    private fun pushPack(to: Collection<Player>, always: Boolean) {
        val sp = Bukkit.getServerResourcePack()
        if (sp == null || to.isEmpty()) return
        val hash = sha1(File("resourcepack", "supermann-heads.zip"))
        if (hash == null || (!always && hash.equals(sp.hash, ignoreCase = true))) return
        val req = ResourcePackRequest.resourcePackRequest()
            .packs(ResourcePackInfo.resourcePackInfo(sp.id, URI.create(Skins.packUrl(sp.url, hash)), hash))
            .replace(true).required(sp.isRequired).build()
        for (p in to) p.sendResourcePacks(req)
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        val p = e.player
        refreshItems(p)
        Bukkit.getScheduler().runTaskLater(plugin, Runnable { if (p.isOnline) pushPack(listOf(p), false) }, 60L)
    }

    // --- The bench ----------------------------------------------------------------------------------

    fun open(p: Player) {
        val h = Holder()
        h.inv = Bukkit.createInventory(h, 54, Component.text("Big Bench (5x5)"))
        draw(h)
        p.openInventory(h.inv)
    }

    private fun draw(h: Holder) {
        val pane = pane(Material.GRAY_STAINED_GLASS_PANE, " ", null, "")
        for (i in 0 until 54) if (!isGrid(i) && i != RESULT) h.inv.setItem(i, pane)
        h.inv.setItem(24, pane(Material.LIME_STAINED_GLASS_PANE, "→", "What you can make shows up on the right", ""))
        val list = approvedFamilies()
        val pages = maxOf(1, (list.size + ICONS.size - 1) / ICONS.size)
        h.page = Math.floorMod(h.page, pages)
        for (i in ICONS.indices) {
            val n = h.page * ICONS.size + i
            if (n >= list.size) break
            val s = list[n]
            val icon = item(s)
            val m = icon.itemMeta
            val lore = ArrayList(m.lore() ?: emptyList())
            lore.add(plainText("Click: puts the recipe in the grid", NamedTextColor.YELLOW))
            m.lore(lore)
            m.persistentDataContainer.remove(tag)
            m.persistentDataContainer.set(filler, PersistentDataType.STRING, s.id)
            if (s.tier != null) m.displayName(title(s.plain, s.color))
            icon.itemMeta = m
            h.inv.setItem(ICONS[i], icon)
        }
        h.inv.setItem(BOOK, pane(Material.BOOK, "Recipes", "Click to see them in chat", ""))
        if (pages > 1) {
            h.inv.setItem(PREV, pane(Material.ARROW, "← Previous page", "Page ${h.page + 1} of $pages", ""))
            h.inv.setItem(NEXT, pane(Material.ARROW, "Next page →", "Page ${h.page + 1} of $pages", ""))
        }
    }

    private fun pane(mat: Material, name: String, lore: String?, id: String): ItemStack {
        val it = ItemStack(mat)
        val m = it.itemMeta
        m.displayName(plainText(name, NamedTextColor.WHITE))
        if (lore != null) m.lore(listOf(plainText(lore, NamedTextColor.GRAY)))
        m.persistentDataContainer.set(filler, PersistentDataType.STRING, id)
        it.itemMeta = m
        return it
    }

    /** The recipe the grid matches (anywhere in the 5x5, also mirrored), or null. */
    private fun match(inv: Inventory): Super? {
        val g = Array(5) { arrayOfNulls<Material>(5) }
        for (i in 0 until 25) {
            val it = inv.getItem(GRID[i])
            g[i / 5][i % 5] = if (it == null || it.type.isAir || superOf(it) != null) null else norm(it.type)
        }
        val have = trim(g)
        for (s in approved()) {
            val want = Array(5) { r -> Array(5) { c -> s.keys[s.shape[r][c]] } }
            val t = trim(want)
            if (same(have, t) || same(have, mirror(t))) return s
        }
        return null
    }

    /** The finished tool, with the enchantments of any tool that went into it. */
    private fun result(inv: Inventory, s: Super): ItemStack {
        val out = item(s)
        val m = out.itemMeta
        var left = 0
        var tools = 0
        for (slot in GRID) {
            val it = inv.getItem(slot) ?: continue
            for ((ench, level) in it.enchantments) if (m.getEnchantLevel(ench) < level) m.addEnchant(ench, level, true)
            val d = it.itemMeta as? Damageable
            if (it.type == s.base && d != null) {
                left += it.type.maxDurability - d.damage
                tools++
            }
        }
        // Two worn tools give a worn long tool: durability is what was left in the tools that went in.
        if (s.tier != null && tools > 0 && m is Damageable) m.damage = maxOf(0, m.maxDamage - left * 2 / tools)
        out.itemMeta = m
        return out
    }

    private fun refresh(inv: Inventory) {
        Bukkit.getScheduler().runTask(plugin, Runnable {
            val s = match(inv)
            inv.setItem(RESULT, if (s == null) null else result(inv, s))
        })
    }

    @EventHandler(ignoreCancelled = true)
    fun onClick(e: InventoryClickEvent) {
        val h = e.view.topInventory.holder as? Holder ?: return
        val p = e.whoClicked as? Player ?: return
        val top = h.inv
        val raw = e.rawSlot
        if (e.action == InventoryAction.COLLECT_TO_CURSOR || e.click == ClickType.DOUBLE_CLICK) { e.isCancelled = true; return }
        if (raw >= 54) {                                            // the player's own inventory
            if (e.isShiftClick) {
                e.isCancelled = true
                val it = e.currentItem
                if (it == null || it.type.isAir) return
                for (slot in GRID) {
                    val g = top.getItem(slot)
                    if (g == null || g.type.isAir) { top.setItem(slot, it.clone()); e.currentItem = null; break }
                }
                refresh(top)
            }
            return
        }
        if (isGrid(raw)) { refresh(top); return }
        e.isCancelled = true
        if (raw == RESULT) { take(p, top, e.isShiftClick); return }
        if (raw == BOOK) { for (s in approvedFamilies()) recipe(p, s); return }
        if (raw == PREV || raw == NEXT) { h.page += if (raw == NEXT) 1 else -1; draw(h); return }
        val it = e.currentItem
        val id = if (it == null || !it.hasItemMeta()) null else it.itemMeta.persistentDataContainer.get(filler, PersistentDataType.STRING)
        val picked = if (id == null) null else supers[id]
        if (picked != null) best(p, picked.family)?.let { fill(p, top, it) }
    }

    private fun take(p: Player, top: Inventory, shift: Boolean) {
        val s = match(top) ?: return
        val out = result(top, s)
        if (shift) {
            for (left in p.inventory.addItem(out).values) p.world.dropItemNaturally(p.location, left)
        } else {
            if (!p.itemOnCursor.type.isAir) return
            p.setItemOnCursor(out)
        }
        for (slot in GRID) {
            val g = top.getItem(slot)
            if (g == null || g.type.isAir) continue
            g.amount -= 1
            top.setItem(slot, if (g.amount > 0) g else null)
        }
        p.playSound(p.location, Sound.BLOCK_SMITHING_TABLE_USE, 1f, 1f)
        p.playSound(p.location, Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.4f)
        p.sendMessage(Component.text("You made ${s.name}!", s.color))
        refresh(top)
    }

    /** The strongest material of a family the player has everything for, otherwise the weakest (to show the recipe). */
    private fun best(p: Player, family: String): Super? {
        var fallback: Super? = null
        var found: Super? = null
        for (s in supers.values) {
            if (s.family != family || !s.approved) continue
            if (fallback == null) fallback = s
            if (missing(p, s).isEmpty()) found = s
        }
        return found ?: fallback
    }

    private fun missing(p: Player, s: Super): List<String> {
        val need = LinkedHashMap<Material, Int>()
        for (row in s.shape) for (ch in row) if (ch != ' ') need.merge(s.keys.getValue(ch), 1, Int::plus)
        val missing = ArrayList<String>()
        for ((mat, n) in need) {
            var have = 0
            for (it in p.inventory.storageContents)
                if (it != null && norm(it.type) == mat && superOf(it) == null) have += it.amount
            if (have < n) missing.add("${n - have} ${pretty(mat)}")
        }
        return missing
    }

    /** Recipe click: moves what is in the grid back, then takes the ingredients from the inventory. */
    private fun fill(p: Player, top: Inventory, s: Super) {
        giveBack(p, top)
        val missing = missing(p, s)
        if (missing.isNotEmpty()) {
            recipe(p, s)
            p.sendMessage(Component.text("You are missing: " + missing.joinToString(", "), NamedTextColor.RED))
            refresh(top)
            return
        }
        for (r in 0 until 5) for (c in 0 until 5) {
            val ch = s.shape[r][c]
            if (ch == ' ') continue
            val mat = s.keys[ch]
            val inv = p.inventory.storageContents
            for (i in inv.indices) {
                val it = inv[i]
                if (it == null || norm(it.type) != mat || superOf(it) != null) continue
                val one = it.clone()
                one.amount = 1
                top.setItem(GRID[r * 5 + c], one)
                it.amount -= 1
                p.inventory.setItem(i, if (it.amount > 0) it else null)
                break
            }
        }
        refresh(top)
    }

    private fun recipe(p: Player, s: Super) {
        val sb = StringBuilder()
        for (row in s.shape) {
            sb.append("\n   ")
            for (ch in row) sb.append(if (ch == ' ') "·" else ch.toString()).append(' ')
        }
        val legend = StringBuilder("\n   ")
        for ((ch, mat) in s.keys) {
            val what = when {
                s.tier != null && mat == s.base -> pretty(s.base).replaceFirst(Regex("^\\w+ "), "") + " (same material)"
                s.tier != null && mat == norm(Material.matchMaterial(TIERS.getValue(s.tier)[1])) -> "the material (planks, stone, ingots, diamond …)"
                else -> pretty(mat)
            }
            legend.append(ch).append(" = ").append(what).append("  ")
        }
        if (s.tier != null) legend.append("\n   Comes in ")
            .append(supers.values.filter { it.family == s.family }.joinToString(", ") { it.tier.toString() })
        p.sendMessage(Component.text(s.plain + ":", s.color).append(Component.text(sb.toString() + legend, NamedTextColor.GRAY)))
    }

    private fun giveBack(p: Player, top: Inventory) {
        for (slot in GRID) {
            val it = top.getItem(slot)
            if (it == null || it.type.isAir) continue
            top.setItem(slot, null)
            for (left in p.inventory.addItem(it).values) p.world.dropItemNaturally(p.location, left)
        }
        top.setItem(RESULT, null)
    }

    @EventHandler(ignoreCancelled = true)
    fun onDrag(e: InventoryDragEvent) {
        val h = e.view.topInventory.holder as? Holder ?: return
        for (raw in e.rawSlots) if (raw < 54 && !isGrid(raw)) { e.isCancelled = true; return }
        refresh(h.inv)
    }

    @EventHandler
    fun onClose(e: InventoryCloseEvent) {
        val h = e.inventory.holder as? Holder ?: return
        val p = e.player as? Player ?: return
        giveBack(p, h.inv)
    }

    fun shutdown() {
        for (p in Pure.players()) if (p.openInventory.topInventory.holder is Holder) p.closeInventory()
    }

    // --- Abilities ----------------------------------------------------------------------------------

    private fun ready(p: Player, s: Super, i: Int, secs: Double): Boolean {
        val k = "${p.uniqueId}:${s.id}:$i"
        val now = System.currentTimeMillis()
        if ((cooldown[k] ?: 0L) > now) return false
        if (secs > 0) cooldown[k] = now + (secs * 1000).toLong()
        return true
    }

    /** Runs the abilities of a tool for one trigger. Returns true if any of them ran. */
    private fun fire(s: Super, trigger: String, c: Ctx): Boolean {
        var any = false
        for ((i, e) in s.abilities.withIndex()) {
            if (e.trigger != trigger) continue
            val min = if (trigger == "use") 0.4 else if (trigger == "hold" && e.type == "heal") 5.0 else 0.0
            if (!ready(c.p, s, i, maxOf(min, clamp(e.cooldown, 0.0, 600.0)))) continue
            try {
                if (apply(s, e, c)) any = true
            } catch (ex: RuntimeException) {
                plugin.logger.warning("Super tool ${s.id} ability ${e.type}: $ex")
            }
        }
        return any
    }

    private fun apply(s: Super, e: Ability, c: Ctx): Boolean {
        val p = c.p
        val w = p.world
        val at = c.at ?: p.eyeLocation.add(p.location.direction.multiply(2))
        val t = (c.target as? LivingEntity)?.takeIf { it !== p }
        val secs = clamp(if (e.seconds <= 0) 5.0 else e.seconds, 1.0, 60.0).toInt()
        when (e.type) {
            "harvest" -> {
                val b = c.block
                return b != null && SEED.containsKey(b.type) && harvest(p, b, clamp(e.strength, 1.0, 4.0).toInt())
            }
            "till" -> {
                val b = c.block
                return b != null && tillable(b) && till(b, clamp(e.strength, 1.0, 3.0).toInt())
            }
            "damage" -> {
                if (t == null) return false
                hurt(p, t, clamp(e.strength, 0.0, 20.0))
            }
            "sweep" -> {
                val r = clamp(e.strength, 1.0, 5.0)
                val mid = t?.location ?: at
                for (n in w.getNearbyEntities(mid, r, 2.0, r)) if (n is Enemy && n is LivingEntity && n !== t) hurt(p, n, 4.0)
                w.spawnParticle(Particle.SWEEP_ATTACK, mid.clone().add(0.0, 1.0, 0.0), 3, r / 2, 0.3, r / 2)
            }
            "effect" -> {
                val pt = potion(e.name) ?: return false
                val ts = if (t != null) listOf(t) else enemies(at, 4.0, p)
                if (ts.isEmpty()) return false
                for (le in ts) le.addPotionEffect(PotionEffect(pt, secs * 20, clamp(e.strength, 1.0, 5.0).toInt() - 1))
            }
            "self_effect" -> {
                val pt = potion(e.name) ?: return false
                val ticks = if (e.trigger == "hold") (if (pt == PotionEffectType.NIGHT_VISION) 300 else 40) else secs * 20
                p.addPotionEffect(PotionEffect(pt, ticks, clamp(e.strength, 1.0, 5.0).toInt() - 1, true, false, true))
            }
            "burn" -> {
                if (t == null) return false
                t.fireTicks = secs * 20
            }
            "freeze" -> {
                val ts = if (t != null) listOf(t) else enemies(at, 3.0, p)
                for (le in ts) {
                    le.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, secs * 20, 3))
                    le.freezeTicks = maxOf(le.maxFreezeTicks, secs * 20)
                }
                w.spawnParticle(Particle.SNOWFLAKE, at, 40, 1.0, 1.0, 1.0, 0.02)
            }
            "lightning" -> {
                val l = t?.location ?: at
                w.strikeLightningEffect(l)
                for (le in enemies(l, 2.5, p)) hurt(p, le, clamp(if (e.strength <= 1) 6.0 else e.strength, 0.0, 20.0))
            }
            "explosion" -> {
                val l = t?.location ?: at
                val r = clamp(e.strength, 1.0, 4.0)
                w.spawnParticle(if (r > 2) Particle.EXPLOSION_EMITTER else Particle.EXPLOSION, l, 1)
                w.playSound(l, Sound.ENTITY_GENERIC_EXPLODE, 1f, 1f)
                for (n in w.getNearbyEntities(l, r * 1.5, r * 1.5, r * 1.5)) {
                    if (n === p || n !is LivingEntity || n is Player) continue
                    hurt(p, n, r * 3)
                    n.velocity = n.location.toVector().subtract(l.toVector()).normalize().multiply(0.6 + r * 0.2).setY(0.5)
                }
            }
            "push" -> {
                val f = clamp(e.strength, 0.5, 4.0)
                val ts = if (t != null) listOf(t) else enemies(p.location, 5.0, p)
                for (le in ts)
                    le.velocity = le.location.toVector().subtract(p.location.toVector()).normalize().multiply(f).setY(0.3 + f * 0.1)
                if (ts.isEmpty()) return false
            }
            "pull" -> {
                val r = clamp(e.strength, 2.0, 16.0)
                val to = p.location
                for (n in w.getNearbyEntities(to, r, r, r)) {
                    val want = if (e.trigger == "hold") n is Item else (n is Enemy || n is Item)
                    if (!want || n === p) continue
                    val v = to.toVector().subtract(n.location.toVector())
                    if (v.lengthSquared() < 2) continue
                    n.velocity = v.normalize().multiply(if (n is Item) 0.5 else 1.0).setY(0.2)
                }
            }
            "blink" -> {
                val r = w.rayTraceBlocks(p.eyeLocation, p.location.direction, clamp(if (e.strength <= 1) 24.0 else e.strength, 4.0, 48.0))
                val hit = r?.hitBlock
                val to = if (hit != null) hit.getRelative(r.hitBlockFace ?: BlockFace.UP).location.add(0.5, 0.0, 0.5)
                    else p.eyeLocation.add(p.location.direction.multiply(clamp(e.strength, 4.0, 48.0)))
                if (!to.block.isPassable || !to.clone().add(0.0, 1.0, 0.0).block.isPassable) to.add(0.0, 1.0, 0.0)
                if (!to.block.isPassable) return false
                to.yaw = p.location.yaw
                to.pitch = p.location.pitch
                w.spawnParticle(Particle.PORTAL, p.location, 40, 0.4, 1.0, 0.4)
                p.teleport(to)
                p.fallDistance = 0f
                w.playSound(to, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1.2f)
            }
            "jump" -> {
                p.velocity = p.velocity.add(p.location.direction.multiply(0.4)).setY(clamp(e.strength, 0.5, 3.0))
                noFall[p.uniqueId] = System.currentTimeMillis() + 8000
                w.spawnParticle(Particle.CLOUD, p.location, 15, 0.3, 0.1, 0.3, 0.05)
            }
            "projectile" -> {
                val type: Class<out Projectile> = when (e.name.uppercase(Locale.ROOT)) {
                    "ARROW" -> Arrow::class.java
                    "SPECTRAL_ARROW" -> SpectralArrow::class.java
                    "WIND_CHARGE" -> WindCharge::class.java
                    "SMALL_FIREBALL", "FIREBALL" -> SmallFireball::class.java
                    "EGG" -> Egg::class.java
                    else -> Snowball::class.java
                }
                val pr: Projectile = p.launchProjectile(type, p.location.direction.multiply(clamp(e.strength, 0.5, 4.0)))
                if (pr is AbstractArrow) pr.pickupStatus = AbstractArrow.PickupStatus.DISALLOWED
                if (pr is Explosive) { pr.setIsIncendiary(false); pr.setYield(0f) }
                pr.persistentDataContainer.set(tag, PersistentDataType.STRING, s.id)
            }
            "heal" -> p.heal(clamp(e.strength, 0.5, 10.0) * 2)
            "freeze_water" -> {
                val r = clamp(e.strength, 1.0, 4.0).toInt()
                val feet = p.location.block.getRelative(BlockFace.DOWN)
                for (dx in -r..r) for (dz in -r..r) {
                    if (dx * dx + dz * dz > r * r) continue
                    val b = feet.getRelative(dx, 0, dz)
                    val lv = b.blockData as? Levelled
                    if (b.type == Material.WATER && lv != null && lv.level == 0 && b.getRelative(BlockFace.UP).type.isAir)
                        b.type = Material.FROSTED_ICE
                }
            }
            "particles" -> {
                val pt = particle(e.name) ?: return false
                val l = t?.location?.add(0.0, 1.0, 0.0) ?: if (e.trigger == "hold") p.location.add(0.0, 1.0, 0.0) else at
                w.spawnParticle(pt, l, clamp(e.strength, 1.0, 100.0).toInt(), 0.5, 0.5, 0.5, 0.02)
            }
            "sound" -> {
                val snd = Registry.SOUNDS.get(NamespacedKey.minecraft(e.name.lowercase(Locale.ROOT).replace("minecraft:", ""))) ?: return false
                w.playSound(t?.location ?: at, snd, 1f, clamp(e.strength, 0.5, 2.0).toFloat())
            }
            else -> return false            // area, tree, vein, smelt are handled where blocks break
        }
        return true
    }

    private fun hurt(p: Player, t: LivingEntity, dmg: Double) {
        if (dmg <= 0) return
        busy.add(p.uniqueId)
        try { t.damage(dmg, p) } finally { busy.remove(p.uniqueId) }
    }

    private fun harvest(p: Player, center: Block, r: Int): Boolean {
        var n = 0
        for (dx in -r..r) for (dz in -r..r) for (dy in -1..1) {
            val b = center.getRelative(dx, dy, dz)
            val seed = SEED[b.type] ?: continue
            val age = b.blockData as? Ageable ?: continue
            if (age.age < age.maximumAge) continue
            var replanted = false
            for (drop in b.getDrops(p.inventory.itemInMainHand, p)) {
                if (!replanted && drop.type == seed) { drop.amount -= 1; replanted = true }
                if (drop.amount > 0) b.world.dropItemNaturally(b.location.add(0.5, 0.3, 0.5), drop)
            }
            age.age = 0
            b.blockData = age
            n++
        }
        if (n > 0) {
            p.playSound(p.location, Sound.ITEM_CROP_PLANT, 1f, 0.8f)
            p.world.spawnParticle(Particle.HAPPY_VILLAGER, center.location.add(0.5, 1.0, 0.5), 30, r.toDouble(), 0.5, r.toDouble())
        }
        return n > 0
    }

    // --- Triggers -----------------------------------------------------------------------------------

    @EventHandler
    fun onInteract(e: PlayerInteractEvent) {
        if (e.action == Action.LEFT_CLICK_BLOCK) lastFace[e.player.uniqueId] = e.blockFace
        if (e.hand != EquipmentSlot.HAND || (e.action != Action.RIGHT_CLICK_BLOCK && e.action != Action.RIGHT_CLICK_AIR)) return
        val p = e.player
        val s = held(p) ?: return
        val b = e.clickedBlock
        val r = p.world.rayTrace(p.eyeLocation, p.location.direction, 48.0, FluidCollisionMode.NEVER, true, 0.3) { x -> x !== p && x is LivingEntity }
        val look = r?.hitEntity
        val at = r?.hitPosition?.toLocation(p.world) ?: p.eyeLocation.add(p.location.direction.multiply(20))
        val ran = fire(s, "use", Ctx(p, look, at, b ?: r?.hitBlock))
        if (ran && b != null && (SEED.containsKey(b.type) || s.has("harvest"))) e.isCancelled = true
    }

    private fun holdTick() {
        for (p in Pure.players()) {
            val s = held(p)
            if (s != null) fire(s, "hold", Ctx(p, null, p.location, null))
        }
        val now = System.currentTimeMillis()
        noFall.values.removeIf { it < now }
    }

    @EventHandler(ignoreCancelled = true)
    fun onFall(e: EntityDamageEvent) {
        val p = e.entity as? Player ?: return
        if (e.cause == EntityDamageEvent.DamageCause.FALL && (noFall[p.uniqueId] ?: 0L) > System.currentTimeMillis()) e.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    fun onHit(e: EntityDamageByEntityEvent) {
        val p = e.damager as? Player ?: return
        if (e.cause != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return
        val s = held(p)
        if (s == null || busy.contains(p.uniqueId)) return
        fire(s, "hit", Ctx(p, e.entity, e.entity.location, null))
    }

    @EventHandler
    fun onProjectile(e: ProjectileHitEvent) {
        val id = e.entity.persistentDataContainer.get(tag, PersistentDataType.STRING) ?: return
        val p = e.entity.shooter as? Player ?: return
        val s = supers[id] ?: return
        val hitEntity = e.hitEntity
        val hitBlock = e.hitBlock
        val at = hitEntity?.location ?: hitBlock?.location?.add(0.5, 1.0, 0.5) ?: e.entity.location
        fire(s, "impact", Ctx(p, hitEntity, at, hitBlock))
        if (e.entity is AbstractArrow) e.entity.remove()
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    fun onBreak(e: BlockBreakEvent) {
        val p = e.player
        val s = held(p)
        if (s == null || busy.contains(p.uniqueId)) return
        val b = e.block
        fire(s, "mine", Ctx(p, null, b.location.add(0.5, 0.5, 0.5), b))
        if (p.isSneaking) return
        val more = ArrayList<Block>()
        val tool = p.inventory.itemInMainHand
        for (ab in s.abilities) {
            if (ab.trigger != "mine") continue
            when (ab.type) {
                "area" -> {
                    if (!b.isPreferredTool(tool)) continue
                    val r = clamp(ab.strength, 1.0, 3.0).toInt()
                    val hard = b.type.hardness
                    val f = lastFace[p.uniqueId] ?: BlockFace.UP
                    for (a in -r..r) for (c in -r..r) {
                        if (a == 0 && c == 0) continue
                        val x = when (f) {
                            BlockFace.UP, BlockFace.DOWN -> b.getRelative(a, 0, c)
                            BlockFace.NORTH, BlockFace.SOUTH -> b.getRelative(a, c, 0)
                            else -> b.getRelative(0, c, a)
                        }
                        val h = x.type.hardness
                        if (x.type.isAir || h < 0 || h > hard + 3 || !x.isPreferredTool(tool) || x.state is Container) continue
                        more.add(x)
                    }
                }
                "tree" -> {
                    if (!Tag.LOGS.isTagged(b.type)) continue
                    val logs = Creator.connected(b, { x -> Tag.LOGS.isTagged(x.type) }, 512)
                    if (!Creator.naturalTree(b, logs)) continue
                    more.addAll(logs)
                    val log = b.type
                    val ground = b.getRelative(BlockFace.DOWN)
                    Bukkit.getScheduler().runTaskLater(plugin, Runnable { replant(b, ground, log) }, 2L)
                }
                "vein" -> {
                    val g = Creator.oreGroup(b.type)
                    if (g != null) more.addAll(Creator.connected(b, { x -> g == Creator.oreGroup(x.type) }, 64))
                }
            }
        }
        if (more.isEmpty()) return
        val id = s.id
        Bukkit.getScheduler().runTask(plugin, Runnable {
            busy.add(p.uniqueId)
            try {
                for (x in more) {
                    if (!p.isOnline || held(p)?.id != id) break
                    if (!x.type.isAir) p.breakBlock(x)
                }
            } finally {
                busy.remove(p.uniqueId)
            }
        })
    }

    @EventHandler(ignoreCancelled = true)
    fun onDrops(e: BlockDropItemEvent) {
        val s = held(e.player)
        if (s == null || !s.has("smelt")) return
        for (it in e.items) {
            val out = smelted(it.itemStack.type) ?: continue
            val n = out.clone()
            n.amount = it.itemStack.amount * out.amount
            it.itemStack = n
        }
    }

    private fun smelted(m: Material): ItemStack? {
        if (smeltCache.containsKey(m)) return smeltCache[m]
        var found: ItemStack? = null
        val probe = ItemStack(m)
        for (rec in Bukkit.recipeIterator()) {
            if (rec is FurnaceRecipe && rec.inputChoice.test(probe)) { found = rec.result; break }
        }
        smeltCache[m] = found
        return found
    }

    // --- Commands -----------------------------------------------------------------------------------

    private fun op(src: CommandSourceStack): Boolean {
        val sp = src.sender as? Player ?: return true
        if (sp.isOp) return true
        sp.sendMessage("Only ops can do that.")
        return false
    }

    private fun ids(args: Array<String>, all: Boolean): Collection<String> {
        val q = if (args.isEmpty()) "" else args[args.size - 1].lowercase(Locale.ROOT)
        return families().filter { (all || !it.approved) && it.family.startsWith(q) }.map { it.family }
    }

    fun register(r: Commands) {
        r.register("givesuper", "Gives a super tool from the Big Bench (op only): /givesuper <tool|all> [player]", object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) {
                if (!op(src)) return
                val want = if (args.isNotEmpty()) Wand.ascii(args[0].lowercase(Locale.ROOT)) else ""
                val one = supers[want] ?: family(want)
                val list = if (want == "all") approvedFamilies() else listOfNotNull(one)
                if (list.isEmpty()) { src.sender.sendMessage("Usage: givesuper <" + supers.keys.joinToString("|") + "|all> [player]"); return }
                val t = if (args.size > 1) Bukkit.getPlayerExact(args[1]) else src.executor as? Player
                if (t == null) { src.sender.sendMessage(if (args.size > 1) "Player not found: " + args[1] else "Usage: givesuper <tool> <player>"); return }
                for (s in list) t.inventory.addItem(item(s))
                t.sendMessage("You got " + list.joinToString(", ") { it.name } + "!")
                if (t != src.sender) src.sender.sendMessage("Gave ${t.name} ${list.size} super tool(s).")
            }

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> {
                if (args.size >= 2) return Pure.players().map { it.name }
                val q = if (args.isEmpty()) "" else args[0].lowercase(Locale.ROOT)
                val out = ArrayList(ids(args, true))
                for (k in supers.keys) if (k.startsWith(q) && !out.contains(k)) out.add(k)
                out.add("all")
                return out
            }
        })
        r.register("superreload", "Reloads the super tools and sends the new resource pack (op only)", BasicCommand { src, _ ->
            if (!op(src)) return@BasicCommand
            val msg = load()
            for (p in Pure.players()) refreshItems(p)
            pushPack(Pure.players(), true)
            src.sender.sendMessage("$msg. The resource pack was sent to everyone online.")
            for (p in Pure.players()) (p.openInventory.topInventory.holder as? Holder)?.let { draw(it) }
        })
        r.register("superlist", "Lists all super tools and whether they are approved", BasicCommand { src, _ ->
            val sb = StringBuilder("Super tools (${families().size}):")
            for (s in families())
                sb.append("\n ").append(if (s.approved) "[ok] " else "[waiting] ").append(s.family).append(" – ").append(s.plain)
                    .append(" (made by ").append(s.madeBy).append(")")
            src.sender.sendMessage(sb.toString())
        })
        r.register("superapprove", "Approves a new super tool so it can be made in the Big Bench (op only)", object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) {
                if (!op(src)) return
                if (args.isEmpty() || !File(dir, args[0].lowercase(Locale.ROOT) + ".json").isFile) {
                    src.sender.sendMessage("Usage: superapprove <id>. Waiting: " + ids(emptyArray(), false).joinToString(", "))
                    return
                }
                val id = args[0].lowercase(Locale.ROOT)
                val f = File(dir, "$id.json")
                try {
                    val o = JsonParser.parseString(Files.readString(f.toPath(), StandardCharsets.UTF_8)).asJsonObject
                    o.addProperty("approved", true)
                    Files.writeString(f.toPath(), GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(o), StandardCharsets.UTF_8)
                } catch (ex: IOException) {
                    src.sender.sendMessage("Could not approve: " + ex.message)
                    return
                } catch (ex: RuntimeException) {
                    src.sender.sendMessage("Could not approve: " + ex.message)
                    return
                }
                load()
                val fam = family(id)
                if (fam != null) Bukkit.broadcast(Component.text("New super tool in the Big Bench: ${fam.plain}! /bb", fam.color))
            }

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> = ids(args, false)
        })
        r.register("superdelete", "Removes a super tool from the Big Bench (op only, the file moves to supers/deleted/)", object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) {
                if (!op(src)) return
                val id = if (args.isNotEmpty()) args[0].lowercase(Locale.ROOT) else ""
                val f = File(dir, "$id.json")
                if (!f.isFile) { src.sender.sendMessage("Usage: superdelete <id>"); return }
                val trash = File(dir, "deleted")
                trash.mkdirs()
                if (!f.renameTo(File(trash, "$id-${System.currentTimeMillis()}.json"))) {
                    src.sender.sendMessage("Could not move the file.")
                    return
                }
                src.sender.sendMessage("Removed $id. ${load()}.")
            }

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> = ids(args, true)
        })
    }

    companion object {
        private val GRID = IntArray(25) { (it / 5) * 9 + it % 5 + 1 }
        private const val RESULT = 25
        private val ICONS = intArrayOf(0, 9, 18, 27, 36, 8, 17, 26, 35, 44)
        private const val PREV = 45
        private const val BOOK = 49
        private const val NEXT = 53
        private val TIER_SUFFIX = Regex(" \\(.*\\)$")
        private val ID = Regex("[a-z0-9_]{2,32}")

        @JvmField val TOOLS: Map<String, String> = mapOf("sword" to "SWORD", "axe" to "AXE", "pickaxe" to "PICKAXE", "shovel" to "SHOVEL", "hoe" to "HOE")

        /** Materials a tool can come in: prefix of the vanilla tool and the material itself (for "@material"). */
        @JvmField val TIERS: Map<String, Array<String>> = linkedMapOf(
            "wood" to arrayOf("WOODEN", "OAK_PLANKS"),
            "stone" to arrayOf("STONE", "COBBLESTONE"),
            "copper" to arrayOf("COPPER", "COPPER_INGOT"),
            "iron" to arrayOf("IRON", "IRON_INGOT"),
            "gold" to arrayOf("GOLDEN", "GOLD_INGOT"),
            "diamond" to arrayOf("DIAMOND", "DIAMOND"),
            "netherite" to arrayOf("NETHERITE", "NETHERITE_INGOT"),
        )

        /** Ability types and which triggers they make sense for; documented for Codex in chatbro.py. */
        @JvmField val ABILITIES: Set<String> = setOf("area", "tree", "vein", "smelt", "harvest", "till", "damage", "sweep", "effect",
            "self_effect", "burn", "freeze", "lightning", "explosion", "push", "pull", "blink", "jump", "projectile", "heal",
            "freeze_water", "particles", "sound")
        @JvmField val TRIGGERS: Set<String> = setOf("mine", "hit", "use", "hold", "impact")

        /** Shipped in the jar under supers/; listed first in the bench. */
        private val BUILTIN = listOf("longsword", "bigpickaxe", "bigshovel", "giantaxe", "greatscythe")

        private val SEED: Map<Material, Material> = mapOf(Material.WHEAT to Material.WHEAT_SEEDS,
            Material.CARROTS to Material.CARROT, Material.POTATOES to Material.POTATO,
            Material.BEETROOTS to Material.BEETROOT_SEEDS, Material.NETHER_WART to Material.NETHER_WART)

        private fun num(o: JsonObject?, k: String, def: Double): Double =
            if (o != null && o.has(k) && o.get(k).isJsonPrimitive) o.get(k).asDouble else def

        private fun str(o: JsonObject?, k: String, def: String): String =
            if (o != null && o.has(k) && o.get(k).isJsonPrimitive) o.get(k).asString else def

        private fun clamp(v: Double, lo: Double, hi: Double): Double = if (v.isNaN()) lo else maxOf(lo, minOf(hi, v))

        private fun plainText(s: String, color: TextColor): Component = Component.text(s, color).decoration(TextDecoration.ITALIC, false)

        private fun title(s: String, color: TextColor): Component = plainText(s, color).decoration(TextDecoration.BOLD, true)

        private fun pretty(m: Material): String = m.name.lowercase(Locale.ROOT).replace('_', ' ')

        /** Same-kind materials count as one in recipes: any planks, any stone that makes stone tools. */
        private fun norm(m: Material?): Material? = when {
            m == null -> null
            Tag.PLANKS.isTagged(m) -> Material.OAK_PLANKS
            m == Material.BLACKSTONE || m == Material.COBBLED_DEEPSLATE -> Material.COBBLESTONE
            else -> m
        }

        private fun parse(o: JsonObject): List<Super> {
            val id = str(o, "id", "").lowercase(Locale.ROOT)
            require(ID.matches(id)) { "invalid id \"$id\"" }
            val kind = TOOLS[str(o, "tool", "")] ?: throw IllegalArgumentException("tool must be one of " + TOOLS.keys)
            val color: TextColor = TextColor.fromHexString(str(o, "color", "#FFFFFF")) ?: NamedTextColor.WHITE
            val rows = o.getAsJsonArray("recipe")
            require(rows != null && rows.size() == 5) { "recipe must have 5 rows" }
            val shape = Array(5) { i ->
                val r = rows.get(i).asString
                require(r.length == 5) { "row ${i + 1} of the recipe must have 5 characters" }
                r
            }
            val tiers = ArrayList<String>()
            if (o.has("materials")) for (e in o.getAsJsonArray("materials")) {
                val t = Wand.ascii(e.asString.lowercase(Locale.ROOT))
                require(TIERS.containsKey(t)) { "unknown material \"$t\", use " + TIERS.keys }
                if (!tiers.contains(t)) tiers.add(t)
            }
            val tiered = tiers.isNotEmpty()
            if (!tiered) tiers.add("netherite")
            val lore = ArrayList<String>()
            if (o.has("description")) for (e in o.getAsJsonArray("description")) lore.add(e.asString)
            val st = if (o.has("stats")) o.getAsJsonObject("stats") else null
            val abilities = ArrayList<Ability>()
            if (o.has("abilities")) for (e in o.getAsJsonArray("abilities")) {
                val a = e.asJsonObject
                val ab = Ability(str(a, "trigger", ""), str(a, "type", ""), num(a, "strength", 1.0), num(a, "seconds", 0.0),
                    str(a, "name", ""), num(a, "cooldown", 0.0))
                require(TRIGGERS.contains(ab.trigger) && ABILITIES.contains(ab.type)) { "unknown ability ${ab.trigger}/${ab.type}" }
                abilities.add(ab)
            }
            val name = str(o, "name", id)
            val ok = o.has("approved") && o.get("approved").asBoolean
            val by = str(o, "made_by", "?")
            val out = ArrayList<Super>()
            for (t in tiers) {
                val tier = TIERS.getValue(t)
                val base = Material.matchMaterial(tier[0] + "_" + kind) ?: continue
                val keys = LinkedHashMap<Char, Material>()
                for (e in o.getAsJsonArray("ingredients")) {
                    val k = e.asJsonObject
                    val ch = str(k, "char", "")
                    val mat = str(k, "material", "")
                    val m = when {
                        mat.equals("@tool", ignoreCase = true) -> base
                        mat.equals("@material", ignoreCase = true) -> Material.matchMaterial(tier[1])
                        else -> Material.matchMaterial(mat)
                    }
                    if (ch.length != 1 || ch == " " || m == null || !m.isItem || m.isAir) throw IllegalArgumentException("invalid ingredient $k")
                    keys[ch[0]] = norm(m)!!
                }
                var filled = 0
                for (r in shape) for (ch in r) {
                    if (ch == ' ') continue
                    require(keys.containsKey(ch)) { "character \"$ch\" in the recipe has no ingredient" }
                    filled++
                }
                require(filled >= 2) { "the recipe needs at least 2 ingredients" }
                // Tiered tools: damage/speed are added to what the vanilla tool of that material has.
                val damage = if (tiered) clamp(num(st, "bonus_damage", 0.0), -5.0, 10.0) else clamp(num(st, "damage", 7.0), 1.0, 20.0)
                val speed = if (tiered) clamp(num(st, "bonus_speed", 0.0), -2.0, 2.0) else clamp(num(st, "speed", 1.2), 0.5, 4.0)
                out.add(Super(if (tiered) id + "_" + t else id, id, if (tiered) t else null, if (tiered) "$name ($t)" else name, color, base,
                    shape, keys, lore, damage, speed, clamp(num(st, "reach", 0.0), 0.0, 4.0), clamp(num(st, "block_reach", 0.0), 0.0, 3.0),
                    abilities, ok, by))
            }
            return out
        }

        private fun sha1(f: File): String? = try {
            FileInputStream(f).use { input ->
                val md = MessageDigest.getInstance("SHA-1")
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }
        } catch (ex: Exception) {
            null
        }

        private fun isGrid(raw: Int): Boolean = GRID.contains(raw)

        private fun trim(g: Array<Array<Material?>>): Array<Array<Material?>> {
            var r0 = 5
            var r1 = -1
            var c0 = 5
            var c1 = -1
            for (r in g.indices) for (c in g[r].indices) if (g[r][c] != null) {
                r0 = minOf(r0, r); r1 = maxOf(r1, r); c0 = minOf(c0, c); c1 = maxOf(c1, c)
            }
            if (r1 < 0) return emptyArray()
            return Array(r1 - r0 + 1) { r -> Array(c1 - c0 + 1) { c -> g[r + r0][c + c0] } }
        }

        private fun mirror(g: Array<Array<Material?>>): Array<Array<Material?>> =
            Array(g.size) { r -> Array(g[r].size) { c -> g[r][g[r].size - 1 - c] } }

        private fun same(a: Array<Array<Material?>>, b: Array<Array<Material?>>): Boolean {
            if (a.isEmpty() || a.size != b.size || a[0].size != b[0].size) return false
            for (r in a.indices) for (c in a[r].indices) if (a[r][c] != b[r][c]) return false
            return true
        }

        private fun potion(n: String?): PotionEffectType? =
            if (n.isNullOrBlank()) null else Registry.MOB_EFFECT.get(NamespacedKey.minecraft(n.lowercase(Locale.ROOT).replace("minecraft:", "")))

        /** Particles that need extra data (dust, block, item) are not allowed. */
        private fun particle(n: String): Particle? = try {
            val p = Particle.valueOf(n.uppercase(Locale.ROOT).replace("MINECRAFT:", ""))
            if (p.dataType == Void::class.java) p else null
        } catch (ex: IllegalArgumentException) {
            null
        }

        private fun enemies(l: Location, r: Double, p: Player): List<LivingEntity> {
            val out = ArrayList<LivingEntity>()
            for (n in l.world.getNearbyEntities(l, r, r, r)) if (n is Enemy && n is LivingEntity && n !== p) out.add(n)
            return out
        }

        private fun tillable(b: Block): Boolean {
            val m = b.type
            return (m == Material.DIRT || m == Material.GRASS_BLOCK || m == Material.DIRT_PATH || m == Material.COARSE_DIRT) &&
                b.getRelative(BlockFace.UP).type.isAir
        }

        private fun till(center: Block, r: Int): Boolean {
            for (dx in -r..r) for (dz in -r..r) {
                val b = center.getRelative(dx, 0, dz)
                if (tillable(b)) b.type = if (b.type == Material.COARSE_DIRT) Material.DIRT else Material.FARMLAND
            }
            return true
        }

        private fun replant(at: Block, ground: Block, log: Material) {
            if (!at.type.isAir || !Tag.DIRT.isTagged(ground.type)) return
            val n = log.name
            if (n.startsWith("STRIPPED_")) return
            val sap = if (n == "MANGROVE_LOG") Material.MANGROVE_PROPAGULE else Material.matchMaterial(n.replace("_LOG", "_SAPLING"))
            if (sap != null && sap.isBlock) at.type = sap
        }
    }
}
