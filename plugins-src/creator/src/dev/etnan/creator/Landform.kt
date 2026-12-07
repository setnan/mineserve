package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.BlockData
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Wither
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import java.util.function.Consumer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The wand's land spell: the mob you point at becomes land, as big as its body (a giant one a lot of land):
 *
 *   earth  a round grassy hill, with grass and flowers on top
 *   stone  a rocky mountain (stone, andesite, gravel), with snow on top when it is high
 *   water  a lake as deep as the hill would be high, with sand on the bed and the shore (lava in the nether)
 *
 * Size: radius 3 + 4 x the mob's width, height (or depth) 3 x its height for a hill, 6 x for a mountain, 2 x for a
 * lake; the width and height are the mob's as it is, so the wand's big makes it grow (a cow: a hill 7 wide and 4 high;
 * a 3x cow: 14 and 13; a ghast: 19 and 12). At most 32 wide and 48 high. It only builds into air and plants and only
 * digs natural ground (never what is built). /wand undo takes the land away and brings the mob back.
 */
class Landform(private val plugin: JavaPlugin, private val woke: Consumer<Entity>) {

    companion object {
        val KINDS = listOf("earth", "stone", "water")
        const val DEFAULT = "earth"
        private val NATURAL = setOf("GRASS_BLOCK", "DIRT", "COARSE_DIRT", "PODZOL", "MYCELIUM", "ROOTED_DIRT", "MUD", "CLAY", "SAND", "RED_SAND",
            "GRAVEL", "STONE", "DEEPSLATE", "ANDESITE", "DIORITE", "GRANITE", "TUFF", "CALCITE", "SANDSTONE", "RED_SANDSTONE", "TERRACOTTA",
            "SNOW_BLOCK", "ICE", "PACKED_ICE", "NETHERRACK", "SOUL_SAND", "SOUL_SOIL", "BASALT", "BLACKSTONE", "END_STONE", "MOSS_BLOCK",
            "COAL_ORE", "IRON_ORE", "COPPER_ORE", "DIRT_PATH", "FARMLAND", "POWDER_SNOW", "SNOW", "CRIMSON_NYLIUM", "WARPED_NYLIUM")
            .mapNotNull { Material.matchMaterial(it) }.toSet()
    }

    private fun bar(p: Player, text: String, ok: Boolean) = p.sendActionBar(Component.text(text, if (ok) NamedTextColor.GOLD else NamedTextColor.RED))

    private fun allowed(w: World) = !Pure.isPure(w) && !LavaRise.isLava(w) && !WinterGame.isWinter(w)

    private fun free(b: Block) = b.type.isAir || (b.isReplaceable && !b.isLiquid) || b.type == Material.WATER && b.blockData.let { it is org.bukkit.block.data.Levelled && it.level != 0 }

    private class Changes {
        val list = mutableListOf<Array<Any>>()
        fun set(b: Block, d: BlockData) { list.add(arrayOf(b, b.blockData.clone(), d.clone())); b.setBlockData(d, false) }
        fun set(b: Block, m: Material) = set(b, m.createBlockData())
    }

