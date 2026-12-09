package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.datacomponent.item.ResolvableProfile
import java.util.Locale
import java.util.TreeMap
import java.util.UUID
import java.util.function.Consumer
import java.util.regex.Pattern
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.command.CommandSender
import org.bukkit.entity.AbstractVillager
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mannequin
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/** Everything a player or the console tells a helper: chat (its name, a full stop, talk mode), the /helper
 *  command, orders for a helper whose owner is logged out, the settings, and the helper command on the console. */
class Orders(@JvmField val core: Helper) {
    companion object {
        const val USAGE = "/helper follow | stay | come | guard | passive | fight | mine | farm | fish | torch | light | bridge | home | sethome | unload | fetch <item> [n] | find <thing> | show | merge | split | big | small | normal | help <player> | attack | join <player> | craft <item> [n] | smelt [item] | remember <name> | goto <name> | places | watch | dance | pickup | bag | unequip | stop" +
            " | quiet | skin <name> | name <name> | dismiss. Right-click it: stay/follow, or give it the armour or weapon in your hand." +
            " Sneak + right-click: its bag. Say its name in chat and it comes; its name and a question, and it answers."

        private const val NO_HOME = "I have no home yet (stand at home in the game and say sethome, or give me sethome <x> <y> <z>)."
        private const val AT_PLACE = "I look at what is there: fields I harvest and sow again, a mob farm I run (call the monsters, kill what comes to me, keep the drops and the experience for you), and where there is only water I fish."
        private const val UNLOAD = "(?:unload|empty your bag|empty the bag|tøm|tøm sekken)"
        private const val NOT_HOME = "home|hjemme|hjem|at_home|around_the_house"

        private val SPACE = Pattern.compile(" ")
        private val WS = Pattern.compile("\\s+")
        private val ENDING = Regex("[.!?\\s]+$")
        private val NAME_IS = Pattern.compile("(?i)(?:your name is|you are called|call yourself|du heter|heter|kall deg)\\s+(.{2,32})")
        private val TRADE_FOR = Pattern.compile("(?:trade for|trade|buy me|buy|kjøp meg|kjøp|handle|bytt til deg)\\s+(.{1,40})")
        private val LOOK_FOR = Pattern.compile("(?:find|look for|finn|let etter)\\s+(.{1,30})")
        private val DIG_FOR = Pattern.compile("(?:mine|dig for|dig|grav etter|grav|hugg)\\s+(.{1,30})")
        private val MAKE = Pattern.compile("(?:craft|make|lag|lage)\\s+(.{1,40})")
        private val COLLECT = Pattern.compile("(?:collect|collect from|hent alt fra|hent fra)\\s+(.{1,30})")
        private val JOB_PLACE = Pattern.compile("jobplace (.+)")
        private val MOB_FARM = Pattern.compile("(?:run |drive |driv |kjør |work (?:at |on )?|jobb (?:på |i |ved )?)?(?:the )?mob ?farm(?:en)?\\b\\s*(.*)")
        private val FARM_AT = Pattern.compile("(?:farm|work|harvest|jobb|høst|arbeid)(?: at| on| in| på| i| ved)?(?: the)? (.{2,30})")
        private val GET_FROM = Pattern.compile("(?:get|fetch|bring|grab|hent|ta med)(?: me| meg| us| oss)?(?: (?:some|the|noen|litt|all the|all))? (.+? (?:from|fra) .+)")
        private val MINE_KIND = Pattern.compile("(?:mine|dig|dig up|grav|grav opp|hent)(?: (?:only|just|bare|kun|some|litt|the|all|all the|alt|all))* ([a-zæøå_ ]+?)(?:,? (?:not|and not|but not|ikke|og ikke|men ikke|here|her|please) .*)?")
        private val PERSONALITY = Pattern.compile("(?:personality|personlighet)\\b\\s*(.*)|(reset) (?:your )?personality|(nullstill) personlighet(?:en)?")

        /** The whole text matches the pattern, as String.matches in Java. */
        private fun String.like(re: String): Boolean = Pattern.matches(re, this)

        /** The words from number {@code from} on, with a space between. */
        private fun tail(args: Array<String>, from: Int): String = args.drop(from).joinToString(" ")

        private fun things(n: Int): String = "$n ${if (n == 1) "thing" else "things"}"

        private fun at(l: Location): String = "${l.world.name} ${l.blockX} ${l.blockY} ${l.blockZ}"
    }

    private fun path(id: UUID, k: String): String = core.path(id, k)
    private fun put(id: UUID, k: String, v: Any?) = core.conf.set(core.path(id, k), v)
    private fun text(id: UUID, k: String, def: String): String = core.conf.getString(core.path(id, k), def) ?: def
    private fun active(id: UUID): Boolean = core.conf.getBoolean(core.path(id, "active"))

    /** The list of routines, numbered. */
    private fun numbered(rs: List<String>): String {
        val sb = StringBuilder()
        for (i in rs.indices) sb.append(" ").append(i + 1).append(") ").append(rs[i].replace("|", ": ")).append(if (i + 1 < rs.size) ";" else ".")
        return sb.toString()
    }

