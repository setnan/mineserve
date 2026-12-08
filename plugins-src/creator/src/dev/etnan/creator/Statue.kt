package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.inventory.ItemStack
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.block.data.BlockData
import org.bukkit.entity.AbstractHorse
import org.bukkit.entity.Bat
import org.bukkit.entity.Bee
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Camel
import org.bukkit.entity.Cat
import org.bukkit.entity.Chicken
import org.bukkit.entity.Cow
import org.bukkit.entity.Frog
import org.bukkit.entity.Mannequin
import org.bukkit.entity.Pig
import org.bukkit.entity.Wolf
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.Entity
import org.bukkit.entity.Fish
import org.bukkit.entity.Ghast
import org.bukkit.entity.Guardian
import org.bukkit.entity.Interaction
import org.bukkit.entity.Llama
import org.bukkit.entity.MagmaCube
import org.bukkit.entity.Mob
import org.bukkit.entity.Phantom
import org.bukkit.entity.Player
import org.bukkit.entity.Slime
import org.bukkit.entity.Squid
import org.bukkit.entity.Dolphin
import org.bukkit.entity.Axolotl
import org.bukkit.entity.Wither
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Transformation
import org.joml.AxisAngle4f
import org.joml.Vector3f
import java.util.UUID
import java.util.function.Consumer

/**
 * The wand's statue spell: the mob you point at becomes a statue of the block chosen with /wa statue <block> (stone,
 * gold, ice, glass, any block). Cast statue on a statue and the mob wakes up again, as it was.
 *
 * A statue is a blocky figure of BlockDisplays in the mob's shape (two legs, body, arms and head for upright mobs;
 * four legs, body, neck and head for animals; a body for fish, birds of the air and the like; one block for slimes and
 * ghasts), at the mob's size and facing its way. The mob itself is kept inside the statue (serialized in its
 * Interaction, the part you hit) and comes back with its name, health, equipment and pet owner.
 *
 * Mining: hit a statue (any hand, a pickaxe, axe or shovel goes twice as fast, creative at once) and it breaks into
 * blocks of its material: what a normal-sized one gives (its volume, at least 1) times the wand size cubed, so a 3x
 * cow gives 27 times as much and a 1/4 one mostly nothing (a 1 in 64 chance). The mob inside
 * is gone then. Making a statue costs nothing (Simon's choice 2026-12-07), so this also makes gold from chickens.
 *
 * Not for players, helpers, the Lion, angels, builders, the Ender Dragon, the Wither, a possessed body or someone
 * else's pet.
 */
class Statue(private val plugin: JavaPlugin, private val woke: Consumer<Entity>) : Listener {

    companion object {
        const val DEFAULT = "stone"
        val SUGGESTED = listOf("stone", "gold_block", "iron_block", "diamond_block", "emerald_block", "netherite_block",
            "copper_block", "oxidized_copper", "quartz_block", "obsidian", "ice", "blue_ice", "glass", "tinted_glass",
            "amethyst_block", "sandstone", "mossy_cobblestone", "deepslate", "prismarine", "snow_block", "white_wool",
            "pink_wool", "honey_block", "slime_block", "glowstone", "sea_lantern", "redstone_block", "lapis_block",
            "gilded_blackstone", "crying_obsidian", "calcite", "tuff", "polished_andesite", "terracotta", "moss_block")

        /** Every block a statue can be made of. */
        val BLOCKS: List<String> by lazy { Material.entries.filter { !it.isLegacy && material(it.name) != null }.map { it.name.lowercase() }.sorted() }

        fun material(name: String?): Material? {
            val m = Material.matchMaterial(name ?: return null) ?: return null
            return if (m.isBlock && !m.isAir && (m.isSolid || m.name.contains("GLASS"))) m else null
        }
    }

    private val idKey = NamespacedKey(plugin, "statue")             // on every part: the statue's id
    private val mobKey = NamespacedKey(plugin, "statue_mob")        // on the Interaction: the mob, serialized
    private val matKey = NamespacedKey(plugin, "statue_material")   // on the Interaction: what it is made of
    private val sizeKey = NamespacedKey(plugin, "statue_blocks")    // on the Interaction: how many blocks mining gives
    private val hits = mutableMapOf<UUID, Pair<Int, Long>>()        // statue -> (hits so far, last hit)

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    /** The statue p points at (its Interaction), or null. */
    private fun aimed(p: Player): Interaction? {
        val r = p.world.rayTraceEntities(p.eyeLocation, p.eyeLocation.direction, 32.0, 0.3) {
            it is Interaction && it.persistentDataContainer.has(mobKey)
        } ?: return null
        val wall = p.rayTraceBlocks(32.0, FluidCollisionMode.NEVER)
        if (wall != null && wall.hitPosition.distanceSquared(p.eyeLocation.toVector()) < r.hitPosition.distanceSquared(p.eyeLocation.toVector())) return null
        return r.hitEntity as? Interaction
    }

