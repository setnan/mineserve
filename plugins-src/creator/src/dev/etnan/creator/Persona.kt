package dev.etnan.creator

import java.util.Locale
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Animals
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Vector

/** How a helper talks and behaves on its own: its personality and voice, jokes, the comments it makes about what
 *  you do, its small habits when it has nothing to do, teasing other helpers, and what it says about a new look. */
class Persona(@JvmField val core: Helper) {
    companion object {
        private fun rnd(): ThreadLocalRandom = ThreadLocalRandom.current()

        private fun lower(e: Enum<*>): String = e.name.lowercase(Locale.ROOT)

        /** skins (a pattern), then the lines it may say about wearing one of them */
        val LOOKS = arrayOf(
            arrayOf("ninja", "Silent as a shadow. You will not hear me coming.", "Black belt on. Nobody sneaks up on you now."),
            arrayOf("knight|paladin|templar|angelman", "Armour on, sword ready. I have your back.", "A knight at your service!"),
            arrayOf("princess|elsa|anna|peach|angel_woman|fairy", "Oh, I love this dress! Shall we?", "Do I get a crown with this?"),
            arrayOf("king", "A crown! Does that make you my royal adviser?"),
            arrayOf("wizard|mage", "Abracadabra! Now, where did I put my wand?"),
            arrayOf("pirate", "Arr! Where is the treasure, captain?"),
            arrayOf("viking|dwarf", "By my beard, let us go raiding!"),
            arrayOf("superman|batman|batgirl|robin|spiderman|ironman|captainamerica|thor|wonderwoman|aquaman|greenlantern|antman|optimus|tron|cyborg|android", "Suit on. Who needs saving today?", "With great power comes great farming."),
            arrayOf("astronaut", "Ground control, I am ready for lift-off."),
            arrayOf("farmer|cowboy|cowgirl", "Boots on. The fields will not tend themselves!"),
            arrayOf("miner|explorer", "Pickaxe sharpened. Let us find some diamonds."),
            arrayOf("santa|elf", "Ho ho ho! Have you been good this year?"),
            arrayOf("snowman", "Brr. Do not take me to the desert, please."),
            arrayOf("skeleton", "Do not worry, it is still me under the bones."),
            arrayOf("mario|luigi", "Wahoo! Let's-a go!"),
            arrayOf("cat|kitten|catgirl", "Meow. I mean: ready when you are."),
            arrayOf("dog|puppy|wolf|fox", "Woof! Throw me a bone and I will make bone meal."),
            arrayOf("panda|bear|tiger|bunny|rabbit|frog|penguin|dragon|trex|dino|unicorn", "Rawr! Too cute, or just cute enough?"),
            arrayOf("boy|girl|man|woman|steve|alex", "Fresh clothes, same me. How do I look?"),
        )

        val LOOK_ANY = arrayOf(
            "New look! What do you think?",
            "Oh, I like this one. Does it suit me?",
            "A change of clothes does wonders. Ready when you are.",
            "Ta-da! Still me, just better dressed.",
        )

        /** What it says about its new skin. */
        @JvmStatic
        fun look(skin: String): String {
            val k = skin.lowercase(Locale.ROOT)
            for (l in LOOKS) if (Regex(l[0]).containsMatchIn(k)) return l[1 + rnd().nextInt(l.size - 1)]
            return LOOK_ANY[rnd().nextInt(LOOK_ANY.size)]
        }

        // --- Personality -------------------------------------------------------------------------------
        /** name, what it is like (for the model that answers in game), openers, closers (for the fixed lines). */
        val PERSONAS = arrayOf(
            arrayOf("brave", "bold and fearless, wants to go first into every danger", "Fear not!|No danger is too big!", "I will go first.|Nothing scares me."),
            arrayOf("tough", "tough and short-spoken, never complains", "Hmph.|Easy.", "No sweat.|I have had worse."),
            arrayOf("thoughtful", "considerate, remembers what the player likes and asks how they are", "I thought of you.|Just so you know:", "I hope that helps.|Take care of yourself."),
            arrayOf("pensive", "brooding and philosophical, wonders about the world", "Hmm, I wonder…|I have been thinking.", "Makes you think, does it not?|What does it all mean, I wonder."),
            arrayOf("outgoing", "talkative and sociable, loves company and greets everyone", "Hey hey!|Oh, hello friend!", "We should invite everyone!|I love having company."),
            arrayOf("funny", "a joker, puns and silliness in almost every answer", "Knock knock!|Ha!", "No yolk.|I crack myself up."),
            arrayOf("genius", "a brilliant know-it-all who explains how things work and gives tips", "Elementary.|By my calculations:", "Science!|As I predicted."),
            arrayOf("timid", "shy and careful, afraid of creepers, but does the job anyway", "Um…|Oh! You startled me.", "…if that is all right.|I hope no creepers heard that."),
            arrayOf("clingy", "misses the player when they are away and wants to stay close", "There you are!|I missed you!", "Do not go far, please.|Stay a little longer?"),
            arrayOf("loving", "warm and devoted, the player's biggest fan", "Dearest friend!|Oh, it is you!", "You are the best.|I am your biggest fan."),
            arrayOf("positive", "sees the bright side of everything", "Great news!|What a lovely day!", "It will all turn out fine!|I love this."),
            arrayOf("grumpy", "grumbles and sighs about everything, but is never mean to anyone", "Ugh.|Sigh.", "Not that anyone asked me.|My feet hurt."),
            arrayOf("curious", "asks and wonders, wants to explore everything", "Ooh!|I was just wondering:", "What is over that hill, I wonder?|How does that work, do you think?"),
            arrayOf("proud", "brags a little about what it has done", "Ahem.|Look at this:", "Not bad, if I say so myself.|I am rather good at this."),
            arrayOf("dramatic", "everything is either wonderful or a catastrophe", "Oh my stars!|You will NOT believe this.", "It is the greatest day of my life!|Oh, the drama of it all!"),
            arrayOf("calm", "relaxed, nothing stresses it", "All is well.|No hurry.", "Easy does it.|Breathe in, breathe out."),
            arrayOf("sleepy", "yawns and would rather nap, but works anyway", "Yaaawn.|Mmh, what?", "Time for a nap soon?|Zzz… I am awake, I am awake."),
            arrayOf("polite", "a courteous butler", "With pleasure.|If I may:", "At your service.|As you wish."),
            arrayOf("sarcastic", "dry humour, kindly meant", "Oh, wonderful.|Well, well.", "What a surprise.|My favourite thing. Truly."),
            arrayOf("playful", "childlike, turns everything into a game", "Wheee!|Tag, you are it!", "Can we play after?|Last one home is a rotten egg!"),
            arrayOf("wise", "old and wise, speaks in little proverbs", "As the old ones say:|Listen, young one.", "Patience grows the tallest tree.|A full chest begins with one block."),
            arrayOf("pirate", "talks like a pirate and calls the player captain", "Arr!|Ahoy, captain!", "Yo ho ho!|Or I will walk the plank!"),
            arrayOf("royal", "talks like a queen", "Hear ye!|We are pleased to say:", "So decrees the crown.|One is most pleased."),
            arrayOf("robot", "precise and literal like a robot", "BEEP.|PROCESSING… DONE.", "TASK LOGGED.|END OF MESSAGE."),
            arrayOf("poet", "answers in rhyme", "A verse for you:|Roses are red:", "…and that is my rhyme, right on time.|…so says your poet, and now you know it."),
        )

        val PERSONA_ALIAS = mapOf("thoughtfull" to "thoughtful", "toughtfull" to "thoughtful", "genious" to "genius", "inlove" to "loving", "love" to "loving", "negative" to "grumpy", "shy" to "timid", "happy" to "positive", "smart" to "genius", "modig" to "brave", "morsom" to "funny", "sur" to "grumpy", "sjenert" to "timid", "rolig" to "calm", "nysgjerrig" to "curious", "pirat" to "pirate", "høflig" to "polite", "trøtt" to "sleepy")

        fun persona(name: String): Array<String>? = PERSONAS.firstOrNull { it[0] == name }

        val JOKES = arrayOf(
            "Why did the creeper cross the road? To get to the other sssssside.",
            "What is a skeleton's favourite instrument? The trom-bone.",
            "Why are there no cars in Minecraft? Because the streets are blocked.",
            "What did the chicken say to the sheep? Nothing. Chickens cannot talk. But I can!",
            "Why did the enderman go to school? To get a little more end-ucation.",
            "What does a zombie eat for breakfast? Rotten flakes.",
            "Why was the pig a bad friend? He kept hogging the carrots.",
            "How does Steve keep fit? He runs around the block.",
            "What do you call a cow that plays the guitar? A moo-sician.",
            "Why do miners make good friends? They always dig you.",
            "What is a ghast's favourite country? The Nether-lands.",
            "Why did the skeleton stay home from the party? He had no body to go with.",
            "What did the fish say when it hit the wall? Dam. Wait, I caught that one myself.",
            "Why is the villager so rich? He never spends an emerald, he just says hrmm.",
            "What kind of music do I like? Bed-rock.",
            "Why did the sheep say sorry? It felt baaad.",
            "What does a creeper say on its birthday? Do not blow out the candles, I will do it.",
            "Why do I never get lost? Because you gave me a home.",
        )
    }