    /** The orders that only change what the helper is like or remembers: these work with the owner away, straight
     *  into helpers.yml. {@code raw} keeps the capitals (for names). False when it is not one of them. */
    fun settings(id: UUID, raw: String, t: String, tell: Consumer<String>): Boolean {
        var args = WS.split(raw)
        for (w in Helper.WORDS) if (t.like(w[1])) { args = SPACE.split(w[0]); break }
        val nm = NAME_IS.matcher(raw)
        if (nm.matches()) args = WS.split("name " + nm.group(1))
        val sub = args[0].lowercase(Locale.ROOT)
        val rest = if (args.size < 2) "" else tail(args, 1).replace('|', ' ').trim()
        val a1 = if (args.size < 2) "" else args[1].lowercase(Locale.ROOT)
        val h = core.helpers[id]                                              // the figure on watch, if there is one
        when (sub) {
            "name" -> {
                if (rest.length < 2) { tell.accept("A name needs at least two letters: name <name>."); return true }
                val name = if (rest.length > 32) rest.substring(0, 32) else rest
                put(id, "name", name)
                core.names[id] = name.lowercase(Locale.ROOT)
                h?.m?.customName(Component.text(name))
                tell.accept("I am now called $name.")
            }
            "personality", "personlighet" -> tell.accept(core.persona.personality(id, rest))
            "callme" -> {
                if (rest.isEmpty()) { tell.accept("callme <name>"); return true }
                put(id, "nick", if (rest.length > 24) rest.substring(0, 24) else rest)
                tell.accept("I will call you $rest.")
            }
            "skin" -> {
                if (rest.isEmpty()) { tell.accept("skin <name>. Skins: " + core.skins.names().joinToString(", ")); return true }
                val want = rest.replace(' ', '_')
                val sl = Skins.slug(want)
                if (core.skins.packProfile(sl) != null) put(id, "skin", "pack:$sl")
                else if (want.like("[A-Za-z0-9_]{3,16}")) put(id, "skin", want)
                else { tell.accept("No skin called $want. Skins: " + core.skins.names().joinToString(", ")); return true }
                if (h != null) h.m.setProfile(core.skins.packProfile(sl) ?: ResolvableProfile.resolvableProfile().name(want).build())
                tell.accept(Persona.look(want) + " (I now look like $want.)")
            }
            "quiet", "torch", "light", "bridge", "pickup", "show" -> {
                val def = sub == "pickup"
                val v = a1 == "on" || a1 != "off" && !core.flag(id, sub, def)
                put(id, sub, v)
                if (sub == "show" && h != null) h.m.setVisibleByDefault(v)
                tell.accept("$sub is now ${if (v) "on" else "off"}.")
            }
            "passive", "fight" -> {
                put(id, "passive", sub == "passive")
                if (h != null && sub == "passive") h.w.target = null
                tell.accept(if (sub == "passive") "I will not fight." else "I fight again.")
            }
            "style" -> {
                if (a1 !in listOf("sword", "bow", "shield")) { tell.accept("style sword | bow | shield"); return true }
                put(id, "style", a1)
                tell.accept("I fight with the $a1 now.")
            }
            "big", "small", "normal" -> {
                var v = if (sub == "normal") 1.0 else Math.max(Helper.MIN_SIZE, Math.min(Helper.MAX_SIZE, core.size(id) * (if (sub == "big") 1.5 else 1 / 1.5)))
                if (Math.abs(v - 1.0) < 0.1) v = 1.0
                put(id, "size", v)
                if (h != null) { Helper.set(h.m, Attribute.SCALE, v); Helper.set(h.w, Attribute.MOVEMENT_SPEED, 0.38 * core.speed(id)) }
                tell.accept("My size is now ${Math.round(v * 100)} % of normal.")
            }
            "sethome", "remember" -> {
                val home = sub == "sethome"
                val at = if (home) 1 else 2                                   // sethome x y z [world] | remember <name> x y z [world]
                if (args.size < at + 3 || !args[at].like("-?\\d+") || !args[at + 1].like("-?\\d+") || !args[at + 2].like("-?\\d+")) {
                    tell.accept(if (home) "While you are not in the world I need the spot: sethome <x> <y> <z> [world]." else "While you are not in the world I need the spot: remember <name> <x> <y> <z> [world].")
                    return true
                }
                val old = core.home(id)
                val w = if (args.size > at + 3) Bukkit.getWorld(args[at + 3]) else if (old != null) old.world else Bukkit.getWorlds()[0]
                if (w == null) { tell.accept("There is no world called ${args[at + 3]}."); return true }
                val l = Location(w, args[at].toInt() + 0.5, args[at + 1].toInt().toDouble(), args[at + 2].toInt() + 0.5)
                put(id, if (home) "home" else "places." + Helper.slug(args[1]), Helper.spot(l))
                if (home) { core.awayWork.awayLet(id); core.awayOre.remove(id); core.awayScan.remove(id); core.awayWork.yards.remove(id) }
                tell.accept((if (home) "Home" else "The place " + Helper.slug(args[1]).replace('_', ' ')) + " is now ${at(l)}.")
            }
            "places" -> {
                val sec = core.conf.getConfigurationSection(path(id, "places"))
                val known = ArrayList<String>()
                core.home(id)?.let { known.add("home (${at(it)})") }
                if (sec != null) for (k in sec.getKeys(false)) {
                    val l = Helper.place(sec.getString(k))
                    known.add(k.replace('_', ' ') + if (l == null) "" else " (${at(l)})")
                }
                tell.accept(if (known.isEmpty()) "I don't remember any places yet." else "I remember: ${known.joinToString(", ")}.")
            }
            "forget" -> {
                val k = Helper.slug(rest)
                val had = k.isNotEmpty() && core.conf.contains(path(id, "places.$k"))
                put(id, "places.$k", null)
                tell.accept(if (had) "Forgotten: $rest." else "I don't know a place called $rest.")
            }
            "sum" -> { tell.accept(core.awayWork.sum(id)); return true }
            "finds" -> { tell.accept(core.awayWork.finds(id)); return true }
            "bag" -> {
                val held = TreeMap<String, Int>()
                for (it in core.bag(id).contents) if (it != null && !Helper.empty(it)) held.merge(Helper.word(it.type), it.amount) { a, b -> a + b }
                tell.accept(if (held.isEmpty()) "My bag is empty." else "In my bag: " + held.map { (k, v) -> "$v $k" }.joinToString(", ") + ".")
            }
            "routines" -> {
                val rs = core.routineList(id)
                tell.accept((if (rs.isEmpty()) "I have no routines." else "My routines:") + numbered(rs))
            }
            "routine" -> {
                val rs = core.routineList(id)
                if (a1 == "clear" || a1 == "reset") { put(id, "routines", null); tell.accept("All ${rs.size} routines are gone.") }
                else if (a1 == "remove" || a1 == "delete") {
                    val n = if (args.size < 3 || !args[2].like("\\d{1,2}")) 0 else args[2].toInt()
                    if (n < 1 || n > rs.size) { tell.accept("Which one? I have ${rs.size}."); return true }
                    val gone = rs.removeAt(n - 1)
                    put(id, "routines", rs)
                    tell.accept("Removed: " + gone.replace("|", ": ") + ".")
                } else {
                    val every = a1 == "every" && args.size > 3 && args[2].like("\\d{1,3}") && args[2].toInt() > 0
                    if (!every && !Helper.TIMES.containsKey(a1) || args.size < (if (every) 4 else 3)) { tell.accept("routine <morning|noon|evening|night|every <minutes>> <orders> | routine remove <number> | routine clear"); return true }
                    if (rs.size >= 10) { tell.accept("Ten routines is all I can keep in my head. Remove one first."); return true }
                    val orders = tail(args, if (every) 3 else 2).replace('|', ' ').trim()
                    rs.add((if (every) "every " + args[2] else a1) + "|" + orders)
                    put(id, "routines", rs)
                    tell.accept("Okay: " + (if (every) "every " + args[2] + " minutes" else "every $a1") + " I will: $orders.")
                }
            }
            "dismiss" -> { put(id, "active", false); core.despawn(id, false); core.awayWork.awayLet(id); tell.accept("I went home. Nothing happens until I am called again (summon).") }
            "summon" -> { put(id, "active", true); tell.accept("I am back on duty" + if (core.flag(id, "watch", false)) "." else ", but with no job for when you are away (say fish, farm, smelt, mine <ore>, explore or guard).") }
            "watch" -> {
                if (a1 == "off") return offline(id, "stop", tell)
                if (Helper.AWAY_JOBS.contains(a1)) return offline(id, if (a1 == "mobfarm") "mobfarm" else if (a1 == "farm" && args.size > 2) "jobplace " + tail(args, 2) else if (a1 == "mine") "mine " + tail(args, 2) else a1, tell)
                put(id, "watch", true)
                val job = text(id, "away.job", "")
                tell.accept("I stay at home while you are away" + if (job.isEmpty()) " and guard." else " and $job.")
            }
            else -> return false
        }
        core.save()
        return true
    }

    /** A new job for while the owner is away: the clock and the reason it stopped start again. */
    private fun newJob(id: UUID, job: String, vararg clear: String) {
        put(id, "watch", true)
        put(id, "away.job", job)
        for (k in clear) put(id, "away.$k", null)
    }

