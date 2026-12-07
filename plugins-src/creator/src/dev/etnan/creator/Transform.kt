package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.TreeType
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.entity.Blaze
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.Enderman
import org.bukkit.entity.Endermite
import org.bukkit.entity.Entity
import org.bukkit.entity.Ghast
import org.bukkit.entity.Hoglin
import org.bukkit.entity.Interaction
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.MagmaCube
import org.bukkit.entity.Mob
import org.bukkit.entity.PiglinAbstract
import org.bukkit.entity.Player
import org.bukkit.entity.Shulker
import org.bukkit.entity.Strider
import org.bukkit.entity.Wither
import org.bukkit.entity.WitherSkeleton
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import java.util.Random
import java.util.function.Consumer

/**
 * Two more of the wand's changes of form:
 *
 * item  (/wa item <item>): the mob you point at becomes a heap of that item, as many as its body is big: twice its
 *       volume (width x width x height) at normal size, at least 1, times its wand size cubed. A chicken or zombie
 *       gives 1, a cow 2, a horse 6, an iron golem 11, a ghast 128, a 3x cow 54, a 1/4 one mostly nothing.
 *       It is gone then. Items only ops may have (command blocks, barriers …) only for ops.
 *
 * tree  (/wa tree <kind>, or auto): the mob becomes a real tree where it stands, and sleeps in it. Cast tree at the
 *       tree (its trunk or leaves) and the mob steps out again and the tree is gone (what was chopped stays chopped).
 *       auto picks a tree that fits: crimson fungus for nether mobs, chorus for end mobs, pale oak for the undead,
 *       otherwise the tree of the biome. A big mob (1.4x and more) gives the same tree scaled up as much (a 3x mob: three
 *       times as high and wide, every block a 3x3x3 cube, leaves that do not wither); a small one gives a bush. The ground under it becomes
 *       what the tree needs (dirt, nylium, end stone, mycelium) and is put back when it wakes.
 *
 * Neither is for players, helpers, the Lion, angels, builders, the Ender Dragon, the Wither, a possessed body or
 * someone else's pet.
 */
class Transform(private val plugin: JavaPlugin, private val woke: Consumer<Entity>) {

    companion object {
        const val DEFAULT_ITEM = "diamond"
        val TREES = listOf("auto", "oak", "big_oak", "birch", "spruce", "big_spruce", "jungle", "big_jungle", "acacia", "dark_oak",
            "cherry", "pale_oak", "mangrove", "azalea", "swamp", "crimson", "warped", "red_mushroom", "brown_mushroom", "chorus")
        private val OP_ONLY = setOf("COMMAND_BLOCK", "CHAIN_COMMAND_BLOCK", "REPEATING_COMMAND_BLOCK", "COMMAND_BLOCK_MINECART",
            "BARRIER", "STRUCTURE_BLOCK", "STRUCTURE_VOID", "JIGSAW", "DEBUG_STICK", "LIGHT", "TEST_BLOCK", "TEST_INSTANCE_BLOCK")
        val ITEMS: List<String> by lazy { Material.entries.filter { it.isItem && !it.isAir && !it.isLegacy }.map { it.name.lowercase() }.sorted() }

        fun item(name: String?): Material? {
            val m = Material.matchMaterial(name ?: return null) ?: return null
            return if (m.isItem && !m.isAir && !m.isLegacy) m else null
        }
    }

    private val treeMob = NamespacedKey(plugin, "tree_mob")
    private val treeBlocks = NamespacedKey(plugin, "tree_blocks")       // x,y,z of every block the tree put down
    private val treeGround = NamespacedKey(plugin, "tree_ground")       // the ground block as it was

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    private fun takeable(p: Player, t: LivingEntity?, isBody: (Entity) -> Boolean, what: String): Mob? {
        val m = t as? Mob ?: run { bar(p, "Point at a mob", false); return null }
        val pdc = m.persistentDataContainer
        if (m is EnderDragon || m is Wither || isBody(m) || pdc.has(NamespacedKey(plugin, "helper_owner")) || pdc.has(NamespacedKey(plugin, "the_lion"))
            || pdc.get(NamespacedKey(plugin, "haven_role"), PersistentDataType.STRING) != null) { bar(p, "That one cannot become $what", false); return null }
        val owner = pdc.get(NamespacedKey(plugin, "pet_owner"), PersistentDataType.STRING)
        if (owner != null && owner != p.uniqueId.toString()) { bar(p, "That is someone else's pet", false); return null }
        return m
    }