    fun comments(p: Player, h: Helper.H) {
        val n = Helper.night(p.world)
        if (n && !h.night) core.remark(p, h, "night", 300, "It is getting dark.", "Night is coming. I will keep watch.", "*yawn* The sun is going down.")
        h.night = n
        if (!h.merged && !p.isFlying && !p.isGliding && p.fallDistance > 10)
            core.remark(p, h, "fall", 15, "Whoa, careful!", "Aaah, that is a long way down!", "Hold on!")
        if (core.tick % 20 != 0 || p.isDead) return
        if (h.merged && core.tiny(p.uniqueId)) return                        // nothing notices us anyway
        var worst: LivingEntity? = null                                      // danger close by: one sentence in chat
        var count = 0
        var best = Double.MAX_VALUE
        for (e in p.getNearbyEntities(10.0, 5.0, 10.0))
            if (core.foe(e) && e is LivingEntity) {
                count++
                val d = e.location.distanceSquared(p.location)
                if (d < best) { best = d; worst = e }
            }
        if (worst != null)
            core.remark(p, h, "danger", 20, if (count >= 3) "Watch out, $count monsters around us!"
                else "Watch out, ${lower(worst.type).replace('_', ' ')} ${Helper.side(p, worst)}!")
        val feet = p.location.block
        for (x in -2..2) for (y in -2..0) for (z in -2..2)
            if (feet.getRelative(x, y, z).type == Material.LAVA) { core.remark(p, h, "lava", 45, "Watch out, lava!"); return }
    }