    /** An order for a helper whose owner is logged out. Everything happens at home. False when it is not something
     *  it can do without the owner in the world. */
    fun offline(id: UUID, words: String, tell: Consumer<String>): Boolean {
        val t = Helper.POLITE.matcher(words.replace(ENDING, "").trim()).replaceAll("").trim().lowercase(Locale.ROOT)
        if (core.builder.buildOrder(id, null, t, tell)) return true
        if (t.like(".*\\b(joke|jokes|vits|vitser|spøk)\\b.*")) { tell.accept(core.persona.joke(id)); return true }
        if (settings(id, words.trim(), t, tell)) return true
        val hm: Location? = core.home(id)
        val noHome = if (hm == null) " But $NO_HOME" else ""
        var m = TRADE_FOR.matcher(t)
        if (m.matches()) {
            if (hm == null) { tell.accept(NO_HOME); return true }
            core.chores.trade(id, null, hm, m.group(1), false, tell)
            return true
        }
        if (t.like("trade|trades|handel|handle|kjøp|what can you buy|hva kan du kjøpe")) {
            if (hm == null) { tell.accept(NO_HOME); return true }
            val offers = ArrayList<String>()
            val home = Helper.HOME.toDouble()
            for (e in hm.world.getNearbyEntities(hm, home, 8.0, home))
                if (e is AbstractVillager) for (r in e.recipes) {
                    if (r.uses >= r.maxUses || offers.size >= 40) continue
                    val cost = r.ingredients.filter { !Helper.empty(it) }.map { "${it.amount} ${Helper.word(it.type)}" }
                    val magic = Helper.magic(r.result)
                    offers.add("${r.result.amount} ${Helper.word(r.result.type)}" + (if (magic == null) "" else " ($magic)") + " for " + cost.joinToString(" + "))
                }
            tell.accept(if (offers.isEmpty()) "There is no villager with anything to sell within 100 blocks of home." else "The villagers at home sell: ${offers.joinToString("; ")}. Say trade and the item, like trade bread 3.")
            return true
        }
        if (t.like("explore|go exploring|utforsk|dra på oppdagelsesferd|oppdag")) {
            newJob(id, "explore", "full", "why", "ms")
            core.save()
            tell.accept("I will explore the land around home while you are away, and remember the buildings I find.$noHome")
            return true
        }
        m = LOOK_FOR.matcher(t)                                               // what it looks for first while exploring
        if (m.matches()) {
            if (m.group(1).like("nothing|nothing special|anything|off|stop|none|ingenting|alt")) {
                put(id, "seek", null)
                core.explorer.seekNow.remove(id)
                core.save()
                tell.accept("Fine, while exploring I dig for what we have least of again: diamond, gold, iron, coal, lapis, redstone, in that order.")
                return true
            }
            val spec = Explorer.seekSpec(m.group(1))
            if (spec != null) {
                put(id, "seek", spec)
                core.save()
                core.awayLog(id, "looks for ${Explorer.seekWord(spec)} first while exploring (asked for)")
                tell.accept("While I explore I look for ${Explorer.seekWord(spec)} first, however much we have. Say find nothing to let me choose again.")
                return true
            }
        }
        m = DIG_FOR.matcher(t)
        if (m.matches()) {
            val target = Explorer.oreTarget(m.group(1))
            if (target == null) { tell.accept("I can dig for ores while you are away: diamond, coal, iron, gold, copper, redstone, lapis, emerald, quartz, ancient debris, obsidian. Not ${m.group(1)}."); return true }
            put(id, "watch", true)
            put(id, "away.job", "mine")
            put(id, "away.target", target)
            for (k in listOf("full", "why", "ms")) put(id, "away.$k", null)
            core.awayOre.remove(id)
            core.awayScan.remove(id)
            core.save()
            tell.accept("I will dig for ${target.lowercase(Locale.ROOT).replace('_', ' ')} within 128 blocks of home while you are away.$noHome")
            return true
        }
        m = MAKE.matcher(t)
        if (m.matches()) { core.chores.craft(id, null, hm, m.group(1), false, tell); return true }
        m = COLLECT.matcher(t)
        val m2 = Helper.COLLECT_WORDS.matcher(t)
        if (m.matches() || m2.matches()) {
            val where = if (m.matches()) m.group(1) else m2.group(1)
            val l = core.placeNamed(id, where)
            if (l == null) { tell.accept("I don't know a place called $where."); return true }
            val barrel = hm != null && core.myBarrel(id, hm.world) != null
            var moved = 0
            for (inv in Helper.stores(l))
                for (j in 0 until inv.size) {
                    val it = inv.getItem(j)
                    if (it == null || Helper.empty(it)) continue
                    val before = it.amount
                    var left = 0
                    if (barrel) core.storage!!.putMine(id, hm!!.world, listOf(it.clone()))
                    else {
                        var rest: Map<Int, ItemStack> = core.bag(id).addItem(it.clone())
                        for (to in Helper.stores(hm, Helper.HOME)) { if (rest.isEmpty()) break; rest = to.addItem(rest.values.iterator().next()) }
                        left = if (rest.isEmpty()) 0 else rest.values.iterator().next().amount
                    }
                    moved += before - left
                    it.amount = left
                    inv.setItem(j, if (left > 0) it else null)
                }
            core.dirty.add(id)
            tell.accept(if (moved == 0) "There was nothing to bring from $where (or everything at home is full)." else "I brought ${things(moved)} from $where home.")
            return true
        }
        if (t.like("(?:tidy|tidy up|sort|sort the chests|rydd|rydd opp|rydd kistene|sorter|sorter kistene)")) {
            val n = core.chores.tidy(id)
            tell.accept(if (n < 0) (if (hm == null) NO_HOME else "I need at least two chests within 100 blocks of home.")
                else if (n == 0) "The chests at home are tidy already." else "I tidied the chests at home: ${things(n)} moved to where the rest of its kind is.")
            return true
        }
        if (t.like(UNLOAD) && hm != null && core.myBarrel(id, hm.world) != null) {
            val moved = core.storage!!.putMine(id, hm.world, core.bag(id))
            core.dirty.add(id)
            tell.accept("I put ${things(moved)} from my bag in your own store in the magic barrel.")
            return true
        }
        if (t.like(UNLOAD)) {
            val bag = core.bag(id)
            var moved = 0
            for (i in 0 until bag.size) {
                val it = bag.getItem(i)
                if (it == null || Helper.empty(it)) continue
                val before = it.amount
                for (inv in Helper.stores(hm, Helper.HOME)) {
                    val rest = inv.addItem(it.clone())
                    it.amount = if (rest.isEmpty()) 0 else rest.values.iterator().next().amount
                    if (it.amount == 0) break
                }
                moved += before - it.amount
                bag.setItem(i, if (it.amount > 0) it else null)
            }
            core.dirty.add(id)
            tell.accept("I put ${things(moved)} from my bag in the chests at home.")
            return true
        }
        if (t.like("(?:smelt now|smelt once|smelt|smelt nå)") && hm != null && text(id, "away.job", "") == "smelt") {
            tell.accept("I took ${core.awayWork.awaySmelt(id, hm)} things out of the furnaces at home and filled them again.")
            return true
        }
        val dismissed = if (active(id)) "" else " But I am dismissed, so nothing happens until I am called."
        val pj = JOB_PLACE.matcher(t)
        var spot: String? = if (pj.matches()) pj.group(1) else null
        val mfo = MOB_FARM.matcher(t)
        if (spot == null && mfo.matches()) {
            val pick = core.farmPick(id, mfo.group(1))
            if (pick.startsWith("?")) { tell.accept(pick.substring(1)); return true }
            spot = pick
            if (core.conf.contains(path(id, "places.$pick"))) core.farmAdd(id, pick)
        }
        if (spot == null) {
            val fm = FARM_AT.matcher(t)
            if (fm.matches() && !Helper.slug(fm.group(1)).like(NOT_HOME) && core.conf.contains(path(id, "places." + Helper.slug(fm.group(1))))) spot = Helper.slug(fm.group(1))
        }
        if (spot != null) {
            newJob(id, "place")
            put(id, "away.place", spot)
            put(id, "away.full", null)
            put(id, "away.ms", null)
            core.save()
            core.awayWork.yards.remove(id)
            core.awayWork.mobYards.remove(id)
            tell.accept("I will work at $spot while you are away. $AT_PLACE" +
                (if (core.placeNamed(id, spot) != null) "" else " But I know no place called $spot yet: stand there and say remember $spot, or give me remember $spot <x> <y> <z> [world].") + dismissed)
            return true
        }
        val job = if (t.like("(?:work|work at home|work around the house|do the chores|chores|jobb|jobb hjemme|arbeid hjemme|hjemmearbeid|gjør husarbeid)")) "home"
            else if (t.like(".*\\b(fish|fisk)\\w*.*")) "fish" else if (t.like(".*\\b(farm|harvest|høst)\\w*.*")) "farm" else if (t.like(".*\\bsmelt\\w*.*")) "smelt"
            else if (t.like(".*\\b(guard|vokt|pass på)\\w*.*")) "guard" else if (t.like(".*\\b(stop|stopp|off|av|nothing|ingenting)\\b.*")) "off" else return false
        val none = job == "off" || job == "guard"
        put(id, "watch", if (job == "off") null else true)
        put(id, "away.job", if (none) null else job)
        put(id, "away.rest", if (none) true else null)                        // told to do nothing: no chores by itself
        put(id, "away.full", null)
        put(id, "away.ms", null)                                              // a new order: the clock starts again
        core.save()
        tell.accept((if (job == "off") "I do nothing while you are away." else "I will ${if (job == "home") "work" else job} at home while you are away.") + noHome + dismissed)
        return true
    }

