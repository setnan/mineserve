package dev.etnan.creator

import com.destroystokyo.paper.entity.ai.VanillaGoal
import com.destroystokyo.paper.profile.ProfileProperty
import io.papermc.paper.datacomponent.item.ResolvableProfile
import io.papermc.paper.entity.TeleportFlag
import io.papermc.paper.event.player.AsyncChatEvent
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.Base64
import java.util.Deque
import java.util.Locale
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.function.Predicate
import java.util.regex.Pattern
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Input
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.block.Barrel
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.block.Furnace
import org.bukkit.block.Lidded
import org.bukkit.block.ShulkerBox
import org.bukkit.block.data.Ageable
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Openable
import org.bukkit.block.data.type.Bed
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.AbstractArrow
import org.bukkit.entity.AbstractVillager
import org.bukkit.entity.Animals
import org.bukkit.entity.Arrow
import org.bukkit.entity.Chicken
import org.bukkit.entity.Cow
import org.bukkit.entity.Creature
import org.bukkit.entity.Creeper
import org.bukkit.entity.Enemy
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.Item
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mannequin
import org.bukkit.entity.Mob
import org.bukkit.entity.PigZombie
import org.bukkit.entity.Piglin
import org.bukkit.entity.Player
import org.bukkit.entity.Pose
import org.bukkit.entity.Sheep
import org.bukkit.entity.Tameable
import org.bukkit.entity.Wolf
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.event.entity.EntityToggleGlideEvent
import org.bukkit.event.entity.FoodLevelChangeEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.entity.ProjectileHitEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.player.PlayerAnimationEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.FurnaceInventory
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.EnchantmentStorageMeta
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.util.Vector

/**
 * A personal helper: a figure in the player model with any player's skin that follows its owner, fights for them
 * (very strong), never dies, lies down when the owner sleeps, and stays or follows when you right-click it. While it
 * waits it puts its weapon away and keeps looking at you. Every player can have one. Only the owner sees it (and its particles and sounds); above it is just its name, like
 * the name tag of a player.
 *
 * It also carries things (a bag of 27 slots: sneak + right-click), picks up what lies around it, wears the armour and
 * weapon you right-click it with, guards a spot, mines the vein or tree you point at, harvests and replants a field,
 * fishes, and puts torches where it is dark. When you die it catches your things, so you wake up with everything. It heals you when you are badly hurt, shears and feeds animals while
 * farming, and empties its bag into chests by itself (next to it, or else at home). Say its name in chat and it comes to you; its name plus a few words is an order
 * ("Bob wait here") or a question that the chat bridge answers ("Bob how do I make a piston?"). Only you see that chat.
 *
 * It has a bit of a personality. With nothing to do it picks you a flower, pets an animal, warms itself at a campfire,
 * watches the sunset or jumps in the rain. It cheers when you find diamonds, gasps when you fall, admires a big build,
 * and warns you in chat ("Watch out, …") when monsters or lava are close. Helpers that meet are friends and tease each
 * other a little. Asked what it thinks of your house it answers from what actually stands around you.
 *
 * When a creeper blows a hole within 32 blocks of home, it puts the blocks back.
 *
 * Under the hood an invisible tamed wolf does the walking and fighting; a Mannequin with the skin is moved onto the
 * wolf every tick. The wolf's own follow-the-owner goal is removed, this class steers it instead. Both are temporary
 * entities: the helper leaves when the owner logs out and comes back when they join. It works in every world,
 * also the ones in MC_RESTRICTED_WORLDS. Settings, bag and gear per player are kept in plugins/Creator/helpers.yml.
 *
 * /helper                       summon (or show help when it is already here)
 * /helper follow|stay|come      follow you, wait here, teleport to you
 * /helper guard                 stay around this spot and fight what comes near
 * /helper passive|fight         stop / start fighting
 * /helper mine                  mine the block you look at and the rest of its vein or tree
 * /helper farm                  harvest and replant ripe crops around where it stands, until you say stop
 * /helper fish                  fish in the nearest water until you say stop or its bag is full
 * /helper torch                 torches where it is dark, on/off
 * /helper light                 carries a light with it, on/off
 * /helper bridge                puts blocks under your feet as you walk out over a gap, and steps when you look up, on/off
 * /helper sethome | home        remember this place as home | take you both home
 * /helper unload                take its bag, and what is in the chests next to it, home and put it in the chests
 *                               there (it empties its bag at home by itself when the bag is full)
 * /helper fetch <item> [n]      bring you items from its bag, the chests next to it or the chests at home
 * /helper find <thing>          point to the nearest ore/block (20 blocks) or structure (village, stronghold …)
 * /helper show                  let the other players see it too, on/off
 * /helper big | small | normal  the wand's size spells without a wand: 1.5 times bigger or smaller (¼ to 3 times).
 *                               Every step away from normal, either way, makes it stronger and faster (you too while
 *                               merged). At the smallest size monsters do not notice it, or you while merged
 * /helper attack                send it at the mob you are looking at (up to 48 blocks away)
 * fill water here | fill lava here   look at a hole, a pool or a moat: it fills it up to the rim from its magic bucket,
 *                               which never runs out once it has scooped water or lava (see Pour.kt)
 * empty the bucket              pours the magic bucket out, so it can be filled with the other
 * /helper join <player>         work together with that player's helper: the same vein, field, water or guard post
 * /helper craft <item> [n]      make it from what is in its bag, the chests here or at home, and your own inventory
 * /helper smelt [item]          load the furnaces here or at home from its bag (ores and raw food, or the item you
 *                               name; fuel: coal, charcoal, blaze rods, lava) and bring back what is done
 * /helper remember <name>       remember this place; /helper goto <name> takes you both there, /helper places
 *                               lists them, /helper forget <name> forgets one
 * /helper watch                 on/off: when you log out it stays and guards home as long as someone is online
 * /helper tidy                  gather like things in the same chest at home (it also does this by itself now and then
 *                               when it is near home; it never puts up signs)
 * /helper repair                mend what you hold and wear, for one ingot, diamond, plank … each from its bag or yours
 * /helper collect <place>       go to a place it remembers and bring back what is in the chests there
 * /helper trade <item> [n]      buy that from a villager within 16 blocks, paying from its bag and your inventory
 * /helper give <player>         carry what you hold in your hand to another player
 * /helper routine <when> <orders>   a standing order: when = morning, noon, evening, night or "every <minutes>";
 *                               orders = what you would say to it, several with "and". /helper routines lists them,
 *                               /helper routine remove <number> removes one, /helper routine clear removes all
 * /helper scout                 run 100 blocks the way you look and tell you what is there
 * /helper wayback               show the way back out along the path you walked in (sparks, for a minute and a half)
 * /helper style <sword|bow|shield>   how it fights: up close, with arrows from where it stands, or drawing the
 *                               monsters that are after you onto itself
 * /helper hide | tag            games: hide and seek (it hides within 30 blocks and says warmer/colder), tag
 * /helper treasure | hint       it buries a small treasure 18 to 40 blocks away and gives you clues; hint repeats the clue
 * /helper callme <name>         what it calls you (it may also come up with a nickname itself in conversation)
 * /helper dance                 a little dance (it waves and dances when you say hi)
 * /helper help <player>         look after another player (follow, fight for and heal them) until you call it back.
 *                               A helper never hurts players
 * /helper merge | split         merge: the helper goes into you. Nothing hurts you, you hit as hard as it does, monsters
 *                               next to you are struck down, and its jobs (mine, farm, fish …) are done by you on
 *                               autopilot until you press a movement key or swing your arm. You get its size, and you
 *                               glow and light up the dark, and you can fly (double-tap jump, like in creative;
 *                               sprint forward in the air to glide fast where you look, like with an elytra).
 *                               split: it steps out again
 * /helper pickup                picking up items, on/off
 * /helper bag                   open its bag (also: sneak + right-click it)
 * /helper unequip               get back the gear you gave it (give: right-click it with armour or a weapon)
 * /helper stop                  stop the job it is doing
 * /helper watch [on|off|guard|fish|farm|smelt|mine <ore>|explore|home]   (home = work at home: all the chores)
 * /helper watch […]   what it does while you are logged out: guard home,
 *                               fish, harvest or smelt at home, dig for one kind of ore within 128 blocks of home, or
 *                               explore the land to 1000 blocks out and remember the buildings it finds. When bag and
 *                               chests are full it makes a new chest from planks or logs and sets it down at home (also on an empty server and after a restart, with no time limit unless
 *                               settings.away-hours is set in helpers.yml). It tells you how it went when you are back.
 * On its own (you more than 12 blocks away, or logged out) it shuts the wooden doors and fence gates around it, so the
 * animals stay in. Its own tools have fortune III, and its rod luck of the sea III, so it brings back more.
 * Console/RCON: helper pause | resume | save | status | tell <player> <words>
 * /helper personality [name] [name] | reset   how it talks: brave, funny, grumpy, pirate, robot … (25 to pick from, at most two)
 * right-click it               it stands still and watches you, whatever it was doing, and fights nothing; a click more (or continue) and it carries on
 * /helper mobfarm [name] [here]  it runs a mob farm from a post outside it (where you stand the first time): strikes what it can reach, sorts the chests, keeps on when you log out
 * /helper continue              back to what it did before a click, come, stay, stop or help interrupted it
 * /helper rescue                (say "help") it drops everything, comes at once and fights what is around you
 * /helper sum                   everything it has done since it began its job while you were away (also ./mc.sh sum)
 * /helper talk [on|off]         talk mode (or just "h" in chat, on and off): everything you write in chat goes to your helper until you say "talk off"
 *                               (or log out). Without it, start a chat line with the helper's name or with a full stop
 * /helper quiet                 comments on what happens, on/off
 * /helper skin <name>           a skin from skins/ (imported with "ai helper skin <name>") or a player's skin
 * /helper name <name>           name shown above it, and the word it listens for in chat
 * /helper dismiss               send it away (until /helper again)
 * /helper ask <anything>        the same as saying its name and <anything> in chat
 * /helper say <text>            used by the chat bridge: the helper says this to you
 *
 * This class is the helper itself: spawning, following, fighting, the bag and gear, home and places, and the
 * events. The rest lives next to it, each part with a reference back here (core):
 *   Orders     chat, /helper, orders while the owner is away, settings, the console command
 *   Chores     work with the owner around: mining, fields, fishing, crafting, smelting, tidying, trading
 *   AwayWork   the work at home while the owner is logged out
 *   Explorer   exploring, ore on the way, treasure maps
 *   Builder    buildings by hand, and taking them down
 *   Persona    personality, jokes, comments and habits
 *   Movement   merging and bridges
 */
class Helper(val plugin: JavaPlugin, val skins: Skins) : Listener {
    @JvmField val orders = Orders(this)
    val chores = Chores(this)
    val awayWork = AwayWork(this)
    val explorer = Explorer(this)
    val builder = Builder(this)
    @JvmField val pour = Pour(this)
    val persona = Persona(this)
    val movement = Movement(this)

    val file = File(plugin.dataFolder, "helpers.yml")
    val conf: YamlConfiguration = YamlConfiguration.loadConfiguration(file)
    val key = NamespacedKey(plugin, "helper_owner")
    val speedKey = NamespacedKey(plugin, "helper_speed")
    val helpers = HashMap<UUID, H>()
    val bags = HashMap<UUID, Inventory>()
    val gear = HashMap<UUID, Array<ItemStack?>>()
    val dirty = HashSet<UUID>()                                    // bags changed since the last save
    val names: MutableMap<UUID, String> = ConcurrentHashMap()      // lower-case helper names, read by the chat thread
    val awayGot = HashMap<UUID, MutableMap<String, Int>>()         // what it got since the last line in the log, by kind
    val awayTold = HashMap<String, Long>()                         // warnings and meetings already in the log
    val awayOre = HashMap<UUID, Deque<Block>>()                    // ore it has seen and not dug out yet
    val awayScan = HashMap<UUID, Int>()                            // how far out it has looked for ore
    val talking: MutableSet<UUID> = ConcurrentHashMap.newKeySet()  // talk mode: all their chat goes to the helper
    val asked = HashMap<UUID, Long>()
    val rubble = HashMap<UUID, Deque<Rubble>>()                    // owner -> what a creeper blew up near home
    val rubbleAt = HashMap<UUID, Long>()
    val buried = HashMap<UUID, Long>()                             // when each player last got a treasure
    val signAsked = HashSet<String>()
    var tick = 0

    var storage: Storage? = null                                   // the magic storage barrels: unload can use your own store there

