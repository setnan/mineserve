package dev.etnan.creator

import io.papermc.paper.command.brigadier.Commands
import java.util.Locale
import java.util.UUID
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.entity.Enemy
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType

/**
 * Magic Wand: a craftable wand (blaze rods, diamonds, eye of ender) with spells chosen by /wand <spell> (alias /wa).
 * Right-click casts, sneak + right-click opens the spell grid (most used first), sneak + scroll steps through the
 * choices of the spell, or through the spells.
 *
 * This class listens and casts. The rest of the wand lives beside it: WandSpells (the table of spells), WandItem (the
 * item and what is kept on it), WandAim (what it points at), WandCommands (/wand, /clones, /givewand), WandBuild (floor,
 * wall, sow, duplicate, undo), WandCharms (the small spells) and one class for each of the bigger spells.
 */
class Wand(private val plugin: JavaPlugin) : Listener {
    private val nature = WandNature()
    private val wand = WandItem(plugin, nature)
    private val clones = Clones(plugin)
    val possession = Possession(plugin)                              // also used by the crowned pig in Haven
    private val apport = Apport(plugin)
    private val rift = Rift(plugin)
    private val rewinder = Rewind(plugin)
    private val soar = Soar(plugin) { wand.holds(it) }
    private val mobs = WandMobs(plugin)
    private val foodRain = FoodRain(plugin)
    private val northernLights = NorthernLights(plugin)
    private val statue = Statue(plugin, mobs::petLoaded)
    private val mobEgg = MobEgg(plugin, mobs::petLoaded)
    private val transform = Transform(plugin, mobs::petLoaded)
    private val landform = Landform(plugin, mobs::petLoaded)
    private val terrain = Terrain(plugin)
    private val wonders = Wonders(plugin, terrain)
    private val pocket = Pocket(plugin, terrain)
    private val mobSkin = MobSkin(plugin)
    private val mobFun = MobFun(plugin) { possession.isBody(it) || statue.isPart(it) || mobSkin.isFigure(it) }
    private val water = WaterMagic()
    private val elementals = Elementals(plugin, statue)

    private val aim = WandAim(plugin, { possession.isBody(it) || mobSkin.isFigure(it) }, { statue.isPart(it) })
    private val build = WandBuild(aim, rewinder, wand.helperKey)
    private val charms = WandCharms(plugin, aim, mobs)
    private val commands: WandCommands = WandCommands(wand, nature, apport, mobSkin, rift, clones, build, ::openMenu)
    private val spellMenu: SpellMenu = SpellMenu(
        { LinkedHashMap(WandSpells.SPELLS) },
        { p -> p.inventory.itemInMainHand.let { if (wand.isWand(it)) wand.modeOf(it) else null } },
        ::choose, ::usesOf, commands::optionsFor,
        { p, spell, args ->
            if (wand.holds(p)) {
                wand.setMode(p.inventory.itemInMainHand, spell)
                p.performCommand("wand $args")
            } else p.sendMessage("Hold the wand to choose.")
        },
        NamespacedKey(plugin, "wand_stars"))

    private val isBody: (Entity) -> Boolean = { possession.isBody(it) }
    private val usesKey = NamespacedKey(plugin, "wand_uses")
    private val roleKey = NamespacedKey(plugin, "haven_role")
    private val lastStep = HashMap<UUID, Long>()
    private val lightAt = HashMap<UUID, Block>()