    /** From the server console or RCON: helper pause | resume | save | status | tell <player> <words>. */
    fun console(to: CommandSender, args: Array<String>) {
        val sub = if (args.isEmpty()) "status" else args[0].lowercase(Locale.ROOT)
        when (sub) {
            "pause", "resume" -> {
                core.conf.set("settings.paused", if (sub == "pause") true else null)
                core.dirty.addAll(core.bags.keys)
                core.flushBags()
                core.save()
                to.sendMessage(if (sub == "pause") "Helpers are paused: no work or guarding while their owners are away. Everything is saved. (helper resume)" else "Helpers work again.")
            }
            "save" -> {
                core.dirty.addAll(core.bags.keys)
                core.flushBags()
                core.save()
                to.sendMessage("Helper bags and progress are saved.")
            }
            "status" -> {
                val sb = StringBuilder(if (core.paused()) "Helpers are PAUSED." else "Helpers are running.")
                val hrs = core.conf.getDouble("settings.away-hours", 0.0)
                sb.append(if (hrs > 0) " Work away from the owner stops after " + hrs.toString().replace(Regex("\\.0$"), "") + " hours." else " Work away from the owner has no time limit.")
                for (k in core.conf.getKeys(false)) {
                    val id = try { UUID.fromString(k) } catch (e: IllegalArgumentException) { continue }
                    if (!active(id)) continue
                    val who = Bukkit.getOfflinePlayer(id).name
                    val on = Bukkit.getPlayer(id) != null
                    val watch = core.flag(id, "watch", false)
                    val did = core.awayWork.awayDid(id)
                    sb.append("\n").append(who ?: k).append(" (").append(core.name(id)).append("): ").append(if (on) "online" else "offline")
                        .append(", when away: ").append(if (watch) text(id, "away.job", "guard") else "nothing").append(if (core.home(id) == null) ", NO HOME SET" else "")
                    if (!on && watch) sb.append(", worked ").append(core.conf.getLong(path(id, "away.ms"), 0) / 60_000).append(" min")
                        .append(if (did.isEmpty()) "" else ", $did").append(if (core.conf.getBoolean(path(id, "away.full"), false)) ", STOPPED: chests full" else "")
                }
                to.sendMessage(sb.toString())
            }
            "named" -> {                                                      // helper named <helper name> <words>
                if (args.size < 3) { to.sendMessage("Usage: helper named <helper name> <words>"); return }
                val owners = core.names.entries.filter { it.value.equals(args[1], ignoreCase = true) }.mapNotNull { Bukkit.getOfflinePlayer(it.key).name }
                if (owners.size != 1) { to.sendMessage(if (owners.isEmpty()) "No helper is called ${args[1]}." else "Several helpers are called ${args[1]} (${owners.joinToString(", ")}): use helper tell <player> <words>."); return }
                val told = args.clone()
                told[0] = "tell"
                told[1] = owners[0]
                console(to, told)
            }
            "tell" -> {
                if (args.size < 3) { to.sendMessage("Usage: helper tell <player> <words>"); return }
                val words = tail(args, 2)
                val pl = Bukkit.getPlayerExact(args[1])
                if (pl != null) {
                    pl.sendMessage(Component.text("[console] ${core.name(pl.uniqueId)}, $words", NamedTextColor.GRAY))
                    talk(pl, words)
                    to.sendMessage("Told ${pl.name}'s helper: $words (the answer shows in the game)")
                    return
                }
                val off = Bukkit.getOfflinePlayerIfCached(args[1])
                if (off == null || !core.conf.contains(off.uniqueId.toString())) { to.sendMessage("${args[1]} has no helper (check the spelling)."); return }
                val id = off.uniqueId
                val who = off.name
                val done = offline(id, words) { heard ->
                    val said = core.persona.voice(id, heard)
                    to.sendMessage("$who's helper: $said")
                    core.awayLog(id, "(from the console: $words) $said")
                }
                if (!done) {
                    if (!words.trim().lowercase(Locale.ROOT).like("help|hjelp|\\?|what can you do|hva kan du")) to.sendMessage("$who's helper: " + core.persona.voice(id, core.persona.shrug(id, words)))
                    else to.sendMessage("$who's helper: " + core.persona.doing(id) + " What works while you are away:\n" +
                        "  jobs while away: mobfarm [name], farm <place> (at a saved place: fields, mob farm or fishing, whatever is there), work (a bit of everything at home), fish, farm, smelt, mine <ore>, explore, guard, stop\n" +
                        "  at once: joke, build house <x> <y> <z> [world], undo build; at home: sum, finds, tidy, unload, trade, trade <item> [times], craft <item> [n], collect <place>, bag\n" +
                        "  settings: personality <name> [name] | reset, name <name>, skin <name>, callme <name>, big, small, normal, style sword|bow|shield, passive, fight, quiet, torch, light, bridge, pickup, show [on|off]\n" +
                        "  places: sethome <x> <y> <z> [world], remember <name> <x> <y> <z> [world], places, forget <name>\n" +
                        "  routines: routine <morning|noon|evening|night|every N> <orders>, routines, routine remove <n>, routine clear\n" +
                        "  dismiss, summon. See also: helper status")
                }
                core.flushBags()
            }
            else -> to.sendMessage("helper pause | resume | save | status | tell <player> <words>")
        }
    }

