package dev.etnan.creator

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.function.BiConsumer
import java.util.function.Function
import java.util.function.Predicate
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.DyeColor
import org.bukkit.Keyed
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.entity.*
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.event.world.EntitiesLoadEvent
import org.bukkit.event.world.EntitiesUnloadEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector

/**
 * Magic Wand spells that change mobs: variant, gold, zombify, morph, tame, ally, pet, ride, and the health that goes with
 * big/small. Called from Wand.cast with the mob the player points at.
 *
 * ally  fights for you for 60 s (never hurts players)
 * pet   your faithful pet for good (cast again to release it): follows you, also to other worlds, and fights for you
 *       with its own strengths (see PetCombat.kt)
 * ride  you sit on it and steer with WASD, space = up/jump, sneak = off; flying mobs fly where you look
 */
class WandMobs(private val plugin: JavaPlugin) : Listener {
    companion object {
        const val ALLY_SECS = 60
        const val DEFAULT_MORPH = "pig"

        /** Too strong for the wand: they are not changed, and nothing is changed into them. */
        private val BOSSES = setOf(EntityType.ENDER_DRAGON, EntityType.WITHER, EntityType.WARDEN, EntityType.ELDER_GUARDIAN)

        private fun evil(type: EntityType): Boolean = type.entityClass?.let { Enemy::class.java.isAssignableFrom(it) } == true

        /** What the morph spell can make, name -> type: the friendly ones first, then the monsters, each from a to z. */
        val MORPHS: Map<String, EntityType> = EntityType.entries
            .filter { it !in BOSSES && it.isSpawnable && it.entityClass?.let { c -> Mob::class.java.isAssignableFrom(c) } == true }
            .sortedWith(compareBy<EntityType> { evil(it) }.thenBy { it.key.key })
            .associateTo(LinkedHashMap()) { it.key.key to it }

        /** True when the morph spell makes a monster of this name. */
        fun evilMorph(name: String): Boolean = MORPHS[name]?.let { evil(it) } == true

        private val VILLAGER_TYPES = listOf(Villager.Type.PLAINS, Villager.Type.DESERT, Villager.Type.JUNGLE,
            Villager.Type.SAVANNA, Villager.Type.SNOW, Villager.Type.SWAMP, Villager.Type.TAIGA)

        private fun bar(p: Player, text: String, ok: Boolean) {
            p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))
        }

        private fun nice(o: Any): String {
            val s = if (o is Keyed) o.key.key else o.toString()
            return s.lowercase(Locale.ROOT).replace('_', ' ')
        }

        private fun puff(e: Entity, particle: Particle) {
            e.world.spawnParticle(particle, e.location.add(0.0, e.height / 2, 0.0), 25, 0.4, 0.6, 0.4, 0.02)
        }

        private fun <E : Enum<E>> next(cur: E): E {
            val all = cur.declaringJavaClass.enumConstants
            return all[(cur.ordinal + 1) % all.size]
        }

        /** Next entry in a data-driven registry (vanilla looks only; our own like supermann:golden are skipped). */
        private fun <T : Keyed> next(key: RegistryKey<T>, cur: T): T {
            val all = RegistryAccess.registryAccess().getRegistry(key).filter { it.key.namespace == "minecraft" }.sortedBy { it.key.key }
            return all[(all.indexOf(cur) + 1) % all.size]
        }

        private fun nextVillager(cur: Villager.Type): Villager.Type = VILLAGER_TYPES[(VILLAGER_TYPES.indexOf(cur) + 1) % VILLAGER_TYPES.size]

        /** The outline of an ally is dark green (the colour of its team), not the plain white. */
        private fun outline(m: Mob, on: Boolean) {
            val sb = Bukkit.getScoreboardManager().mainScoreboard
            var t = sb.getTeam("wand_ally")
            val who = m.uniqueId.toString()
            if (on) {
                if (t == null) { t = sb.registerNewTeam("wand_ally"); t.color(NamedTextColor.DARK_GREEN) }
                if (sb.getEntryTeam(who) == null) t.addEntry(who)
            } else if (t != null && t.hasEntry(who)) t.removeEntry(who)
            m.isGlowing = on
        }

        private fun flies(e: Entity): Boolean =
            e is Flying || e is Bee || e is Parrot || e is Allay || e is Vex || e is Bat || e is Blaze || e is EnderDragon || e is Wither || e is Breeze
    }

    private class Ride(val mob: LivingEntity, val aware: Boolean, val gravity: Boolean)

    private val petKey = NamespacedKey(plugin, "pet_owner")
    private val helperKey = NamespacedKey(plugin, "helper_owner")
    private val sizeKey = NamespacedKey(plugin, "wand_size")
    private val stayKey = NamespacedKey(plugin, "pet_stay")
    private val crownedKey = NamespacedKey(plugin, "crowned_pig")
    private val roleKey = NamespacedKey(plugin, "haven_role")
    private val allies = HashMap<UUID, Pair<UUID, Long>>()          // mob -> (owner, until millis)
    private val pets = HashSet<UUID>()                              // loaded mobs with the pet_owner tag
    private val rides = HashMap<UUID, Ride>()                       // player -> the mob, and how it was before
    private var tick = 0
    private val combat: PetCombat

    init {
        for (w in Bukkit.getWorlds()) for (e in w.entities) if (isPet(e)) pets.add(e.uniqueId)
        combat = PetCombat(plugin, Predicate { friendly(it) }, Function { ownerOf(it) }, BiConsumer { vex, owner ->
            allies[vex.uniqueId] = Pair(owner, System.currentTimeMillis() + 30_000L)
            outline(vex, true)
        })
        Bukkit.getPluginManager().registerEvents(combat, plugin)
        Bukkit.getPluginManager().registerEvents(MobSize(plugin), plugin)   // bigger = stronger and more to gain
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 1L, 1L)
    }

    private fun isHelper(e: Entity): Boolean = e.persistentDataContainer.has(helperKey, PersistentDataType.STRING)

    private fun isPet(e: Entity): Boolean = e.persistentDataContainer.has(petKey, PersistentDataType.STRING)

    /** A pet sent to a place with apport stays there (until fetched). */
    private fun staying(e: Entity): Boolean = e.persistentDataContainer.has(stayKey)

    private fun petOwner(e: Entity): UUID? = e.persistentDataContainer.get(petKey, PersistentDataType.STRING)?.let { UUID.fromString(it) }

    // --- Size -> health ---------------------------------------------------------------------------------

    /** Big mobs take more, small ones less: max health follows the scale (3x bigger = 3x the health). */
    fun sizeHealth(t: LivingEntity, scale: Double) {
        val mh = t.getAttribute(Attribute.MAX_HEALTH) ?: return
        val ratio = t.health / mh.value
        mh.removeModifier(sizeKey)
        if (Math.abs(scale - 1) > 0.01) mh.addModifier(AttributeModifier(sizeKey, scale - 1, AttributeModifier.Operation.MULTIPLY_SCALAR_1))
        t.health = Math.max(0.5, Math.min(mh.value, ratio * mh.value))
    }

    // --- variant ---------------------------------------------------------------------------------------

    fun variant(p: Player, t: LivingEntity): Boolean {
        val now: Any = when (t) {
            is Sheep -> { t.color = next(t.color ?: DyeColor.WHITE); t.color!! }
            is Shulker -> { t.color = next(t.color ?: DyeColor.PURPLE); t.color!! }
            is Cat -> { t.catType = next(RegistryKey.CAT_VARIANT, t.catType); t.catType }
            is Wolf -> { t.variant = next(RegistryKey.WOLF_VARIANT, t.variant); t.variant }
            is Frog -> { t.variant = next(RegistryKey.FROG_VARIANT, t.variant); t.variant }
            is Chicken -> {
                if (t.variant.key.namespace != "minecraft") { bar(p, "Golden chickens stay golden", false); return false }
                t.variant = next(RegistryKey.CHICKEN_VARIANT, t.variant); t.variant
            }
            is MushroomCow -> { t.variant = next(t.variant); t.variant }
            is Cow -> { t.variant = next(RegistryKey.COW_VARIANT, t.variant); t.variant }
            is Pig -> { t.variant = next(RegistryKey.PIG_VARIANT, t.variant); t.variant }
            is Horse -> {
                t.color = next(t.color)
                if (t.color.ordinal == 0) t.style = next(t.style)
                nice(t.color) + ", " + nice(t.style)
            }
            is Llama -> { t.color = next(t.color); t.color }
            is Parrot -> { t.variant = next(t.variant); t.variant }
            is Axolotl -> { t.variant = next(t.variant); t.variant }
            is Fox -> { t.foxType = next(t.foxType); t.foxType }
            is Rabbit -> { t.rabbitType = next(t.rabbitType); t.rabbitType }
            is TropicalFish -> {
                val rnd = ThreadLocalRandom.current()
                val cs = DyeColor.entries
                val ps = TropicalFish.Pattern.entries
                t.pattern = ps[rnd.nextInt(ps.size)]; t.bodyColor = cs[rnd.nextInt(cs.size)]; t.patternColor = cs[rnd.nextInt(cs.size)]
                t.pattern
            }
            is Villager -> { t.villagerType = nextVillager(t.villagerType); t.villagerType }
            is ZombieVillager -> { t.villagerType = nextVillager(t.villagerType); t.villagerType }
            else -> { bar(p, "That one has only one look", false); return false }
        }
        puff(t, Particle.HAPPY_VILLAGER)
        bar(p, "Look: " + nice(now), true)
        return true
    }

    // --- gold ------------------------------------------------------------------------------------------

    fun gold(p: Player, t: LivingEntity): Boolean {
        if (t !is Chicken) { bar(p, "Point at a chicken", false); return false }
        if (t.variant.key.namespace != "minecraft") { bar(p, "It is already golden", false); return false }
        val gc = GoldenChicken.instance ?: return false
        gc.makeGolden(t)
        puff(t, Particle.WAX_ON)
        t.world.playSound(t.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.2f)
        bar(p, "A Golden Chicken! It lays golden eggs.", true)
        return true
    }

    // --- zombify / cure --------------------------------------------------------------------------------

    fun zombify(p: Player, t: LivingEntity): Boolean {
        if (t is ZombieVillager) {
            t.conversionPlayer = p                                     // cured by you: you get the cheap trades
            t.conversionTime = 1
            bar(p, "Cured! It turns back into a villager", true)
            puff(t, Particle.HEART)
            return true
        }
        val out: LivingEntity? = when {
            t is Villager -> t.zombify()
            t is PigZombie -> replace(t, Piglin::class.java)
            t is Piglin || t is PiglinBrute -> replace(t, PigZombie::class.java)
            t is Zoglin -> replace(t, Hoglin::class.java)
            t is Hoglin -> replace(t, Zoglin::class.java)
            t is ZombieHorse -> replace(t, Horse::class.java)
            t is Horse -> replace(t, ZombieHorse::class.java)
            t is Husk || (t is Zombie && t !is Drowned) -> replace(t, Villager::class.java)
            else -> { bar(p, "Works on villagers, zombies, piglins, hoglins and horses", false); return false }
        }
        if (out == null) return false
        out.world.playSound(out.location, Sound.ENTITY_ZOMBIE_VILLAGER_CONVERTED, 1f, 1f)
        puff(out, Particle.WITCH)
        bar(p, "It became a " + nice(out.type), true)
        return true
    }

    // --- morph -----------------------------------------------------------------------------------------

    /** The mob becomes the kind of mob chosen, friendly or not. It keeps its name, its age, its size and its owner. */
    fun morph(p: Player, t: LivingEntity, kind: String): Boolean {
        val type = MORPHS[kind] ?: run { bar(p, "Choose a mob first: /wa morph <mob>", false); return false }
        val pdc = t.persistentDataContainer
        if (t !is Mob || isHelper(t) || pdc.has(crownedKey) || pdc.has(roleKey)) { bar(p, "The wand cannot change that one", false); return false }
        if (t.type in BOSSES) { bar(p, "Bosses are too strong for the wand", false); return false }
        if (t.type == type) { bar(p, "It is a " + nice(type) + " already", false); return false }
        val owner = petOwner(t)
        if (owner != null && owner != p.uniqueId) { bar(p, "That is " + Bukkit.getOfflinePlayer(owner).name + "'s pet", false); return false }
        val tamed = t is Tameable && t.isTamed
        if (tamed && (t as Tameable).ownerUniqueId != p.uniqueId) { bar(p, "That is someone else's animal", false); return false }
        if (evil(type) && p.world.name.lowercase(Locale.ROOT).endsWith("_haven")) { bar(p, "Nothing turns evil in Haven", false); return false }
        val n = try {
            t.world.spawnEntity(t.location, type) as Mob
        } catch (e: RuntimeException) {
            bar(p, "No " + nice(type) + " can be made here", false); return false
        }
        n.customName(t.customName())
        n.isCustomNameVisible = t.isCustomNameVisible
        if (t is Ageable && n is Ageable) { if (t.isAdult) n.setAdult() else n.setBaby() }
        n.isPersistent = true
        if (n is Piglin) n.isImmuneToZombification = true            // or it turns into something else again at once
        if (n is Hoglin) n.isImmuneToZombification = true
        val scale = t.getAttribute(Attribute.SCALE)?.baseValue ?: 1.0
        if (Math.abs(scale - 1.0) > 0.01) n.getAttribute(Attribute.SCALE)?.let { it.baseValue = scale; sizeHealth(n, scale) }
        if (tamed && n is Tameable) n.owner = p
        if (owner != null) {                                           // still your pet, whatever it looks like
            n.persistentDataContainer.set(petKey, PersistentDataType.STRING, owner.toString())
            if (staying(t)) n.persistentDataContainer.set(stayKey, PersistentDataType.BYTE, 1)
            n.removeWhenFarAway = false
            pets.add(n.uniqueId)
        }
        val was = nice(t.type)
        t.eject()
        t.remove()
        n.world.playSound(n.location, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, if (evil(type)) 0.7f else 1.3f)
        puff(n, Particle.WITCH)
        puff(n, if (evil(type)) Particle.ANGRY_VILLAGER else Particle.HEART)
        bar(p, "The $was became a " + nice(type), true)
        return true
    }

    private fun <T : LivingEntity> replace(old: LivingEntity, type: Class<T>): T {
        val n = old.world.spawn(old.location, type) { e ->
            e.customName(old.customName())
            e.isCustomNameVisible = old.isCustomNameVisible
            if (old is Ageable && e is Ageable && !old.isAdult) e.setBaby()
            if (e is Mob) e.isPersistent = old is Mob && old.isPersistent || old.customName() != null
        }
        old.remove()
        return n
    }

    // --- tame ------------------------------------------------------------------------------------------

    fun tame(p: Player, t: LivingEntity): Boolean {
        when (t) {
            is Tameable -> {
                val owner = t.ownerUniqueId
                if (t.isTamed && owner != null && owner != p.uniqueId) {
                    bar(p, "It already belongs to " + Bukkit.getOfflinePlayer(owner).name, false)
                    return false
                }
                t.isTamed = true
                t.owner = p
                if (t is Sittable) t.isSitting = false
            }
            is Fox -> t.firstTrustedPlayer = p
            is Ocelot -> t.isTrusting = true
            else -> {
                bar(p, "That one cannot be tamed (try pet)", false)
                return false
            }
        }
        puff(t, Particle.HEART)
        bar(p, "Tamed! It is yours now", true)
        return true
    }

    // --- ally (60 s) -----------------------------------------------------------------------------------

    fun ally(p: Player, t: LivingEntity): Boolean {
        if (t !is Mob || isHelper(t)) { bar(p, "Point at a mob", false); return false }
        allies[t.uniqueId] = Pair(p.uniqueId, System.currentTimeMillis() + ALLY_SECS * 1000L)
        t.target = null
        outline(t, true)
        puff(t, Particle.TOTEM_OF_UNDYING)
        bar(p, "It fights for you for $ALLY_SECS s", true)
        return true
    }

    /** The player a pet or an ally belongs to, or null. */
    private fun ownerOf(e: Entity): UUID? = petOwner(e) ?: allies[e.uniqueId]?.first

    /** Mobs that are on a player's side: allies, pets and helpers. They never go for players or each other. */
    private fun friendly(e: Entity?): Boolean = e != null && (allies.containsKey(e.uniqueId) || isPet(e) || isHelper(e))

    // --- pet (for good) --------------------------------------------------------------------------------

    fun pet(p: Player, t: LivingEntity): Boolean {
        if (t !is Mob || isHelper(t)) { bar(p, "Point at a mob", false); return false }
        val owner = petOwner(t)
        if (owner != null && owner != p.uniqueId) {
            bar(p, "It is already " + Bukkit.getOfflinePlayer(owner).name + "'s pet", false)
            return false
        }
        if (owner != null) {
            t.persistentDataContainer.remove(petKey)
            t.persistentDataContainer.remove(stayKey)
            pets.remove(t.uniqueId)
            puff(t, Particle.CLOUD)
            bar(p, "It is free again", true)
            return true
        }
        t.persistentDataContainer.set(petKey, PersistentDataType.STRING, p.uniqueId.toString())
        t.isPersistent = true
        t.removeWhenFarAway = false
        t.target = null
        pets.add(t.uniqueId)
        puff(t, Particle.HEART)
        bar(p, "Your pet now! It follows you and fights for you (cast pet on it again to let it go)", true)
        return true
    }

    /** A mob that came back (from a statue): if it is a pet, it is looked after again. */
    fun petLoaded(e: Entity) { if (isPet(e)) pets.add(e.uniqueId) }

    @EventHandler
    fun onLoad(e: EntitiesLoadEvent) { for (x in e.entities) if (isPet(x)) pets.add(x.uniqueId) }

    @EventHandler
    fun onUnload(e: EntitiesUnloadEvent) { for (x in e.entities) pets.remove(x.uniqueId) }

    // --- ride ------------------------------------------------------------------------------------------

    fun ride(p: Player, t: LivingEntity): Boolean {
        if (t is Player || isHelper(t)) { bar(p, "Point at a mob", false); return false }
        if (t.passengers.isNotEmpty()) { bar(p, "Someone is already riding it", false); return false }
        if (p.isInsideVehicle) p.leaveVehicle()
        val aware = t !is Mob || t.isAware
        val gravity = t.hasGravity()
        if (!t.addPassenger(p)) { bar(p, "It does not want to be ridden", false); return false }
        if (t is Mob) t.isAware = false                            // it goes where you steer, not where it wants
        if (flies(t)) t.setGravity(false)
        rides[p.uniqueId] = Ride(t, aware, gravity)
        bar(p, "WASD to steer, space = ${if (flies(t)) "up" else "jump"}, sneak = get off", true)
        return true
    }

    private fun endRide(id: UUID) {
        val r = rides.remove(id) ?: return
        val t = r.mob
        if (!t.isValid) return
        if (t is Mob) t.isAware = r.aware
        t.setGravity(r.gravity)
    }

    private fun steer(p: Player, t: LivingEntity) {
        val inp = p.currentInput
        val look = p.location
        t.setRotation(look.yaw, 0f)
        val fwd = look.direction
        val fly = flies(t)
        if (!fly) fwd.setY(0)
        if (fwd.lengthSquared() > 0) fwd.normalize()
        val side = Vector(-fwd.z, 0.0, fwd.x)
        if (side.lengthSquared() > 0) side.normalize()
        val move = Vector()
        if (inp.isForward) move.add(fwd)
        if (inp.isBackward) move.subtract(fwd.clone().multiply(0.5))
        if (inp.isLeft) move.subtract(side)
        if (inp.isRight) move.add(side)
        val scale = t.getAttribute(Attribute.SCALE)?.value ?: 1.0
        val speed = (if (fly) 0.55 else 0.32) * (if (inp.isSprint) 1.6 else 1.0) * Math.max(0.7, Math.min(2.0, scale))
        if (move.lengthSquared() > 0) move.normalize().multiply(speed)
        val y = if (fly) (if (inp.isJump) 0.4 else if (move.lengthSquared() > 0) move.y else 0.0)
            else (if (inp.isJump && t.isOnGround) 0.6 else t.velocity.y)
        t.velocity = Vector(move.x, y, move.z)
    }

    // --- Every tick ------------------------------------------------------------------------------------

    private fun tick() {
        tick++
        for (id in ArrayList(rides.keys)) {
            val p = Bukkit.getPlayer(id)
            val t = rides[id]?.mob ?: continue
            if (p == null || !t.isValid || p.vehicle !== t) { endRide(id); continue }
            steer(p, t)
        }
        if (tick % 10 != 0) return
        val now = System.currentTimeMillis()
        for (id in ArrayList(allies.keys)) {
            val e = Bukkit.getEntity(id)
            val (owner, until) = allies[id] ?: continue
            if (e !is Mob || !e.isValid || until < now) {
                allies.remove(id)
                if (e is Mob && e.isValid) { outline(e, false); e.target = null }
                continue
            }
            combat.fight(e, owner, e.location, 16)
        }
        for (id in ArrayList(pets)) {
            val m = Bukkit.getEntity(id)
            if (m !is Mob || !m.isValid || rides.values.any { it.mob === m }) continue
            val owner = petOwner(m)?.let { Bukkit.getPlayer(it) }
            if (owner == null || owner.world !== m.world) continue
            if (m.target is Player) m.target = null
            if (staying(m)) {                                          // sent somewhere with apport: guards that place
                if (!combat.fight(m, owner.uniqueId, m.location, 8) && tick % 40 == 0) combat.rest(m)
                continue
            }
            val d = m.location.distanceSquared(owner.location)
            val fighting = d < PetCombat.LEASH * PetCombat.LEASH && combat.fight(m, owner.uniqueId, owner.location, 12)
            if (!fighting) {
                if (m.target != null && m.target !is Player) m.target = null
                if (tick % 40 == 0) combat.rest(m)
            }
            if (d > 24 * 24) { m.target = null; m.teleport(owner.location) }
            else if (fighting) continue
            else if (d > 3.5 * 3.5) m.pathfinder.moveTo(owner, 1.3)
            else m.pathfinder.stopPathfinding()
        }
    }

    // --- Allies, pets and helpers never hurt players or each other --------------------------------------

    @EventHandler(ignoreCancelled = true)
    fun onTarget(e: EntityTargetEvent) {
        val target = e.target
        if (!friendly(e.entity) || target == null) return
        if (target is Player || friendly(target)) e.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onHit(e: EntityDamageByEntityEvent) {
        var d = e.damager
        val shooter = (d as? Projectile)?.shooter
        if (shooter is Entity) d = shooter
        if (friendly(d) && (e.entity is Player || friendly(e.entity))) e.isCancelled = true
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) { endRide(e.player.uniqueId) }

    /** Pets go with their owner: a pet near where the owner was comes along, also to another world (not to the worlds without powers). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onOwnerTeleport(e: PlayerTeleportEvent) {
        val from = e.from
        val to = e.to
        val tw = to.world
        if (Pure.isPure(tw) || LavaRise.isLava(tw) || WinterGame.isWinter(tw)) return
        if (from.world === tw && from.distanceSquared(to) < 24 * 24) return
        val p = e.player
        for (id in ArrayList(pets)) {
            val m = Bukkit.getEntity(id)
            if (m !is Mob || p.uniqueId != petOwner(m) || m.world !== from.world || m.location.distanceSquared(from) > 32 * 32
                || m.passengers.isNotEmpty() || m.isInsideVehicle || staying(m)) continue
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                if (m.isValid && p.isOnline && p.world === tw) { m.target = null; m.teleport(p.location) }
            }, 5L)
        }
    }

    /** The owner hears when a pet dies. */
    @EventHandler
    fun onDeath(e: EntityDeathEvent) {
        val o = petOwner(e.entity) ?: return
        pets.remove(e.entity.uniqueId)
        combat.forget(e.entity.uniqueId)
        Bukkit.getPlayer(o)?.sendMessage(Component.text("Your pet ${e.entity.name} has died.", NamedTextColor.RED))
    }

    fun shutdown() {
        for (id in ArrayList(rides.keys)) endRide(id)
        for (id in allies.keys) (Bukkit.getEntity(id) as? Mob)?.let { outline(it, false) }
        allies.clear()
    }
}