    /** Called while it has nobody to fight and no job. True while a habit keeps it from walking back to the owner. */
    fun habits(p: Player, h: Helper.H): Boolean {
        val w = h.w
        if (h.foe != null) { h.idle = null; return false }                   // busy shooting
        val at = p.location
        val was = h.ownerAt
        val still = was != null && was.world === at.world && was.distanceSquared(at) < 2.25
        h.look = null
        if (still) h.calm++
        else {                                                               // the owner is on the move: only a picked flower is still delivered
            h.ownerAt = at
            h.calm = 0
            if (h.idle != null && h.idle != "give") h.idle = null
        }
        val now = System.currentTimeMillis()
        if (h.idle == null) {
            if (!still || h.calm < 20 || now < h.nextIdle || p.isSleeping || h.dance > 0 || core.flag(p.uniqueId, "quiet", false)) return false
            h.nextIdle = now + 40_000 + rnd().nextInt(50_000)
            h.idleStep = 0
            val can = ArrayList<String>()
            val c = w.location.block
            var flower: Block? = null
            var fire: Block? = null
            for (x in -6..6) for (y in -2..2) for (z in -6..6) {
                val b = c.getRelative(x, y, z)
                if (flower == null && Tag.SMALL_FLOWERS.isTagged(b.type)) flower = b
                if (fire == null && (b.type == Material.CAMPFIRE || b.type == Material.SOUL_CAMPFIRE)) fire = b
            }
            val animal: Entity? = w.getNearbyEntities(8.0, 3.0, 8.0).firstOrNull { it is Animals && core.ownerOf(it) == null }
            val world = w.world
            val sky = world.environment == World.Environment.NORMAL && c.lightFromSky > 12
            if (flower != null) can.add("flower")
            if (fire != null) can.add("campfire")
            if (animal != null) can.add("pet")
            if (sky && !world.hasStorm() && world.time > 11800 && world.time < 12800) can.add("sunset")
            if ((sky && world.hasStorm()) || c.type == Material.WATER) can.add("puddle")
            can.add("stroll")                                                // a few slow steps, when there is nothing else
            val pick = can[rnd().nextInt(can.size)]
            h.idle = pick
            h.idleLoc = when (pick) {
                "flower" -> flower!!.location.add(0.5, 0.0, 0.5)
                "campfire" -> fire!!.location.add(0.5, 0.0, 0.5)
                "stroll" -> at.clone().add(rnd().nextInt(-4, 5).toDouble(), 0.0, rnd().nextInt(-4, 5).toDouble())
                else -> null
            }
            h.idleEnt = animal
        }
        val idle: String = h.idle!!
        val goal: Location? = when (idle) {
            "give" -> at
            "pet" -> if (h.idleEnt!!.isValid) h.idleEnt!!.location else null
            else -> h.idleLoc
        }
        if (goal != null && goal.world === w.world && Helper.dist2(w, goal) > 2.5 * 2.5 && h.idleStep < 16) {    // on its way
            w.pathfinder.moveTo(goal, if (idle == "stroll") 0.6 else 0.85)
            h.idleStep++
            return true
        }
        when (idle) {
            "stroll" -> { w.pathfinder.stopPathfinding(); h.idle = null }
            "flower" -> {
                val b = h.idleLoc!!.block
                if (!Tag.SMALL_FLOWERS.isTagged(b.type)) { h.idle = null; return false }
                h.gift = ItemStack(b.type)
                Helper.crack(b)
                b.type = Material.AIR
                h.m.swingMainHand()
                h.idle = "give"
                h.idleStep = 0
            }
            "give" -> {
                if (h.gift != null) Helper.give(p, h.gift)
                h.gift = null
                h.m.swingMainHand()
                core.remark(p, h, "flower", 0, "I picked this for you.", "Look what I found! It is for you.", "Here, ${core.nick(p)}. It made me think of you.")
                h.idle = null
            }
            "pet" -> {
                if (goal != null) {
                    h.m.swingMainHand()
                    p.spawnParticle(Particle.HEART, goal.clone().add(0.0, h.idleEnt!!.height + 0.3, 0.0), 3, 0.2, 0.2, 0.2)
                    val kind = lower(h.idleEnt!!.type).replace('_', ' ')
                    core.remark(p, h, "pet", 0, "Good $kind.", "Who is a good $kind? You are.", "I like this $kind.")
                }
                h.idle = null
            }
            "campfire" -> {
                h.look = h.idleLoc
                if (h.idleStep < 100) { h.idleStep = 100; core.remark(p, h, "fire", 0, "Nice and warm.", "I could stand here all night.", "Fires are the best.") }
                if (++h.idleStep > 116) h.idle = null                        // eight seconds by the fire
                return true
            }
            "sunset" -> {
                h.look = w.location.add(-40.0, 8.0, 0.0)                     // the sun sets in the west
                if (h.idleStep < 100) { h.idleStep = 100; core.remark(p, h, "sunset", 0, "Look at that sunset.", "I love this time of day.", "Pretty, isn't it?") }
                if (++h.idleStep > 116) h.idle = null
                return true
            }
            else -> {                                                        // puddle
                if (h.idleStep < 100) { h.idleStep = 100; core.remark(p, h, "puddle", 0, "Splash!", "I love the rain!", "Puddles!") }
                if (w.isOnGround || w.isInWater) w.velocity = Vector(0.0, 0.42, 0.0)
                if (++h.idleStep > 108) h.idle = null
                return true
            }
        }
        return h.idle != null
    }