    /** Free text for the helper: the words it knows become a command, the rest goes to the chat bridge (which follows
     *  the server log, asks its model and answers with /helper say or another /helper command). */
    fun talk(p: Player, text: String) {
        val id = p.uniqueId
        val clean = Helper.POLITE.matcher(text.replace(ENDING, "").trim()).replaceAll("").trim()
        val t = clean.lowercase(Locale.ROOT)
        fun run(order: String) = command(p, SPACE.split(order))
        /** The words of the first group as the owner wrote them (with capitals): they end the line. */
        fun asWritten(found: String): String = clean.substring(clean.length - found.length)
        if (t.isEmpty()) { run("come"); return }
        if (core.pour.order(p, t) { core.say(p, it) }) return
        if (core.builder.buildOrder(id, p, t) { core.say(p, it) }) return
        val gf = GET_FROM.matcher(t)
        if (gf.matches()) { run("fetch " + gf.group(1)); return }
        val mk = MINE_KIND.matcher(t)
        if (mk.matches() && Chores.mineKind(mk.group(1)) != null) { run("mine " + mk.group(1).trim()); return }
        val mfw = MOB_FARM.matcher(t)
        if (mfw.matches()) { if (mfw.group(1).isEmpty()) run("mobfarm") else run("mobfarm " + mfw.group(1)); return }
        val pm = PERSONALITY.matcher(t)
        if (pm.matches()) { core.say(p, core.persona.personality(id, pm.group(1) ?: "reset")); return }
        val fp = FARM_AT.matcher(t)
        if (fp.matches() && !Helper.slug(fp.group(1)).like(NOT_HOME) && core.conf.contains(path(id, "places." + Helper.slug(fp.group(1))))) {
            command(p, arrayOf("watch", "farm", Helper.slug(fp.group(1))))
            return
        }
        for (w in Helper.WORDS)
            if (t.like(w[1])) { run(w[0]); return }
        val here = core.helpers[id]
        var m = Helper.FETCH_WORDS.matcher(t)
        if (m.matches() && here != null && core.fetch(p, here, m.group(1), true)) return
        m = Helper.FIND_WORDS.matcher(t)
        if (m.matches() && core.find(p, m.group(1), true)) return
        m = Helper.COLLECT_WORDS.matcher(t)
        if (m.matches() && core.placeNamed(id, m.group(1)) != null) { run("collect " + m.group(1)); return }
        m = Helper.ROUTINE_WORDS.matcher(t)
        if (m.matches()) { run("routine " + Helper.TIME_WORDS.getOrDefault(m.group(1), m.group(1)) + " " + m.group(2)); return }
        m = Helper.EVERY_WORDS.matcher(t)
        if (m.matches()) { run("routine every " + m.group(1) + " " + m.group(2)); return }
        m = Helper.UNROUTINE_WORDS.matcher(t)
        if (m.matches()) { command(p, arrayOf("routine", "remove", m.group(1))); return }
        m = Helper.GIVE_WORDS.matcher(t)
        if (m.matches() && Bukkit.getPlayer(m.group(1)) != null) { command(p, arrayOf("give", m.group(1))); return }
        m = Helper.TRADE_WORDS.matcher(t)
        if (m.matches() && here != null && core.chores.trade(p, here, m.group(1), true)) return
        m = Helper.CALLME_WORDS.matcher(t)
        if (m.matches()) { run("callme " + asWritten(m.group(1))); return }
        m = Helper.JOIN_WORDS.matcher(t)
        if (m.matches() && Bukkit.getPlayer(m.group(1)) != null) { command(p, arrayOf("join", m.group(1))); return }
        m = Helper.REMEMBER_WORDS.matcher(t)
        if (m.matches()) { run("remember " + m.group(1)); return }
        m = Helper.GOTO_WORDS.matcher(t)
        if (m.matches() && core.placeNamed(id, m.group(1)) != null) { run("goto " + m.group(1)); return }
        m = Helper.SMELT_WORDS.matcher(t)
        if (m.matches() && here != null && Material.matchMaterial(Helper.slug(m.group(1)).uppercase(Locale.ROOT)) != null) { run("smelt " + m.group(1)); return }
        m = Helper.CRAFT_WORDS.matcher(t)
        if (m.matches() && here != null && core.chores.craft(p, here, m.group(1), true)) return
        m = Helper.HELP_WORDS.matcher(t)
        if (m.matches() && Bukkit.getPlayer(m.group(1)) != null) { command(p, arrayOf("help", m.group(1))); return }
        m = Helper.SKIN_WORDS.matcher(t)
        if (m.matches()) { run("skin " + m.group(1)); return }
        m = Helper.NAME_WORDS.matcher(t)
        if (m.matches()) { run("name " + asWritten(m.group(1))); return }
        val now = System.currentTimeMillis()
        if (now - core.asked.getOrDefault(id, 0L) < 3000) { Helper.bar(p, "One thing at a time…"); return }
        core.asked[id] = now
        if (!core.helpers.containsKey(id)) run("summon")
        val name = core.name(id)
        core.plugin.logger.info("HELPER_ASK ${p.name}|${name.replace('|', ' ')}|" + (core.persona.context(p) + core.persona.personaNote(id)).replace('|', ' ') + "|" + text.replace(Regex("\\s+"), " "))
        Helper.bar(p, "$name is thinking…")
    }