    private fun size(m: Mob) = m.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH)?.getModifier(NamespacedKey(plugin, "wand_size"))?.let { 1.0 + it.amount } ?: 1.0

    // --- item ---------------------------------------------------------------------------------------------

    fun toItem(p: Player, t: LivingEntity?, itemName: String, isBody: (Entity) -> Boolean): Boolean {
        val mat = item(itemName) ?: run { bar(p, "Choose an item: /wa item <item>", false); return false }
        if (mat.name in OP_ONLY && !p.isOp) { bar(p, "Only ops can make that", false); return false }
        val m = takeable(p, t, isBody, "an item") ?: return false
        val s = size(m)
        // the body decides: twice its volume at normal size (at least 1), times the wand size cubed
        val natural = m.width * m.width * m.height / (s * s * s)
        val base = maxOf(1.0, Math.round(natural * 2).toDouble())
        val exact = base * s * s * s
        var n = exact.toInt() + if (Math.random() < exact - exact.toInt()) 1 else 0
        val at = m.location.add(0.0, m.height / 2, 0.0)
        m.world.spawnParticle(Particle.ITEM, at, 40, m.width / 2, m.height / 2, m.width / 2, 0.1, ItemStack(mat))
        m.world.playSound(at, Sound.ENTITY_ITEM_PICKUP, 1f, 0.6f)
        m.remove()
        val total = n
        while (n > 0) {
            val take = minOf(n, mat.maxStackSize)
            at.world.dropItemNaturally(at, ItemStack(mat, take))
            n -= take
        }
        bar(p, if (total == 0) "It turned to dust" else "It became $total ${mat.name.lowercase().replace('_', ' ')}", true)
        return true
    }

    // --- tree ---------------------------------------------------------------------------------------------

    private fun tt(n: String): TreeType? = TreeType.entries.firstOrNull { it.name == n }

    private fun autoTree(m: Mob, s: Double): String {
        if (m is PiglinAbstract || m is Hoglin || m is Blaze || m is Ghast || m is Strider || m is MagmaCube || m is WitherSkeleton) return "crimson"
        if (m is Enderman || m is Endermite || m is Shulker) return "chorus"
        val undead = try { Tag.ENTITY_TYPES_UNDEAD.isTagged(m.type) } catch (_: Throwable) { false }
        if (undead) return "pale_oak"
        val b = m.location.block.biome.key.key
        val kind = when {
            "cherry" in b -> "cherry"; "jungle" in b -> "jungle"; "savanna" in b || "desert" in b || "badlands" in b -> "acacia"
            "taiga" in b || "snow" in b || "grove" in b || "frozen" in b -> "spruce"; "birch" in b -> "birch"; "dark" in b -> "dark_oak"
            "mangrove" in b -> "mangrove"; "swamp" in b -> "swamp"; "mushroom" in b -> "red_mushroom"; "pale" in b -> "pale_oak"
            "crimson" in b -> "crimson"; "warped" in b -> "warped"; b.startsWith("end") -> "chorus"
            else -> "oak"
        }
        if (s < 0.6) return "azalea"                       // a big mob gives the same tree, scaled up (see tree)
        return kind
    }

    private fun treeType(kind: String): TreeType? = when (kind) {
        "oak" -> tt("TREE"); "big_oak" -> tt("BIG_TREE"); "birch" -> tt("BIRCH"); "spruce" -> tt("REDWOOD"); "big_spruce" -> tt("MEGA_REDWOOD")
        "jungle" -> tt("SMALL_JUNGLE"); "big_jungle" -> tt("JUNGLE"); "acacia" -> tt("ACACIA"); "dark_oak" -> tt("DARK_OAK")
        "cherry" -> tt("CHERRY"); "pale_oak" -> tt("PALE_OAK"); "mangrove" -> tt("MANGROVE"); "azalea" -> tt("AZALEA"); "swamp" -> tt("SWAMP")
        "crimson" -> tt("CRIMSON_FUNGUS"); "warped" -> tt("WARPED_FUNGUS"); "red_mushroom" -> tt("RED_MUSHROOM")
        "brown_mushroom" -> tt("BROWN_MUSHROOM"); "chorus" -> tt("CHORUS_PLANT"); else -> null
    }

    private fun groundFor(kind: String): Material = when (kind) {
        "crimson" -> Material.CRIMSON_NYLIUM; "warped" -> Material.WARPED_NYLIUM; "chorus" -> Material.END_STONE
        "red_mushroom", "brown_mushroom" -> Material.MYCELIUM; "mangrove" -> Material.MUD; else -> Material.DIRT
    }

    private fun groundOk(kind: String, g: Block): Boolean = when (kind) {
        "crimson" -> g.type == Material.CRIMSON_NYLIUM; "warped" -> g.type == Material.WARPED_NYLIUM; "chorus" -> g.type == Material.END_STONE
        "red_mushroom", "brown_mushroom" -> g.type == Material.MYCELIUM || g.type == Material.PODZOL
        else -> Tag.DIRT.isTagged(g.type)
    }

    /** The tree spell: wakes the tree you point at, or turns the mob into a tree of [kind]. */
    fun tree(p: Player, t: LivingEntity?, kind: String, isBody: (Entity) -> Boolean): Boolean {
        sleeper(p)?.let { return wake(p, it) }
        val m = takeable(p, t, isBody, "a tree") ?: return false
        val k = if (kind == "auto") autoTree(m, size(m)) else kind
        val type = treeType(k) ?: run { bar(p, "No such tree: $k", false); return false }
        val base = m.location.block
        val ground = base.getRelative(BlockFace.DOWN)
        if (!ground.type.isSolid) { bar(p, "It must stand on the ground", false); return false }
        val oldGround = ground.blockData.asString
        if (!groundOk(k, ground)) ground.type = groundFor(k)
        val placed = mutableListOf<Int>()
        @Suppress("DEPRECATION") val bytes = Bukkit.getUnsafe().serializeEntity(m)
        val loc = m.location
        m.remove()
        val scale = size(m).let { if (it >= 1.4) it else 1.0 }      // a giant mob: a giant tree
        fun free(b: Block) = b.type.isAir || b.isReplaceable || Tag.LEAVES.isTagged(b.type)   // never over what is built
        val shape = mutableListOf<org.bukkit.block.BlockState>()
        val ok = base.world.generateTree(base.location, Random(), type, java.util.function.Predicate<org.bukkit.block.BlockState> { st ->
            if (scale > 1.0) { shape += st; return@Predicate false }   // only the shape: it is built bigger below
            if (!free(st.block)) return@Predicate false
            placed += st.x; placed += st.y; placed += st.z
            true
        })
        if (scale > 1.0) {
            // every block of the tree becomes a cube of scale x scale x scale, around the trunk's centre
            val off = (scale - 1) / 2
            for (st in shape) {
                val rx = st.x - base.x; val ry = st.y - base.y; val rz = st.z - base.z
                val data = st.blockData.clone()
                if (data is org.bukkit.block.data.type.Leaves) data.isPersistent = true   // far from the trunk now: must not wither
                for (x in Math.floor(rx * scale - off).toInt() until Math.floor((rx + 1) * scale - off).toInt())
                    for (y in Math.floor(ry * scale).toInt() until Math.floor((ry + 1) * scale).toInt())
                        for (z in Math.floor(rz * scale - off).toInt() until Math.floor((rz + 1) * scale - off).toInt()) {
                            val wy = base.y + y
                            if (wy < base.world.minHeight || wy >= base.world.maxHeight) continue
                            val b = base.world.getBlockAt(base.x + x, wy, base.z + z)
                            if (!free(b)) continue
                            b.setBlockData(data, false)
                            placed += b.x; placed += b.y; placed += b.z
                        }
            }
        }
        if ((!ok && shape.isEmpty()) || placed.isEmpty()) {
            ground.blockData = Bukkit.createBlockData(oldGround)
            @Suppress("DEPRECATION") Bukkit.getUnsafe().deserializeEntity(bytes, loc.world).spawnAt(loc)
            bar(p, "No room for a tree here", false)
            return false
        }
        loc.world.spawn(base.location.add(0.5, 0.0, 0.5), Interaction::class.java) { i ->
            i.interactionWidth = 1.2f
            i.interactionHeight = 2f
            i.isResponsive = false
            i.persistentDataContainer.set(treeMob, PersistentDataType.BYTE_ARRAY, bytes)
            i.persistentDataContainer.set(treeBlocks, PersistentDataType.INTEGER_ARRAY, placed.toIntArray())
            i.persistentDataContainer.set(treeGround, PersistentDataType.STRING, oldGround)
        }
        loc.world.spawnParticle(Particle.HAPPY_VILLAGER, loc.clone().add(0.0, 2.0, 0.0), 60, 1.5, 2.0, 1.5, 0.0)
        loc.world.playSound(loc, Sound.BLOCK_AZALEA_LEAVES_PLACE, 1f, 0.7f)
        bar(p, "It became ${if (k == "azalea") "a bush" else "a ${k.replace('_', ' ')} tree"}. Cast tree at it to wake it.", true)
        return true
    }

    /** The sleeping mob of the tree p points at: its marker, found from the block p looks at. */
    private fun sleeper(p: Player): Interaction? {
        val hit = p.rayTraceBlocks(48.0, FluidCollisionMode.NEVER)?.hitBlock ?: return null
        for (e in hit.world.getNearbyEntities(hit.location, 12.0, 24.0, 12.0)) {
            val i = e as? Interaction ?: continue
            val a = i.persistentDataContainer.get(treeBlocks, PersistentDataType.INTEGER_ARRAY) ?: continue
            for (j in a.indices step 3) if (a[j] == hit.x && a[j + 1] == hit.y && a[j + 2] == hit.z) return i
        }
        return null
    }

    private fun wake(p: Player, i: Interaction): Boolean {
        val pdc = i.persistentDataContainer
        val w = i.world
        val a = pdc.get(treeBlocks, PersistentDataType.INTEGER_ARRAY) ?: IntArray(0)
        for (j in a.indices step 3) {
            val b = w.getBlockAt(a[j], a[j + 1], a[j + 2])
            val m = b.type
            if (Tag.LOGS.isTagged(m) || Tag.LEAVES.isTagged(m) || Tag.WART_BLOCKS.isTagged(m) || m == Material.SHROOMLIGHT || m.name.endsWith("_MUSHROOM_BLOCK")
                || m == Material.MUSHROOM_STEM || m == Material.CHORUS_PLANT || m == Material.CHORUS_FLOWER || m == Material.VINE
                || m == Material.MANGROVE_ROOTS || m == Material.MUDDY_MANGROVE_ROOTS || m == Material.MOSS_CARPET || m == Material.PALE_HANGING_MOSS
                || m == Material.WEEPING_VINES || m == Material.WEEPING_VINES_PLANT || m == Material.TWISTING_VINES || m == Material.TWISTING_VINES_PLANT
                || m == Material.COCOA || m == Material.BEE_NEST || m == Material.HANGING_ROOTS || m == Material.CREAKING_HEART) {
                w.spawnParticle(Particle.BLOCK, b.location.add(0.5, 0.5, 0.5), 4, 0.3, 0.3, 0.3, 0.0, b.blockData)
                b.setType(Material.AIR, false)
            }
        }
        val base = i.location.block
        pdc.get(treeGround, PersistentDataType.STRING)?.let { base.getRelative(BlockFace.DOWN).blockData = Bukkit.createBlockData(it) }
        val bytes = pdc.get(treeMob, PersistentDataType.BYTE_ARRAY)
        val at = i.location
        i.remove()
        if (bytes != null) {
            @Suppress("DEPRECATION") val mob = Bukkit.getUnsafe().deserializeEntity(bytes, w)
            mob.spawnAt(at)
            woke.accept(mob)
        }
        w.playSound(at, Sound.BLOCK_WOOD_BREAK, 1f, 0.7f)
        w.playSound(at, Sound.ENTITY_ZOMBIE_VILLAGER_CURE, 0.4f, 1.6f)
        bar(p, "It stepped out of the tree!", true)
        return true
    }
}