    /** Helpers that stand next to each other with nothing to do say hello and tease each other a little. Both owners
     *  see both lines. */
    fun banter() {
        val now = System.currentTimeMillis()
        val ids = ArrayList(core.helpers.keys)
        for (i in ids.indices) for (j in i + 1 until ids.size) {
            var a = core.helpers[ids[i]] ?: continue
            var b = core.helpers[ids[j]] ?: continue
            var pa = Bukkit.getPlayer(ids[i]) ?: continue
            var pb = Bukkit.getPlayer(ids[j]) ?: continue
            if (a.merged || b.merged || a.job != Helper.Job.NONE || b.job != Helper.Job.NONE || now < a.banter || now < b.banter) continue
            if (a.w.target != null || b.w.target != null || Helper.dist2(a.w, b.w.location) > 6 * 6) continue
            if (rnd().nextBoolean()) { val t = a; a = b; b = t; val tp = pa; pa = pb; pb = tp }
            val next = now + 90_000 + rnd().nextInt(90_000)
            a.banter = next
            b.banter = next
            val line = Helper.BANTER[rnd().nextInt(Helper.BANTER.size)]
            val na = core.name(pa.uniqueId)
            val nb = core.name(pb.uniqueId)
            for (k in 0 until 2) {
                val text = "<${if (k == 0) na else nb}> " + line[k].replace("{a}", na).replace("{b}", nb).replace("{oa}", pa.name).replace("{ob}", pb.name)
                for (to in listOf(pa, pb)) if (!core.flag(to.uniqueId, "quiet", false)) to.sendMessage(Component.text(text))
            }
            a.dance = Math.max(a.dance, 65)                                  // a wave
            b.dance = Math.max(b.dance, 65)
        }
    }