    /** The land spell. Returns the undo list (blocks, then a Runnable that brings the mob back) or null. */
    fun cast(p: Player, t: LivingEntity?, kind: String, isBody: (Entity) -> Boolean): List<Array<Any>>? {
        if (!allowed(p.world)) { bar(p, "The land does not listen here", false); return null }
        val m = t as? Mob ?: run { bar(p, "Point at a mob", false); return null }
        val pdc = m.persistentDataContainer
        if (m is EnderDragon || m is Wither || isBody(m) || pdc.has(NamespacedKey(plugin, "helper_owner")) || pdc.has(NamespacedKey(plugin, "the_lion"))
            || pdc.get(NamespacedKey(plugin, "haven_role"), PersistentDataType.STRING) != null) { bar(p, "That one will not become land", false); return null }
        val owner = pdc.get(NamespacedKey(plugin, "pet_owner"), PersistentDataType.STRING)
        if (owner != null && owner != p.uniqueId.toString()) { bar(p, "That is someone else's pet", false); return null }

        val w = m.world
        val radius = (3 + 4 * m.width).roundToInt().coerceIn(3, 32)
        val height = ((when (kind) { "stone" -> 6.0; "water" -> 2.0; else -> 3.0 }) * m.height).roundToInt().coerceIn(2, 48)
        val cx = m.location.blockX; val cz = m.location.blockZ; val cy = m.location.blockY
        @Suppress("DEPRECATION") val bytes = Bukkit.getUnsafe().serializeEntity(m)
        val back = m.location
        w.spawnParticle(Particle.BLOCK, m.location.add(0.0, m.height / 2, 0.0), 80, m.width, m.height / 2, m.width, 0.0,
            (if (kind == "water") Material.BLUE_WOOL else if (kind == "stone") Material.STONE else Material.DIRT).createBlockData())
        m.remove()

        val ch = Changes()
        val nether = w.environment == World.Environment.NETHER
        val rnd = Random(cx * 31L + cz)
        for (dx in -radius - 1..radius + 1) for (dz in -radius - 1..radius + 1) {
            val d = sqrt((dx * dx + dz * dz).toDouble())
            if (d > radius + 1) continue
            val ground = surface(w, cx + dx, cy, cz + dz) ?: continue
            if (d > radius) {                                            // the rim: a shore for a lake
                if (kind == "water" && ground.type in NATURAL) ch.set(ground, if (nether) Material.BASALT else Material.SAND)
                continue
            }
            val f = 0.5 + 0.5 * cos(PI * d / radius)                     // 1 in the middle, 0 at the edge
            when (kind) {
                "earth" -> {
                    val top = (height * f + rnd.nextDouble(-0.4, 0.4)).roundToInt()
                    if (top <= 0) continue
                    if (ground.type == Material.GRASS_BLOCK) ch.set(ground, Material.DIRT)
                    for (y in 1..top) {
                        val b = ground.getRelative(0, y, 0)
                        if (!free(b)) break
                        ch.set(b, if (y == top) (if (nether) Material.CRIMSON_NYLIUM else Material.GRASS_BLOCK) else if (nether) Material.NETHERRACK else Material.DIRT)
                    }
                    val above = ground.getRelative(0, top + 1, 0)
                    if (!nether && free(above) && rnd.nextInt(6) == 0)
                        ch.set(above, listOf(Material.SHORT_GRASS, Material.SHORT_GRASS, Material.DANDELION, Material.POPPY, Material.CORNFLOWER).random(rnd))
                }
                "stone" -> {
                    val g = (1 - d / radius).coerceAtLeast(0.0).pow(1.2)
                    val top = (height * g + rnd.nextDouble(-1.2, 1.2)).roundToInt()
                    if (top <= 0) continue
                    for (y in 1..top) {
                        val b = ground.getRelative(0, y, 0)
                        if (!free(b)) break
                        val mat = when {
                            y == top && !nether && top > height * 0.65 -> Material.SNOW_BLOCK
                            y == top && !nether && top < height * 0.2 -> Material.GRASS_BLOCK
                            else -> when (rnd.nextInt(10)) { 0 -> Material.ANDESITE; 1 -> Material.GRAVEL; 2 -> Material.COBBLESTONE; 3 -> Material.TUFF; else -> if (nether) Material.BLACKSTONE else Material.STONE }
                        }
                        ch.set(b, if (mat == Material.GRAVEL && y == 1) Material.STONE.createBlockData() else mat.createBlockData())
                    }
                }
                else -> {                                                // water: dig down as deep as a hill would rise
                    val depth = (height * f + rnd.nextDouble(-0.4, 0.4)).roundToInt().coerceAtLeast(1)
                    val above = ground.getRelative(0, 1, 0)
                    if (above.isReplaceable && !above.isLiquid && !above.type.isAir) ch.set(above, Material.AIR)
                    var dug = 0
                    for (y in 0 until depth) {
                        val b = ground.getRelative(0, -y, 0)
                        if (b.type !in NATURAL && !b.isLiquid) break
                        ch.set(b, if (nether) Material.LAVA else Material.WATER)
                        dug++
                    }
                    val bed = ground.getRelative(0, -dug, 0)
                    if (bed.type in NATURAL) ch.set(bed, if (nether) Material.BASALT else if (rnd.nextInt(4) == 0) Material.CLAY else if (rnd.nextBoolean()) Material.SAND else Material.GRAVEL)
                }
            }
        }
        w.playSound(back, if (kind == "water") Sound.ENTITY_GENERIC_SPLASH else Sound.BLOCK_ROOTED_DIRT_PLACE, 1.2f, 0.6f)
        w.playSound(back, Sound.ENTITY_EVOKER_CAST_SPELL, 0.7f, 0.6f)
        val name = when (kind) { "stone" -> "a mountain"; "water" -> if (nether) "a lava lake" else "a lake"; else -> "a hill" }
        bar(p, "It became $name ($radius wide, $height ${if (kind == "water") "deep" else "high"}). /wand undo turns it back.", true)
        val out = ch.list.toMutableList<Array<Any>>()
        out.add(arrayOf(Runnable {
            @Suppress("DEPRECATION") val mob = Bukkit.getUnsafe().deserializeEntity(bytes, back.world)
            mob.spawnAt(back.clone().add(0.0, 0.5, 0.0))
            woke.accept(mob)
        }))
        return out
    }

    /** The top natural or solid block of the column near y (through air, plants, leaves and trunks). */
    private fun surface(w: World, x: Int, y: Int, z: Int): Block? {
        for (yy in minOf(w.maxHeight - 1, y + 8) downTo maxOf(w.minHeight, y - 12)) {
            val b = w.getBlockAt(x, yy, z)
            if (b.type.isAir || (b.isReplaceable && !b.isLiquid) || Tag.LEAVES.isTagged(b.type) || Tag.LOGS.isTagged(b.type)) continue
            if (b.isLiquid) return null
            return b
        }
        return null
    }
}