    /** Statue spell: wakes the statue p points at, or turns the mob t into a statue of [material]. */
    fun cast(p: Player, t: Entity?, material: String, isBody: (Entity) -> Boolean): Boolean {
        aimed(p)?.let { return wake(p, it) }
        val m = t as? Mob ?: run { bar(p, "Point at a mob (or at a statue to wake it)", false); return false }
        val pdc = m.persistentDataContainer
        if (m is EnderDragon || m is Wither || isBody(m) || pdc.has(NamespacedKey(plugin, "helper_owner")) || pdc.has(NamespacedKey(plugin, "the_lion"))
            || pdc.get(NamespacedKey(plugin, "haven_role"), PersistentDataType.STRING) != null) { bar(p, "That one cannot become a statue", false); return false }
        val owner = pdc.get(NamespacedKey(plugin, "pet_owner"), PersistentDataType.STRING)
        if (owner != null && owner != p.uniqueId.toString()) { bar(p, "That is someone else's pet", false); return false }
        val mat = material(material) ?: Material.STONE
        m.eject(); m.leaveVehicle()
        @Suppress("DEPRECATION") val bytes = Bukkit.getUnsafe().serializeEntity(m)
        val at = m.location.clone().apply { pitch = 0f }
        val w = m.width.toFloat()
        val h = m.height.toFloat()
        val id = UUID.randomUUID().toString()
        val parts = shape(m, w, h)
        // what a mob of normal size gives (at least 1), times the wand size cubed: a 3x mob 27 times, a 1/4 mob mostly none
        val size = m.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH)?.getModifier(NamespacedKey(plugin, "wand_size"))?.let { 1.0 + it.amount } ?: 1.0
        val volume = parts.sumOf { (it[3] * it[4] * it[5]).toDouble() }
        val exact = maxOf(1.0, Math.round(volume / (size * size * size)).toDouble()) * size * size * size
        val blocks = exact.toInt() + if (kotlin.random.Random.nextDouble() < exact - exact.toInt()) 1 else 0
        val carvedLook = look(mat)
        val nearest = carvedLook != null && carvedLook != mat.name.lowercase()
        val skin = pdc.get(NamespacedKey(plugin, "mob_skin"), PersistentDataType.STRING)
        m.remove()
        // its own look (or its skin's) carved in stone where the resource pack and datapack have it; else blocks
        val carved = carvedLook != null && carve(m, skin, bytes, at, carvedLook, id)
        if (!carved) for (part in parts) {
            at.world.spawn(at, BlockDisplay::class.java) { d ->
                d.block = data(mat, part)
                d.transformation = Transformation(Vector3f(part[0] - part[3] / 2, part[1], part[2] - part[5] / 2), AxisAngle4f(),
                    Vector3f(part[3], part[4], part[5]), AxisAngle4f())
                d.setRotation(at.yaw, 0f)
                d.persistentDataContainer.set(idKey, PersistentDataType.STRING, id)
            }
        }
        at.world.spawn(at, Interaction::class.java) { i ->
            i.interactionWidth = maxOf(w, if (quadruped(m)) w * 1.6f else w)
            i.interactionHeight = h
            i.persistentDataContainer.set(idKey, PersistentDataType.STRING, id)
            i.persistentDataContainer.set(mobKey, PersistentDataType.BYTE_ARRAY, bytes)
            i.persistentDataContainer.set(matKey, PersistentDataType.STRING, mat.name)
            i.persistentDataContainer.set(sizeKey, PersistentDataType.INTEGER, blocks)
        }
        at.world.spawnParticle(Particle.BLOCK, at.clone().add(0.0, h / 2.0, 0.0), 60, w / 2.0, h / 2.0, w / 2.0, 0.0, mat.createBlockData())
        at.world.playSound(at, Sound.BLOCK_STONE_PLACE, 1f, 0.7f)
        at.world.playSound(at, Sound.ENTITY_EVOKER_CAST_SPELL, 0.6f, 0.8f)
        bar(p, "A ${mat.name.lowercase().replace('_', ' ')} statue" +
            (if (carved && nearest) ", its look carved in ${carvedLook!!.replace('_', ' ')} (the nearest of the carved stones)" else "") +
            ". Cast statue on it again to wake it.", true)
        return true
    }

    /** Removes the figure of statue i (and i itself), with crumbs. */
    private fun crumble(i: Interaction) {
        val id = i.persistentDataContainer.get(idKey, PersistentDataType.STRING)
        val at = i.location
        val mat = Material.matchMaterial(i.persistentDataContainer.get(matKey, PersistentDataType.STRING) ?: "STONE") ?: Material.STONE
        for (e in at.world.getNearbyEntities(at, 8.0, 8.0, 8.0))
            if (e !is Interaction && e.persistentDataContainer.get(idKey, PersistentDataType.STRING) == id) {
                at.world.spawnParticle(Particle.BLOCK, e.location.add(0.0, 0.5, 0.0), 20, 0.4, 0.4, 0.4, 0.0, (e as? BlockDisplay)?.block ?: mat.createBlockData())
                e.remove()
            }
        i.remove()
        hits.remove(i.uniqueId)
    }

    /** Hitting a statue mines it: after enough hits it breaks into blocks, and the mob inside is gone. */
    @EventHandler(ignoreCancelled = true)
    fun onHit(e: PrePlayerAttackEntityEvent) {
        val i = (e.attacked as? Interaction ?: interactionOf(e.attacked)) ?: return
        val pdc = i.persistentDataContainer
        if (!pdc.has(mobKey)) return
        e.isCancelled = true
        val p = e.player
        val mat = Material.matchMaterial(pdc.get(matKey, PersistentDataType.STRING) ?: "STONE") ?: Material.STONE
        val tool = p.inventory.itemInMainHand.type.name
        val fast = tool.endsWith("_PICKAXE") || tool.endsWith("_AXE") || tool.endsWith("_SHOVEL")
        val need = if (p.gameMode == GameMode.CREATIVE) 1 else maxOf(1, Math.ceil(mat.hardness.coerceIn(0.5f, 6f) * (if (fast) 1.0 else 2.0)).toInt())
        val now = System.currentTimeMillis()
        val before = hits[i.uniqueId]?.takeIf { now - it.second < 5000 }?.first ?: 0
        val n = before + 1
        val at = i.location.add(0.0, i.interactionHeight / 2.0, 0.0)
        i.world.spawnParticle(Particle.BLOCK, at, 12, 0.3, 0.3, 0.3, 0.0, mat.createBlockData())
        i.world.playSound(at, mat.createBlockData().soundGroup.hitSound, 1f, 0.8f)
        if (n < need) {
            hits[i.uniqueId] = n to now
            p.sendActionBar(Component.text("Mining the statue " + "■".repeat(n) + "□".repeat(need - n), NamedTextColor.GRAY))
            return
        }
        var left = pdc.get(sizeKey, PersistentDataType.INTEGER) ?: 1                        // 0 for a tiny one: only crumbs
        i.world.playSound(at, mat.createBlockData().soundGroup.breakSound, 1f, 0.9f)
        crumble(i)
        if (p.gameMode != GameMode.CREATIVE) while (left > 0) {
            val take = minOf(left, mat.maxStackSize)
            i.world.dropItemNaturally(at, ItemStack(mat, take))
            left -= take
        }
        val total = pdc.get(sizeKey, PersistentDataType.INTEGER) ?: 1
        p.sendActionBar(Component.text(if (total == 0) "The little statue crumbled to dust" else "The statue broke into $total ${mat.name.lowercase().replace('_', ' ')}", NamedTextColor.GOLD))
    }

    private fun wake(p: Player, i: Interaction): Boolean {
        val bytes = i.persistentDataContainer.get(mobKey, PersistentDataType.BYTE_ARRAY) ?: return false
        val at = i.location
        crumble(i)
        @Suppress("DEPRECATION") val mob = Bukkit.getUnsafe().deserializeEntity(bytes, at.world)
        mob.spawnAt(at)
        woke.accept(mob)
        at.world.playSound(at, Sound.BLOCK_STONE_BREAK, 1f, 0.8f)
        at.world.playSound(at, Sound.ENTITY_ZOMBIE_VILLAGER_CURE, 0.4f, 1.6f)
        bar(p, "It woke up!", true)
        return true
    }

    // --- The carved figure: the mob's own look, or its skin, in stone (statue_pack.py) -----------------------

    /** The blocks the looks are carved in (textures/entity/statue/<block>/ and the variants statue_<block>_*): the
     *  opaque suggestions, the same list as LOOKS in statue_pack.py. */
    private val looks: List<Pair<String, Material>> by lazy {
        SUGGESTED.mapNotNull { Material.matchMaterial(it) }.filter { it.isOccluding }.map { it.name.lowercase() to it }
    }

    /** The carved look nearest in colour to mat, or null for see-through blocks (glass, ice: those stay blocks). */
    private fun look(mat: Material): String? {
        if (!mat.isOccluding) return null
        looks.firstOrNull { it.second == mat }?.let { return it.first }
        val c = mat.createBlockData().mapColor
        return looks.minByOrNull { (_, m) ->
            val d = m.createBlockData().mapColor
            (c.red - d.red) * (c.red - d.red) + (c.green - d.green) * (c.green - d.green) + (c.blue - d.blue) * (c.blue - d.blue)
        }!!.first
    }

    /** A statue variant (supermann:statue_<look>_<variant>) of the variant cur, if the datapack has it. */
    private fun <T : org.bukkit.Keyed> variant(reg: io.papermc.paper.registry.RegistryKey<T>, cur: T, look: String): T? =
        io.papermc.paper.registry.RegistryAccess.registryAccess().getRegistry(reg).get(NamespacedKey("supermann", "statue_${look}_${cur.key.key}"))

    /** Makes the carved figure of m (already gone) at at; false if there is none for it. */
    private fun carve(m: Mob, skin: String?, bytes: ByteArray, at: Location, look: String, id: String): Boolean {
        val zombie = m.type.name in setOf("ZOMBIE", "HUSK", "DROWNED")
        val profile = when {
            skin != null -> Haven.skins.statueProfile(Skins.slug(skin), look)
            zombie -> io.papermc.paper.datacomponent.item.ResolvableProfile.resolvableProfile()
                .skinPatch { b -> b.body(net.kyori.adventure.key.Key.key("supermann", "entity/statue/$look/zombie/${m.type.name.lowercase()}")) }.build()
            else -> null
        }
        if (profile != null) {                                    // a person: a Mannequin with the carved skin
            at.world.spawn(at, Mannequin::class.java) { f ->
                f.setProfile(profile)
                f.setDescription(Component.empty())
                f.bodyYaw = at.yaw
                f.getAttribute(org.bukkit.attribute.Attribute.SCALE)?.baseValue = (m.height / 1.8).coerceIn(0.25, 4.0)
                still(f, id)
            }
            return true
        }
        // an animal: a copy of it that never moves, in the statue variant of its own variant
        @Suppress("DEPRECATION") val copy = Bukkit.getUnsafe().deserializeEntity(bytes, at.world) as? Mob ?: return false
        val ok = when (copy) {
            is Cow -> variant(io.papermc.paper.registry.RegistryKey.COW_VARIANT, copy.variant, look)?.let { copy.variant = it } != null
            is Pig -> variant(io.papermc.paper.registry.RegistryKey.PIG_VARIANT, copy.variant, look)?.let { copy.variant = it } != null
            is Chicken -> variant(io.papermc.paper.registry.RegistryKey.CHICKEN_VARIANT, copy.variant, look)?.let { copy.variant = it } != null
            is Cat -> variant(io.papermc.paper.registry.RegistryKey.CAT_VARIANT, copy.catType, look)?.let { copy.catType = it } != null
            is Wolf -> variant(io.papermc.paper.registry.RegistryKey.WOLF_VARIANT, copy.variant, look)?.let { copy.variant = it } != null
            is Frog -> variant(io.papermc.paper.registry.RegistryKey.FROG_VARIANT, copy.variant, look)?.let { copy.variant = it } != null
            else -> false
        }
        if (!ok) return false
        val pdc = copy.persistentDataContainer
        for (k in pdc.keys.toList()) if (k.namespace == idKey.namespace) pdc.remove(k)   // not a pet, no skin: only a statue
        copy.setAI(false)
        copy.isInvisible = false
        copy.removeWhenFarAway = false
        (copy as? org.bukkit.entity.Breedable)?.ageLock = true
        still(copy, id)
        copy.spawnAt(at)
        return true
    }

    private fun still(e: org.bukkit.entity.LivingEntity, id: String) {
        e.isSilent = true
        e.isInvulnerable = true
        e.setGravity(false)
        e.isCollidable = false
        e.isPersistent = true
        e.persistentDataContainer.set(idKey, PersistentDataType.STRING, id)
        if (e is Mannequin) e.isImmovable = true
    }

    /** A part of a statue (its figure or blocks): the wand looks through it. */
    fun isPart(e: Entity) = e !is Interaction && e.persistentDataContainer.has(idKey)

    private fun interactionOf(e: Entity): Interaction? {
        val id = e.persistentDataContainer.get(idKey, PersistentDataType.STRING) ?: return null
        return e.world.getNearbyEntities(e.location, 6.0, 6.0, 6.0).firstOrNull {
            it is Interaction && it.persistentDataContainer.get(idKey, PersistentDataType.STRING) == id } as? Interaction
    }

    /** Nothing hurts a statue's figure, and it cannot be milked, sheared, led, ridden or named. */
    @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    fun onHurt(e: org.bukkit.event.entity.EntityDamageEvent) { if (isPart(e.entity)) e.isCancelled = true }

    @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    fun onTouch(e: org.bukkit.event.player.PlayerInteractEntityEvent) { if (isPart(e.rightClicked)) e.isCancelled = true }

    // --- The figure ---------------------------------------------------------------------------------------

    private fun quadruped(m: Mob) = m is Llama || m is AbstractHorse || m is Camel || (!blob(m) && !swims(m) && m.height <= m.width * 1.6f)

    private fun blob(m: Mob) = m is Slime || m is MagmaCube || m is Ghast || m is Guardian || m.type.name == "HAPPY_GHAST"

    private fun swims(m: Mob) = m is Fish || m is Squid || m is Dolphin || m is Axolotl || m is Phantom || m is Bat || m is Bee

    /** The parts as [centre x, bottom y, centre z, size x, size y, size z], local to the mob facing +z. */
    fun shape(m: Mob, w: Float, h: Float): List<FloatArray> {
        fun part(x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float) = floatArrayOf(x, y, z, sx, sy, sz)
        return when {
            blob(m) -> listOf(part(0f, 0f, 0f, w, h, w))
            swims(m) -> {
                val len = w * 1.8f
                val hs = minOf(h * 0.9f, w * 0.7f)
                listOf(part(0f, h * 0.15f, -w * 0.15f, w * 0.8f, h * 0.7f, len * 0.75f),          // body
                    part(0f, h * 0.2f, len * 0.35f, hs, hs * 0.85f, hs),                         // head
                    part(0f, h * 0.3f, -len * 0.6f, w * 0.15f, h * 0.5f, w * 0.4f))              // tail
            }
            quadruped(m) -> {
                val len = w * 1.5f
                val legH = h * 0.4f
                val leg = w * 0.26f
                val bodyTop = legH + h * 0.4f
                val hs = minOf(w * 0.6f, h * 0.38f)
                val headY = maxOf(bodyTop - hs * 0.4f, h - hs)
                val out = mutableListOf(
                    part(0f, legH, 0f, w, bodyTop - legH, len),                                   // body
                    part(-w * 0.3f, 0f, len * 0.35f, leg, legH, leg), part(w * 0.3f, 0f, len * 0.35f, leg, legH, leg),
                    part(-w * 0.3f, 0f, -len * 0.35f, leg, legH, leg), part(w * 0.3f, 0f, -len * 0.35f, leg, legH, leg),
                    part(0f, headY, len / 2 + hs * 0.3f, hs, hs, hs))                             // head
                if (headY - bodyTop > 0.1f) out.add(part(0f, bodyTop - 0.05f, len / 2 - w * 0.05f, w * 0.32f, headY - bodyTop + 0.15f, w * 0.32f))   // neck
                out
            }
            else -> {                                                                             // upright
                val legH = h * 0.375f
                val bodyH = h * 0.375f
                val hs = minOf(w * 0.9f, h * 0.25f)
                listOf(
                    part(-w * 0.22f, 0f, 0f, w * 0.42f, legH, w * 0.45f), part(w * 0.22f, 0f, 0f, w * 0.42f, legH, w * 0.45f),
                    part(0f, legH, 0f, w * 0.88f, bodyH, w * 0.5f),
                    part(-w * 0.62f, legH + bodyH * 0.05f, 0f, w * 0.36f, bodyH * 0.95f, w * 0.4f),
                    part(w * 0.62f, legH + bodyH * 0.05f, 0f, w * 0.36f, bodyH * 0.95f, w * 0.4f),
                    part(0f, minOf(legH + bodyH, h - hs), 0f, hs, hs, hs))
            }
        }
    }

    @Suppress("UNUSED_PARAMETER") private fun data(m: Material, part: FloatArray): BlockData = m.createBlockData()
}