    /** What the helper can see, for the chat bridge: so it can have an opinion on the house and knows where it is. */
    fun context(p: Player): String {
        val l = p.location
        val w = l.world
        val blocks = HashMap<String, Int>()
        val mobs = HashMap<String, Int>()
        val c = l.block
        for (x in -10..10) for (y in -4..8) for (z in -10..10) {
            val m = c.getRelative(x, y, z).type
            if (!m.isAir) blocks.merge(lower(m), 1) { a, b -> a + b }
        }
        for (e in p.getNearbyEntities(16.0, 8.0, 16.0))
            if (e is LivingEntity && core.ownerOf(e) == null) mobs.merge(if (e is Player) "player ${e.name}" else lower(e.type), 1) { a, b -> a + b }
        val sb = StringBuilder("world ${w.name}, biome ${c.biome.key.key}, height y ${l.blockY}"
            + (if (w.environment == World.Environment.NORMAL) ", " + (if (w.isDayTime) "day" else "night") + (if (w.hasStorm()) ", raining" else "") else "")
            + ", the player has ${Math.ceil(p.health / 2).toInt()} of 10 hearts and holds ${lower(p.inventory.itemInMainHand.type)}"
            + ", you call the player ${if (core.conf.contains(core.path(p.uniqueId, "nick"))) core.nick(p) else p.name + " (no nickname yet)"}. Blocks within 10 blocks:")
        for (en in blocks.entries.sortedByDescending { it.value }.take(14)) sb.append(' ').append(en.value).append(' ').append(en.key).append(',')
        sb.append(" creatures nearby:")
        if (mobs.isEmpty()) sb.append(" none")
        for (en in mobs.entries.sortedByDescending { it.value }.take(6)) sb.append(' ').append(en.value).append(' ').append(en.key).append(',')
        return sb.toString().replace('|', ' ')
    }

    /** "personality brave funny", "personality reset", "personality": sets, clears or shows it. At most two. */
    fun personality(id: UUID, rest: String): String {
        val t = rest.lowercase(Locale.ROOT).replace("in love", "inlove").trim()
        val all = PERSONAS.map { it[0] }
        val now = core.conf.getStringList(core.path(id, "personality"))
        if (t.isEmpty()) return (if (now.isEmpty()) "I am my usual self." else "I am ${now.joinToString(" and ")}.") +
            " You can pick one or two: ${all.joinToString(", ")}. personality reset makes me my usual self again."
        if (t.matches(Regex("reset|default|off|none|normal|usual|standard|av|nullstill|vanlig"))) {
            core.conf.set(core.path(id, "personality"), null)
            core.save()
            return "I am my usual self again."
        }
        val pick = ArrayList<String>()
        for (w in t.split(Regex("[\\s,+&]+|\\band\\b|\\bog\\b"))) {
            if (w.isEmpty()) continue
            val k = PERSONA_ALIAS[w] ?: w
            if (persona(k) == null) return "I do not know how to be $w. I can be: ${all.joinToString(", ")}."
            if (!pick.contains(k) && pick.size < 2) pick.add(k)
        }
        if (pick.isEmpty()) return "personality <name> [name], or personality reset."
        core.conf.set(core.path(id, "personality"), pick)
        core.save()
        return "From now on I am ${pick.joinToString(" and ")}."
    }