    fun register(r: Commands) {
        r.register("helper", "Your helper: /helper [follow|stay|come|guard|mine|farm|torch|bag|skin <name>|name <name>|dismiss|…]", object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) {
                val p = src.executor
                if (p is Player) command(p, args) else console(src.sender, args)
            }

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> {
                if (args.size <= 1) {
                    val a = if (args.isEmpty()) "" else args[0].lowercase(Locale.ROOT)
                    return Helper.SUBS.filter { it.startsWith(a) }
                }
                if (args.size != 2) return emptyList()
                val pl = src.executor as? Player
                return when (args[0].lowercase(Locale.ROOT)) {
                    "goto", "forget" -> if (pl == null) emptyList() else core.conf.getConfigurationSection(path(pl.uniqueId, "places"))?.getKeys(false)?.toList() ?: emptyList()
                    "watch" -> listOf("on", "off", "guard", "fish", "farm", "smelt", "mine", "explore", "home", "mobfarm")
                    "style" -> listOf("sword", "bow", "shield")
                    "routine" -> listOf("morning", "noon", "evening", "night", "every", "remove", "clear")
                    "help", "join", "give" -> Pure.players().map { it.name }.filter { it != src.sender.name }
                    "skin" -> {
                        val part = args[1].lowercase(Locale.ROOT)                 // "boy" also finds blueboy and coolboy
                        (core.skins.names() + Pure.players().map { it.name }).filter { it.lowercase(Locale.ROOT).contains(part) }
                    }
                    else -> emptyList()
                }
            }
        })
    }

    /** Turns a yes/no setting around (or sets it with on/off) and returns the new value. */
    fun toggle(id: UUID, k: String, def: Boolean, args: Array<String>): Boolean {
        val v = if (args.size > 1) args[1].equals("on", ignoreCase = true) else !core.flag(id, k, def)
        put(id, k, v)
        core.save()
        return v
    }

    fun command(p: Player, args: Array<String>) {
        val id = p.uniqueId
        val sub = if (args.isEmpty()) "" else args[0].lowercase(Locale.ROOT)
        val rest = tail(args, 1)
        var h: Helper.H? = core.helpers[id]
        if (h == null && sub in listOf("sleep", "wake", "follow", "stay", "guard", "mine", "farm", "fish", "bag", "stop", "home", "unload", "fetch", "merge", "split", "big", "small", "normal", "max", "min", "defend", "help", "attack", "join", "craft", "smelt", "goto", "dance", "repair", "collect", "trade", "give", "scout", "wayback", "hide", "tag", "treasure", "hint")) {
            p.sendMessage("You have no helper here: /helper")
            return
        }
        if (h != null && h.merged && sub in listOf("stay", "guard", "come", "show", "help", "join", "dance", "hide", "tag")) {
            core.say(p, "We are one right now. Say split first.")
            return
        }
        when (sub) {
            "help" -> {
                val t = if (args.size < 2) null else Bukkit.getPlayer(args[1])
                if (t == null) { core.say(p, if (args.size < 2) "Who should I help? Say help and a player's name." else "I can't find ${args[1]}."); return }
                if (t === p) { core.stay(p, h!!, false); return }
                core.release(h!!)
                h!!.ward = t.uniqueId
                t.showEntity(core.plugin, h.m)
                h.w.teleport(t.location)
                core.say(p, "I will look after ${t.name} until you call me back.")
                t.sendMessage(Component.text("<${core.name(id)}> ${p.name} sent me to look after you."))
            }
            "big" -> core.movement.resize(p, h!!, core.size(id) * 1.5, true)
            "small" -> core.movement.resize(p, h!!, core.size(id) / 1.5, true)
            "normal" -> core.movement.resize(p, h!!, 1.0, true)
            "defend" -> {
                val on = !(args.size > 1 && args[1].equals("off", ignoreCase = true))
                if (h!!.merged) { h.defend = on; core.say(p, if (on) "I strike what comes near us. Say defend off and the fighting is yours again." else "The fighting is yours again.") }
                else { put(id, "passive", !on); core.save(); core.say(p, if (on) "I keep the monsters off you." else "I leave the monsters alone.") }
            }
            "max" -> core.movement.resize(p, h!!, Helper.MAX_SIZE, true)
            "min" -> core.movement.resize(p, h!!, Helper.MIN_SIZE, true)
            "merge" -> core.movement.merge(p, h!!)
            "split" -> core.movement.split(p, h!!)
            "", "summon" -> {
                if (h != null && (sub.isEmpty() || h.merged)) { p.sendMessage(Component.text(USAGE, NamedTextColor.GOLD)); return }
                put(id, "active", true)
                core.save()
                core.spawn(p, null)
                p.sendMessage(Component.text("Your helper is here! Right-click it to make it wait or follow. /helper for more.", NamedTextColor.GOLD))
            }
            "follow" -> core.stay(p, h!!, false)
            "stay" -> core.stay(p, h!!, true)
            "mobfarm" -> core.mobfarm(p, h!!, rest)
            "continue" -> core.carryOn(p, h!!)
            "rescue" -> core.rescue(p, h!!)
            "stop" -> {
                val worked = h!!.job != Helper.Job.NONE
                core.stay(p, h, false)
                if (worked) core.say(p, "Okay, I stopped.")
            }
            "come" -> {
                if (h == null) { command(p, arrayOf("summon")); return }
                h.w.teleport(p.location)
                core.stay(p, h, false)
            }
            "guard" -> {
                core.release(h!!)
                h!!.stance = Helper.Stance.GUARD
                h.anchor = h.w.location
                Helper.bar(p, "Your helper guards this spot")
            }
            "passive", "fight" -> {
                put(id, "passive", sub == "passive")
                core.save()
                if (h != null && sub == "passive") h.w.target = null
                Helper.bar(p, if (sub == "passive") "Your helper will not fight" else "Your helper fights for you")
            }
            "mine" -> core.chores.startMine(p, h!!, rest)
            "farm" -> core.chores.startFarm(p, h!!)
            "fish" -> core.chores.startFish(p, h!!)
            "light" -> Helper.bar(p, if (toggle(id, "light", false, args)) "Your helper carries a light" else "Your helper put the light out")
            "bridge" -> Helper.bar(p, if (toggle(id, "bridge", false, args)) "Your helper builds under your feet (look up for steps)" else "No more bridge building")
            "show" -> {
                val v = toggle(id, "show", false, args)
                h?.m?.setVisibleByDefault(v)
                Helper.bar(p, if (v) "Everyone can see your helper" else "Only you can see your helper")
            }
            "sethome" -> {
                put(id, "home", Helper.spot(p.location))
                core.save()
                core.awayWork.yards.remove(id)
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "execute as ${p.name} at @s run function supermann:home_save")   // /home goes here too
                core.say(p, "Got it, this is home. I bring my things to the chests here.")
            }
            "home" -> {
                val l = core.home(id)
                if (l == null) { core.say(p, "I don't know where home is. Stand there and say sethome."); return }
                core.travel(p, h!!, l)
                core.say(p, "Home again!")
            }
            "unload" -> core.unload(p, h!!, false)
            "fetch" -> core.fetch(p, h!!, rest, false)
            "find" -> core.find(p, rest, false)
            "torch" -> Helper.bar(p, if (toggle(id, "torch", false, args)) "Your helper puts torches where it is dark" else "No more torches")
            "pickup" -> Helper.bar(p, if (toggle(id, "pickup", true, args)) "Your helper picks things up" else "Your helper leaves things on the ground")
            "talk" -> {
                val on = if (args.size > 1) args[1].equals("on", ignoreCase = true) else !core.talking.contains(id)
                if (on) core.talking.add(id) else core.talking.remove(id)
                put(id, "talk", if (on) true else null)                          // kept over logouts and restarts
                core.save()
                p.sendMessage(Component.text(if (on) "Talk mode: everything you write now goes to ${core.name(id)} and nobody else sees it. Say \"h\" or \"talk off\" to chat with the others again."
                    else "Talk mode is off: your chat goes to everyone again. A line that starts with a full stop still goes to ${core.name(id)}.", NamedTextColor.GRAY))
            }
            "quiet" -> Helper.bar(p, if (toggle(id, "quiet", false, args)) "Your helper keeps quiet" else "Your helper talks again")
            "bag", "chest" -> p.openInventory(core.bag(id))
            "unequip" -> {
                val g = core.gear(id)
                var any = false
                for (i in g.indices) { any = any or !Helper.empty(g[i]); Helper.give(p, g[i]); g[i] = null }
                core.store(id, "gear", g)
                core.save()
                if (h != null) core.dress(id, h)
                Helper.bar(p, if (any) "You got its gear back" else "It has none of your gear")
            }
            "hello" -> {
                if (h == null) command(p, arrayOf("summon"))
                h = core.helpers[id]
                if (h != null && !h.merged) h.dance = 80                         // a wave, then a little dance
                core.say(p, "Hi ${core.nick(p)}!")
            }
            "dance" -> h!!.dance = 50
            "sleep" -> core.sleep(p, h!!)
            "wake" -> { val was = h!!.sleep || h.bedGo != null; core.stay(p, h, false); if (was) core.say(p, "I am up! What do we do?") }
            "scout" -> core.scout(p, h!!)
            "wayback" -> core.wayback(p, h!!)
            "hide" -> core.startGame(p, h!!, true)
            "tag" -> core.startGame(p, h!!, false)
            "treasure" -> core.startTreasure(p, h!!)
            "hint" -> core.say(p, if (h!!.treasure == null) "There is no treasure hidden right now. Say treasure and I bury one." else core.clue(p, h))
            "style" -> {
                val st = if (args.size < 2) "" else args[1].lowercase(Locale.ROOT)
                if (st !in listOf("sword", "bow", "shield")) { p.sendMessage("Usage: /helper style <sword|bow|shield>"); return }
                put(id, "style", st)
                core.save()
                if (h != null) { h.foe = null; h.w.target = null }
                Helper.bar(p, if (st == "bow") "Your helper shoots from where it stands" else if (st == "shield") "Your helper draws the monsters onto itself" else "Your helper fights up close")
            }
            "build" -> if (!core.builder.buildOrder(id, p, args.joinToString(" ").lowercase(Locale.ROOT)) { core.say(p, it) }) core.say(p, "I can build a little house: build house (here, in front of you), build house <x> <y> <z>, and undo build.")
            "sum" -> core.say(p, core.awayWork.sum(id))
            "log" -> core.say(p, text(id, "away.report", "").ifEmpty { "Nothing to tell from the last time you were away." })
            "finds" -> core.say(p, core.awayWork.finds(id))
            "shear" -> core.chores.woolTrip(p) { }
            "tidy" -> {
                val here = Helper.stores(p.location, 16)                         // the chests where its owner stands, or else those at home
                val hm = core.home(id)
                val atHome = hm != null && hm.world === p.world && hm.distanceSquared(p.location) <= Helper.HOME * Helper.HOME
                val near = here.size >= 2 && !atHome
                val n = if (near) core.chores.tidy(here) else core.chores.tidy(id)
                val where = if (near) "here" else "at home"
                val stuck = core.chores.tidyStuck
                core.say(p, if (n < 0) (if (here.size == 1) "There is only one chest here, and I" else "I see no chests here, and I") + " need at least two chests within 100 blocks of home to tidy there (say sethome)."
                    else if (n == 0) "The chests $where are tidy already."
                    else "Done: ${things(n)} in the chests $where moved to where the rest of its kind is." +
                        if (stuck > 0) " $stuck" + (if (stuck == 1) " thing sits" else " things sit") + " in a chest for something else and I found no better chest: an empty chest there would help." else "")
            }
            "repair" -> core.chores.repair(p, h!!)
            "collect" -> core.chores.collect(p, h!!, rest)
            "trade" -> core.chores.trade(p, h!!, rest, false)
            "give" -> {
                val t = if (args.size < 2) null else Bukkit.getPlayer(args[1])
                val it = p.inventory.itemInMainHand
                if (t == null || t === p) { core.say(p, if (args.size < 2) "Who should get it? Say give and a player's name." else "I can't find ${args[1]}."); return }
                if (Helper.empty(it)) { core.say(p, "Hold what I should bring to ${t.name} in your hand."); return }
                val what = "${it.amount} ${Helper.word(it.type)}"
                p.inventory.setItemInMainHand(null)
                Helper.give(t, it)
                core.zip(p, h!!)
                t.playSound(t.location, Sound.ENTITY_ITEM_PICKUP, 0.6f, 1f)
                core.say(p, "I brought $what to ${t.name}.")
                t.sendMessage(Component.text("<${core.name(id)}> ${p.name} sent you $what."))
            }
            "routines" -> {
                val rs = core.routineList(id)
                if (rs.isEmpty()) { core.say(p, "I have no routines. Say for example: every morning farm and smelt."); return }
                core.say(p, "My routines:" + numbered(rs) + " Remove one with: remove routine <number>. Remove all with: clear routines.")
            }
            "routine" -> {
                val rs = core.routineList(id)
                val a1 = if (args.size < 2) "" else args[1].lowercase(Locale.ROOT)
                if (a1 == "clear" || a1 == "reset") {
                    put(id, "routines", null)
                    core.save()
                    h?.ran?.clear()
                    core.say(p, if (rs.isEmpty()) "I had no routines." else "All ${rs.size} routines are gone. A fresh start!")
                    return
                }
                if (a1 == "remove" || a1 == "delete") {
                    val n = if (args.size < 3 || !args[2].like("\\d{1,2}")) 0 else args[2].toInt()
                    if (n < 1 || n > rs.size) { core.say(p, if (rs.isEmpty()) "I have no routines." else "Which one? I have ${rs.size}. Say routines to see them."); return }
                    val gone = rs.removeAt(n - 1)
                    put(id, "routines", rs)
                    core.save()
                    core.say(p, "Removed: " + gone.replace("|", ": ") + ".")
                    return
                }
                val every = a1 == "every" && args.size > 3 && args[2].like("\\d{1,3}") && args[2].toInt() > 0
                if (!every && !Helper.TIMES.containsKey(a1) || args.size < (if (every) 4 else 3)) {
                    p.sendMessage("Usage: /helper routine <morning|noon|evening|night|every <minutes>> <orders>, /helper routine remove <number>, /helper routine clear")
                    return
                }
                if (rs.size >= 10) { core.say(p, "Ten routines is all I can keep in my head. Remove one first."); return }
                val orders = tail(args, if (every) 3 else 2).replace('|', ' ').trim()
                rs.add((if (every) "every " + args[2] else a1) + "|" + orders)
                put(id, "routines", rs)
                core.save()
                core.say(p, "Okay: " + (if (every) "every " + args[2] + " minutes" else "every $a1") + " I will: $orders. (Where I am standing then.)")
            }
            "callme" -> {
                var nick = rest.replace('|', ' ').trim()
                if (nick.isEmpty()) { p.sendMessage("Usage: /helper callme <name>"); return }
                if (nick.length > 24) nick = nick.substring(0, 24)
                put(id, "nick", nick)
                core.save()
                core.say(p, "Okay, $nick it is!")
            }
            "attack" -> {
                val eye = p.eyeLocation
                val hit = p.world.rayTraceEntities(eye, eye.direction, 48.0, 0.4) { it is LivingEntity && it !is Player && it !is Mannequin && core.ownerOf(it) == null }
                val le = hit?.hitEntity as? LivingEntity
                if (le == null) { core.say(p, "Look at what I should attack."); return }
                val what = le.type.name.lowercase(Locale.ROOT).replace('_', ' ')
                if (h!!.merged) { le.damage(core.damage(id), p); p.swingMainHand(); return }
                core.release(h)
                h.ordered = le.uniqueId
                if (Helper.dist2(h.w, le.location) > 12 * 12) h.w.teleport(le.location)
                h.w.target = le
                Helper.bar(p, "Your helper goes for the $what")
            }
            "join" -> {
                val t = if (args.size < 2) null else Bukkit.getPlayer(args[1])
                val o = if (t == null || t === p) null else core.helpers[t.uniqueId]
                if (t == null || o == null || o.merged || (o.job == Helper.Job.NONE && o.stance != Helper.Stance.GUARD)) {
                    core.say(p, if (t == null) "Whose helper should I join? Say join and a player's name." else "${t.name}'s helper is not doing a job I can join.")
                    return
                }
                core.release(h!!)
                h!!.anchor = o.anchor
                h.done = 0
                h.stuck = 0
                h.cast = 0
                if (o.job == Helper.Job.NONE) h.stance = Helper.Stance.GUARD
                else { h.job = o.job; h.queue = o.queue }                       // one shared list: they split the work
                h.w.teleport(o.w.location)
                core.say(p, "I am working with ${t.name}'s helper now. Say stop to get me back.")
                t.sendMessage(Component.text("<${core.name(t.uniqueId)}> ${p.name}'s helper ${core.name(id)} is helping me."))
            }
            "craft" -> core.chores.craft(p, h!!, rest, false)
            "smelt" -> core.chores.smelt(p, h!!, rest)
            "watch" -> {
                val a1 = if (args.size < 2) "" else args[1].lowercase(Locale.ROOT)
                if (!Helper.AWAY_JOBS.contains(a1)) {
                    val on = toggle(id, "watch", false, args)
                    val job = text(id, "away.job", "")
                    Helper.bar(p, if (!on) "Your helper leaves with you when you log out" else if (job.isEmpty()) "Your helper guards home while you are logged out" else "Your helper will $job at home while you are logged out")
                    return
                }
                val at = if (a1 == "mobfarm") "mobfarm" else if (a1 == "farm" && args.size > 2) tail(args, 2) else null
                if (at != null) {                                               // work at a saved place
                    if (core.placeNamed(id, at) == null) { core.say(p, "I know no place called $at. Stand there and say remember $at first."); return }
                    newJob(id, "place")
                    put(id, "away.place", at)
                    core.save()
                    core.awayWork.yards.remove(id)
                    core.awayWork.mobYards.remove(id)
                    core.say(p, "When you log out I will work at $at. $AT_PLACE")
                    return
                }
                if (a1 == "mine") {
                    val target = if (args.size < 3) null else Explorer.oreTarget(tail(args, 2))
                    if (target == null) { core.say(p, "Dig for what? Say for example: watch mine diamond. I know diamond, coal, iron, gold, copper, redstone, lapis, emerald, quartz, ancient debris and obsidian."); return }
                    put(id, "away.target", target)
                    core.awayOre.remove(id)
                    core.awayScan.remove(id)
                }
                put(id, "watch", true)
                put(id, "away.job", if (a1 == "guard") null else a1)
                put(id, "away.rest", if (a1 == "guard") true else null)
                core.save()
                val hrs = core.conf.getDouble("settings.away-hours", 0.0)
                val hours = if (hrs > 0) ", for up to " + hrs.toString().replace(Regex("\\.0$"), "") + " hours" else ", for as long as you are away"
                val work = when (a1) {
                    "fish" -> "fish in the water at home"
                    "farm" -> "harvest and replant the fields at home"
                    "mine" -> "dig for " + text(id, "away.target", "ore").lowercase(Locale.ROOT).replace('_', ' ') + " within 128 blocks of home"
                    "mobfarm" -> "work at the mob farm" + (if (core.conf.contains(path(id, "places.mobfarm"))) "" else " (stand in its killing room and say remember mobfarm first)") + ": call the monsters, kill what comes to me and keep the drops and the experience for you"
                    "home" -> "work at home: fish, tend the fields, feed and shear the animals, slaughter when there are more than twelve grown ones of a kind, keep the furnaces going and the doors and gates shut"
                    "explore" -> "explore the land around home and remember the buildings I find"
                    else -> "keep the furnaces at home going, with ore and fuel from the chests and your magic barrel"
                }
                core.say(p, if (core.home(id) == null) "I need a home for that first. Stand at home and say sethome."
                    else if (a1 == "guard") "When you log out I stay and guard home."
                    else "When you log out I will $work$hours, also when nobody else is here. It goes in the chests at home, and I tell you how it went when you are back.")
            }
            "pause", "resume" -> {
                if (!p.isOp) { core.say(p, "Only an operator can do that."); return }
                console(p, arrayOf(sub))
            }
            "remember" -> {
                val k = Helper.slug(rest)
                if (k.isEmpty()) { p.sendMessage("Usage: /helper remember <name>"); return }
                put(id, "places.$k", Helper.spot(p.location))
                core.save()
                core.say(p, "I will remember this place as ${k.replace('_', ' ')}.")
            }
            "forget" -> {
                val k = Helper.slug(rest)
                val had = k.isNotEmpty() && core.conf.contains(path(id, "places.$k"))
                put(id, "places.$k", null)
                core.save()
                core.say(p, if (had) "Forgotten." else "I don't know a place called $rest.")
            }
            "places" -> {
                val known = ArrayList<String>(core.conf.getConfigurationSection(path(id, "places"))?.getKeys(false) ?: emptySet())
                if (core.home(id) != null) known.add(0, "home")
                core.say(p, if (known.isEmpty()) "I don't remember any places yet. Say: remember this place as the mine." else "I remember: " + known.joinToString(", ").replace('_', ' ') + ".")
            }
            "goto" -> {
                val l = core.placeNamed(id, rest)
                if (l == null) { core.say(p, "I don't know a place called $rest."); return }
                core.travel(p, h!!, l)
                core.say(p, "Here we are!")
            }
            "skin" -> {
                if (args.size < 2) { p.sendMessage("Usage: /helper skin <skin from skins/ or a Minecraft player name>"); return }
                val want = args.drop(1).joinToString("_")
                val s = Skins.slug(want)
                if (core.skins.packProfile(s) != null) put(id, "skin", "pack:$s")
                else if (args.size == 2 && args[1].like("[A-Za-z0-9_]{3,16}")) put(id, "skin", args[1])
                else {
                    val have = core.skins.names()
                    p.sendMessage("No skin called $want. " + (if (have.isEmpty()) "No skins yet" else "Skins: " + have.joinToString(", ")) +
                        ". New PNG files in skins/ on the server are ready about 20 s after you save them. A Minecraft player name (3-16 letters) works too.")
                    return
                }
                core.save()
                if (h != null) h.m.setProfile(core.profile(p))
                if (core.skins.packProfile(s) != null && core.skins.signed(s) == null) core.plugin.logger.info("HELPER_SIGN ${p.name}|$s")   // ready for the next merge
                if (h != null && h.merged) core.wearSkin(p, false)
                core.say(p, Persona.look(want))
            }
            "name" -> {
                var name = rest.replace('|', ' ').trim()
                if (name.length < 2) { p.sendMessage("Usage: /helper name <name> (at least two letters)"); return }
                if (name.length > 32) name = name.substring(0, 32)
                put(id, "name", name)
                core.save()
                core.names[id] = name.lowercase(Locale.ROOT)
                h?.m?.customName(core.title(p))
                p.sendMessage(Component.text("Your helper is now called $name. Say \"$name\" in chat and it comes.", NamedTextColor.GOLD))
            }
            "dismiss", "off" -> {
                put(id, "active", false)
                core.save()
                core.despawn(id, true)
                p.sendMessage(Component.text("Your helper went home. /helper brings it back.", NamedTextColor.GOLD))
            }
            "say" -> if (rest.isNotEmpty()) core.say(p, rest, false)
            "personality" -> core.say(p, core.persona.personality(id, rest))
            "buildplan" -> core.builder.buildPlan(id) { core.say(p, it) }
            "ask" -> talk(p, rest)
            else -> talk(p, args.joinToString(" "))
        }
    }
}