    init {
        for (k in conf.getKeys(false)) {
            try { names[UUID.fromString(k)] = conf.getString("$k.name", "Helper")!!.lowercase(Locale.ROOT) } catch (ignored: IllegalArgumentException) { }
        }
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 20L, 1L)
    }

    fun useStorage(s: Storage) { storage = s }

    /** You placed or opened a magic barrel: that is your barrel now, and your helper remembers where it stands. */
    fun barrelUsed(p: Player, b: Block) {
        val id = p.uniqueId
        val at = "${b.world.name} ${b.x} ${b.y} ${b.z}"
        if (at == conf.getString(path(id, "barrel"))) return
        conf.set(path(id, "barrel"), at)
        save()
        if (helpers[id] != null) say(p, "I will remember your magic barrel here (${b.x} ${b.y} ${b.z}), and put everything I gather in your own store in it.")
    }

    /** Your own magic barrel, when it stands in this world (or its nether or end) and is still there. Gone: forgotten. */
    fun myBarrel(id: UUID, w: World?): Location? {
        val s = conf.getString(path(id, "barrel"))
        val store = storage
        if (s == null || store == null || w == null) return null
        val a = s.split(" ")
        val bw = Bukkit.getWorld(a[0])
        if (bw == null || realm(bw) != realm(w)) return null
        val b = bw.getBlockAt(a[1].toInt(), a[2].toInt(), a[3].toInt())
        if (!store.isBarrel(b)) { conf.set(path(id, "barrel"), null); save(); return null }
        return b.location
    }

    fun path(id: UUID, k: String): String = "$id.$k"

    fun active(p: Player): Boolean = !Pure.isPure(p.world) && conf.getBoolean(path(p.uniqueId, "active"))   // no helper in a world without cheats

    fun flag(id: UUID, k: String, def: Boolean): Boolean = conf.getBoolean(path(id, k), def)

    fun save() {
        try { conf.save(file) } catch (e: IOException) { plugin.logger.warning("Could not save helpers.yml: " + e.message) }
    }

    /**
     * A monster the helper fights or warns about. Piglins (you trade gold with them) and zombified piglins are
     * left alone until they go for a player or a helper; piglin brutes are always foes.
     */
    fun foe(e: Entity): Boolean {
        if (e !is Enemy || e !is LivingEntity || e.isDead || ownerOf(e) != null) return false
        if (e is Piglin || e is PigZombie) {
            val t = (e as Mob).target
            return t != null && !t.isDead && (t is Player || ownerOf(t) != null)
        }
        return true
    }

    fun ownerOf(e: Entity): UUID? = e.persistentDataContainer.get(key, PersistentDataType.STRING)?.let { UUID.fromString(it) }

    fun profile(owner: Player): ResolvableProfile {
        val skin = conf.getString(path(owner.uniqueId, "skin")) ?: return ResolvableProfile.resolvableProfile(owner.playerProfile)
        if (skin.startsWith("pack:")) {                        // a PNG from skins/ in the resource pack
            val rp = skins.packProfile(skin.substring(5))
            val sg = if (rp == null) null else skins.signed(skin.substring(5))
            if (sg != null) return ResolvableProfile.resolvableProfile().addProperty(ProfileProperty("textures", sg[0], sg[1])).build()   // seen by everyone, with or without the resource pack
            if (rp != null && signAsked.add(skin)) plugin.logger.info("HELPER_SIGN ${owner.name}|${skin.substring(5)}")
            return rp ?: ResolvableProfile.resolvableProfile(owner.playerProfile)
        }
        return ResolvableProfile.resolvableProfile().name(skin).build()   // a Minecraft player's skin
    }

    fun name(id: UUID): String = conf.getString(path(id, "name"), "Helper")!!

    fun title(owner: Player): Component = Component.text(name(owner.uniqueId))      // plain white, like a player's

    /**
     * The helper talks: looks like a chat line from it, only the owner gets it.
     * `own`: a line of the plugin's, which gets a touch of the personality (what the model answers has it already).
     */
    @JvmOverloads
    fun say(p: Player, text: String, own: Boolean = true) {
        val line = if (own) persona.voice(p.uniqueId, text) else text
        p.sendMessage(Component.text("<${name(p.uniqueId)}> $line"))
        awayLog(p.uniqueId, "says: $line")                        // the server log shows what it is up to
    }

    /** A comment at most once per so many seconds, and not at all when the owner has asked for quiet. */
    fun remark(p: Player, h: H, kind: String, seconds: Int, vararg lines: String) {
        if (flag(p.uniqueId, "quiet", false)) return
        val now = System.currentTimeMillis()
        if (now - (h.said[kind] ?: 0L) < seconds * 1000L) return
        h.said[kind] = now
        say(p, lines[ThreadLocalRandom.current().nextInt(lines.size)])
    }

    // --- Spawning ------------------------------------------------------------------------------------

    fun spawn(p: Player, where: Location?) {
        despawn(p.uniqueId, false)
        val owner = p.uniqueId.toString()
        val at = where ?: p.location.add(p.location.direction.setY(0).normalize().multiply(-1.5))
        val h = H()
        h.owner = p.uniqueId
        h.w = p.world.spawn(at, Wolf::class.java) { b ->
            b.isTamed = true
            b.owner = p
            b.setAdult()
            b.isPersistent = false
            b.removeWhenFarAway = false
            b.isSilent = true
            b.isInvisible = true
            b.isVisibleByDefault = false                       // only the owner gets it, see showEntity below
            b.isCollidable = false
            set(b, Attribute.MAX_HEALTH, 200.0)
            b.health = 200.0
            set(b, Attribute.ATTACK_DAMAGE, DAMAGE)
            set(b, Attribute.MOVEMENT_SPEED, 0.38 * speed(p.uniqueId))
            set(b, Attribute.FOLLOW_RANGE, 48.0)
            set(b, Attribute.WATER_MOVEMENT_EFFICIENCY, 1.0)    // it wades and swims as fast as it walks
            b.persistentDataContainer.set(key, PersistentDataType.STRING, owner)
        }
        val goals = Bukkit.getMobGoals()
        val creature: Creature = h.w
        val tame: Tameable = h.w
        goals.removeGoal(creature, VanillaGoal.WATER_AVOIDING_RANDOM_STROLL)   // a calm temper: no wandering about,
        goals.removeGoal(creature, VanillaGoal.RANDOM_STROLL)                  // no begging, no fleeing,
        goals.removeGoal(creature, VanillaGoal.PANIC)                          // no looking all over the place
        goals.removeGoal(tame, VanillaGoal.TAMABLE_ANIMAL_PANIC)
        goals.removeGoal(h.w, VanillaGoal.WOLF_BEG)
        goals.removeGoal(h.w, VanillaGoal.RANDOM_LOOK_AROUND)
        goals.removeGoal(h.w, VanillaGoal.LEAP_AT)                   // no jumping in through gaps after a monster
        goals.removeGoal(tame, VanillaGoal.FOLLOW_OWNER)             // think() decides where it walks
        h.m = p.world.spawn(at, Mannequin::class.java) { b ->
            b.setProfile(profile(p))
            b.customName(title(p))
            b.isCustomNameVisible = true
            b.setDescription(null)                             // no second line under the name
            b.isVisibleByDefault = flag(p.uniqueId, "show", false)
            b.setGravity(false)
            b.isPersistent = false
            b.isSilent = true
            b.isCollidable = false
            b.isInvulnerable = true
            set(b, Attribute.SCALE, size(p.uniqueId))
            b.persistentDataContainer.set(key, PersistentDataType.STRING, owner)
        }
        h.night = night(p.world)
        helpers[p.uniqueId] = h
        names[p.uniqueId] = name(p.uniqueId).lowercase(Locale.ROOT)
        dress(p.uniqueId, h)
        p.showEntity(plugin, h.w)
        p.showEntity(plugin, h.m)
        p.spawnParticle(Particle.CLOUD, at.clone().add(0.0, 1.0, 0.0), 15, 0.3, 0.6, 0.3, 0.02)
    }

    fun despawn(id: UUID, poof: Boolean) {
        val h = helpers[id] ?: return
        release(h)                                             // also lets go of a player it was looking after
        helpers.remove(id)
        val p = Bukkit.getPlayer(id)
        if (poof && p != null && h.m.isValid && h.m.world === p.world) {
            val l = h.m.location.add(0.0, 1.0, 0.0)
            p.spawnParticle(Particle.POOF, l, 30, 0.35, 0.7, 0.35, 0.03)
            p.playSound(l, Sound.BLOCK_FIRE_EXTINGUISH, 0.35f, 1.8f)
        }
        if (h.merged && p != null) { h.gliding = false; p.isGliding = false; movement.ownBody(p) }
        h.ticket?.removePluginChunkTicket(plugin)
        clearLight(h)
        h.m.eject()
        h.w.remove()
        h.m.remove()
    }

    fun shutdown() {
        builder.saveSites()                                            // a building in progress goes on after the restart
        for (id in ArrayList(helpers.keys)) despawn(id, false)
        rebuild(true)
        dirty.addAll(bags.keys)
        flushBags()
        save()                                                 // also the counters of work done while owners are away
    }

    // --- Every tick: the figure follows the wolf; twice a second: decide what to do --------------------

    fun tick() {
        tick++
        if (tick % 20 == 0)                                   // (re)spawn for players who should have one
            for (p in Pure.players()) if (active(p) && !helpers.containsKey(p.uniqueId)) spawn(p, null)
        if (tick % 600 == 0) flushBags()
        if (tick == 100) builder.loadSites()                          // the worlds are loaded by now
        if (tick % 200 == 0) awayWork.away()
        if (tick % 100 == 0) persona.banter()
        if (tick % 2 == 0 && rubble.isNotEmpty()) rebuild(false)
        for (id in ArrayList(helpers.keys)) {
            val p = Bukkit.getPlayer(id)
            val h = helpers[id] ?: continue
            if (p == null) {                                   // logged out: only a helper on watch stays, while someone is online
                if (!h.watching || !h.w.isValid || !h.m.isValid) { despawn(id, false); continue }
                if (tick % 10 == 0 && !paused()) guard(id, h)
                if (tick % 20 == 0 && !paused()) { shut(h.w.location, 4, h.w); awayWork.awayMeet(id, h.w.location) }
                val l = h.w.location
                l.pitch = 0f
                if (h.m.world !== l.world || h.m.location.distanceSquared(l) > 0.0001) h.m.teleport(l)
                continue
            }
            if (Pure.isPure(p.world)) {                         // its owner went to a world without cheats: it stays behind
                if (h.merged) movement.ownBody(p)
                despawn(id, false)
                continue
            }
            if (!h.w.isValid || !h.m.isValid) { spawn(p, null); continue }
            if (h.merged) movement.autopilot(p, h)
            if (tick % 10 == 0) think(p, h)
            if (tick % 5 == 0) light(id, h)
            if (tick % 2 == 0 && flag(id, "bridge", false)) movement.bridge(p, h)
            val l = h.w.location
            l.pitch = 0f
            val look = when {
                h.sleep -> null
                h.stance == Stance.STAY || h.dance > 50 -> p.eyeLocation
                h.job == Job.FISH && h.cast > 0 -> h.anchor
                else -> h.look
            }
            if (look != null && look.world === l.world) {         // waiting: it watches you; fishing: the water
                val d = look.toVector().subtract(l.toVector().setY(l.y + 1.6))
                if (d.lengthSquared() > 0.01 && d.lengthSquared() < 32 * 32) l.direction = d
            }
            if (h.dance > 0) {                                 // hi: a wave, then a spin with a bob
                h.dance--
                if (h.dance > 50) { if (h.dance % 5 == 0) h.m.swingMainHand() }
                else {
                    l.yaw = l.yaw + h.dance * 36f
                    if (h.dance % 8 == 0) { h.m.swingMainHand(); p.spawnParticle(Particle.NOTE, l.clone().add(0.0, 2.2, 0.0), 1, 0.3, 0.1, 0.3, 1.0) }
                }
            }
            val at = h.m.location
            if (h.m.world !== l.world || at.distanceSquared(l) > 0.0001 || Math.abs(at.yaw - l.yaw) > 0.5 || Math.abs(at.pitch - l.pitch) > 0.5)
                h.m.teleport(l, TeleportFlag.EntityState.RETAIN_PASSENGERS)
            val pose = if ((p.isSleeping || h.sleep) && Mannequin.validPoses().contains(Pose.SLEEPING)) Pose.SLEEPING
                else if (h.dance > 0 && h.dance <= 50 && (h.dance / 5) % 2 == 0) Pose.SNEAKING else Pose.STANDING
            if (h.m.pose != pose) h.m.setPose(pose, true)
            if (h.tool != null && tick - h.toolTick > 60) h.tool = null
            if (tick % 10 == 0 && fighting(h.w)) wield(h, Material.NETHERITE_SWORD)
            if (h.shown != shownKey(id, h)) dress(id, h)
        }
    }

    /** True while the wolf is after something that is still alive. */
    private fun fighting(w: Wolf): Boolean = w.target?.isDead == false

    fun think(p: Player, h: H) {
        val id = p.uniqueId
        val w = h.w
        val bed = h.bedGo
        if (bed != null && !h.merged) {                                   // on its way to bed
            if (bed.world !== w.world) h.bedGo = null
            else if (w.location.distanceSquared(bed) > 2.5 * 2.5 && ++h.bedTries < 40) { w.pathfinder.moveTo(bed, 1.0); return }
            else {
                h.hold = true
                h.stance = Stance.STAY
                w.target = null
                w.pathfinder.stopPathfinding()
                w.isAware = false
                h.holdAt = bed
                h.bedGo = null
                h.sleep = true
                h.sleptNight = night(w.world)
                w.teleport(bed)
            }
        }
        if (h.sleep && !h.merged) {                                       // up with the sun
            if (h.sleptNight && !night(w.world)) { release(h); say(p, "Good morning, ${nick(p)}! I slept well."); return }
            if (night(w.world)) h.sleptNight = true
        }
        if (h.errand != null && !h.merged && !h.hold) { errand(p, h); return }
        if (h.hold && !h.merged) {                                        // stands still and looks at its owner, monsters or not
            w.target = null
            val spot = h.holdAt
            val l = if (spot != null && spot.world === w.world) spot.clone() else w.location
            if (!h.sleep && w.world === p.world) l.direction = p.eyeLocation.toVector().subtract(l.toVector().add(Vector(0.0, 1.5, 0.0)))
            l.pitch = 0f
            if (w.location.distanceSquared(l) > 0.04) { w.teleport(l); w.velocity = Vector(0, 0, 0) }      // pushed, or carried by water: back to its spot
            else w.setRotation(l.yaw, 0f)
            return
        }
        val far = dist2(w, p.location)
        if ((h.stance != Stance.FOLLOW || h.job != Job.NONE) && far > 64 * 64 && !builder.sites.containsKey(id) &&
            (!pour.jobs.containsKey(id) || far > 160 * 160)) {      // the owner left: drop everything
            val worked = h.job != Job.NONE
            release(h)
            if (worked) say(p, "You went far away, so I stopped and came after you.")
        }
        if (tick % 20 == 0 && !h.merged && far > 12 * 12) shut(w.location, 4, w)      // on its own: doors and gates shut behind it
        if (tick % 40 == 0) awayWork.awayMeet(id, w.location)
        val golden = GoldenChicken.instance
        if (tick % 100 == 0 && golden != null)
            for (e in w.getNearbyEntities(12.0, 6.0, 12.0)) if (e is Chicken && golden.isGolden(e)) goldSeen(id, e, null)
        val ward = h.ward?.let { Bukkit.getPlayer(it) }
        if (h.ward != null && ward == null) {                             // the one it looked after has left
            release(h)
            w.teleport(p.location)
            say(p, "They left, so I am back with you.")
        }
        persona.comments(p, h)
        heal(p, h, p)
        if (ward != null) heal(p, h, ward)
        val scale = h.m.getAttribute(Attribute.SCALE)                     // the wand's big/small cast on it counts too
        if (scale != null && Math.abs(scale.baseValue - (if (h.fit > 0) h.fit else size(id))) > 0.01) movement.resize(p, h, scale.baseValue, false)
        if (scale != null && !h.merged) {                                  // under a roof it makes itself small enough to stand upright (a head in the ceiling turns it black)
            val want = size(id)
            var free = 0
            val need = Math.ceil(1.85 * want).toInt() + 1
            val feet = h.w.location.block
            while (free < need && !feet.getRelative(0, free, 0).type.isOccluding) free++
            val fit = if (free >= need) want else Math.min(want, Math.max(0.3, (free - 0.15) / 1.8))
            if (Math.abs(fit - (if (h.fit > 0) h.fit else want)) > 0.01) set(h.m, Attribute.SCALE, fit)
            h.fit = fit
        }
        val full = bags[id]                                                // a full bag: empty it into chests, here or at home
        val now = System.currentTimeMillis()
        if (full != null && full.firstEmpty() == -1 && now - h.unloadFailed > 30_000 && !unload(p, h, true)) h.unloadFailed = now
        crumbs(p, h)
        if (h.treasure != null) clues(p, h)
        if (h.game != null) { game(p, h); return }
        routines(p, h)
        val hm = if (tick % 6000 == 0 && h.job == Job.NONE) home(id) else null      // every five minutes, near home: tidy the chests
        if (hm != null && dist2(w, hm) < 24 * 24) {
            val n = chores.tidy(id)
            if (n > 0) remark(p, h, "tidy", 0, "I tidied the chests at home: $n${if (n == 1) " thing" else " things"} moved to where the rest of its kind is.")
        }
        if (h.stance == Stance.STAY) return
        if (!h.merged) { fightStyle(p, h); aid(p, h) }
        if (flag(id, "pickup", true)) pickUp(p, h)
        if (flag(id, "torch", false) && tick % 20 == 0) torch(w)
        if (h.merged) {                                                   // the owner is the body now
            h.goal = null
            movement.aura(p, h)
            if (h.job != Job.NONE) chores.work(p, h)
            return
        }
        if (h.job != Job.NONE) {                                          // at work: monsters near its owner or itself come first
            var fighting = fighting(w)
            if (!fighting && h.farm == null) {
                if (dist2(w, p.location) < 32 * 32) protect(id, h, p.location)
                if (w.target == null && h.foe == null) protect(id, h, w.location)
                fighting = w.target != null
            }
            if (fighting) { swordReach(h); h.idle = null; h.look = null; return }      // the job goes on when the monster is dead
            chores.work(p, h)
            return
        }
        val post = h.anchor
        if (h.farm != null && System.currentTimeMillis() - h.farmSort > 60_000 && post != null) {
            h.farmSort = System.currentTimeMillis()
            awayWork.sortFarm(id, post)
        }
        if (swordReach(h)) { h.idle = null; h.look = null; return }
        val busy = fighting(w)
        if (h.stance == Stance.GUARD) { guard(id, h); return }
        val lead = ward ?: p                                              // who it walks with and fights for
        val d = dist2(w, lead.location)
        if (d > (if (busy) 64 * 64 else 24 * 24)) { w.target = null; w.teleport(lead.location); return }
        if (lead.isSleeping) return
        if (!busy && d > 4 * 4 && tick % 20 == 0) {                       // shut in somewhere with no way to its owner: after four seconds it is fetched
            val way = w.pathfinder.findPath(lead.location)
            if (way != null && way.canReachFinalPoint()) h.boxed = 0
            else if (++h.boxed >= 4) { h.boxed = 0; w.teleport(lead.location); return }
        }
        if (!busy) protect(id, h, lead.location)
        if (w.target != null) { h.idle = null; h.look = null; return }
        if (ward == null && persona.habits(p, h)) return
        walk(h, lead.location, d, 6.0, if (d > 14 * 14) 1.4 else 1.0)     // calm: it lets its owner get six blocks ahead, and walks, not runs, after them
    }

    /**
     * A monster is at its owner and it does not get there (water, a fence, a ledge): after two seconds it stands
     * at its owner's side and strikes from there.
     */
    fun aid(p: Player, h: H) {
        val w = h.w
        val id = p.uniqueId
        if (h.farm != null || h.stance == Stance.GUARD || p.world !== w.world || p.isDead || flag(id, "passive", false)) { h.stall = 0; return }
        var near: Mob? = null
        var bd = 7.0 * 7
        for (e in p.getNearbyEntities(7.0, 4.0, 7.0)) if (foe(e) && e is Mob && e.target === p) {
            val d = e.location.distanceSquared(p.location)
            if (d < bd) { bd = d; near = e }
        }
        if (near == null || dist2(w, near.location) <= 3.5 * 3.5) { h.stall = 0; return }
        if (++h.stall < 4) return
        h.stall = 0
        w.teleport(p.location)
        h.shun.remove(near.uniqueId)
        w.target = near
        h.sword = near                                                    // swordReach() strikes from where it stands
    }

    /** Walks towards a place when it is further away than `keep` blocks, and stops again when it is close. */
    fun walk(h: H, to: Location, d2: Double, keep: Double, speed: Double) {
        if (d2 > keep * keep) {
            h.w.pathfinder.moveTo(to, speed)
            h.moving = true
        } else if (h.moving && d2 < (keep - 1.5) * (keep - 1.5)) {
            h.w.pathfinder.stopPathfinding()
            h.moving = false
        }
    }

    /** Holds its post: fights what comes within range of it and walks back afterwards. Works with the owner offline. */
    fun guard(id: UUID, h: H) {
        val w = h.w
        val post = h.anchor!!
        var busy = fighting(w)
        if (busy && dist2(w.target!!, post) > (GUARD_RANGE + 8) * (GUARD_RANGE + 8)) { w.target = null; busy = false }
        if (!busy) protect(id, h, post)
        val d = dist2(w, post)
        if (d > 32 * 32) w.teleport(post)
        else if (!busy && w.target == null) walk(h, post, d, 4.0, 1.2)
    }

    fun protect(id: UUID, h: H, around: Location) {
        if (flag(id, "passive", false)) return
        var best: LivingEntity? = null
        var bd = (GUARD_RANGE * GUARD_RANGE).toDouble()
        val r = GUARD_RANGE.toDouble()
        for (e in around.world.getNearbyEntities(around, r, 8.0, r))
            if (foe(e) && e is LivingEntity && (h.shun[e.uniqueId] ?: 0L) < System.currentTimeMillis()) {
                val d = e.location.distanceSquared(around)
                if (d < bd) { bd = d; best = e }
            }
        if (best == null) return
        if (style(id) == "bow") h.foe = best                             // it shoots from where it stands, see shoot()
        else h.w.target = best
    }

    /**
     * A monster it has no way to walk up to (behind the wall of a mob farm, across a gap): it does not try to get
     * in. It goes as near as the ground lets it and strikes with the sword from there, when the monster is within
     * 4.5 blocks and in sight (or within 3, through a slit). What it cannot reach either it leaves alone for 15 s.
     */
    fun swordReach(h: H): Boolean {
        val w = h.w
        if (h.merged) return false
        var t = h.sword?.takeIf { !it.isDead && it.isValid && it.world === w.world }
        h.sword = t
        if (t == null && h.farm != null) {                                  // at its post by the mob farm: the nearest monster within reach
            val from = w.location.add(0.0, 1.2, 0.0)
            var best = 4.5 * 4.5
            for (e in w.getNearbyEntities(5.0, 5.0, 5.0)) if (foe(e) && e is LivingEntity) {
                val d2 = from.distanceSquared(e.location.add(0.0, e.height / 2, 0.0))
                if (d2 < best && (d2 <= 9 || w.hasLineOfSight(e) || h.m.hasLineOfSight(e))) { best = d2; t = e }
            }
            h.sword = t
            if (t != null) w.target = null
        }
        if (t == null) {
            val v = w.target
            if (v == null || v.isDead || v is Player) return false
            val pr = w.pathfinder.findPath(v)
            if (pr != null && pr.canReachFinalPoint()) return false        // it can walk up to it: it fights as before
            w.target = null
            h.sword = v
            t = v
        }
        val eye = w.location.add(0.0, 1.2, 0.0)
        val body = t.location.add(0.0, t.height / 2, 0.0)
        val d = eye.distance(body)
        if (d > GUARD_RANGE + 8) { h.sword = null; return false }
        if (d <= 4.5 && (d <= 3 || w.hasLineOfSight(t) || h.m.hasLineOfSight(t))) {
            w.pathfinder.stopPathfinding()
            val l = w.location
            l.direction = body.toVector().subtract(eye.toVector())
            w.setRotation(l.yaw, 0f)
            if (h.farm != null) t.addScoreboardTag("helper_farm")          // counted, not a line each in the log
            t.damage(8.0, w)
            wield(h, Material.NETHERITE_SWORD)
            try { h.m.swingMainHand() } catch (ignored: RuntimeException) { }
            w.world.playSound(w.location, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.6f, 1f)
            return true
        }
        val end = w.pathfinder.findPath(t.location)?.finalPoint
        if (h.farm == null && end != null && end.distance(t.location) <= 4.0 && end.distanceSquared(w.location) > 1) { w.pathfinder.moveTo(end, 1.2); return true }
        h.shun[t.uniqueId] = System.currentTimeMillis() + 15_000
        h.sword = null
        return false
    }

    /** Back to plain following: no job, not sitting, no guard post. */
    fun release(h: H) {
        val e = h.errand
        if (e != null) {                                                  // called off on the way: what it carries goes into its bag
            for (it in e.load) for (r in bag(e.id).addItem(it).values) h.w.world.dropItemNaturally(h.w.location, r)
            dirty.add(e.id)
            h.errand = null
        }
        endGame(h)
        pour.cancel(h)
        h.foe = null
        val ward = h.ward
        if (ward != null) {
            val t = Bukkit.getPlayer(ward)
            if (t != null && !h.m.isVisibleByDefault) t.hideEntity(plugin, h.m)
            h.ward = null
        }
        h.job = Job.NONE
        h.queue = ArrayDeque()
        h.ordered = null
        h.idle = null
        h.look = null
        h.stance = Stance.FOLLOW
        if (h.hold) h.w.isAware = true
        h.hold = false
        h.defend = false
        h.sleep = false
        h.bedGo = null
        h.farm = null
        h.holdAt = null
        h.sword = null
        h.w.isSitting = false
    }

    fun nick(p: Player): String = conf.getString(path(p.uniqueId, "nick"), p.name)!!

    // --- Habits: what it does when there is nothing to do ---------------------------------------------------

    /** It is happy for you: treasure found, and a big build growing. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onOwnerBreak(e: BlockBreakEvent) {
        val h = helpers[e.player.uniqueId] ?: return
        val t = e.block.type.name
        if (!(t.endsWith("DIAMOND_ORE") || t.endsWith("EMERALD_ORE") || t == "ANCIENT_DEBRIS")) return
        val what = if (t == "ANCIENT_DEBRIS") "Ancient debris" else if (t.endsWith("DIAMOND_ORE")) "Diamonds" else "Emeralds"
        remark(e.player, h, "treasure", 20, "$what! We are rich!", "$what!! You found them!", "Yes! $what!")
        if (!h.merged && h.job == Job.NONE) h.dance = 50
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onOwnerPlace(e: BlockPlaceEvent) {
        val h = helpers[e.player.uniqueId] ?: return
        val now = System.currentTimeMillis()
        if (now - h.placedSince > 300_000) { h.placedSince = now; h.placed = 0 }
        if (++h.placed != 120) return                                     // 120 blocks within five minutes
        remark(e.player, h, "build", 600, "Wow, look at what you are building!", "This is turning into something great, ${nick(e.player)}.", "I love it. Keep going!")
        if (!h.merged && h.job == Job.NONE) h.dance = Math.max(h.dance, 70)      // a round of applause
    }

    // --- The bag, picking things up, torches -------------------------------------------------------------

    fun bag(id: UUID): Inventory = bags.computeIfAbsent(id) {
        val holder = Bag(id)
        val inv = Bukkit.createInventory(holder, 27, Component.text("Helper bag"))
        holder.inv = inv
        val items = load(id, "bag")
        if (items != null) for (i in 0 until Math.min(items.size, 27)) inv.setItem(i, items[i])
        inv
    }

    // --- One bag and one set of gear for each group of worlds, as the players have (Multiverse-Inventories) ---------

    var groupsAt = -1L
    val groups = LinkedHashMap<String, List<String>>()

    /** The inventory group a world belongs to; a world in no group is a group of its own. */
    fun group(w: World): String {
        val f = File(plugin.dataFolder.parentFile, "Multiverse-Inventories/groups.yml")
        if (f.lastModified() != groupsAt) {
            groupsAt = f.lastModified()
            groups.clear()
            val sec = YamlConfiguration.loadConfiguration(f).getConfigurationSection("groups")
            if (sec != null) for (g in sec.getKeys(false)) groups[g] = sec.getStringList("$g.worlds")
        }
        val name = w.name
        for ((g, worlds) in groups) for (m in worlds) {
            try {
                if (if (m.startsWith("r=")) Pattern.matches(m.substring(2), name) else m.equals(name, ignoreCase = true)) return g.replace('.', '_')
            } catch (ignored: RuntimeException) { }
        }
        return name.replace('.', '_')
    }

    /** The group whose bag and gear the helper has now. What it had before there were groups stays where its home is. */
    fun grp(id: UUID): String {
        conf.getString(path(id, "group"))?.let { return it }
        val hw = home(id)?.world
        val p = Bukkit.getPlayer(id)
        val g = if (hw != null) group(hw) else if (p != null) group(p.world) else "default"
        for (k in arrayOf("bag", "gear")) {
            val old = conf.getString(path(id, k))
            if (old != null) { conf.set(path(id, "inv.$g.$k"), old); conf.set(path(id, k), null) }
        }
        conf.set(path(id, "group"), g)
        save()
        return g
    }

    fun inv(id: UUID, k: String): String = if (k == "bag" || k == "gear") "inv.${grp(id)}.$k" else k

    /** Its owner is in another group of worlds now: what it carried and wore stays behind, and what it had here is back. */
    fun regroup(id: UUID, w: World) {
        val to = group(w)
        if (to == grp(id)) return
        val old = bags.remove(id)
        if (old != null) {
            for (v in ArrayList(old.viewers)) v.closeInventory()
            store(id, "bag", old.contents)
        }
        dirty.remove(id)
        gear.remove(id)
        conf.set(path(id, "group"), to)
        save()
        helpers[id]?.let { dress(id, it) }
    }

    /** Home, when it lies in the group of worlds the helper is in now. */
    fun homeNow(id: UUID): Location? {
        val hm = home(id)
        val hw = hm?.world
        return if (hw != null && group(hw) == grp(id)) hm else null
    }

    /** There is one home: /save home (the datapack's, where /home takes you) is the helper's home too. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onSaveHome(e: PlayerCommandPreprocessEvent) {
        if (!Pattern.matches("/save\\s+home", e.message.trim().lowercase(Locale.ROOT))) return
        val p = e.player
        conf.set(path(p.uniqueId, "home"), spot(p.location))
        save()
        awayWork.yards.remove(p.uniqueId)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldGroup(e: PlayerChangedWorldEvent) = regroup(e.player.uniqueId, e.player.world)

    @EventHandler(priority = EventPriority.LOWEST)
    fun onJoinGroup(e: PlayerJoinEvent) = regroup(e.player.uniqueId, e.player.world)

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuitGroup(e: PlayerQuitEvent) {                                    // away it works at home, with what it has there
        val hw = home(e.player.uniqueId)?.world
        if (hw != null) regroup(e.player.uniqueId, hw)
    }

    @Suppress("UNCHECKED_CAST")
    fun load(id: UUID, what: String): Array<ItemStack?>? {
        val k = inv(id, what)
        val s = conf.getString(path(id, k))
        if (s.isNullOrEmpty()) return null
        return try {
            ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(s)) as Array<ItemStack?>
        } catch (e: RuntimeException) {
            plugin.logger.warning("Could not read the helper $k of $id: ${e.message}")
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun store(id: UUID, k: String, items: Array<out ItemStack?>) {
        conf.set(path(id, inv(id, k)), Base64.getEncoder().encodeToString(ItemStack.serializeItemsAsBytes(items as Array<ItemStack>)))
    }

    fun flushBags() {
        if (dirty.isEmpty()) return
        for (id in dirty) bags[id]?.let { store(id, "bag", it.contents) }
        dirty.clear()
        save()
    }

    @EventHandler
    fun onBagClose(e: InventoryCloseEvent) {
        val b = e.inventory.getHolder(false) as? Bag ?: return
        dirty.add(b.owner)
        flushBags()
    }

    /** Merged, what it gets goes in your own inventory first and in its bag only when yours is full. Returns what did not fit. */
    fun stash(p: Player, h: H, vararg items: ItemStack): Map<Int, ItemStack> {
        val left: List<ItemStack> = if (h.merged) ArrayList(p.inventory.addItem(*items).values) else items.asList()
        if (left.isEmpty()) return HashMap()
        dirty.add(p.uniqueId)
        return bag(p.uniqueId).addItem(*left.toTypedArray())
    }

    /** Puts items in the bag (merged: in your inventory first); what does not fit is dropped at the helper's feet. */
    fun keep(p: Player, h: H, items: Collection<ItemStack>) {
        if (items.isEmpty()) return
        dirty.add(p.uniqueId)
        for (rest in stash(p, h, *items.toTypedArray()).values) {
            h.w.world.dropItem(h.w.location, rest)
            remark(p, h, "full", 60, "My bag is full!", "I can't carry any more.")
        }
    }

    /** Takes what lies within three blocks (the whole field while farming). Never something a player threw down: that is theirs. */
    fun pickUp(p: Player, h: H) {
        var took = false
        val reach = if (h.job == Job.FARM) FARM_RANGE + 1.0 else 3.0
        for (e in h.w.getNearbyEntities(reach, 3.0, reach)) {
            if (e !is Item || !e.isValid || e.pickupDelay > 0 || e.thrower != null) continue
            val stack = e.itemStack
            val before = stack.amount
            val rest = stash(p, h, stack.clone())
            if (rest.isEmpty()) e.remove()
            else {
                val r = rest.values.first()
                if (r.amount == before) { remark(p, h, "full", 60, "My bag is full!", "I can't carry any more."); continue }
                e.itemStack = r
            }
            took = true
        }
        if (took) {
            dirty.add(p.uniqueId)
            p.playSound(h.w.location, Sound.ENTITY_ITEM_PICKUP, 0.25f, 1.4f)
        }
    }

    fun torch(w: Wolf) {
        val b = w.location.block
        if (!b.type.isAir || b.lightLevel > 7 || !b.getRelative(BlockFace.DOWN).type.isOccluding) return
        b.type = Material.TORCH
        b.world.playSound(b.location, Sound.BLOCK_WOOD_PLACE, 0.6f, 1f)
    }

    // --- Home, chests: emptying the bag and fetching things ---------------------------------------------------

    fun home(id: UUID): Location? = place(conf.getString(path(id, "home")))

    fun zip(p: Player, h: H) {                                     // it is gone and back in a blink
        val l = h.w.location.add(0.0, 1.0, 0.0)
        p.spawnParticle(Particle.PORTAL, l, 40, 0.3, 0.6, 0.3, 0.4)
        p.playSound(l, Sound.ENTITY_ENDERMAN_TELEPORT, 0.3f, 1.6f)
    }

    /** The chests next to the helper that do not already belong to home. */
    fun awayChests(here: Location, home: List<Inventory>): List<Inventory> {
        fun where(inv: Inventory): Any = inv.location?.toVector() ?: inv
        val at = home.mapTo(HashSet()) { where(it) }
        val store = storage
        return stores(here).filter {
            where(it) !in at && !it.isEmpty && !(store != null && it.getHolder(false) is Barrel && store.barrelNear(it.location, 1))   // not the magic barrel itself
        }
    }

    /** Takes everything out of the chests next to it, to carry along. */
    private fun emptyInto(e: Errand, chests: List<Inventory>) {
        for (inv in chests) for (i in 0 until inv.size) {
            val it = inv.getItem(i)
            if (it != null && !empty(it)) { e.load.add(it.clone()); inv.setItem(i, null) }
        }
    }

    private fun things(n: Int): String = if (n == 1) "$n thing" else "$n things"

    /**
     * Empties the bag into the chests at home. When asked to, it also empties the chests next to it and carries
     * that home too. Things go to a chest that already has that kind first. Quiet (no complaints) when the helper
     * does it by itself, and then it leaves other chests alone.
     */
    fun unload(p: Player, h: H, auto: Boolean): Boolean {
        val id = p.uniqueId
        val hm = homeLinked(id, h.w.world)
        val mb = myBarrel(id, h.w.world)
        if (mb != null) {                                                 // your own magic barrel: all of it in your own store (Mine), never the chests
            val store = storage!!
            val here = if (auto) emptyList() else awayChests(h.w.location, emptyList())
            if (!auto && !h.merged && mb.world === h.w.world && (!bag(id).isEmpty || here.isNotEmpty())) {      // asked to: it walks there with it all
                if (h.hold || h.errand != null) release(h)
                val e = Errand(id, mb, ArrayList(), "your magic barrel", put = true, mine = true)
                emptyInto(e, here)
                if (here.isNotEmpty()) swing(p, h)
                h.errand = e
                h.w.isSitting = false
                say(p, "I will take my bag${if (here.isEmpty()) "" else " and the chests here"} to your magic barrel at ${mb.blockX} ${mb.blockY} ${mb.blockZ}.")
                return true
            }
            var moved = store.putMine(id, p.world, bag(id))
            for (inv in here) moved += store.putMine(id, p.world, inv)
            if (moved == 0) {
                if (!auto) say(p, "My bag is empty already, and there is no chest here with anything in it.")
                return false
            }
            dirty.add(id)
            zip(p, h)
            say(p, "I put ${things(moved)} from my bag${if (here.isEmpty()) "" else " and the chests here"} in your own store in the magic barrel (the Mine tab).")
            return true
        }
        val to = stores(hm, HOME)
        if (hm == null || to.isEmpty()) {
            if (!auto) say(p, if (home(id) == null) "I don't know where home is. Stand at home and say sethome."
                else if (hm == null) "Home is in another world. I only carry things home from its own nether and end."
                else "There is no chest within 100 blocks of home.")
            return false
        }
        val bag = bag(id)
        val here = if (auto) emptyList() else awayChests(h.w.location, to)
        if (bag.isEmpty && here.isEmpty()) {
            if (!auto) say(p, "My bag is empty already, and there is no chest here with anything in it.")
            return false
        }
        val extra = if (here.isEmpty()) "" else " and what was in the ${if (here.size == 1) "chest" else "${here.size} chests"} here"
        val far = hm.world !== h.w.world                                  // home is in the overworld of this nether or end: it zips there and back
        val first = to[0].location
        if (!auto && !h.merged && !far && first != null) {                // asked to: it empties the chests here and walks home with it all
            if (h.hold || h.errand != null) release(h)
            val e = Errand(id, first.block.location, to, "the chests at home", put = true)
            emptyInto(e, here)
            if (here.isNotEmpty()) swing(p, h)
            h.errand = e
            h.w.isSitting = false
            say(p, "I will take my bag$extra home and put it in the chests there.")
            return true
        }
        var moved = store(bag, to)
        for (inv in here) moved += store(inv, to)
        if (moved == 0) {
            if (!auto) say(p, "The chests at home are full.")
            return false
        }
        dirty.add(id)
        zip(p, h)
        say(p, "I put ${things(moved)} from my bag$extra in the chests at home.")
        return true
    }

    fun lid(chest: Location, open: Boolean) {
        val l = chest.block.state as? Lidded ?: return
        if (open) l.open() else l.close()
    }

    /** Home, when it lies in this world or in the overworld, nether or end that belongs to it. */
    fun homeLinked(id: UUID, w: World): Location? {
        val hm = home(id)
        val hw = hm?.world
        return if (hw != null && realm(hw) == realm(w)) hm else null
    }

    /** Home, when it lies in this world: nothing is carried from one world to another. */
    fun homeIn(id: UUID, w: World): Location? = home(id)?.takeIf { it.world === w }

    /** Puts one stack into the chests, those that already have its kind first when asked to. Returns what did not fit. */
    private fun putIn(it: ItemStack, into: List<Inventory>, sameKindFirst: Boolean): ItemStack? {
        var rest: ItemStack? = it
        val kind = it.type
        for (pass in (if (sameKindFirst) 0 else 1)..1) for (inv in into) {
            val r = rest ?: return null
            if (pass == 0 && !inv.contains(kind)) continue
            rest = inv.addItem(r).values.firstOrNull()
        }
        return rest
    }

    /**
     * An errand done the way a player would: walk to the chest (a teleport when it is far or there is no way), open
     * it, take or put, and for a fetch walk back to the owner and hand it over.
     */
    fun errand(p: Player, h: H) {
        val e = h.errand ?: return
        val w = h.w
        val at = e.at
        val spotText = "${at.blockX} ${at.blockY} ${at.blockZ}"
        val store = storage
        if (p.world !== at.world) {                                       // its owner went to another world: what it carries goes back where it came from
            if (e.mine && store != null) store.putMine(e.id, at.world, e.load)
            else for (it in e.load) putIn(it, e.from, false)?.let { r -> at.world.dropItemNaturally(at.clone().add(0.5, 1.0, 0.5), r) }
            e.load.clear()
            h.errand = null
            return
        }
        e.ticks++
        if (e.phase == 0 || e.phase == 2) {                               // on the way: to the chest, or back to its owner
            val goal = if (e.phase == 0) standBy(at) else p.location
            val d = dist2(w, goal)
            if (d <= (if (e.phase == 0) 2.2 * 2.2 else 3.0 * 3)) { w.pathfinder.stopPathfinding(); e.phase++; e.ticks = 0; return }
            if (d > 40 * 40 || e.ticks > 24) { w.teleport(goal); e.ticks = 0 }                    // far, or no way there in twelve seconds
            else w.pathfinder.moveTo(goal, 1.25)
            return
        }
        if (e.phase == 1) {                                               // at the chest
            h.look = at.clone().add(0.5, 0.5, 0.5)
            if (e.ticks == 1) { lid(at, true); swing(p, h); return }
            if (e.ticks < 3) return
            lid(at, false)
            h.look = null
            if (e.put && e.mine && store != null) {                       // your own magic barrel
                val moved = store.putMine(e.id, at.world, bag(e.id)) + store.putMine(e.id, at.world, e.load)
                e.load.clear()
                dirty.add(e.id)
                h.errand = null
                say(p, if (moved == 0) "There was nothing to put away." else "I put ${things(moved)} in your own store in the magic barrel (the Mine tab), at $spotText.")
                return
            }
            if (e.put) {
                var moved = store(bag(e.id), e.from)
                for (it in e.load) {                                      // what it carried from the chests out there
                    val before = it.amount
                    var rest = putIn(it, e.from, true)
                    if (rest != null) rest = bag(e.id).addItem(rest).values.firstOrNull()     // home is full: it keeps it in the bag
                    if (rest != null) at.world.dropItemNaturally(standBy(at), rest)
                    moved += before - (rest?.amount ?: 0)
                }
                e.load.clear()
                dirty.add(e.id)
                h.errand = null
                say(p, if (moved == 0) "The chests there are full." else "I put ${things(moved)} in ${e.where}, at $spotText.")
                return
            }
            var got = 0
            for (inv in e.from) {
                var i = 0
                while (i < inv.size && got < e.amount) {
                    val it = inv.getItem(i++)
                    if (it == null || empty(it) || it.type != e.want) continue
                    val take = Math.min(e.amount - got, it.amount)
                    val out = it.clone()
                    out.amount = take
                    e.load.add(out)
                    it.amount -= take
                    inv.setItem(i - 1, if (it.amount > 0) it else null)
                    got += take
                }
            }
            if (got == 0) { h.errand = null; say(p, "Someone was there before me: the ${word(e.want!!)} is gone from ${e.where}."); return }
            wield(h, e.want)
            e.phase = 2
            e.ticks = 0
            return
        }
        var got = 0                                                       // back: here you go
        for (it in e.load) { got += it.amount; give(p, it) }
        e.load.clear()
        h.errand = null
        swing(p, h)
        zip(p, h)
        say(p, "Here you go: $got ${word(e.want!!)}, from ${e.where} ($spotText).")
    }

    /**
     * "20 iron", "iron_ingot 20", "diamonds", "bones from mobfarm": brings it from the bag, the chests here, the
     * chests at home or the chests at a place it remembers. It walks there and back with it.
     */
    fun fetch(p: Player, h: H, said: String, quiet: Boolean): Boolean {
        val id = p.uniqueId
        var what = said
        var placeName: String? = null
        var placeAt: Location? = null
        val fm = FROM_PLACE.matcher(what.trim())
        if (fm.matches()) {
            placeName = fm.group(2).trim()
            placeAt = placeNamed(id, placeName)
            if (placeAt == null) { if (!quiet) say(p, "I don't know a place called $placeName. Stand there and say remember $placeName."); return false }
            if (placeAt.world !== p.world) { if (!quiet) say(p, "$placeName is in another world (${placeAt.world.name}). I carry nothing from one world to another."); return false }
            what = fm.group(1)
        }
        var amount = 64
        val n = NUMBER.matcher(what)
        if (n.find()) { amount = Math.max(1, n.group(1).toInt()); what = what.substring(0, n.start()) + what.substring(n.end()) }
        val term = what.trim().uppercase(Locale.ROOT).replace(Regex("[\\s-]+"), "_")
        if (term.isEmpty()) { if (!quiet) p.sendMessage("Usage: /helper fetch <item> [amount]"); return false }
        var from = ArrayList<Inventory>()
        val spots = LinkedHashMap<String, Location>()                     // the places it remembers, nearest first
        val sec = conf.getConfigurationSection(path(id, "places"))
        if (sec != null && placeAt == null) {
            val here = HashMap<String, Location>()                        // only the places in this world
            for (k in sec.getKeys(false)) place(sec.getString(k))?.takeIf { it.world === p.world }?.let { here[k] = it }
            for (k in here.keys.sortedBy { dist2(h.w, here.getValue(it)) }) spots[k] = here.getValue(k)
        }
        if (placeAt != null) from.addAll(stores(placeAt, NEAR_PLACE))
        else {                                                            // its bag, the chests here, at home, and at every place it remembers
            from.add(bag(id)); from.addAll(stores(h.w.location)); from.addAll(stores(homeIn(id, p.world), HOME))
            for (l in spots.values) for (inv in stores(l, NEAR_PLACE)) if (!from.contains(inv)) from.add(inv)
        }
        var want: Material? = null
        search@ for (t in if (term.endsWith("S")) listOf(term, term.dropLast(1)) else listOf(term)) {
            for (inv in from) for (it in inv.contents) {
                if (it == null || empty(it)) continue
                val name = it.type.name
                if (name == t) { want = it.type; break@search }
                val best = want
                if (name.contains(t) && (best == null || name.length < best.name.length)) want = it.type
            }
            if (want != null) break
        }
        val kind = want
        if (kind == null) {
            if (!quiet) say(p, "I can't find any " + term.lowercase(Locale.ROOT).replace('_', ' ') +
                if (placeAt != null) " in the chests at $placeName." else " in my bag, the chests here, the chests at home or at the places I remember in this world.")
            return false
        }
        if (!h.merged) {
            if (placeAt == null && bag(id).contains(kind)) from = arrayListOf(bag(id))        // it carries it already: here you go
            else for (inv in from) {
                val chest = inv.location
                if (!inv.contains(kind) || chest == null || inv === bag(id)) continue
                if (h.hold) release(h)
                val at = chest.block.location
                val hm = home(id)
                val near = spots.entries.firstOrNull { it.value.world === at.world && it.value.distanceSquared(at) <= (NEAR_PLACE + 1) * (NEAR_PLACE + 1) }?.key
                val where = if (placeAt != null) "the chests at $placeName"
                    else if (dist2(h.w, at) <= 12 * 12) "the chest here"
                    else if (near != null) "the chests at " + near.replace('_', ' ')
                    else if (hm != null && hm.world === at.world && hm.distanceSquared(at) <= HOME * HOME) "the chests at home"
                    else "a chest"
                val e = Errand(id, at, ArrayList(from).also { it.remove(bag(id)) }, where, want = kind, amount = amount)
                if (h.errand != null) release(h)
                h.errand = e
                h.w.isSitting = false
                say(p, "I will get the ${word(kind)} from $where. Back in a moment.")
                return true
            }
        }
        var got = 0
        for (inv in from) {
            var i = 0
            while (i < inv.size && got < amount) {
                val it = inv.getItem(i++)
                if (it == null || empty(it) || it.type != kind) continue
                val take = Math.min(amount - got, it.amount)
                val out = it.clone()
                out.amount = take
                give(p, out)
                it.amount -= take
                inv.setItem(i - 1, if (it.amount > 0) it else null)
                got += take
            }
        }
        dirty.add(id)
        zip(p, h)
        say(p, "Here you go: $got ${kind.name.lowercase(Locale.ROOT).replace('_', ' ')}.")
        return true
    }

    // --- Places it remembers ---------------------------------------------------------------------------------

    /** The saved place that fits the name best: the same name, or one that contains the other. "home" is home. */
    fun placeNamed(id: UUID, name: String): Location? {
        val want = slug(name)
        if (want.isEmpty()) return null
        val sec = conf.getConfigurationSection(path(id, "places"))
        if (sec != null) {
            if (sec.contains(want)) return place(sec.getString(want))
            for (k in sec.getKeys(false)) if (k.contains(want) || want.contains(k)) return place(sec.getString(k))
        }
        return if (want == "home" || want == "hjem") home(id) else null
    }

    fun travel(p: Player, h: H, to: Location) {
        release(h)
        zip(p, h)
        p.teleport(to)
        h.w.teleport(to)
    }

    // --- Fighting style, scouting, the way back, games, treasure ---------------------------------------------

    fun style(id: UUID): String = conf.getString(path(id, "style"), "sword")!!

    /** Bow: an arrow a second at its foe, from where it stands. Shield: what hunts the owner hunts the helper instead. */
    fun fightStyle(p: Player, h: H) {
        val style = style(p.uniqueId)
        if (style == "shield" && tick % 20 == 0) {
            for (e in p.getNearbyEntities(12.0, 6.0, 12.0)) if (e is Mob && ownerOf(e) == null && e.target === p) e.target = h.w
            return
        }
        if (style != "bow") { h.foe = null; return }
        val foe = h.foe ?: return
        if (foe.isDead || !foe.isValid || dist2(h.w, foe.location) > 28 * 28) { h.foe = null; h.look = null; return }
        h.look = foe.eyeLocation
        if (tick % 20 != 0 || !h.m.hasLineOfSight(foe)) return
        val from = h.m.eyeLocation
        val v = foe.eyeLocation.subtract(0.0, 0.3, 0.0).toVector().subtract(from.toVector())
        val far = v.length()
        v.normalize().multiply(2.4)
        v.y = v.y + far * 0.012                                           // a little up for the drop
        val owner = p.uniqueId.toString()
        h.m.launchProjectile(Arrow::class.java, v) { a ->
            a.pickupStatus = AbstractArrow.PickupStatus.DISALLOWED
            a.isPersistent = false
            a.persistentDataContainer.set(key, PersistentDataType.STRING, owner)   // onBite: its hit counts as the helper's
        }
        h.m.swingMainHand()
        from.world.playSound(from, Sound.ENTITY_ARROW_SHOOT, 0.7f, 1.1f)
    }

    /**
     * A hundred blocks the way the owner looks, in steps of 16: biomes, water, lava, structures and monsters. Only
     * land that already exists is looked at.
     */
    fun scout(p: Player, h: H) {
        val l = p.location
        var d = l.direction.setY(0)
        if (d.lengthSquared() < 0.01) d = Vector(0, 0, 1)
        d.normalize()
        val w = l.world
        val reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.STRUCTURE)
        val seen = ArrayList<String>()
        val things = LinkedHashSet<String>()
        var biome: String? = null
        var monsters = 0
        var water = false
        var lava = false
        var dist = 16
        while (dist <= 112) {
            val x = l.blockX + Math.round(d.x * dist).toInt()
            val z = l.blockZ + Math.round(d.z * dist).toInt()
            if (!w.isChunkGenerated(x shr 4, z shr 4)) { seen.add("land nobody has been to from $dist blocks on"); break }
            val b = w.getBlockAt(x, l.blockY, z).biome.key.key.replace('_', ' ')
            if (b != biome) { seen.add(b + if (biome == null) "" else " from $dist blocks"); biome = b }
            val top = w.getHighestBlockAt(x, z).type
            if (top == Material.WATER && !water) { water = true; things.add("water at $dist blocks") }
            if (top == Material.LAVA && !lava) { lava = true; things.add("lava at $dist blocks") }
            for (gs in w.getStructures(x shr 4, z shr 4)) reg.getKey(gs.structure)?.let { things.add("a " + it.key.replace('_', ' ')) }
            for (e in w.getChunkAt(x shr 4, z shr 4).entities) if (e is Enemy) monsters++
            dist += 16
        }
        zip(p, h)
        say(p, "I ran ${direction(l, l.clone().add(d.clone().multiply(100)))} and back. ${seen.joinToString(", then ")}." +
            (if (things.isEmpty()) "" else " I saw ${things.joinToString(", ")}.") +
            if (monsters > 0) " And $monsters${if (monsters == 1) " monster." else " monsters."}" else " No monsters in sight.")
    }

    /** Remembers where the owner walks (a crumb every four blocks), and shows the way back while that is asked for. */
    fun crumbs(p: Player, h: H) {
        val at = p.location
        if (h.trail < 0) {
            var last = h.crumbs.lastOrNull()
            if (last != null && (last.world !== at.world || last.distanceSquared(at) > 60 * 60)) { h.crumbs.clear(); last = null }   // teleported
            if (last == null || last.distanceSquared(at) > 16) h.crumbs.add(at)
            if (h.crumbs.size > 800) h.crumbs.removeAt(0)
            return
        }
        if (tick > h.trailEnd || h.trailTop > h.crumbs.size || h.crumbs[h.trail].world !== at.world) { h.trail = -1; return }
        var near = h.trail
        var best = Double.MAX_VALUE
        for (i in h.trail until h.trailTop) {
            val d = h.crumbs[i].distanceSquared(at)
            if (d < best) { best = d; near = i }
        }
        if (near <= h.trail + 1 && best < 36) { h.trail = -1; h.crumbs.clear(); say(p, "Here we are, out again."); return }
        var from = at.clone().add(0.0, 0.6, 0.0)
        for (i in near - 1 downTo Math.max(h.trail, near - 8)) {
            val to = h.crumbs[i].clone().add(0.0, 0.6, 0.0)
            val d = to.toVector().subtract(from.toVector())
            val len = d.length()
            if (len > 0.1) {
                d.normalize()
                var t = 0.5
                while (t <= len) { p.spawnParticle(Particle.END_ROD, from.clone().add(d.clone().multiply(t)), 1, 0.0, 0.0, 0.0, 0.0); t += 0.6 }
            }
            from = to
        }
    }

    fun wayback(p: Player, h: H) {
        if (h.crumbs.size < 3) { say(p, "I have not followed you far enough to know a way back."); return }
        if (p.location.block.lightFromSky >= 14) { say(p, "We are outside already."); return }
        h.trail = Math.max(0, h.crumbs.indexOfLast { it.block.lightFromSky >= 14 })
        h.trailTop = h.crumbs.size
        h.trailEnd = tick + 20 * 90
        say(p, "Follow the sparks, I remember the way we came.")
    }

    fun endGame(h: H) {
        if (h.game == null) return
        h.game = null
        h.w.isSitting = false
        h.m.isCustomNameVisible = true
    }

    fun startGame(p: Player, h: H, hide: Boolean) {
        release(h)
        if (hide) {
            val spot = spotNear(p, 10, 30)
            if (spot == null) { say(p, "I can't find a place to hide here."); return }
            zip(p, h)
            h.w.teleport(spot)
            h.w.isSitting = true
            h.m.isCustomNameVisible = false                        // the name would give it away through the walls
            h.gameDist = spot.distance(p.location)
            say(p, "Ready or not, I am hidden! Come and find me.")
        } else say(p, "Catch me if you can!")
        h.game = if (hide) "hide" else "flee"
        h.gameAt = System.currentTimeMillis()
        h.gameN = 0
    }

    fun game(p: Player, h: H) {
        val w = h.w
        val now = System.currentTimeMillis()
        val d = if (w.world !== p.world) 999.0 else w.location.distance(p.location)
        if (d > 60) { endGame(h); w.teleport(p.location); say(p, "You went too far away, so the game is over."); return }
        when (h.game) {
            "hide" -> {
                if (d < 3 && p.hasLineOfSight(h.m)) {
                    val secs = (now - h.gameAt) / 1000
                    endGame(h)
                    h.dance = 50
                    say(p, "You found me! That took you $secs seconds.")
                    return
                }
                if (++h.gameN % 10 != 0) return                           // a hint every five seconds
                say(p, if (d < 6) "Hot! Very hot!" else if (d < h.gameDist - 2) "Warmer." else if (d > h.gameDist + 2) "Colder." else "About the same.")
                h.gameDist = d
            }
            "flee" -> {
                if (d < 2.2 && now > h.gameAt) {
                    h.game = "chase"
                    h.gameAt = now + 3000
                    w.pathfinder.stopPathfinding()
                    say(p, "You got me! Now I am it. Run!")
                    return
                }
                var away = w.location.toVector().subtract(p.location.toVector()).setY(0)
                if (away.lengthSquared() < 0.01) away = Vector(1, 0, 0)
                away.normalize().rotateAroundY(ThreadLocalRandom.current().nextDouble(-0.6, 0.6))
                w.pathfinder.moveTo(w.location.add(away.multiply(8)), 1.35)
            }
            else -> {                                                     // chase
                if (now < h.gameAt) return                                // a head start for the owner
                if (d < 1.8) {
                    h.game = "flee"
                    h.gameAt = now + 2000
                    say(p, "Got you! You are it.")
                    return
                }
                w.pathfinder.moveTo(p.location, 1.25)
            }
        }
    }

    fun startTreasure(p: Player, h: H) {
        val now = System.currentTimeMillis()
        if (h.treasure != null) { say(p, "You have not found the last one yet! " + clue(p, h)); return }
        if (now - (buried[p.uniqueId] ?: 0L) < 20 * 60_000) { say(p, "I need to find new treasure first. Ask me again in a while."); return }
        val spot = spotNear(p, 18, 40)
        if (spot == null) { say(p, "I can't find a good place to bury anything here."); return }
        val b = spot.block.getRelative(0, -2, 0)                          // one block under the ground you stand on
        if (b.state is Container || b.type.hardness < 0) { say(p, "I can't find a good place to bury anything here."); return }
        b.type = Material.CHEST
        val chest = b.state as? Chest ?: return
        val r = ThreadLocalRandom.current()
        val inv = chest.blockInventory
        inv.addItem(ItemStack(Material.EMERALD, 2 + r.nextInt(4)), ItemStack(Material.BREAD, 4 + r.nextInt(5)), ItemStack(Material.TORCH, 16))
        val extra = when (r.nextInt(6)) {
            0 -> Material.GOLDEN_APPLE
            1 -> Material.NAME_TAG
            2 -> Material.COOKIE
            3 -> Material.IRON_INGOT
            4 -> Material.EXPERIENCE_BOTTLE
            else -> Material.GOLD_INGOT
        }
        inv.addItem(ItemStack(extra, 1 + r.nextInt(4)))
        if (r.nextInt(10) == 0) inv.addItem(ItemStack(Material.DIAMOND))
        buried[p.uniqueId] = now
        h.treasure = b.location.add(0.5, 0.0, 0.5)
        h.clue = 1
        zip(p, h)
        say(p, "I buried a treasure for you! " + clue(p, h))
    }

    fun clue(p: Player, h: H): String {
        val l = p.location
        val t = h.treasure!!
        if (h.clue >= 3) return "Clue 3: it is right under your feet. Dig!"
        if (h.clue == 2) {
            val top = t.block.getRelative(BlockFace.UP)
            var tree = false
            var water = false
            for (x in -4..4) for (y in 0..4) for (z in -4..4) {
                val m = top.getRelative(x, y, z).type
                tree = tree || Tag.LOGS.isTagged(m)
                water = water || m == Material.WATER
            }
            return "Clue 2: you are close. It lies under ${word(top.type)}${if (tree) ", by a tree" else ""}${if (water) ", near water" else ""}."
        }
        val way = when (direction(l, t)) {
            "east", "north-east" -> "towards where the sun rises"
            "west", "south-west" -> "towards where the sun sets"
            "north", "north-west" -> "with the rising sun on your right hand"
            else -> "with the rising sun on your left hand"
        }
        return "Clue 1: walk $way, about ${(Math.round(l.distance(t) / 5) * 5).toInt()} steps."
    }

    fun clues(p: Player, h: H) {
        val t = h.treasure ?: return
        if (t.world !== p.world) return
        val chest = t.block.state as? Chest
        if (t.block.type != Material.CHEST || (chest != null && chest.blockInventory.isEmpty)) {
            h.treasure = null
            if (!h.merged && h.game == null && h.job == Job.NONE) h.dance = 50
            say(p, "You found the treasure! Well done, ${nick(p)}.")
            return
        }
        val d = t.distance(p.location)
        val now = if (d < 3) 3 else if (d < 10) 2 else 1
        if (now > h.clue) { h.clue = now; say(p, clue(p, h)) }
        if (h.clue == 3) p.spawnParticle(Particle.HAPPY_VILLAGER, t.clone().add(0.0, 1.2, 0.0), 4, 0.3, 0.2, 0.3)
    }

    /** What a helper (or its merged owner, or its arrow) kills goes in the server log. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onKill(e: EntityDeathEvent) {
        if (e.entity is Player) return
        val hit = e.entity.lastDamageCause as? EntityDamageByEntityEvent ?: return
        val by = hit.damager
        val id = if (by is Player) by.uniqueId.takeIf { helpers[it]?.merged == true } else ownerOf(by)
        if (id == null) return
        if (e.entity.scoreboardTags.contains("helper_farm")) {                             // the mob farm: counted, not a line each in the log
            xp(id, Math.max(5, e.droppedExp))
            e.droppedExp = 0
            bump(id, "mobs", 1)
            return
        }
        if (by !is Player) { xp(id, e.droppedExp); e.droppedExp = 0 }                      // merged: the owner picks the orbs up themselves
        val l = e.entity.location
        val drops = e.drops.filter { !empty(it) }.map { "${it.amount} ${word(it.type)}" }
        awayLog(id, "killed a ${e.entityType.key.key.replace('_', ' ')} at ${l.world.name} ${l.blockX} ${l.blockY} ${l.blockZ}" +
            if (drops.isEmpty()) "" else " (it dropped ${drops.joinToString(", ")})")
    }

    /**
     * Closes the open wooden doors and fence gates within `r` blocks that no player stands by, so the animals
     * stay in. `self`: the helper, which does not shut a door it is standing in. Returns how many.
     */
    fun shut(around: Location, r: Int, self: Entity?): Int {
        val w = around.world
        var n = 0
        val ry = Math.min(r, 4)
        for (x in -r..r) for (y in -ry..ry) for (z in -r..r) {
            val b = w.getBlockAt(around.blockX + x, around.blockY + y, around.blockZ + z)
            val t = b.type
            val door = Tag.DOORS.isTagged(t) && t != Material.IRON_DOOR
            if (!door && !Tag.FENCE_GATES.isTagged(t)) continue
            val o = b.blockData as? Openable
            if (o == null || !o.isOpen) continue
            val at = b.location.add(0.5, 0.5, 0.5)
            if (self != null && self.location.distanceSquared(at) < 2.6) continue
            if (at.getNearbyPlayers(5.0).isNotEmpty()) continue
            o.isOpen = false
            b.blockData = o
            if (door && o is Bisected) {
                val other = b.getRelative(if (o.half == Bisected.Half.BOTTOM) BlockFace.UP else BlockFace.DOWN)
                val oo = other.blockData as? Openable
                if (other.type == t && oo != null && oo.isOpen) { oo.isOpen = false; other.blockData = oo; n-- }
            }
            w.playSound(at, if (door) Sound.BLOCK_WOODEN_DOOR_CLOSE else Sound.BLOCK_FENCE_GATE_CLOSE, 0.7f, 1f)
            n++
        }
        return Math.max(n, 0)
    }

    // --- Work while the owner is logged out ----------------------------------------------------------------------
    // /helper watch fish|farm|smelt: the job is done at home also when the server is empty and after a restart, without
    // the figure having to be there (the figure stays and guards when the owner logged out with it). Everything that
    // counts is in helpers.yml (<uuid>.away.*) and in the chests, so nothing is lost when the server stops.

    fun paused(): Boolean = conf.getBoolean("settings.paused", false)

    /** Keeps count of what came in while the owner is away; enchanted things get a line of their own in the log. */
    fun awayNote(id: UUID, items: Collection<ItemStack?>) {
        for (it in items) {
            if (it == null || empty(it)) continue
            awayGot.computeIfAbsent(id) { TreeMap() }.merge(word(it.type), it.amount, Int::plus)
            val magic = magic(it)
            if (magic == null) {
                if (TREASURE.contains(it.type)) awayLog(id, "FOUND ${it.amount} ${word(it.type).uppercase(Locale.ROOT)}")
                continue
            }
            awayLog(id, "FOUND ${word(it.type).uppercase(Locale.ROOT)}: $magic")
            val finds = conf.getStringList(path(id, "away.finds"))
            if (finds.size < 30) { finds.add("${word(it.type)} ($magic)"); conf.set(path(id, "away.finds"), finds) }
        }
    }

    /** Something is in the way of the work: one line in the log, once per time away. */
    fun awayWarn(id: UUID, key: String, text: String) {
        if (awayTold.putIfAbsent("$id:warn:$key", System.currentTimeMillis()) == null) awayLog(id, "NOTE: $text")
    }

    fun awayLog(id: UUID, text: String) {
        val shown = if (text.startsWith("FOUND ")) "found " + text.substring(6).lowercase(Locale.ROOT) else text
        val line = name(id) + (if (LOG_VERB.matcher(shown).matches()) " " else ": ") + shown   // just its name; whose it is says the status
        val c = when {
            text.startsWith("FOUND") && text.contains(":") -> NamedTextColor.LIGHT_PURPLE     // enchanted things
            text.startsWith("FOUND") || text.startsWith("found a ") || text.startsWith("the house") -> NamedTextColor.GOLD            // treasure, buildings
            text.startsWith("killed ") -> NamedTextColor.RED
            text.startsWith("NOTE:") || text.startsWith("stopped") -> NamedTextColor.YELLOW
            text.startsWith("met ") -> NamedTextColor.AQUA
            text.startsWith("last 10 min") || text.startsWith("starts to") -> NamedTextColor.GREEN
            else -> null
        }
        if (c == null) plugin.logger.info(line)
        else Bukkit.getConsoleSender().sendMessage(Component.text("[Creator] $line", c))               // colours in the console
    }

    fun addToBag(id: UUID, items: Collection<ItemStack?>): Int {
        val bag = bag(id)
        var n = 0
        for (it in items) {
            if (it == null || empty(it)) continue
            n += it.amount - (bag.addItem(it.clone()).values.firstOrNull()?.amount ?: 0)
        }
        if (n > 0) dirty.add(id)
        return n
    }

    /** What the helper earns in experience is its owner's: given at once, or kept until they log in. */
    fun xp(id: UUID, n: Int) {
        if (n <= 0) return
        val p = Bukkit.getPlayer(id)
        if (p != null) { p.giveExp(n); return }
        conf.set(path(id, "xp"), conf.getInt(path(id, "xp"), 0) + n)
        bump(id, "xp", n)
    }

    fun bump(id: UUID, k: String, n: Int) {
        if (n > 0) conf.set(path(id, "away.$k"), conf.getInt(path(id, "away.$k"), 0) + n)
    }

    /** The saved places that are mob farms. */
    fun farms(id: UUID): MutableList<String> {
        val names = ArrayList<String>()
        for (n in conf.getStringList(path(id, "mobfarms"))) if (conf.contains(path(id, "places.$n")) && !names.contains(n)) names.add(n)
        return names
    }

    fun farmAdd(id: UUID, name: String) {
        val names = farms(id)
        if (!names.contains(name)) { names.add(name); conf.set(path(id, "mobfarms"), names) }
    }

    /** Which mob farm is meant: the one named, the only one there is, or (starting with ?) a question back. */
    fun farmPick(id: UUID, arg: String): String {
        val name = slug(arg)
        if (name.isNotEmpty()) return name
        if (conf.contains(path(id, "places.mobfarm"))) farmAdd(id, "mobfarm")
        val names = farms(id)
        if (names.isEmpty()) return "?I have no mob farm yet. Stand at it in the game, where I should strike from, and say mobfarm."
        if (names.size == 1) return names[0]
        return "?Which one? I know ${names.joinToString(", ")}. Say mobfarm and the name."
    }

    /**
     * "mobfarm", "mobfarm <name>", "mobfarm <name> here": it runs a mob farm from a post outside it. With no name it
     * is the only mob farm there is; with none yet (or a new name, or "here") the post is where its owner stands.
     */
    fun mobfarm(p: Player, h: H, arg: String) {
        val id = p.uniqueId
        var a = arg.lowercase(Locale.ROOT).trim()
        val here = Pattern.matches("(?:.* )?(?:here|her)", a)
        if (here) a = a.replace(Regex("(?:^| )(?:here|her)$"), "").trim()
        var name = slug(a)
        val names = farms(id)
        if (conf.contains(path(id, "places.mobfarm")) && !names.contains("mobfarm")) names.add("mobfarm")
        if (name.isEmpty()) {
            if (names.size > 1 && !here) { say(p, "Which one? I know ${names.joinToString(", ")}. Say mobfarm and the name."); return }
            name = if (names.size == 1 && !here) names[0] else if (names.isEmpty()) "mobfarm" else "mobfarm${names.size + 1}"
        }
        val made = here || !conf.contains(path(id, "places.$name"))
        if (made) conf.set(path(id, "places.$name"), spot(p.location))
        farmAdd(id, name)
        save()
        val post = place(conf.getString(path(id, "places.$name")))
        if (post == null) { say(p, "I cannot find $name any more."); return }
        release(h)
        h.farm = name
        h.farmSort = System.currentTimeMillis() - 50_000
        h.stance = Stance.GUARD
        h.anchor = post
        awayWork.mobYards.remove(id)
        if (h.w.world !== post.world || h.w.location.distanceSquared(post) > 2.25) h.w.teleport(post)
        say(p, (if (made) "This post is mob farm $name now. " else "I run mob farm $name. ") + "I stay outside, strike what I can reach with my sword and sort what lands in the chests every minute. I keep at it when you log out. Say stop when I should come with you.")
    }

    /** A golden chicken it has not seen before: its owner hears of it (at once, or in the finds when they are away). */
    fun goldSeen(id: UUID, c: Chicken, how: String?) {
        val seen = conf.getStringList(path(id, "golden"))
        val key = c.uniqueId.toString()
        if (seen.contains(key)) return
        seen.add(key)
        while (seen.size > 200) seen.removeAt(0)
        conf.set(path(id, "golden"), seen)
        val l = c.location
        val where = "${l.blockX} ${l.blockY} ${l.blockZ}"
        val p = Bukkit.getPlayer(id)
        if (p != null) { say(p, "Look, a golden chicken at $where! I will take good care of it. It lays golden eggs."); awayLog(id, "FOUND a golden chicken at ${l.world.name} $where"); return }
        awayLog(id, "FOUND a golden ${if (how == null) "chicken" else "chick ($how from a golden egg)"} at ${l.world.name} $where")
        val finds = conf.getStringList(path(id, "away.finds"))
        if (finds.size < 30) { finds.add(if (how == null) "a golden chicken at $where" else "a golden chick $how at $where"); conf.set(path(id, "away.finds"), finds) }
    }

    // --- Chores: tidying, mending, errands, trading, deliveries, routines, fixing creeper holes --------------------

    fun routineList(id: UUID): MutableList<String> = ArrayList(conf.getStringList(path(id, "routines")))

    /**
     * Standing orders: at a time of day (when the world clock passes it) or every so many minutes. Each order in a
     * routine is said to the helper as if the owner said it, fifteen seconds apart.
     */
    fun routines(p: Player, h: H) {
        val rs = conf.getStringList(path(p.uniqueId, "routines"))
        val t = p.world.time
        val last = h.lastTime
        val now = System.currentTimeMillis()
        h.lastTime = t
        for (r in rs) {
            val a = r.split("|", limit = 2)
            if (a.size < 2) continue
            val due: Boolean
            val at = TIMES[a[0]]
            if (at != null) due = last >= 0 && last != t && (if (last < t) last < at && at <= t else at > last || at <= t)
            else {
                val every = a[0].replace(Regex("\\D"), "").toLong() * 60_000L
                val ranAt = h.ran.putIfAbsent(r, now)
                due = ranAt != null && now - ranAt >= every
                if (due) h.ran[r] = now
            }
            if (!due) continue
            val said = ROUTINE_SPLIT.split(a[1])
            for (i in said.indices) {
                val order = said[i].trim()
                if (order.isEmpty()) continue
                Bukkit.getScheduler().runTaskLater(plugin, Runnable { if (p.isOnline && helpers.containsKey(p.uniqueId)) orders.talk(p, order) }, 1L + i * 300L)
            }
        }
    }

    /** A creeper within 32 blocks of someone's home: nothing drops, and the helper puts the blocks back. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBoom(e: EntityExplodeEvent) {
        if (e.entity !is Creeper || e.blockList().isEmpty()) return
        val at = e.location
        val owners = ArrayList<UUID>()
        for (k in conf.getKeys(false)) try { val u = UUID.fromString(k); if (conf.getBoolean(path(u, "active"))) owners.add(u) } catch (ignored: IllegalArgumentException) { }
        for (id in owners) {
            val hm = home(id)
            if (hm == null || hm.world !== at.world || hm.distanceSquared(at) > 32 * 32) continue
            val blocks = e.blockList().sortedBy { it.y }
            val q = rubble.computeIfAbsent(id) { ArrayDeque() }
            for (b in blocks) q.add(Rubble(b, b.blockData))
            e.setYield(0f)
            rubbleAt[id] = System.currentTimeMillis() + 4000
            val p = Bukkit.getPlayer(id)
            if (p != null) say(p, "A creeper blew a hole near home! I will put it back.")
            else awayLog(id, "a creeper blew up ${blocks.size} blocks near home, putting them back")
            return
        }
    }

    /** One block back every other tick, bottom first (everything at once when the server stops). */
    fun rebuild(all: Boolean) {
        val now = System.currentTimeMillis()
        for (id in ArrayList(rubble.keys)) {
            val q = rubble[id] ?: continue
            if (!all && now < (rubbleAt[id] ?: 0L)) continue
            while (true) {
                val r = q.poll() ?: break
                val b = r.block
                if (!(b.isEmpty || b.isLiquid || b.isReplaceable)) continue
                b.setBlockData(r.data, false)
                if (all) continue
                b.world.playSound(b.location, b.blockSoundGroup.placeSound, 0.5f, 1f)
                val h = helpers[id]
                if (h != null && !h.merged) h.m.swingMainHand()
                break
            }
            if (q.isEmpty()) {
                rubble.remove(id)
                val p = Bukkit.getPlayer(id)
                if (p != null && !all) say(p, "There, the hole is fixed.")
            }
        }
    }

    // --- Healing, a carried light, bridges and steps, finding things ---------------------------------

    /** Regeneration for the owner, or the player it looks after, when they are down to four hearts and it is close. */
    fun heal(p: Player, h: H, who: Player) {
        val now = System.currentTimeMillis()
        if (who.isDead || who.health > 8 || dist2(h.w, who.location) > 16 * 16 || now - h.healed < 30_000) return
        h.healed = now
        who.addPotionEffect(PotionEffect(PotionEffectType.REGENERATION, 120, 2))
        who.spawnParticle(Particle.HEART, who.location.add(0.0, 1.2, 0.0), 6, 0.4, 0.4, 0.4)
        swing(p, h)
        if (who !== p) { who.sendMessage(Component.text("<${name(p.uniqueId)}> You are hurt! Let me help.")); return }
        remark(p, h, "heal", 0, "Hold still, I am patching you up!", "You are hurt! Let me help.", "Here, this will make you feel better.")
    }

    fun clearLight(h: H) {
        val l = h.light
        if (l != null && l.type == Material.LIGHT) l.type = Material.AIR
        h.light = null
    }

    /** An invisible light block that moves with the helper's head. */
    fun light(id: UUID, h: H) {
        var want: Block? = null
        if (flag(id, "light", false) || h.merged) {                      // merged, the owner shines
            val feet = h.w.location.block
            val head = feet.getRelative(BlockFace.UP)
            want = if (head.isEmpty || head == h.light) head else if (feet.isEmpty || feet == h.light) feet else null
        }
        if (want == h.light) return
        clearLight(h)
        if (want != null) { want.type = Material.LIGHT; h.light = want }
    }

    /** A line of sparks from the owner towards a place, a few times, so they see which way to go. */
    fun point(p: Player, to: Location) {
        for (k in 0 until 6) Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (!p.isOnline || p.world !== to.world) return@Runnable
            val from = p.eyeLocation.subtract(0.0, 0.4, 0.0)
            val d = to.toVector().subtract(from.toVector())
            val len = Math.min(d.length(), 14.0)
            if (len < 0.5) return@Runnable
            d.normalize()
            var t = 1.0
            while (t <= len) { p.spawnParticle(Particle.END_ROD, from.clone().add(d.clone().multiply(t)), 1, 0.0, 0.0, 0.0, 0.0); t += 0.5 }
        }, k * 15L)
    }

    /**
     * The nearest structure with that word in its name (village, stronghold, mansion …), or else the nearest block
     * of that kind within 20 blocks (ores first). False when the word means nothing to it.
     */
    fun find(p: Player, what: String, quiet: Boolean): Boolean {
        var term = what.trim().lowercase(Locale.ROOT).replace(Regex("[\\s-]+"), "_")
        if (term.isEmpty()) { if (!quiet) p.sendMessage("Usage: /helper find <ore, block or structure>"); return false }
        val fid = p.uniqueId
        if (Pattern.matches("nothing|nothing_special|anything|off|stop|none|ingenting|alt", term)) {      // back to choosing from the stock
            conf.set(path(fid, "seek"), null)
            explorer.seekNow.remove(fid)
            save()
            say(p, "Fine, while exploring I dig for what we have least of again: diamond, gold, iron, coal, lapis, redstone, in that order.")
            return true
        }
        val spec = Explorer.seekSpec(what)
        if (spec != null) {
            conf.set(path(fid, "seek"), spec)
            save()
            awayLog(fid, "looks for ${Explorer.seekWord(spec)} first while exploring (asked for)")
            say(p, "While I explore I look for ${Explorer.seekWord(spec)} first, however much we have. Say find nothing to let me choose again.")
        }
        if (term.endsWith("s") && term.length > 3) term = term.dropLast(1)
        if (term == "temple") term = "pyramid"
        val here = p.location
        val word = term.replace('_', ' ')
        val reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.STRUCTURE)
        var best: Location? = null
        var known = false
        var tried = 0
        for (st in reg) {
            val k = reg.getKey(st)
            if (k == null || !k.key.contains(term) || tried++ >= 6) continue
            known = true
            val r = p.world.locateNearestStructure(here, st, 64, false) ?: continue
            val l = r.location
            l.y = here.y
            val b = best
            if (b == null || l.distanceSquared(here) < b.distanceSquared(here)) best = l
        }
        if (known) {
            val b = best
            if (b == null) { say(p, "There is no $word anywhere near here in this world."); return true }
            say(p, "The nearest $word is ${b.distance(here).toInt()} blocks to the ${direction(here, b)}, at x ${b.blockX}, z ${b.blockZ}.")
            point(p, b)
            return true
        }
        val mob = Chores.mobFor(term)
        if (mob != null) {
            val mobName = mob.name.lowercase(Locale.ROOT).replace('_', ' ')
            chores.seekMob(p, mob, { true }) { e ->
                if (e == null) say(p, "I find no $mobName within ${Chores.ORE_RANGE} blocks.")
                else {
                    val l = e.location
                    val now = p.location
                    say(p, "The nearest $mobName is ${l.distance(now).toInt()} blocks to the ${direction(now, l)}, at ${l.blockX} ${l.blockY} ${l.blockZ}. Follow the sparks!")
                    point(p, l)
                }
            }
            return true
        }
        val up = term.uppercase(Locale.ROOT)
        val kinds = HashSet<Material>()
        for (m in Material.values()) if (!m.isLegacy && m.isBlock && !m.isAir && m.name.contains(up)) kinds.add(m)
        if (kinds.any { it.name.endsWith("_ORE") }) kinds.removeIf { !it.name.endsWith("_ORE") }
        if (kinds.isEmpty()) { if (!quiet) say(p, "I don't know what $word is."); return false }
        val c = here.block
        var hit: Block? = null
        var bd = Int.MAX_VALUE
        val lo = p.world.minHeight
        val hi = p.world.maxHeight
        for (x in -20..20) for (z in -20..20) for (y in Math.max(lo, c.y - 20)..Math.min(hi - 1, c.y + 20)) {
            val d = x * x + z * z + (y - c.y) * (y - c.y)
            if (d >= bd) continue
            val b = c.world.getBlockAt(c.x + x, y, c.z + z)
            if (kinds.contains(b.type)) { bd = d; hit = b }
        }
        if (hit == null) { chores.seekBlock(p, kinds, word) { b -> point(p, b.location.add(0.5, 0.5, 0.5)) }; return true }
        val l = hit.location.add(0.5, 0.5, 0.5)
        val dy = hit.y - c.y
        say(p, "There is ${hit.type.name.lowercase(Locale.ROOT).replace('_', ' ')} ${Math.sqrt(bd.toDouble()).toInt()} blocks away, to the " +
            direction(here, l) + (if (dy == 0) "" else if (dy > 0) ", $dy up" else ", ${-dy} down") + ". Follow the sparks!")
        point(p, l)
        return true
    }

    // --- Merged: the helper is inside its owner -------------------------------------------------------------

    fun size(id: UUID): Double = conf.getDouble(path(id, "size"), 1.0)

    /** How many size steps (of 1.5 times) it is away from normal, bigger or smaller: 0 to about 3.4. */
    fun power(id: UUID): Double = Math.abs(Math.log(size(id)) / Math.log(1.5))

    /** Bigger or smaller, it hits harder (half as much again per step) and moves faster (15 % per step). */
    fun damage(id: UUID): Double = DAMAGE * (1 + 0.5 * power(id))

    fun speed(id: UUID): Double = 1 + 0.15 * power(id)

    /** At the smallest size monsters do not notice it. */
    fun tiny(id: UUID): Boolean = size(id) <= 0.26

    /** What is hunting the helper (or its merged owner) loses track of it. */
    fun forget(p: Player, h: H) {
        for (e in p.getNearbyEntities(40.0, 20.0, 40.0)) {
            if (e !is Mob || ownerOf(e) != null) continue
            val t = e.target ?: continue
            if (t === h.w || t === h.m || (h.merged && t === p)) e.target = null
        }
    }

    /**
     * The owner takes the helper's skin (given back by ownBody). A skin from the pack must be signed first: the chat
     * bridge does that through mineskin.org when the server has a key, and answers with "mergeskin".
     */
    fun wearSkin(p: Player, ask: Boolean) {
        val id = p.uniqueId
        val skin = conf.getString(path(id, "skin"))
        if (skin == null || !skin.startsWith("pack:")) return
        val tex = skins.signed(skin.substring(5))
        if (tex == null) { if (ask) plugin.logger.info("HELPER_SIGN ${p.name}|${skin.substring(5)}"); return }
        val prof = p.playerProfile
        if (!conf.contains(path(id, "ownskin.value")))
            for (pp in prof.properties) if (pp.name == "textures") {
                conf.set(path(id, "ownskin.value"), pp.value)
                conf.set(path(id, "ownskin.signature"), pp.signature)
                save()
            }
        prof.setProperty(ProfileProperty("textures", tex[0], tex[1]))
        p.playerProfile = prof
    }

    fun swing(p: Player, h: H) {
        if (h.merged) p.swingMainHand() else h.m.swingMainHand()
    }

    /** Walks towards a place: the wolf finds its own way, a merged owner is pushed there tick by tick (autopilot). */
    fun go(h: H, to: Location, speed: Double) {
        if (h.merged) h.goal = to else h.w.pathfinder.moveTo(to, speed)
    }

    /** Without an elytra the server would end the glide at once. */
    @EventHandler
    fun onGlide(e: EntityToggleGlideEvent) {
        val h = helpers[e.entity.uniqueId]
        if (h != null && h.merged && h.gliding && !e.isGliding) e.isCancelled = true
    }

    @EventHandler
    fun onSwing(e: PlayerAnimationEvent) {
        val h = helpers[e.player.uniqueId]
        if (h != null && h.merged && h.job != Job.NONE) movement.control(e.player, h)
    }

    @EventHandler(ignoreCancelled = true)
    fun onHunger(e: FoodLevelChangeEvent) {
        val p = e.entity as? Player ?: return
        if (movement.merged(p) && e.foodLevel < p.foodLevel) e.isCancelled = true
    }

    // --- Gear: what it wears and holds --------------------------------------------------------------------

    fun gear(id: UUID): Array<ItemStack?> = gear.computeIfAbsent(id) {
        val g = arrayOfNulls<ItemStack>(GEAR.size)
        val saved = load(id, "gear")
        if (saved != null) for (i in 0 until Math.min(saved.size, g.size)) g[i] = saved[i]
        g
    }

    /** What decides what is shown on the figure: when this changes it is dressed again. */
    fun shownKey(id: UUID, h: H): String = "${h.stance}:${h.job}:${style(id)}:${h.tool}"

    /** What it holds for the next three seconds: the sword in a fight, the axe at a tree, the shovel in the dirt. */
    fun wield(h: H, m: Material?) { h.tool = m; h.toolTick = tick }

    /**
     * Shows the gear on the figure. With nothing in its hand it holds a netherite sword in a fight (for show, not to
     * take). Waiting, its hands are empty (that is how you see it waits); on a job it holds the tool for the job.
     */
    fun dress(id: UUID, h: H) {
        val g = gear(id)
        val style = style(id)
        h.shown = shownKey(id, h)
        val tool = h.tool ?: when (h.job) {
            Job.MINE -> Material.NETHERITE_PICKAXE
            Job.FARM -> Material.NETHERITE_HOE
            Job.FISH -> Material.FISHING_ROD
            Job.NONE -> null
        }
        for (i in GEAR.indices) {
            val hand = GEAR[i] == EquipmentSlot.HAND
            val hands = hand || GEAR[i] == EquipmentSlot.OFF_HAND
            val own = g[i]?.takeIf { !empty(it) }
            val it = if (hands && h.stance == Stance.STAY) null
                else if (hand && tool == Material.NETHERITE_SWORD) (if (style == "bow") ItemStack(Material.BOW) else own ?: ench(tool))   // a fight: its own weapon
                else if (hand) (if (tool == null) null else if (tool.maxDurability > 0) ench(tool) else ItemStack(tool))                 // the tool for what it does, or else empty hands
                else if (hands) own?.takeIf { it.type != Material.SHIELD }   // no shield
                else own
            h.m.equipment.setItem(GEAR[i], it)
        }
    }

    fun equip(p: Player, h: H, slot: Int) {
        val held = p.inventory.itemInMainHand
        val one = held.clone()
        one.amount = 1
        held.amount -= 1
        p.inventory.setItemInMainHand(held)
        val g = gear(p.uniqueId)
        give(p, g[slot])
        g[slot] = one
        store(p.uniqueId, "gear", g)
        save()
        dress(p.uniqueId, h)
        p.playSound(h.w.location, Sound.ITEM_ARMOR_EQUIP_GENERIC, 0.8f, 1f)
        bar(p, "Your helper puts it on. /helper unequip gives it back")
    }

    // --- Never dies, hits hard -----------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onHurt(e: EntityDamageEvent) {
        val who = e.entity
        if (who is Player) {                                            // merged with their helper: as unbreakable as it is
            if (movement.merged(who) && e.cause != EntityDamageEvent.DamageCause.VOID && e.cause != EntityDamageEvent.DamageCause.KILL) {
                e.isCancelled = true
                who.fireTicks = 0
            }
            return
        }
        val owner = ownerOf(who) ?: return
        e.isCancelled = true
        who.fireTicks = 0
        if (e.cause == EntityDamageEvent.DamageCause.VOID) {
            val p = Bukkit.getPlayer(owner)
            if (p != null && who is Wolf) who.teleport(p.location)
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBite(e: EntityDamageByEntityEvent) {
        val by = e.damager
        val hit = e.entity
        val l = hit.location.add(0.0, hit.height * 0.6, 0.0)
        if (by is Player) {                                             // merged: the owner hits like the helper (never players)
            if (!movement.merged(by) || hit is Player || ownerOf(hit) != null) return
            e.damage = Math.max(e.damage, damage(by.uniqueId))
            l.world.spawnParticle(Particle.SWEEP_ATTACK, l, 1)
            return
        }
        val owner = ownerOf(by) ?: return
        if (hit is Player) { e.isCancelled = true; return }             // never hurts players
        e.damage = damage(owner)
        helpers[owner]?.let { wield(it, Material.NETHERITE_SWORD); it.m.swingMainHand() }
        l.world.spawnParticle(Particle.SWEEP_ATTACK, l, 1)              // everyone sees the blow, not the helper
        l.world.playSound(l, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.6f, 1f)
    }

    /**
     * The wolf must not go after players or other helpers (wolves normally attack whoever hits their owner), and
     * after nothing at all when its owner has made it passive.
     */
    @EventHandler(ignoreCancelled = true)
    fun onTarget(e: EntityTargetEvent) {
        val target = e.target ?: return
        val hunted = if (target is Player) (if (movement.merged(target)) target.uniqueId else null) else ownerOf(target)
        if (hunted != null && tiny(hunted) && ownerOf(e.entity) == null) { e.isCancelled = true; return }   // too small to notice
        val owner = ownerOf(e.entity) ?: return
        val h = helpers[owner]
        val sent = h != null && target.uniqueId == h.ordered              // /helper attack beats passive
        if (target is Player || ownerOf(target) != null || ((flag(owner, "passive", false) || style(owner) == "bow") && !sent)) e.isCancelled = true
        if (h != null && h.hold) e.isCancelled = true                     // clicked on: it fights nothing
    }

    /** Arrows and other projectiles fly through helpers: to everyone but the owner there is nothing there. */
    @EventHandler(ignoreCancelled = true)
    fun onProjectile(e: ProjectileHitEvent) {
        val hit = e.hitEntity
        if (hit != null && ownerOf(hit) != null) e.isCancelled = true
    }

    // --- Right-click: stay / follow, give gear, open the bag ------------------------------------------------

    @EventHandler(priority = EventPriority.LOW)
    fun onClick(e: PlayerInteractEntityEvent) {
        val owner = ownerOf(e.rightClicked)
        if (owner == null || e.isCancelled) return             // cancelled = the Magic Wand already cast on it
        e.isCancelled = true                                   // no feeding, leashing or vanilla sit toggle
        val p = e.player
        if (e.hand != EquipmentSlot.HAND || p.uniqueId != owner) return
        val h = helpers[owner] ?: return
        if (p.isSneaking) { p.openInventory(bag(owner)); return }
        val slot = gearSlot(p.inventory.itemInMainHand)
        if (slot >= 0) { equip(p, h, slot); return }
        if (flowerGift(p, h)) return
        if (h.hold) carryOn(p, h) else hold(p, h)                      // a click: stand still and watch me; a click more: carry on
    }

    /** A flower in the owner's hand, and a click on the helper: it takes the flower, hearts rise around it and it says thank you. */
    fun flowerGift(p: Player, h: H): Boolean {
        val it = p.inventory.itemInMainHand
        if (empty(it)) return false
        val m = it.type
        if (!(Tag.FLOWERS.isTagged(m) || Tag.SMALL_FLOWERS.isTagged(m) || m == Material.TORCHFLOWER || m == Material.PITCHER_PLANT || m == Material.SPORE_BLOSSOM || m == Material.PINK_PETALS)
            || Tag.LEAVES.isTagged(m)) return false
        val id = p.uniqueId
        it.amount -= 1
        bag(id).addItem(ItemStack(m))                                      // it keeps it (if the bag has room)
        dirty.add(id)
        wield(h, m)                                                        // and holds it for a moment
        val k = if (h.fit > 0) h.fit else size(id)
        val l = h.m.location
        l.world.spawnParticle(Particle.HEART, l.clone().add(0.0, 1.2 * k, 0.0), 9, 0.45 * k, 0.5 * k, 0.45 * k, 0.0)
        l.world.playSound(l, Sound.ENTITY_ALLAY_AMBIENT_WITH_ITEM, 0.8f, 1.3f)
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (h.m.isValid) h.m.world.spawnParticle(Particle.HEART, h.m.location.add(0.0, 1.9 * k, 0.0), 4, 0.3 * k, 0.2 * k, 0.3 * k, 0.0)
        }, 14L)
        val flower = word(m)
        val line = FLOWER_THANKS[ThreadLocalRandom.current().nextInt(FLOWER_THANKS.size)]
        val an = if (flower[0] in "aeiou") "an " else "a "
        say(p, line.replace("%F", an.replaceFirstChar { it.uppercaseChar() } + flower).replace("%f", an + flower).replace("%n", nick(p)))
        return true
    }

    /** Remembers what it is doing (a job, a guard post, a building) so that "continue" can take it up again. */
    fun snap(id: UUID, h: H) {
        val s = builder.sites[id]
        if (s != null && !s.paused) { s.paused = true; h.was = Was(null, Job.NONE, null, ArrayDeque(), null); return }
        if (h.hold || (h.job == Job.NONE && h.stance != Stance.GUARD)) return          // nothing going on: keep what was remembered before
        h.was = Was(h.stance, h.job, h.anchor, ArrayDeque(h.queue), h.farm)
    }

    /** Sleep: it walks to the nearest free bed and lies down, until morning or the next order. */
    fun sleep(p: Player, h: H) {
        val o = h.w.location
        var best: Block? = null
        var bd = Double.MAX_VALUE
        var bestBed: Bed? = null
        for (dx in -16..16) for (dy in -5..5) for (dz in -16..16) {
            val b = o.block.getRelative(dx, dy, dz)
            if (!Tag.BEDS.isTagged(b.type)) continue
            val bed = b.blockData as? Bed ?: continue
            if (bed.part != Bed.Part.HEAD || bed.isOccupied) continue
            val d = (dx * dx + dy * dy + dz * dz).toDouble()
            if (d < bd) { bd = d; best = b; bestBed = bed }
        }
        if (best == null || bestBed == null) { say(p, "I see no free bed within 16 blocks. Put one down and I will sleep in it."); return }
        snap(p.uniqueId, h)
        release(h)
        val along = bestBed.facing.direction                               // from the foot of the bed to the pillow
        val l = best.location.add(0.5, 0.5625, 0.5).subtract(along.clone().multiply(1.3))   // a lying figure has its feet where it "stands"
        l.direction = along
        l.yaw = 90 - l.yaw                                                 // ... and its head a quarter turn from where it faces
        l.pitch = 0f
        h.bedGo = l
        h.bedTries = 0
        say(p, if (night(o.world)) "Good night, ${nick(p)}. Wake me if you need me." else "A nap? Gladly. Wake me if you need me.")
    }

    /** Clicked on: it stands still and watches its owner, whatever it was doing, and fights nothing until it hears continue, come or help. */
    fun hold(p: Player, h: H) {
        snap(p.uniqueId, h)
        release(h)
        h.hold = true
        h.stance = Stance.STAY
        h.w.target = null
        h.w.pathfinder.stopPathfinding()
        h.w.velocity = Vector(0, 0, 0)
        h.w.isAware = false                                                // no will of its own until it hears continue, come or help
        h.holdAt = h.w.location
        bar(p, "Your helper stands still and watches you (say continue, come or help)")
    }

    /** "continue": back to what it did before it was interrupted. */
    fun carryOn(p: Player, h: H) {
        val id = p.uniqueId
        val was = h.was
        h.was = null
        val s = builder.sites[id]
        release(h)
        if (s != null && s.paused) { s.paused = false; say(p, if (s.down) "Back to taking it down." else "Back to the building."); return }
        val stance = was?.stance
        if (was == null || stance == null) {
            val at = conf.getString(path(id, "plan"), "")!!.split(" ")              // nothing was interrupted: the last building near here, if it has parts left out
            try {
                if (s == null && at.size == 5 && at[0] == p.world.name
                    && Math.hypot(at[1].toInt() - p.x, at[3].toInt() - p.z) < 64) { builder.buildOn(id, "") { said -> say(p, said) }; return }
            } catch (ignored: NumberFormatException) { }
            bar(p, "Your helper follows you")
            return
        }
        h.stance = stance
        h.job = was.job
        h.anchor = was.anchor
        h.queue = was.queue
        h.farm = was.farm
        if (h.farm != null) { say(p, "Back to the mob farm."); return }
        say(p, when (h.job) {
            Job.FISH -> "Back to the fishing."
            Job.FARM -> "Back to the fields."
            Job.MINE -> "Back to the digging."
            Job.NONE -> "Back to my post."
        })
    }

    /** "help": it drops everything, comes at once and fights what is around its owner. "continue" afterwards takes the job up again. */
    fun rescue(p: Player, h: H) {
        val id = p.uniqueId
        snap(id, h)
        release(h)
        if (dist2(h.w, p.location) > 6 * 6) h.w.teleport(p.location)
        protect(id, h, p.location)
        say(p, if (flag(id, "passive", false)) "I am here! (You told me not to fight; say fight and I will.)" else "I am here! Stay behind me.")
    }

    fun stay(p: Player, h: H, sit: Boolean) {
        snap(p.uniqueId, h)
        release(h)
        if (sit) {
            h.stance = Stance.STAY
            h.w.isSitting = true
            h.w.target = null
        }
        bar(p, if (sit) "Your helper waits here" else "Your helper follows you")
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) {
        val p = e.player
        val id = p.uniqueId
        val h = helpers[id]
        val farm = h?.farm
        if (farm != null) {
            conf.set(path(id, "away.prevjob"), conf.getString(path(id, "away.job")))
            conf.set(path(id, "away.prevplace"), conf.getString(path(id, "away.place")))
            conf.set(path(id, "away.auto"), true)
            if (!flag(id, "watch", false)) { conf.set(path(id, "away.autowatch"), true); conf.set(path(id, "watch"), true) }
            conf.set(path(id, "away.job"), "place")
            conf.set(path(id, "away.place"), farm)
            conf.set(path(id, "away.full"), null)
            awayWork.mobYards.remove(id)
            awayWork.yards.remove(id)
        }
        talking.remove(id)
        val site = builder.sites[id]
        if (site != null) {                                    // a building in progress: it finishes it on its own
            site.paused = false
            awayLog(id, "keeps building the ${site.name} at ${site.where} while you are away")
        }
        if (h == null || !flag(id, "watch", false)) { despawn(id, true); return }
        for (k in AWAY_COUNTS) conf.set(path(id, "away.$k"), null)    // a new time away
        if (h.merged) movement.split(p, h)                              // on watch: it stays behind and guards home
        release(h)
        val post = home(id) ?: h.w.location
        h.stance = Stance.GUARD
        h.anchor = post
        h.watching = true
        awayLog(id, "stays on watch at ${post.world.name} ${post.blockX} ${post.blockY} ${post.blockZ}")
        val chunk = post.chunk
        h.ticket = chunk
        chunk.addPluginChunkTicket(plugin)
        h.w.teleport(post)
        flushBags()
    }

    /** With a helper out, death costs nothing: it catches the things (and the levels), so there is no gravestone. */
    @EventHandler(priority = EventPriority.HIGH)
    fun onOwnerDeath(e: PlayerDeathEvent) {
        val h = helpers[e.player.uniqueId]
        if (h == null || e.keepInventory) return
        e.keepInventory = true
        e.drops.clear()
        e.keepLevel = true
        e.droppedExp = 0
        h.saved = true
    }

    @EventHandler
    fun onRespawn(e: PlayerRespawnEvent) {
        val p = e.player
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            val h = helpers[p.uniqueId]
            if (h == null || !h.saved || !p.isOnline) return@Runnable
            h.saved = false
            release(h)
            h.w.teleport(p.location)
            say(p, "I caught your things when you fell. You still have everything.")
        }, 10L)
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        val p = e.player
        val id = p.uniqueId
        conf.set(path(id, "ownskin"), null)                    // a login brings their own skin back by itself
        movement.ownBody(p)                                             // the server stopped while they were merged
        val sched = Bukkit.getScheduler()
        if (flag(id, "talk", false)) {                         // talk mode was on when they left: it still is
            talking.add(id)
            sched.runTaskLater(plugin, Runnable {
                if (p.isOnline && talking.contains(id)) bar(p, "Talk mode is on: your chat goes to ${name(id)} (say h to chat with the others)")
            }, 60L)
        }
        if (active(p)) sched.runTaskLater(plugin, Runnable { if (p.isOnline && active(p)) spawn(p, null) }, 40L)
        sched.runTaskLater(plugin, Runnable { if (p.isOnline) awayWork.awayReport(p) }, 100L)
    }

    // --- Talking to it: its name in chat ------------------------------------------------------------------

    /**
     * "Bob", "Bob come", "Bob, how do I make a piston?": chat that starts with your helper's name goes to the helper
     * and nobody else sees it. So does chat that starts with a full stop (".come"), and in talk mode all of it. Only for players who have (had) a helper.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onChat(e: AsyncChatEvent) {
        val p = e.player
        val id = p.uniqueId
        val name = names[id]
        if (name == null || name.length < 2) return
        val msg = PlainTextComponentSerializer.plainText().serialize(e.message()).trim()
        var rest: String
        if (msg.equals("h", ignoreCase = true)) rest = msg                             // "h": talk mode on/off
        else if (msg.length > 1 && msg[0] == '.' && msg[1] != '.') rest = msg.substring(1)      // ".come"
        else if (msg.lowercase(Locale.ROOT).startsWith(name)) {
            rest = msg.substring(name.length)
            if (rest.isNotEmpty() && Character.isLetterOrDigit(rest[0])) {             // "Bobby", not "Bob"
                if (!talking.contains(id)) return
                rest = msg
            }
        } else if (talking.contains(id)) rest = msg                                    // talk mode
        else {                                                                         // an order word in the open chat: it did not hear it
            val t = msg.lowercase(Locale.ROOT).replace(Regex("[.!?\\s]+$"), "")
            val order = Pattern.matches("(?:skin|mine|dig|grav|build|bygg) .+", t) || WORDS.any { Pattern.matches(it[1], t) }
            val first = name.replaceFirstChar { it.uppercaseChar() }
            if (order) Bukkit.getScheduler().runTask(plugin, Runnable {
                if (p.isOnline) p.sendMessage(Component.text("$first did not hear that (it went to everyone). Say \"h\" once and all you write goes to $first, or write .$t or $first $t.", NamedTextColor.GRAY))
            })
            return
        }
        e.isCancelled = true
        val words = rest.replaceFirst(Regex("^[\\s,:;.!?]+"), "").trim()
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (!p.isOnline) return@Runnable
            p.sendMessage(Component.text("<${p.name}> $msg", NamedTextColor.GRAY))
            orders.talk(p, words)
        })
    }

    enum class Stance { FOLLOW, STAY, GUARD }
    enum class Job { NONE, MINE, FARM, FISH }

    /** What it did before it was interrupted (for "continue"). No stance: it was building. */
    class Was(val stance: Stance?, val job: Job, val anchor: Location?, val queue: Deque<Block>, val farm: String?)

    /** A block a creeper blew away near home, and what it was. */
    class Rubble(val block: Block, val data: BlockData)

    /** A trip to a chest: to put things in it, or to take something out and bring it back. */
    class Errand(val id: UUID, val at: Location, val from: List<Inventory>, val where: String, val put: Boolean = false,
                 val mine: Boolean = false, val want: Material? = null, val amount: Int = 0) {
        var phase = 0
        var ticks = 0
        val load = ArrayList<ItemStack>()
    }

    /** One helper that is in the world right now. */
    class H {
        var bedGo: Location? = null; var bedTries = 0; var sleep = false; var sleptNight = false   // on its way to a bed; lying in it
        var errand: Errand? = null                             // on its way to a chest and back
        var defend = false                                     // merged: it strikes the monsters that come near (asked for with defend)
        var fit = -1.0                                         // the size it is shown in (smaller than its real size under a low roof)
        var tool: Material? = null; var toolTick = 0           // what it holds just now (sword, axe, shovel), and since when
        lateinit var w: Wolf
        lateinit var m: Mannequin
        var stance = Stance.FOLLOW
        var job = Job.NONE
        var anchor: Location? = null                       // the guard post, the middle of the field, or the fishing water
        var queue: Deque<Block> = ArrayDeque()             // blocks left to mine or harvest (shared when helpers work together)
        var done = 0; var stuck = 0; var cast = 0          // cast: half-seconds until the fish bites, 0 = not cast yet
        var merged = false; var gliding = false; var hold = false   // hold: clicked on, stands still and watches its owner, fights nothing
        var farm: String? = null                           // the mob farm it is running: it keeps its post there, strikes what it can reach and sorts the chests
        var farmSort = 0L
        var holdAt: Location? = null                       // where it was clicked on: it does not let itself be pushed or carried off from there
        var sword: LivingEntity? = null                    // a monster it cannot walk up to: it stays outside and reaches it with the sword
        var stall = 0                                      // thinks in a row a monster was at its owner and it was not
        var boxed = 0                                      // seconds it has had no way to its owner
        val shun = HashMap<UUID, Long>()                   // monsters it can neither walk to nor reach, left alone for a while
        var was: Was? = null                               // what it did before it was interrupted
        var ordered: UUID? = null                          // the mob it was sent at with /helper attack
        var watching = false; var saved = false            // watching: the owner is offline and it guards home
        var ticket: Chunk? = null                          // kept loaded while it watches
        var ownerAt: Location? = null; var idleLoc: Location? = null; var look: Location? = null   // habits: where the owner stood, where it is going, what it looks at
        var idleEnt: Entity? = null
        var idle: String? = null                           // the habit it is busy with: flower, give, pet, campfire, sunset, puddle
        var gift: ItemStack? = null
        var calm = 0; var idleStep = 0; var placed = 0     // calm: half-seconds the owner has stood still
        var nextIdle = 0L; var placedSince = 0L; var banter = 0L
        var lastTime = -1L                                 // routines: the world time at the last look
        val ran = HashMap<String, Long>()                  // routines "every N minutes": when each last ran
        var foe: LivingEntity? = null                      // bow style: what it is shooting at
        val crumbs = ArrayList<Location>()                 // where the owner has walked
        var trail = -1; var trailTop = 0; var trailEnd = 0 // the way back: exit crumb, newest crumb, tick it stops showing
        var game: String? = null                           // hide, flee or chase
        var gameAt = 0L
        var gameDist = 0.0
        var gameN = 0
        var treasure: Location? = null
        var clue = 0
        var dance = 0                                      // ticks left of waving (above 50) and dancing
        lateinit var owner: UUID
        var ward: UUID? = null                             // another player it is looking after right now
        var goal: Location? = null; var last: Location? = null   // merged: where the owner is being walked to, and where they were
        var still = 0
        var light: Block? = null                           // where its carried light is right now
        var healed = 0L; var unloadFailed = 0L
        var shown = ""                                     // the stance and job its hands were last dressed for
        var moving = false; var night = false
        val said = HashMap<String, Long>()                 // when it last said each kind of comment
    }

    class Bag(val owner: UUID) : InventoryHolder {
        var inv: Inventory? = null
        override fun getInventory(): Inventory = inv!!
    }

    companion object {
        const val DAMAGE = 20.0         // per bite/hit: most monsters die in one or two
        const val HOME = 100            // chests, furnaces, fields and water this close to home belong to home
        const val GUARD_RANGE = 16      // monsters this close to the owner (or the guard post) get attacked
        const val VEIN_MAX = 128        // blocks in one /helper mine
        const val FARM_RANGE = 8
        const val NEAR_PLACE = 24       // how far around a remembered place its chests count
        const val MIN_SIZE = 0.1        // the size spell: the figure, and the owner too while they are merged
        const val MAX_SIZE = 6.0
        val GEAR = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.HAND, EquipmentSlot.OFF_HAND)
        val TOOLS = arrayOf(Material.NETHERITE_PICKAXE, Material.NETHERITE_SHOVEL, Material.NETHERITE_AXE, Material.SHEARS)
        val SIDES = arrayOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
        val SEEDS: Map<Material, Material> = mapOf(Material.WHEAT to Material.WHEAT_SEEDS, Material.CARROTS to Material.CARROT,
            Material.POTATOES to Material.POTATO, Material.BEETROOTS to Material.BEETROOT_SEEDS, Material.NETHER_WART to Material.NETHER_WART)
        val HAND_GEAR: Pattern = Pattern.compile(".*_(SWORD|AXE|PICKAXE|SHOVEL|HOE|SPEAR)|TRIDENT|MACE|BOW|CROSSBOW|FISHING_ROD")
        val FUELS: Set<Material> = setOf(Material.COAL, Material.CHARCOAL, Material.COAL_BLOCK, Material.BLAZE_ROD, Material.LAVA_BUCKET, Material.DRIED_KELP_BLOCK)
        val RAW_ORES: Set<Material> = setOf(Material.RAW_IRON, Material.RAW_GOLD, Material.RAW_COPPER)   // what the furnaces take from the magic barrel
        val TIMES: Map<String, Int> = mapOf("morning" to 500, "noon" to 6000, "evening" to 11500, "night" to 13500)
        val TIME_WORDS: Map<String, String> = mapOf("morgen" to "morning", "middag" to "noon", "kveld" to "evening", "natt" to "night")
        val AWAY_JOBS: List<String> = listOf("guard", "fish", "farm", "smelt", "mine", "explore", "home", "mobfarm")
        val ORE_WORDS: Map<String, String> = mapOf("diamant" to "DIAMOND", "diamanter" to "DIAMOND", "kull" to "COAL", "jern" to "IRON", "gull" to "GOLD",
            "kobber" to "COPPER", "smaragd" to "EMERALD", "smaragder" to "EMERALD", "kvarts" to "QUARTZ", "netherite" to "ANCIENT_DEBRIS",
            "debris" to "ANCIENT_DEBRIS", "obsidian" to "OBSIDIAN")
        /** What is counted while the owner is away, and starts from nothing each time they leave. */
        val AWAY_COUNTS: List<String> = listOf("ms", "fish", "crops", "sown", "meal", "fed", "meat", "wool", "smelted", "mined", "explored", "xp", "eggs",
            "chicks", "goldchicks", "mobs", "sorted", "full", "why", "finds")
        val TREASURE: Set<Material> = setOf(Material.NAME_TAG, Material.SADDLE, Material.NAUTILUS_SHELL, Material.DIAMOND, Material.EMERALD,
            Material.ANCIENT_DEBRIS, Material.HEART_OF_THE_SEA, Material.TOTEM_OF_UNDYING, Material.ENCHANTED_GOLDEN_APPLE, Material.GOLDEN_APPLE)
        /** Things that grow wild on trees and on the ground: they do not make a spot "built on". */
        val WILD: Set<String> = setOf("SHELF_MUSHROOM", "BUSH", "FIREFLY_BUSH", "CACTUS_FLOWER", "LEAF_LITTER", "WILDFLOWERS",
            "SHORT_DRY_GRASS", "TALL_DRY_GRASS", "RED_MUSHROOM_BLOCK", "BROWN_MUSHROOM_BLOCK", "MUSHROOM_STEM", "BEE_NEST", "COCOA",
            "GLOW_LICHEN", "HANGING_ROOTS", "AZALEA", "FLOWERING_AZALEA", "MANGROVE_ROOTS", "MUDDY_MANGROVE_ROOTS", "LILY_PAD",
            "PALE_MOSS_BLOCK", "PALE_MOSS_CARPET", "PALE_HANGING_MOSS", "BIG_DRIPLEAF", "BIG_DRIPLEAF_STEM", "SMALL_DRIPLEAF",
            "SPORE_BLOSSOM", "CAVE_VINES", "CAVE_VINES_PLANT", "BAMBOO_SAPLING", "KELP", "KELP_PLANT", "SEAGRASS", "TALL_SEAGRASS")
        val MOBS = arrayOf(EntityType.ZOMBIE, EntityType.ZOMBIE, EntityType.SKELETON, EntityType.SKELETON, EntityType.CREEPER, EntityType.SPIDER)
        val MEAT: Map<EntityType, Material> = mapOf(EntityType.COW to Material.BEEF, EntityType.PIG to Material.PORKCHOP, EntityType.SHEEP to Material.MUTTON, EntityType.CHICKEN to Material.CHICKEN)
        val FODDER = arrayOf(Material.WHEAT, Material.CARROT, Material.POTATO, Material.BEETROOT, Material.WHEAT_SEEDS, Material.BEETROOT_SEEDS, Material.MELON_SEEDS, Material.PUMPKIN_SEEDS)
        val FLOWER_THANKS = arrayOf(
            "Oh, %f! That was so thoughtful of you.", "For me? Thank you, %n. It is lovely.", "You remembered that I like flowers! Thank you.",
            "%F! I will keep it close. Thank you, %n.", "That is the nicest thing anyone has done for me today.", "It smells wonderful. Thank you!",
            "You are too kind, %n. I love it.", "A flower, for me? Now I am blushing.", "Thank you! It makes me think of you, %n.",
            "How pretty! You always know how to make me smile.", "I will treasure it. That was sweet of you.", "Aww. Thank you, %n. You made my day.")
        val SUBS: List<String> = listOf("follow", "stay", "come", "guard", "passive", "fight", "mine", "farm", "fish", "torch", "light", "bridge",
            "home", "sethome", "unload", "fetch", "find", "show", "merge", "split", "big", "small", "normal", "max", "min", "defend", "help",
            "attack", "join", "craft", "smelt", "remember", "goto", "places", "forget", "watch", "dance", "callme", "sleep", "wake",
            "tidy", "shear", "repair", "collect", "trade", "give", "routine", "routines",
            "scout", "wayback", "style", "hide", "tag", "treasure", "hint", "talk", "sum", "log", "finds", "build", "personality", "continue", "rescue", "mobfarm",
            "pickup", "bag", "unequip", "stop", "quiet", "skin", "name", "dismiss", "ask")
        val FROM_PLACE: Pattern = Pattern.compile("(.*?)\\s+(?:from|fra)\\s+(?:the\\s+|my\\s+)?(.+?)(?:\\s+(?:and|og)\\s+.*)?", Pattern.CASE_INSENSITIVE)
        val LOG_VERB: Pattern = Pattern.compile("(?:starts|stopped|slaughtered|killed|met|says|found|took|caught|paused|made|closed|sees) .*|paused")
        val ROUTINE_SPLIT: Pattern = Pattern.compile("\\s*(?:,|;|\\band\\b|\\bog\\b|\\bthen\\b|\\bså\\b)\\s*")

        /** What the helper understands without the chat bridge: {subcommand, whole-sentence pattern}. English and Norwegian. */
        val WORDS: Array<Array<String>> = arrayOf(
            arrayOf("continue", "continue|go on|carry on|keep going|back to work|fortsett|fortsett med det|jobb videre"),
            arrayOf("rescue", "help|help me|hjelp|hjelp meg|save me|redd meg"),
            arrayOf("come", "come|come here|come to me|here|kom|kom hit|kom her|hit"),
            arrayOf("follow", "follow|follow me|with me|come with me|følg|følg meg|bli med"),
            arrayOf("stay", "stay|stay here|wait|wait here|sit|vent|vent her|bli|bli her|sitt"),
            arrayOf("guard", "guard|guard here|guard this|stand guard|vakt|pass på|pass på her|stå vakt"),
            arrayOf("passive", "passive|peaceful|don'?t fight|do not fight|stop fighting|ikke slåss|fredelig"),
            arrayOf("fight", "fight|protect me|slåss|beskytt meg"),
            arrayOf("defend", "defend|defend me|defend us|forsvar|forsvar meg|forsvar oss"),
            arrayOf("defend off", "defend off|stop defending|ikke forsvar|slutt å forsvare"),
            arrayOf("attack", "attack|attack that|attack it|attack him|kill|kill that|kill it|get it|get him|angrip|angrip den|angrip det|ta den|drep|drep den"),
            arrayOf("smelt", "smelt|smelt everything|cook|cook the food|smelt alt|stek|stek maten|kok"),
            arrayOf("dance", "dance|danse|dans"),
            arrayOf("sleep", "sleep|go to bed|go to sleep|bedtime|good night|sov|legg deg|gå og legg deg|god natt|natta"),
            arrayOf("wake", "wake up|wake|get up|våkn opp|våkne|stå opp"),
            arrayOf("finds", "finds|special|anything special|did you find anything(?: special)?|what did you find|found anything(?: special)?|funn|noe spesielt|fant du noe(?: spesielt)?|hva fant du|har du funnet noe(?: spesielt)?"),
            arrayOf("log", "log|logg|helper log|report|rapport|details|detaljer"),
            arrayOf("sum", "sum|sum up|summary|what have you done|oppsummer|oppsummering|summer|hva har du gjort"),
            arrayOf("watch fish", "fish (?:while|when) i(?: am|'?m) (?:away|gone|logged out)|fisk (?:mens|når) jeg er (?:borte|logget ut)"),
            arrayOf("watch farm", "(?:farm|harvest) (?:while|when) i(?: am|'?m) (?:away|gone|logged out)|høst (?:mens|når) jeg er (?:borte|logget ut)"),
            arrayOf("watch smelt", "smelt (?:while|when) i(?: am|'?m) (?:away|gone|logged out)|smelt (?:mens|når) jeg er (?:borte|logget ut)"),
            arrayOf("watch home", "work at home|(?:work|work at home|do the chores) (?:while|when) i(?: am|'?m) (?:away|gone|logged out)|jobb hjemme|(?:jobb|jobb hjemme|arbeid hjemme) (?:mens|når) jeg er (?:borte|logget ut)"),
            arrayOf("watch explore", "explore (?:while|when) i(?: am|'?m) (?:away|gone|logged out)|utforsk (?:mens|når) jeg er (?:borte|logget ut)"),
            arrayOf("watch guard", "guard (?:while|when) i(?: am|'?m) (?:away|gone|logged out)|(?:vokt|pass på) (?:mens|når) jeg er (?:borte|logget ut)"),
            arrayOf("shear", "shear|shear sheep|shear the sheep|get wool|fetch wool|find wool|bring wool|bring me wool|hent ull|klipp sau|klipp sauer|klipp sauene"),
            arrayOf("tidy", "tidy|tidy up|sort|sort the chests|rydd|rydd opp|rydd kistene|sorter|sorter kistene"),
            arrayOf("repair", "repair|fix|fix my things|fix my gear|repair my gear|reparer|fiks|fiks tingene mine|reparer utstyret|reparer utstyret mitt"),
            arrayOf("routines", "routines|show routines|what are your routines|rutiner|vis rutiner|hvilke rutiner har du"),
            arrayOf("routine clear", "clear routines|reset routines|forget all routines|nullstill|nullstill rutiner|slett alle rutiner|fjern alle rutiner"),
            arrayOf("places", "places|where can we go|what places do you know|steder|hvilke steder husker du|hvor kan vi dra"),
            arrayOf("watch on", "watch|keep watch|guard home|watch the house|guard when i am gone|hold vakt|hold vakt hjemme|pass på huset|vokt hjemme|pass på hjemme"),
            arrayOf("watch off", "stop watching|no watch|don'?t keep watch|ikke hold vakt|slutt å holde vakt"),
            arrayOf("mine", "mine|mine this|mine that|dig|dig this|chop|chop this|hugg|hugg denne|hugg dette|grav|grav her|grav denne"),
            arrayOf("farm", "farm|farm here|harvest|høst|høst her"),
            arrayOf("fish", "fish|go fish|go fishing|start fishing|fisk|fiske|fisk litt|dra og fisk"),
            arrayOf("torch", "torch|torches|fakler|fakkel"),
            arrayOf("light", "light|light up|lantern|carry a light|lys|lys opp|lykt"),
            arrayOf("bridge", "bridge|build a bridge|stairs|build stairs|bro|bygg bro|trapp|bygg trapp"),
            arrayOf("home", "home|take me home|let'?s go home|hjem|ta meg hjem|vi drar hjem"),
            arrayOf("sethome", "set home|sethome|this is home|home is here|sett hjem|her er hjemme|dette er hjemme|her bor vi"),
            arrayOf("unload", "unload|empty|empty your bag|empty the bag|tøm|tøm sekken|tøm sekken din|tøm deg"),
            arrayOf("big", "big|bigger|grow|get bigger|get big|stor|større|bli stor|bli større|voks"),
            arrayOf("small", "small|smaller|shrink|get smaller|get small|liten|mindre|bli liten|bli mindre|krymp"),
            arrayOf("max", "max|maximum|max size|huge|giant|biggest|maks|størst|kjempestor|kjempe"),
            arrayOf("min", "min|minimum|min size|tiny|smallest|minst|bitteliten|ørliten"),
            arrayOf("normal", "normal|normal size|be normal|vanlig|vanlig størrelse|normal størrelse|bli normal|bli vanlig"),
            arrayOf("merge", "merge|merge with me|fuse|become me|smelt sammen|smelt sammen med meg|slå oss sammen|bli meg"),
            arrayOf("split", "split|split up|unmerge|separate|come out|del oss|del deg|skill oss|kom ut"),
            arrayOf("show on", "show|show yourself|vis deg"),
            arrayOf("show off", "hide yourself from the others|don'?t show yourself|skjul deg|skjul deg for de andre"),
            arrayOf("hide", "hide|hide and seek|play hide and seek|let'?s play hide and seek|gjemsel|gjem deg|vi leker gjemsel|lek gjemsel"),
            arrayOf("tag", "tag|play tag|let'?s play tag|sisten|vi leker sisten|lek sisten"),
            arrayOf("treasure", "treasure|treasure hunt|hide a treasure|skatt|skattejakt|gjem en skatt"),
            arrayOf("hint", "hint|clue|give me a hint|give me a clue|ledetråd|gi meg et hint|gi meg en ledetråd"),
            arrayOf("scout", "scout|scout ahead|look ahead|speid|speid foran|se hva som er foran"),
            arrayOf("wayback", "wayback|way back|way out|show the way out|show the way back|veien ut|veien tilbake|vis veien ut|vis veien tilbake"),
            arrayOf("style bow", "bow|use your bow|shoot|shoot them|bue|bruk buen|skyt|skyt dem"),
            arrayOf("style shield", "shield|use your shield|tank|skjold|bruk skjoldet|stå foran meg"),
            arrayOf("style sword", "sword|use your sword|sverd|bruk sverdet"),
            arrayOf("bag", "bag|chest|inventory|open|open bag|open the bag|sekk|kiste|åpne|åpne sekken"),
            arrayOf("pickup", "pickup|pick up|plukk|plukk opp"),
            arrayOf("unequip", "unequip|undress|take off|kle av|kle av deg"),
            arrayOf("stop", "stop|cancel|stopp|avbryt"),
            arrayOf("quiet", "quiet|be quiet|shut up|hysj|stille|vær stille"),
            arrayOf("talk", "h"),
            arrayOf("talk on", "talk|talk on|talk mode|let'?s talk|snakk|snakk på|snakkemodus|la oss snakke|vi snakker"),
            arrayOf("talk off", "talk off|stop talk mode|normal chat|chat|snakk av|vanlig chat|ferdig snakket"),
            arrayOf("dismiss", "dismiss|go home|leave|bye|gå hjem|forsvinn|ha det"),
            arrayOf("hello", "hi|hello|hey|hei|hallo|summon|appear"),
        )
        val SKIN_WORDS: Pattern = Pattern.compile("(?:skin|look like|looks like|ser ut som)\\s+(.{1,40})")
        val NAME_WORDS: Pattern = Pattern.compile("(?:name|your name is|du heter|heter|navn)\\s+(.{1,32})")
        val FETCH_WORDS: Pattern = Pattern.compile("(?:fetch|get|get me|bring|bring me|give me|hent|gi meg)\\s+(.{1,40})")
        val FIND_WORDS: Pattern = Pattern.compile("(?:find|locate|where is|where are|finn|hvor er)\\s+(?:(?:the|a|an|some|nearest|closest|nærmeste|en|et)\\s+)*(.{1,40})")
        val NUMBER: Pattern = Pattern.compile("\\b(\\d{1,4})\\b")
        val HELP_WORDS: Pattern = Pattern.compile("(?:help|protect|look after|take care of|hjelp|beskytt|pass på|se etter)\\s+(\\w{3,16})")
        val JOIN_WORDS: Pattern = Pattern.compile("(?:join|work with|bli med|samarbeid med|jobb med|jobb sammen med)\\s+(\\w{3,16})")
        val CRAFT_WORDS: Pattern = Pattern.compile("(?:craft|craft me|make|make me|lag|lag meg)\\s+(.{1,40})")
        val SMELT_WORDS: Pattern = Pattern.compile("(?:smelt|cook|stek|kok)\\s+(.{1,40})")
        val REMEMBER_WORDS: Pattern = Pattern.compile("(?:remember (?:this place|this|here) as|call this place|husk (?:dette stedet|stedet|dette|her) som|kall dette stedet|kall stedet)\\s+(.{1,30})")
        val GOTO_WORDS: Pattern = Pattern.compile("(?:take me to|bring me to|go to|teleport to|ta meg til|gå til|dra til|til)\\s+(.{1,30})")
        val ARTICLE: Pattern = Pattern.compile("^(?:the|a|an|some|en|et|ei|noen)\\s+")
        val COLLECT_WORDS: Pattern = Pattern.compile("(?:go to|gå til|dra til)\\s+(.{1,30}?)\\s+(?:and|og)\\s+(?:fetch|get|bring|collect|hent|ta med)\\s+(?:everything|it all|all|alt|alt sammen)")
        val TRADE_WORDS: Pattern = Pattern.compile("(?:trade for|buy|buy me|kjøp|kjøp meg)\\s+(.{1,40})")
        val GIVE_WORDS: Pattern = Pattern.compile("(?:give|bring|send|gi|send)\\s+(?:this|it|dette|denne|den)\\s+(?:to|til)\\s+(\\w{3,16})")
        val ROUTINE_WORDS: Pattern = Pattern.compile("(?:every|hver)\\s+(morning|noon|evening|night|morgen|middag|kveld|natt)\\s*[:,]?\\s*(.{2,120})")
        val EVERY_WORDS: Pattern = Pattern.compile("(?:every|hvert|hver)\\s+(\\d{1,3})\\.?\\s*min\\w*\\s*[:,]?\\s*(.{2,120})")
        val UNROUTINE_WORDS: Pattern = Pattern.compile("(?:remove|delete|fjern|slett)\\s+(?:routine|rutine)\\s+(\\d{1,2})")
        val CALLME_WORDS: Pattern = Pattern.compile("(?:call me|kall meg)\\s+(.{1,24})")
        /** What two helpers say when they meet: {first, answer}; {a} and {b} are their names, {oa} and {ob} their owners. */
        val BANTER: Array<Array<String>> = arrayOf(
            arrayOf("Hi {b}! Still carrying everything for {ob}?", "Hi {a}! Someone has to. You look good today."),
            arrayOf("{b}, I bet I can beat more zombies than you.", "You are on, {a}. Loser carries the cobblestone."),
            arrayOf("Nice to see you, {b}!", "You too, {a}! Did you get taller, or is it just the hair?"),
            arrayOf("{b}, race you to the next tree?", "Only if you promise not to sulk when I win, {a}."),
            arrayOf("Good work today, {b}.", "Thanks, {a}. You were almost as good as me."),
            arrayOf("{b}! I saved you a spot.", "You are the best, {a}. Don't tell {oa} I said that."),
            arrayOf("Psst, {b}. I think {oa} is lost again.", "Ha! {ob} too. Good thing they have us, {a}."),
        )
        val POLITE: Pattern = Pattern.compile("^(?:please|can you|could you|kan du|vær så snill)\\s+|\\s+(?:please|takk)\$", Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)

        /** The helper's own tools have the best there is on them: fortune and luck count for what it brings back. */
        fun ench(m: Material): ItemStack {
            val it = ItemStack(m)
            val n = m.name
            if (n.endsWith("_PICKAXE") || n.endsWith("_AXE") || n.endsWith("_SHOVEL") || n.endsWith("_HOE")) {
                it.addUnsafeEnchantment(Enchantment.FORTUNE, 3)
                it.addUnsafeEnchantment(Enchantment.EFFICIENCY, 5)
            } else if (m == Material.FISHING_ROD) {
                it.addUnsafeEnchantment(Enchantment.LUCK_OF_THE_SEA, 3)
                it.addUnsafeEnchantment(Enchantment.LURE, 3)
            } else if (n.endsWith("_SWORD")) {
                it.addUnsafeEnchantment(Enchantment.SHARPNESS, 5)
                it.addUnsafeEnchantment(Enchantment.LOOTING, 3)
            } else return it
            it.addUnsafeEnchantment(Enchantment.UNBREAKING, 3)
            it.addUnsafeEnchantment(Enchantment.MENDING, 1)
            return it
        }

        @OptIn(ExperimentalContracts::class)
        fun empty(i: ItemStack?): Boolean {
            contract { returns(false) implies (i != null) }
            return i == null || i.isEmpty
        }

        fun bar(p: Player, text: String) = p.sendActionBar(Component.text(text, NamedTextColor.GOLD))

        fun set(e: LivingEntity, a: Attribute, v: Double) { e.getAttribute(a)?.baseValue = v }

        fun dist2(a: Entity, b: Location): Double = if (a.world !== b.world) Double.MAX_VALUE else a.location.distanceSquared(b)

        fun night(w: World): Boolean = w.environment == World.Environment.NORMAL && !w.isDayTime

        /** "behind you", "on your left" …: where something is, seen from where the player is looking. */
        fun side(p: Player, e: Entity): String {
            val to = e.location.toVector().subtract(p.location.toVector()).setY(0)
            val f = p.location.direction.setY(0)
            if (to.lengthSquared() < 0.01 || f.lengthSquared() < 0.01) return "right here"
            to.normalize()
            f.normalize()
            val dot = f.dot(to)
            val cross = f.x * to.z - f.z * to.x
            return if (dot > 0.7) "ahead" else if (dot < -0.7) "behind you" else if (cross > 0) "on your right" else "on your left"
        }

        fun spot(l: Location): String = "${l.x} ${l.y} ${l.z} ${l.yaw} ${l.world.name}"

        fun place(s: String?): Location? {
            if (s == null) return null
            val a = s.split(" ", limit = 5)
            val w = (if (a.size < 5) null else Bukkit.getWorld(a[4])) ?: return null
            return Location(w, a[0].toDouble(), a[1].toDouble(), a[2].toDouble(), a[3].toFloat(), 0f)
        }

        /** The chests, barrels and shulker boxes within eight blocks of a place (the chunks are loaded if they are not). */
        fun stores(around: Location?, r: Int = 8): MutableList<Inventory> {
            val out = ArrayList<Inventory>()
            if (around == null) return out
            val seen = HashSet<Any>()
            val w = around.world
            val bx = around.blockX
            val bz = around.blockZ
            for (cx in ((bx - r) shr 4)..((bx + r) shr 4)) for (cz in ((bz - r) shr 4)..((bz + r) shr 4))
                for (st in w.getChunkAt(cx, cz).getTileEntities({ b -> b.location.distanceSquared(around) <= (r + 0.5) * (r + 0.5) }, false))
                    if (st is Container && (st is Chest || st is Barrel || st is ShulkerBox)) {
                        val inv = st.inventory
                        val l = inv.location                               // both halves of a double chest give the same one
                        if (seen.add(l?.toVector() ?: inv)) out.add(inv)
                    }
            return out
        }

        /**
         * Moves everything in one inventory into the given chests, to a chest that already has that kind first.
         * Returns how many things moved.
         */
        fun store(from: Inventory, to: List<Inventory>): Int {
            var moved = 0
            for (i in 0 until from.size) {
                val it = from.getItem(i)
                if (it == null || empty(it)) continue
                val before = it.amount
                var pass = 0
                while (pass < 2 && it.amount > 0) {
                    for (inv in to) {
                        if (inv === from) continue
                        if (pass == 0 && !inv.contains(it.type)) continue
                        it.amount = inv.addItem(it.clone()).values.firstOrNull()?.amount ?: 0
                        if (it.amount == 0) break
                    }
                    pass++
                }
                moved += before - it.amount
                from.setItem(i, if (it.amount > 0) it else null)
            }
            return moved
        }

        fun standBy(chest: Location): Location {
            val c = chest.block
            for (d in arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1), intArrayOf(1, 1), intArrayOf(-1, -1), intArrayOf(1, -1), intArrayOf(-1, 1)))
                for (dy in 0 downTo -1) {
                    val b = c.getRelative(d[0], dy, d[1])
                    if (b.isPassable && b.getRelative(BlockFace.UP).isPassable && b.getRelative(BlockFace.DOWN).type.isSolid) return b.location.add(0.5, 0.0, 0.5)
                }
            return c.location.add(0.5, 1.0, 0.5)
        }

        /** A world and its own nether and end belong together: hope, hope_nether, hope_the_end. */
        fun realm(w: World): String = w.name.replaceFirst(Regex("_(nether|the_end)$"), "")

        fun slug(name: String): String =
            ARTICLE.matcher(name.trim().lowercase(Locale.ROOT)).replaceFirst("").replace(Regex("[^\\p{L}\\p{N}]+"), "_").replace(Regex("^_|_$"), "")

        /** A place to stand between `min` and `max` blocks from the owner, roughly at their height. */
        fun spotNear(p: Player, min: Int, max: Int): Location? {
            val r = ThreadLocalRandom.current()
            val l = p.location
            for (tries in 0 until 30) {
                val a = r.nextDouble(Math.PI * 2)
                val d = min + r.nextDouble((max - min).toDouble())
                val x = l.blockX + (Math.cos(a) * d).toInt()
                val z = l.blockZ + (Math.sin(a) * d).toInt()
                for (y in l.blockY + 8 downTo l.blockY - 8) {
                    val b = l.world.getBlockAt(x, y, z)
                    if (b.type.isOccluding && b.getRelative(BlockFace.UP).isPassable && !b.getRelative(BlockFace.UP).isLiquid && b.getRelative(0, 2, 0).isPassable)
                        return b.location.add(0.5, 1.0, 0.5)
                }
            }
            return null
        }

        /** "mending, unbreaking 3" for an enchanted book or thing, null for plain things. */
        fun magic(it: ItemStack?): String? {
            if (empty(it) || !it.hasItemMeta()) return null
            val meta = it.itemMeta
            val en = if (meta is EnchantmentStorageMeta) meta.storedEnchants else it.enchantments
            if (en.isEmpty()) return null
            return en.entries.joinToString(", ") { (e, lvl) -> e.key.key.replace('_', ' ') + if (e.maxLevel > 1) " $lvl" else "" }
        }

        fun natural(m: Material): Boolean {
            val n = m.name                                         // (the dirt tag of this version has no grass block in it)
            if (WILD.contains(n)) return true
            if (m == Material.GRASS_BLOCK || m == Material.DIRT || m == Material.COARSE_DIRT || m == Material.ROOTED_DIRT || m == Material.PODZOL || m == Material.MYCELIUM
                || m == Material.MUD || m == Material.MOSS_BLOCK || m == Material.SHORT_GRASS || m == Material.TALL_GRASS || m == Material.FERN || m == Material.LARGE_FERN
                || m == Material.DEAD_BUSH || m == Material.VINE || m == Material.SNOW_BLOCK || m == Material.TUFF || m == Material.CALCITE || m == Material.TERRACOTTA
                || n.endsWith("_ORE") || n.endsWith("_TERRACOTTA") && !n.contains("GLAZED")) return true
            return m.isAir || Tag.LOGS.isTagged(m) || Tag.LEAVES.isTagged(m) || Tag.DIRT.isTagged(m) || Tag.BASE_STONE_OVERWORLD.isTagged(m) || Tag.SAND.isTagged(m)
                || Tag.FLOWERS.isTagged(m) || Tag.SAPLINGS.isTagged(m) || Tag.REPLACEABLE.isTagged(m) || Tag.SNOW.isTagged(m) || m == Material.GRAVEL || m == Material.CLAY
                || m == Material.SANDSTONE || m == Material.RED_MUSHROOM || m == Material.BROWN_MUSHROOM || m == Material.SUGAR_CANE || m == Material.MOSS_CARPET
                || m == Material.PUMPKIN || m == Material.MELON || m == Material.BAMBOO || m == Material.SWEET_BERRY_BUSH || m == Material.ICE || m == Material.CACTUS
        }

        fun mat(name: String): Material? = Material.matchMaterial(name)

        /** What kind of loot something is: each kind gets chests of its own at the mob farm. */
        fun lootKind(it: ItemStack): String {
            val m = it.type
            if (m.maxDurability > 0 || m == Material.ENCHANTED_BOOK) return "gear"
            return when (m) {
                Material.BONE, Material.BONE_MEAL, Material.ARROW, Material.TIPPED_ARROW, Material.SPECTRAL_ARROW -> "skeleton"
                Material.ROTTEN_FLESH, Material.IRON_INGOT, Material.IRON_NUGGET, Material.CARROT, Material.POTATO, Material.BAKED_POTATO, Material.POISONOUS_POTATO, Material.COPPER_INGOT -> "zombie"
                Material.GUNPOWDER -> "creeper"
                Material.STRING, Material.SPIDER_EYE -> "spider"
                Material.GLASS_BOTTLE, Material.GLOWSTONE_DUST, Material.REDSTONE, Material.SUGAR, Material.STICK -> "witch"
                Material.ENDER_PEARL, Material.SLIME_BALL, Material.BLAZE_ROD, Material.MAGMA_CREAM, Material.GOLD_NUGGET, Material.GOLD_INGOT, Material.PHANTOM_MEMBRANE -> "rare"
                else -> if (m.name.startsWith("MUSIC_DISC")) "creeper" else "other"
            }
        }

        fun count(inv: List<Inventory>, kind: Predicate<Material>): Int {
            var n = 0
            for (i in inv) for (it in i.storageContents) if (it != null && !empty(it) && kind.test(it.type)) n += it.amount
            return n
        }

        fun take(inv: List<Inventory>, kind: Predicate<Material>, amount: Int) {
            var n = amount
            for (i in inv) {
                val c = i.storageContents
                var k = 0
                while (k < c.size && n > 0) {
                    val it = c[k++]
                    if (it == null || empty(it) || !kind.test(it.type)) continue
                    val t = Math.min(n, it.amount)
                    it.amount -= t
                    i.setItem(k - 1, if (it.amount > 0) it else null)
                    n -= t
                }
            }
        }

        fun word(m: Material): String = m.name.lowercase(Locale.ROOT).replace('_', ' ')

        fun furnaces(around: Location?, r: Int = 8): MutableList<FurnaceInventory> {
            val out = ArrayList<FurnaceInventory>()
            if (around == null) return out
            val w = around.world
            val bx = around.blockX
            val bz = around.blockZ
            for (cx in ((bx - r) shr 4)..((bx + r) shr 4)) for (cz in ((bz - r) shr 4)..((bz + r) shr 4))
                for (st in w.getChunkAt(cx, cz).getTileEntities({ b -> b.location.distanceSquared(around) <= (r + 0.5) * (r + 0.5) }, false))
                    if (st is Furnace) out.add(st.inventory)
            return out
        }

        fun direction(from: Location, to: Location): String {
            val dx = to.x - from.x
            val dz = to.z - from.z
            val names = arrayOf("south", "south-west", "west", "north-west", "north", "north-east", "east", "south-east")
            return names[Math.floor(((Math.toDegrees(Math.atan2(-dx, dz)) + 360 + 22.5) % 360) / 45).toInt()]
        }

        fun toolFor(m: Material): Material? {
            if (m.isAir || Tag.LEAVES.isTagged(m)) return null
            val n = m.name
            if (Tag.LOGS.isTagged(m) || Tag.PLANKS.isTagged(m) || n.contains("WOOD") || n.endsWith("_STEM") || m == Material.PUMPKIN || m == Material.MELON || m == Material.BAMBOO) return Material.NETHERITE_AXE
            if (m == Material.GRASS_BLOCK || Tag.DIRT.isTagged(m) || Tag.SAND.isTagged(m) || m == Material.GRAVEL || m == Material.CLAY || m == Material.PODZOL || m == Material.MYCELIUM
                || m == Material.MUD || Tag.SNOW.isTagged(m) || m == Material.SNOW_BLOCK) return Material.NETHERITE_SHOVEL
            return if (m.isSolid && m.hardness >= 0.8f) Material.NETHERITE_PICKAXE else null
        }

        /** Which slot the helper would put this in, or -1 when it is not something to wear or wield. */
        fun gearSlot(it: ItemStack?): Int {
            if (empty(it)) return -1
            val s = it.type.equipmentSlot
            if (s == EquipmentSlot.HAND && !HAND_GEAR.matcher(it.type.name).matches()) return -1
            return GEAR.indexOf(s)
        }

        fun give(p: Player, it: ItemStack?) {
            if (empty(it)) return
            for (rest in p.inventory.addItem(it).values) p.world.dropItem(p.location, rest)
        }

        fun vein(m: Material): String = m.name.replace("DEEPSLATE_", "")    // ore and deepslate ore are one vein

        fun ripe(b: Block): Boolean {
            val t = b.type
            if (SEEDS.containsKey(t)) { val a = b.blockData as? Ageable; return a != null && a.age == a.maximumAge }
            if (t == Material.MELON || t == Material.PUMPKIN)                // only the ones growing from a stem, not decoration
                return SIDES.any { val n = b.getRelative(it).type; n == Material.ATTACHED_MELON_STEM || n == Material.ATTACHED_PUMPKIN_STEM }
            return t == Material.SUGAR_CANE && b.getRelative(BlockFace.DOWN).type == Material.SUGAR_CANE
                && b.getRelative(0, -2, 0).type != Material.SUGAR_CANE   // the second block: the bottom one stays
        }

        fun drops(b: Block): Collection<ItemStack> {
            for (tool in TOOLS) {
                val d = b.getDrops(ench(tool))
                if (!d.isEmpty()) return d
            }
            return emptyList()
        }

        fun crack(b: Block) {
            val l = b.location.add(0.5, 0.5, 0.5)
            b.world.spawnParticle(Particle.BLOCK, l, 20, 0.25, 0.25, 0.25, b.blockData)
            b.world.playSound(l, b.blockSoundGroup.breakSound, 0.8f, 1f)
        }

        fun mineBlock(b: Block): Collection<ItemStack> {
            val d = drops(b)
            crack(b)
            b.type = Material.AIR
            return d
        }
    }
}