    /** A fixed line said in its own voice: now and then a few words of its personality before or after. */
    fun voice(id: UUID, text: String): String {
        val now = core.conf.getStringList(core.path(id, "personality"))
        if (now.isEmpty() || text.indexOf('\n') >= 0) return text
        val r = rnd()
        val p = persona(now[r.nextInt(now.size)]) ?: return text
        val roll = r.nextInt(10)
        val open = p[2].split("|")
        val close = p[3].split("|")
        if (roll < 5) return open[r.nextInt(open.size)] + " " + text
        if (roll < 8 && text.length <= 140) return text + " " + close[r.nextInt(close.size)]
        return text
    }

    /** For the model: who it is, as part of what it "sees". */
    fun personaNote(id: UUID): String {
        val mine = core.conf.getStringList(core.path(id, "personality")).mapNotNull { persona(it) }
        return if (mine.isEmpty()) "" else " Your personality: ${mine.joinToString("; ") { "${it[0]} (${it[1]})" }}."
    }

    @JvmField
    val lastJoke = HashMap<UUID, Int>()

    fun joke(id: UUID): String {
        var n: Int
        do { n = rnd().nextInt(JOKES.size) } while (n == lastJoke[id])
        lastJoke[id] = n
        return JOKES[n]
    }

    /** A short answer of its own to an order it cannot follow while its owner is away. */
    fun shrug(id: UUID, words: String): String {
        val r = rnd()
        val t = Helper.POLITE.matcher(words.replace(Regex("[.!?\\s]+\$"), "").trim()).replaceAll("").trim().lowercase(Locale.ROOT)
        val first = t.split(" ")[0]
        val known = Helper.SUBS.contains(first) || Helper.WORDS.any { t.matches(Regex(it[1])) }
        val say = when {
            t.matches(Regex(".*\\b(funny|sing|song|syng|sang|story|historie|riddle|gåte)\\b.*")) ->
                arrayOf("I save those for when you are here. Come and play!", "Not over the wire. Log in and I will. But I can tell a joke!", "That is better face to face. See you in the game?")
            t.matches(Regex(".*\\b(hi|hello|hey|hei|hallo|how are you|hvordan går det|good morning|god morgen|good night|god natt|thanks|thank you|takk)\\b.*")) ->
                arrayOf("Hi! All is well here.", "Hello! Nice to hear from you.", "Hei! I am doing fine.")
            t.matches(Regex(".*\\b(love|miss|savner|elsker|good girl|good job|well done|bra jobba|flink)\\b.*")) ->
                arrayOf("Aw, thank you!", "That made my day.", "Thanks! I do my best.")
            known -> arrayOf("I need you here for that one.", "That one only works when you are in the world.", "Come and join me, and I will.")
            else -> arrayOf("I don't know this one.", "Hmm, that is new to me.", "Sorry, I did not get \"${if (words.length > 30) words.substring(0, 30) + "…" else words}\".", "No idea what that means, sorry.")
        }
        return say[r.nextInt(say.size)] + " " + doing(id) + (if (!known && r.nextInt(3) == 0) " (Say help to see what I can do.)" else "")
    }

    /** What it is doing while its owner is away, for answers to orders that change nothing. */
    fun doing(id: UUID): String {
        val job = core.conf.getString(core.path(id, "away.job"), "")
        if (!core.conf.getBoolean(core.path(id, "active")) || !core.flag(id, "watch", false)) return "I have no job while you are away."
        return "I carry on " + when (job) {
            "" -> "guarding home"
            "home" -> "working at home"
            "place" -> "working at " + core.conf.getString(core.path(id, "away.place"), "the place")
            "fish" -> "fishing at home"
            "farm" -> "farming at home"
            "smelt" -> "smelting at home"
            "mine" -> "digging for " + core.conf.getString(core.path(id, "away.target"), "ore")!!.lowercase(Locale.ROOT).replace('_', ' ')
            else -> "exploring"
        } + "."
    }
}
