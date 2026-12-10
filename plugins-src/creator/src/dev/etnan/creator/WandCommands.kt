package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import java.util.Locale
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * The commands of the Magic Wand: /wand (alias /wa) chooses the spell and the choices of a spell, /clones and /givewand.
 * optionsFor lists the same choices for the spell menu and for sneak + scroll.
 */
class WandCommands(
    private val wand: WandItem,
    private val nature: WandNature,
    private val apport: Apport,
    private val mobSkin: MobSkin,
    private val rift: Rift,
    private val clones: Clones,
    private val build: WandBuild,
    private val openMenu: (Player) -> Unit,
) {
    fun register(r: Commands) {
        r.register("wand", "The Magic Wand: /wand <spell>, /wand undo", listOf("wa"), object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) = wandCommand(src, args)

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> = wandSuggest(src, args)
        })
        r.register("clones", "Clones of you that do what you do: /clones <count> <seconds>, /clones off", object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) {
                val p = src.executor as? Player
                if (p == null) { src.sender.sendMessage("Must be run by a player"); return }
                if (args.isNotEmpty() && args[0].equals("off", ignoreCase = true)) { clones.dismiss(p, true); return }
                val nt = parseClones(p, args)
                if (nt != null) clones.summon(p, nt.first, nt.second)
            }

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> =
                if (args.size <= 1) listOf("5", "10", "20", "off") else listOf("10", "40", "100", "300")
        })
        r.register("givewand", "Gives you (or a player) a Magic Wand (op only)", BasicCommand { src, args -> give(src, args.getOrNull(0)) })
    }

    // --- /wand --------------------------------------------------------------------------------------

    private fun wandCommand(src: CommandSourceStack, args: Array<String>) {
        val sub = args.getOrNull(0)?.lowercase(Locale.ROOT)
        if (sub == "give") { give(src, args.getOrNull(1)); return }
        val p = src.executor as? Player
        if (p == null) { src.sender.sendMessage("Must be run by a player"); return }
        if (sub == "undo") { build.undo(p); return }
        if (sub == "menu") {
            if (wand.holds(p)) openMenu(p) else p.sendMessage("Hold the wand first.")
            return
        }
        val w = p.inventory.itemInMainHand
        if (sub == null || !wand.isWand(w)) {
            if (!wand.isWand(w)) p.sendMessage("Hold the Magic Wand in your hand. Recipe: _ diamond eye_of_ender / _ blaze_rod diamond / blaze_rod _ _.")
            val sb = StringBuilder("Spells:")
            for ((k, d) in WandSpells.SPELLS) sb.append("\n  ").append(k).append(" – ").append(d)
            sb.append("\n  undo – undoes the last floor, wall, duplicate, biome or grow")
            p.sendMessage(sb.toString())
            return
        }
        if (sub == "apport") { apportCommand(p, w, args); return }
        if (args.size >= 2 && choice(p, w, sub, args)) return
        val mode = WandSpells.find(args[0])
        if (mode == null) { p.sendMessage("Unknown spell \"${args[0]}\". Press Tab for suggestions."); return }
        wand.setMode(w, mode)
        bar(p, mode)
    }

    private fun bar(p: Player, text: String) = p.sendActionBar(Component.text("Magic Wand: $text", NamedTextColor.GOLD))

    /** Says why the choice was not made; true, as the command is dealt with. */
    private fun told(p: Player, text: String): Boolean {
        p.sendMessage(text)
        return true
    }

    /** Keeps a choice on the wand, sets the wand to its spell and says so. */
    private fun pick(p: Player, w: ItemStack, key: NamespacedKey, value: String, spell: String, said: String) {
        wand.keep(w, key, value)
        wand.setMode(w, spell)
        bar(p, said)
    }

    /**
     * "/wa <sub> <value>" where sub is a spell with choices (or light, radius): makes the choice. False when sub is no such
     * word, so that it is read as the name of a spell.
     */
    private fun choice(p: Player, w: ItemStack, sub: String, args: Array<String>): Boolean {
        val typed = args[1]
        val v = typed.lowercase(Locale.ROOT)
        when (sub) {
            "light" -> {
                if (v != "on" && v != "off") return false
                wand.setLamp(p, w, v == "on")
            }
            "radius" -> {
                val n = typed.toIntOrNull()?.coerceIn(3, 24) ?: return told(p, "The radius is a number, 3 to 24")
                wand.keepRadius(w, n)
                wand.setMode(w, wand.modeOf(w))
                bar(p, "terrain radius $n")
            }
            "season", "bridge" -> {
                val season = sub == "season"
                if (v !in (if (season) Terrain.SEASONS else Terrain.BRIDGES)) return told(p, if (season) "Seasons: winter, spring" else "Bridges: stone, wood")
                pick(p, w, if (season) wand.seasonKey else wand.bridgeKey, v, sub, if (season) v else "$v bridges")
            }
            "waterfall" -> {
                if (v != "water" && v != "lava") return told(p, "Usage: /wa waterfall <water|lava> [width 1-32]")
                val wd = if (args.size < 3) 9 else args[2].toIntOrNull()?.coerceIn(1, 32) ?: return told(p, "The width is a number, 1 to 32")
                pick(p, w, wand.fallKey, "$v:$wd", sub, (if (v == "lava") "lava falls " else "waterfalls ") + wd + " wide")
            }
            "land" -> {
                if (v !in Landform.KINDS) return told(p, "Land: earth (a hill), stone (a mountain), water (a lake)")
                pick(p, w, wand.landKey, v, sub, "mobs into " + when (v) { "earth" -> "hills"; "stone" -> "mountains"; else -> "lakes" })
            }
            "item", "tree" -> {
                val item = sub == "item"
                val name = v.replace("minecraft:", "")
                if (if (item) Transform.item(name) == null else name !in Transform.TREES)
                    return told(p, if (item) "\"$typed\" is not an item. Press Tab for suggestions." else "Trees: " + Transform.TREES.joinToString(", "))
                pick(p, w, if (item) wand.itemKey else wand.treeKey, name, sub, (if (item) "mobs into " else "mobs into trees: ") + name.replace('_', ' '))
            }
            "element" -> {
                if (v !in Elementals.KINDS) return told(p, "Elements: " + Elementals.KINDS.joinToString(", "))
                pick(p, w, wand.elementKey, v, sub, "$v elementals")
            }
            "skin" -> {
                val found = mobSkin.names().lastOrNull { it.equals(typed, ignoreCase = true) }
                    ?: return told(p, "No skin called \"$typed\". Press Tab for the skins (from skins/ and the players online).")
                pick(p, w, wand.skinKey, found, sub, "mobs get the skin $found")
            }
            "statue" -> {
                val b = v.replace("minecraft:", "")
                if (Statue.material(b) == null) return told(p, "\"$typed\" is not a block a statue can be made of. Press Tab for suggestions.")
                pick(p, w, wand.statueKey, b, sub, "statues of " + b.replace('_', ' '))
            }
            "rewind" -> {
                if (!Rewind.TIMES.containsKey(v)) return told(p, "Rewind: " + Rewind.TIMES.keys.joinToString(", ") + " (10 minutes, an hour, a day, a week, or everything in this world)")
                pick(p, w, wand.rewindKey, v, sub, "rewind $v")
            }
            "weather" -> {
                if (v !in WandCharms.WEATHERS) return told(p, "Weather: " + WandCharms.WEATHERS.joinToString(", "))
                pick(p, w, wand.weatherKey, v, sub, "weather: $v")
            }
            "foodrain" -> {
                val name = v.replace("minecraft:", "")
                if (name !in FoodRain.FOODS) return told(p, "\"$typed\" is not something to eat. Press Tab for the list.")
                pick(p, w, wand.foodKey, name, sub, "raining " + name.replace('_', ' '))
            }
            "morph" -> {
                val name = v.replace("minecraft:", "")
                if (name !in WandMobs.MORPHS) return told(p, "\"$typed\" is not a mob the wand can make. Press Tab for the list.")
                pick(p, w, wand.morphKey, name, sub, "mobs into " + name.replace('_', ' ') + if (WandMobs.evilMorph(name)) " (a monster)" else "")
            }
            "rift" -> {
                if (v !in Rift.PLACES) return told(p, "Rift to: " + Rift.PLACES.joinToString(", "))
                pick(p, w, wand.riftKey, v, sub, "rift to the $v")
            }
            "biome" -> {
                if (nature.biome(typed) == null) return told(p, "Unknown biome \"$typed\". Press Tab for the list.")
                pick(p, w, wand.biomeKey, v, sub, "biome $v")
            }
            else -> return false
        }
        return true
    }

    /** /wa apport [set|delete <name> | list | <name>]: the places the apport spell sends mobs to. */
    private fun apportCommand(p: Player, w: ItemStack, args: Array<String>) {
        val sub = args.getOrNull(1)?.lowercase(Locale.ROOT) ?: ""
        var name: String? = null
        when (sub) {
            "" -> apport.list(p)
            "list" -> { apport.list(p); return }
            "delete" -> {
                if (args.size < 3) p.sendMessage("Usage: /wa apport delete <name>") else apport.delete(p, args[2])
                return
            }
            "set" -> {
                if (args.size < 3) { p.sendMessage("Usage: /wa apport set <name> (saves where you stand)"); return }
                if (!apport.save(p, args[2])) return
                name = args[2].lowercase(Locale.ROOT)
            }
            else -> {
                if (apport.place(p, sub) == null) { p.sendMessage("You have no place \"$sub\". /wa apport set $sub saves where you stand."); return }
                name = sub
            }
        }
        if (name != null) wand.keep(w, wand.apportKey, name)
        wand.setMode(w, "apport")
        if (name != null) bar(p, "apport to $name")
    }

    private fun wandSuggest(src: CommandSourceStack, args: Array<String>): Collection<String> {
        val q = if (args.isEmpty()) "" else args[args.size - 1].lowercase(Locale.ROOT)
        val sub = args.getOrNull(0)?.lowercase(Locale.ROOT)
        fun Collection<String>.matching(): List<String> = filter { it.startsWith(q) }
        if (args.size >= 2 && sub == "light") return listOf("on", "off")
        val ap = src.executor as? Player
        if (args.size >= 2 && sub == "apport" && ap != null) return when {
            args.size == 2 -> listOf("set", "delete", "list") + apport.names(ap)
            args.size == 3 && args[1].equals("delete", ignoreCase = true) -> apport.names(ap)
            else -> emptyList()
        }.matching()
        if (args.size >= 2 && sub == "biome") return nature.biomeNames().matching()
        if (args.size == 3 && sub == "waterfall") return listOf("5", "9", "15", "25", "32")
        if (args.size == 2) when (sub) {
            "radius" -> return listOf("3", "5", "8", "12", "16", "24")
            "season" -> return Terrain.SEASONS.matching()
            "bridge" -> return Terrain.BRIDGES.matching()
            "waterfall" -> return listOf("water", "lava").matching()
            "land" -> return Landform.KINDS.matching()
            "item" -> return Transform.ITEMS.asSequence().filter { it.startsWith(q) }.take(200).toList()
            "tree" -> return Transform.TREES.matching()
            "morph" -> return WandMobs.MORPHS.keys.matching()
            "foodrain" -> return FoodRain.FOODS.keys.matching()
            "weather" -> return WandCharms.WEATHERS.matching()
            "element" -> return Elementals.KINDS.matching()
            "skin" -> return mobSkin.names().filter { it.lowercase(Locale.ROOT).startsWith(q) }
            "statue" -> return (if (q.isEmpty()) Statue.SUGGESTED else Statue.BLOCKS).matching()
            "rewind" -> return Rewind.TIMES.keys.matching()
            "rift" -> return Rift.PLACES.matching()
        }
        val out = ArrayList(WandSpells.SPELLS.keys.matching())
        if ("undo".startsWith(q)) out.add("undo")
        return out
    }

    // --- /clones and /givewand ----------------------------------------------------------------------

    /** Parses "<count> [t<secs>|<secs>]" (default 5 clones for 10 s); null after a usage message. */
    private fun parseClones(p: Player, args: Array<String>): Pair<Int, Int>? {
        var n = 5
        var t = 10
        var plain = 0
        for (arg in args) {
            val a = arg.lowercase(Locale.ROOT).replace("s", "")
            try {
                if (a.startsWith("t")) t = a.substring(1).toInt()
                else if (plain++ == 0) n = a.toInt()
                else t = a.toInt()
            } catch (ex: NumberFormatException) {
                p.sendMessage("Usage: /clones <count> <seconds>, e.g. /clones 10 100 (or /clones 10 t100)")
                return null
            }
        }
        return n.coerceIn(1, Clones.MAX) to t.coerceIn(1, Clones.MAX_SECS)
    }

    private fun give(src: CommandSourceStack, name: String?) {
        val sp = src.sender as? Player
        if (sp != null && !sp.isOp) {
            sp.sendMessage("Only ops can give wands. Craft one: _ diamond eye_of_ender / _ blaze_rod diamond / blaze_rod _ _.")
            return
        }
        val t = if (name != null) Bukkit.getPlayerExact(name) else src.executor as? Player
        if (t == null) { src.sender.sendMessage(if (name == null) "Usage: givewand <player>" else "Could not find $name"); return }
        t.inventory.addItem(wand.item("floor"))
        t.sendMessage("You got a Magic Wand! /wa <spell> chooses, right-click casts, sneak + right-click opens the spell grid, sneak + scroll steps.")
        if (t != src.sender) src.sender.sendMessage("Gave ${t.name} a Magic Wand.")
    }

    // --- The choices of a spell ---------------------------------------------------------------------

    /** The choices of a spell for the menu: [value, the /wa arguments that choose it, "1" if the wand in hand has it now]. */
    fun optionsFor(p: Player, spell: String): List<Array<String>> {
        val held = wand.holds(p)
        val out = ArrayList<Array<String>>()
        fun now(key: NamespacedKey, def: String): String = if (held) wand.text(p, key, def) else def
        fun each(values: Collection<String>, cur: String) {
            for (v in values) out.add(arrayOf(v, "$spell $v", if (v == cur) "1" else "0"))
        }
        when (spell) {
            "biome" -> each(nature.biomeNames(), if (held) wand.biomeOf(p.inventory.itemInMainHand.itemMeta) else "")
            "item" -> each(Transform.ITEMS, now(wand.itemKey, Transform.DEFAULT_ITEM))
            "tree" -> each(Transform.TREES, now(wand.treeKey, "auto"))
            "weather" -> each(WandCharms.WEATHERS, now(wand.weatherKey, WandCharms.DEFAULT_WEATHER))
            "foodrain" -> each(FoodRain.FOODS.keys, now(wand.foodKey, FoodRain.DEFAULT))
            "morph" -> each(WandMobs.MORPHS.keys, now(wand.morphKey, WandMobs.DEFAULT_MORPH))
            "land" -> each(Landform.KINDS, now(wand.landKey, Landform.DEFAULT))
            "element" -> each(Elementals.KINDS, now(wand.elementKey, Elementals.DEFAULT))
            "rift" -> each(rift.places(p.world), now(wand.riftKey, "nether"))
            "rewind" -> each(Rewind.TIMES.keys, now(wand.rewindKey, Rewind.DEFAULT))
            "apport" -> each(apport.names(p), now(wand.apportKey, ""))
            "season" -> each(Terrain.SEASONS, now(wand.seasonKey, "winter"))
            "bridge" -> each(Terrain.BRIDGES, now(wand.bridgeKey, "stone"))
            "skin" -> each(mobSkin.names(), now(wand.skinKey, MobSkin.DEFAULT))
            "statue" -> each(Statue.SUGGESTED + Statue.BLOCKS.filter { it !in Statue.SUGGESTED }, now(wand.statueKey, Statue.DEFAULT))
            "waterfall" -> {
                val cur = now(wand.fallKey, "water:9")
                for (f in listOf("water", "lava")) for (wd in listOf("5", "9", "15", "25", "32"))
                    out.add(arrayOf("$f $wd", "waterfall $f $wd", if ("$f:$wd" == cur) "1" else "0"))
            }
        }
        if (spell in Terrain.SIZED || spell in Wonders.SIZED) {
            val r = if (held) wand.radius(p) else Terrain.DEFAULT_RADIUS
            for (n in intArrayOf(3, 5, 8, 12, 16, 20, 24)) out.add(arrayOf("radius $n", "radius $n", if (n == r) "1" else "0"))
        }
        return out
    }
}