    init {
        val pm = Bukkit.getPluginManager()
        for (l in listOf(clones, rewinder, rift, soar, possession, statue, mobFun, mobSkin, pocket, mobEgg, spellMenu, elementals, mobs))
            pm.registerEvents(l, plugin)
        val r = ShapedRecipe(wand.recipeKey, wand.item("floor"))
        r.shape(" DE", " BD", "B  ")
        r.setIngredient('E', Material.ENDER_EYE)
        r.setIngredient('D', Material.DIAMOND)
        r.setIngredient('B', Material.BLAZE_ROD)
        Bukkit.removeRecipe(wand.recipeKey)
        Bukkit.addRecipe(r)
        for (p in Pure.players()) p.discoverRecipe(wand.recipeKey)
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { lightTick() }, 20L, 5L)
    }

    fun register(r: Commands) = commands.register(r)

    private fun openMenu(p: Player) { spellMenu.open(p) }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        e.player.discoverRecipe(wand.recipeKey)
        for (it in e.player.inventory.contents) wand.migrate(it)
        for (it in e.player.enderChest.contents) wand.migrate(it)
    }

    // --- Choosing -----------------------------------------------------------------------------------

    /** How often p has cast each spell, kept on the player ("floor=12;tree=3"). */
    private fun usesOf(p: Player): MutableMap<String, Int> {
        val m = HashMap<String, Int>()
        val s = p.persistentDataContainer.get(usesKey, PersistentDataType.STRING)
        if (s.isNullOrEmpty()) return m
        for (part in s.split(';')) {
            val i = part.indexOf('=')
            if (i > 0) part.substring(i + 1).toIntOrNull()?.let { m[part.substring(0, i)] = it }
        }
        return m
    }

    private fun countUse(p: Player, spell: String) {
        val m = usesOf(p)
        m.merge(spell, 1, Int::plus)
        p.persistentDataContainer.set(usesKey, PersistentDataType.STRING, m.entries.joinToString(";") { "${it.key}=${it.value}" })
    }

    /** The spell menu chose a spell for the wand in hand. */
    private fun choose(p: Player, spell: String) {
        val h = p.inventory.itemInMainHand
        if (!wand.isWand(h)) { p.sendMessage("Hold the wand to choose a spell."); return }
        wand.setMode(h, spell)
        p.sendActionBar(loud(spell).append(Component.text(" – " + WandSpells.describe(spell), NamedTextColor.GOLD)))
        p.playSound(p.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.5f)
    }

    @EventHandler
    fun onUse(e: PlayerInteractEvent) {
        if (e.action != Action.RIGHT_CLICK_AIR && e.action != Action.RIGHT_CLICK_BLOCK) return
        val w = e.item
        if (e.hand != EquipmentSlot.HAND || w == null || !wand.isWand(w)) return
        e.isCancelled = true
        use(e.player, w)
    }

    /** Right-clicking a mob up close (no air/block click then) casts too, so the wand works on helpers and animals next to you. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onUseEntity(e: PlayerInteractEntityEvent) {
        val w = e.player.inventory.itemInMainHand
        if (e.hand != EquipmentSlot.HAND || !wand.isWand(w)) return
        e.isCancelled = true
        use(e.player, w)
    }

    private fun use(p: Player, w: ItemStack) {
        val mode = wand.modeOf(w)
        if (p.isSneaking) spellMenu.open(p)                  // sneak + right-click: the spell grid
        else tryCast(p, mode)
    }

    /** "◀ before   NOW   after ▶" for place i of n in a list. */
    private fun wheel(before: String, now: String, after: String): Component =
        Component.text("◀ $before   ", NamedTextColor.GRAY).append(loud(now)).append(Component.text("   $after ▶", NamedTextColor.GRAY))

    private fun loud(s: String): Component = Component.text(s.uppercase(Locale.ROOT), NamedTextColor.GOLD, TextDecoration.BOLD)

    /**
     * Moves the wand dir spells on (-1 = back) and shows "◀ before   SPELL   after ▶"; when the player stops for a
     * moment, the action bar shows what the spell does.
     */
    private fun step(p: Player, w: ItemStack, dir: Int) {
        val keys = WandSpells.SPELLS.keys.toList()
        val n = keys.size
        val i = Math.floorMod(keys.indexOf(wand.modeOf(w)) + dir, n)
        val cur = keys[i]
        wand.setMode(w, cur)
        p.sendActionBar(wheel(keys[Math.floorMod(i - 1, n)], cur, keys[(i + 1) % n]))
        p.playSound(p.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.5f, 1.2f + 0.8f * i / n)
        val at = System.currentTimeMillis()
        lastStep[p.uniqueId] = at
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (!p.isOnline || lastStep[p.uniqueId] != at) return@Runnable
            val h = p.inventory.itemInMainHand
            if (wand.isWand(h) && wand.modeOf(h) == cur) p.sendActionBar(Component.text(cur + " – " + WandSpells.describe(cur), NamedTextColor.GOLD))
        }, 16L)
    }

    /**
     * Sneak + scroll while holding the wand goes through the choices of its spell (down = next, up = back), or, for a
     * spell with no choices, changes the spell; the wand stays in hand.
     * While soaring, scroll without sneaking sets the speed (up = faster).
     */
    @EventHandler(ignoreCancelled = true)
    fun onScroll(e: PlayerItemHeldEvent) {
        val p = e.player
        val flying = soar.isSoaring(p)
        if (!p.isSneaking && !flying) return
        val w = p.inventory.getItem(e.previousSlot)
        if (w == null || !wand.isWand(w)) return
        var d = e.newSlot - e.previousSlot
        if (d > 4) d -= 9 else if (d < -4) d += 9             // 8 -> 0 is one step down, 0 -> 8 one step up
        if (Math.abs(d) != 1) return                           // a number key, not the wheel: the slot changes as usual
        e.isCancelled = true
        if (flying && !p.isSneaking) soar.changeSpeed(p, -d)   // soaring: wheel up = faster
        else if (!stepOption(p, w, d)) step(p, w, d)
    }

    /** Sneak + scroll on a spell with no choices: the spells of its part of the menu (Size: big, small, normal). */
    private fun stepSibling(p: Player, w: ItemStack, mode: String, dir: Int): Boolean {
        val (group, list) = spellMenu.siblings(mode) ?: return false
        val n = list.size
        if (n < 2) return false
        val i = Math.floorMod(list.indexOf(mode) + dir, n)
        wand.setMode(w, list[i])
        p.sendActionBar(Component.text("$group:  ", NamedTextColor.GRAY)
            .append(wheel(list[Math.floorMod(i - 1, n)], list[i], list[(i + 1) % n]))
            .append(Component.text("   ${i + 1}/$n", NamedTextColor.DARK_GRAY)))
        p.playSound(p.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.5f, 1.2f + 0.6f * i / n)
        return true
    }

    /**
     * Sneak + scroll on a spell with choices goes through its choices (statue: the stones, skin: the skins, tree: the
     * trees …; a spell whose only choice is its size: the radius). False when the spell has none.
     */
    private fun stepOption(p: Player, w: ItemStack, dir: Int): Boolean {
        val mode = wand.modeOf(w)
        val all = commands.optionsFor(p, mode)
        var opts = all.filter { !it[0].startsWith("radius ") && (mode != "statue" || it[0] in Statue.SUGGESTED) }
        if (opts.isEmpty()) opts = all
        if (opts.isEmpty()) return stepSibling(p, w, mode, dir)
        val n = opts.size
        val now = opts.indexOfFirst { it[2] == "1" }
        val i = if (now < 0) 0 else Math.floorMod(now + dir, n)
        fun label(o: Array<String>): String = o[0].replace('_', ' ')
        p.performCommand("wand " + opts[i][1])
        p.sendActionBar(Component.text("$mode:  ", NamedTextColor.GRAY)
            .append(wheel(label(opts[Math.floorMod(i - 1, n)]), label(opts[i]), label(opts[(i + 1) % n])))
            .append(Component.text("   ${i + 1}/$n", NamedTextColor.DARK_GRAY)))
        p.playSound(p.location, Sound.UI_BUTTON_CLICK, 0.4f, 1.2f + 0.6f * i / n)
        return true
    }

    // --- Casting ------------------------------------------------------------------------------------

    /** Casts with effects and error handling. No cooldown. */
    private fun tryCast(p: Player, mode: String) {
        val ok = try {
            cast(p, mode)
        } catch (ex: RuntimeException) {
            plugin.logger.warning("Magic Wand $mode: $ex")
            p.sendMessage("The spell failed.")
            false
        }
        if (!ok) return
        countUse(p, mode)                                      // the menu puts the most used first
        val eye = p.eyeLocation
        p.world.spawnParticle(Particle.FLAME, eye.add(eye.direction.multiply(0.8)), 6, 0.1, 0.1, 0.1, 0.02)
        p.playSound(p.location, Sound.ENTITY_EVOKER_CAST_SPELL, 0.6f, 1.4f)
    }

    private fun no(p: Player, text: String, color: NamedTextColor = NamedTextColor.GOLD): Boolean {
        p.sendActionBar(Component.text(text, color))
        return false
    }

    /** A spell that gives back what it changed (null: it did nothing): kept for /wand undo and for rewind. */
    private fun changed(p: Player, u: List<Array<Any>>?, evenEmpty: Boolean = false): Boolean {
        if (u == null) return false
        if (evenEmpty || u.isNotEmpty()) build.remember(p, ArrayList(u))
        return true
    }

    private fun cast(p: Player, mode: String): Boolean {
        if (mode in WandSpells.AT_SOMETHING) {                 // pointed at the Lion: nothing happens
            val hit = aim.pointed(p)
            if (hit != null && aim.beyond(p, hit)) return false
            if (hit != null && (mode == "disarm" || mode == "ride" || mode == "fetch")) {
                val role = hit.persistentDataContainer.get(roleKey, PersistentDataType.STRING)
                if (role == "angel" || role == "builder")      // big, small and lift are fine; these are not
                    return no(p, (if (role == "angel") "An angel" else "A builder") + " is not yours to " + mode)
            }
        }
        if (mode == "fire" && p.world.name.lowercase(Locale.ROOT).endsWith("_haven")) return no(p, "No fire in Haven")
        if ((mode == "biome" || mode == "grow") && (LavaRise.isLava(p.world) || WinterGame.isWinter(p.world)))
            return no(p, "Nature does not listen to the wand here")
        if (mode == "foodrain" && (LavaRise.isLava(p.world) || WinterGame.isWinter(p.world))) return no(p, "No food falls from the sky here")
        val radius = wand.radius(p)
        return when (mode) {
            "biome" -> changed(p, nature.changeBiome(p, nature.biome(wand.biomeOf(p.inventory.itemInMainHand.itemMeta)) ?: return false))
            "grow" -> changed(p, nature.grow(p))
            "floor" -> build.floor(p)
            "wall" -> build.wall(p)
            "sow" -> build.sow(p)
            "duplicate" -> build.duplicate(p)
            "friendly", "hostile" -> charms.morph(p, mode == "friendly")
            "outfit" -> charms.outfit(p)
            "big", "small" -> charms.resize(p, mode == "big")
            "normal" -> charms.normal(p)
            "blink" -> charms.blink(p)
            "lift" -> charms.lift(p)
            "fetch" -> charms.fetch(p)
            "freeze" -> charms.freeze(p)
            "disarm" -> charms.disarm(p)
            "shield" -> charms.shield(p)
            "guardian" -> charms.guardian(p)
            "radar" -> charms.radar(p)
            "reveal" -> charms.reveal(p)
            "open" -> charms.open(p)
            "water", "fire" -> charms.pour(p, mode == "water")
            "repair" -> charms.repair(p)
            "day" -> charms.day(p)
            "weather" -> charms.weather(p, wand.text(p, wand.weatherKey, WandCharms.DEFAULT_WEATHER))
            "aurora" -> northernLights.toggle(p)
            "foodrain" -> foodRain.cast(p, wand.text(p, wand.foodKey, FoodRain.DEFAULT))
            "morph" -> mobs.morph(p, aim.living(p, 32.0, false) ?: return no(p, "Point at a mob", NamedTextColor.RED),
                wand.text(p, wand.morphKey, WandMobs.DEFAULT_MORPH))
            "variant", "gold", "zombify", "tame", "ally", "pet", "ride" -> {
                val t = aim.living(p, 32.0, false) ?: return no(p, "Point at a mob", NamedTextColor.RED)
                when (mode) {
                    "variant" -> mobs.variant(p, t)
                    "gold" -> mobs.gold(p, t)
                    "zombify" -> mobs.zombify(p, t)
                    "tame" -> mobs.tame(p, t)
                    "ally" -> mobs.ally(p, t)
                    "pet" -> mobs.pet(p, t)
                    else -> mobs.ride(p, t)
                }
            }
            "apport" -> apport.send(p, aim.living(p, 64.0, false), wand.text(p, wand.apportKey), isBody)
            "soar" -> soar.cast(p)
            "scare", "dance", "conga", "bounce" -> mobFun.cast(p, mode)
            "pinata" -> mobFun.pinata(p, aim.living(p, 32.0, false))
            "rewind" -> {
                val u = rewinder.cast(p, radius, wand.text(p, wand.rewindKey, Rewind.DEFAULT)) ?: return false
                build.rememberUnwritten(p, ArrayList(u))       // not in the journal: rewinding is not a change to rewind
                true
            }
            "pocket" -> pocket.cast(p, radius)
            "egg" -> mobEgg.cast(p, aim.living(p, 32.0, false), isBody)
            in TERRAIN -> {
                rewinder.guard(p, radius + if (mode == "volcano") 16 else 4)
                changed(p, terrain.cast(p, mode, radius, wand.text(p, wand.seasonKey, "winter"), wand.text(p, wand.bridgeKey, "stone")))
            }
            in WONDERS -> {
                if (mode in WandSpells.GUARDED) rewinder.guard(p, radius + 4)
                changed(p, wonders.cast(p, mode, radius, if (mode == "herd") aim.living(p, 48.0, false) else null))
            }
            "waterfall" -> {
                val f = wand.text(p, wand.fallKey, "water:9").split(":")
                rewinder.guard(p, 16)
                changed(p, water.waterfall(p, f[0] == "lava", if (f.size > 1) f[1].toInt() else 9), evenEmpty = true)
            }
            "drain", "flood" -> {
                rewinder.guard(p, 24)
                changed(p, if (mode == "drain") water.drain(p) else water.flood(p))
            }
            "land" -> changed(p, landform.cast(p, aim.living(p, 48.0, false), wand.text(p, wand.landKey, Landform.DEFAULT), isBody), evenEmpty = true)
            "item" -> transform.toItem(p, aim.living(p, 32.0, false), wand.text(p, wand.itemKey, Transform.DEFAULT_ITEM), isBody)
            "tree" -> transform.tree(p, aim.living(p, 32.0, false), wand.text(p, wand.treeKey, "auto"), isBody)
            "element" -> elementals.cast(p, aim.living(p, 32.0, false), wand.text(p, wand.elementKey, Elementals.DEFAULT))
            "skin" -> mobSkin.cast(p, aim.living(p, 32.0, false), wand.text(p, wand.skinKey, MobSkin.DEFAULT))
            "statue" -> statue.cast(p, aim.living(p, 32.0, false), wand.text(p, wand.statueKey, Statue.DEFAULT), isBody)
            "home" -> rift.openHome(p)
            "rift" -> rift.open(p, wand.text(p, wand.riftKey, "nether"))
            "possess" -> {
                if (possession.isPossessing(p)) { possession.release(p, false); true }
                else possession.possess(p, aim.living(p, 32.0, false))
            }
            "invisible" -> {
                p.addPotionEffect(PotionEffect(PotionEffectType.INVISIBILITY, 600, 0))
                true
            }
            "light" -> {
                val h = p.inventory.itemInMainHand
                wand.setLamp(p, h, !wand.lampOn(h))
                true
            }
            else -> false
        }
    }

    // --- Light --------------------------------------------------------------------------------------

    /** A light block follows every player who holds a wand with its lantern on. */
    private fun lightTick() {
        for (p in Pure.players()) {
            val id = p.uniqueId
            val old = lightAt[id]
            val on = !p.isDead && (wand.lampOn(p.inventory.itemInMainHand) || wand.lampOn(p.inventory.itemInOffHand))
            val want = if (on) p.location.block.getRelative(BlockFace.UP) else null
            if (old != null && old != want) {
                if (old.type == Material.LIGHT) old.type = Material.AIR
                lightAt.remove(id)
            }
            if (want != null && (want.isEmpty || want.type == Material.LIGHT)) {
                if (want.type != Material.LIGHT) want.type = Material.LIGHT
                lightAt[id] = want
            }
        }
    }

    fun shutdown() {
        clones.shutdown()
        northernLights.shutdown()
        mobSkin.shutdown()
        rewinder.save()
        mobFun.shutdown()
        mobs.shutdown()
        possession.releaseAll()
        elementals.shutdown()
        for (b in lightAt.values) if (b.type == Material.LIGHT) b.type = Material.AIR
    }

    companion object {
        private val TERRAIN = setOf("flatten", "canyon", "cave", "crater", "river", "island", "volcano", "erode", "season", "ore", "raise",
            "lower", "bridge", "split")
        private val WONDERS = setOf("storm", "stairs", "forest", "garden", "reef", "meadow", "gravity", "antigravity", "time", "glow",
            "unglow", "herd", "warm", "cold", "roof", "path", "harvest", "cozy")

        /** Lower-case ASCII form of a name, used for model strings and command matching. */
        @JvmStatic
        fun ascii(s: String): String = s.lowercase(Locale.ROOT).replace("å", "a").replace("ø", "o").replace("æ", "ae")
    }
}
