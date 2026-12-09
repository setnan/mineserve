package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import java.util.EnumSet
import java.util.Locale
import java.util.UUID
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.inventory.meta.CompassMeta
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin

/**
 * Metal Detector: a craftable compass (diamond, obsidian, 4 iron, redstone). Hold it and /detector <thing>:
 * blocks within 48 blocks (ores, spawners, chests …), structures (stronghold, village …) or biomes. Guides with an
 * arrow and distance on the action bar, beeps faster when closer, particles near the target, and the needle points
 * at it (lodestone target). Right-click searches again, sneak + right-click stops.
 * Looks: custom_model_data "metal_detector" on the vanilla compass (detector_pack.py).
 */
class Detector(private val plugin: JavaPlugin) : Listener {
    companion object {
        private const val RANGE = 48
        private const val MODEL = "metal_detector"
        /** Keys used before the plugin was renamed from Skaper; items carrying them are converted on join. */
        private val OLD_TAG = NamespacedKey("skaper", "detektor")
        private val OLD_TAG2 = NamespacedKey("skaper", "metalldetektor")
        private val ARROWS = arrayOf("↑", "↗", "→", "↘", "↓", "↙", "←", "↖")

        // friendly names -> blocks
        private val BLOCKS = LinkedHashMap<String, List<Material>>()
        // -> structures (minecraft:<key>)
        private val STRUCTS = LinkedHashMap<String, List<String>>()
        // -> biomes
        private val BIOMES = LinkedHashMap<String, List<String>>()
        private val STRUCT_OF = HashMap<String, String>()

        private fun b(k: String, vararg m: Material) { BLOCKS[k] = m.toList() }
        private fun s(k: String, vararg v: String) { STRUCTS[k] = v.toList(); STRUCT_OF[k] = v[0] }
        private fun bi(k: String, vararg v: String) { BIOMES[k] = v.toList() }

        init {
            b("diamond", Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE)
            b("iron", Material.IRON_ORE, Material.DEEPSLATE_IRON_ORE)
            b("gold", Material.GOLD_ORE, Material.DEEPSLATE_GOLD_ORE, Material.NETHER_GOLD_ORE)
            b("coal", Material.COAL_ORE, Material.DEEPSLATE_COAL_ORE)
            b("copper", Material.COPPER_ORE, Material.DEEPSLATE_COPPER_ORE)
            b("redstone", Material.REDSTONE_ORE, Material.DEEPSLATE_REDSTONE_ORE)
            b("lapis", Material.LAPIS_ORE, Material.DEEPSLATE_LAPIS_ORE)
            b("emerald", Material.EMERALD_ORE, Material.DEEPSLATE_EMERALD_ORE)
            b("netherite", Material.ANCIENT_DEBRIS)
            b("quartz", Material.NETHER_QUARTZ_ORE)
            b("spawner", Material.SPAWNER, Material.TRIAL_SPAWNER)
            b("chest", Material.CHEST, Material.TRAPPED_CHEST, Material.BARREL)
            b("amethyst", Material.BUDDING_AMETHYST, Material.AMETHYST_CLUSTER)
            b("obsidian", Material.OBSIDIAN, Material.CRYING_OBSIDIAN)
            b("lava", Material.LAVA)
            s("stronghold", "stronghold"); s("endportal", "stronghold"); s("end_portal", "stronghold"); s("end_portal_frame", "stronghold")
            s("village", "village_plains", "village_desert", "village_savanna", "village_snowy", "village_taiga")
            s("desert_temple", "desert_pyramid"); s("jungle_temple", "jungle_pyramid"); s("witch_hut", "swamp_hut")
            s("mansion", "mansion"); s("monument", "monument"); s("shipwreck", "shipwreck", "shipwreck_beached")
            s("mineshaft", "mineshaft", "mineshaft_mesa"); s("fortress", "fortress"); s("bastion", "bastion_remnant")
            s("end_city", "end_city"); s("outpost", "pillager_outpost"); s("igloo", "igloo"); s("ancient_city", "ancient_city")
            s("trial_chambers", "trial_chambers"); s("treasure", "buried_treasure"); s("ocean_ruin", "ocean_ruin_cold", "ocean_ruin_warm")
            s("ruined_portal", "ruined_portal", "ruined_portal_desert", "ruined_portal_jungle", "ruined_portal_swamp",
                "ruined_portal_mountain", "ruined_portal_ocean", "ruined_portal_nether")
            s("trail_ruins", "trail_ruins")
            bi("mushroom", "mushroom_fields"); bi("jungle", "jungle", "bamboo_jungle", "sparse_jungle"); bi("cherry", "cherry_grove")
            bi("desert", "desert"); bi("snow", "snowy_plains", "snowy_taiga"); bi("ice_spikes", "ice_spikes"); bi("savanna", "savanna")
            bi("swamp", "swamp", "mangrove_swamp"); bi("badlands", "badlands", "eroded_badlands", "wooded_badlands")
            bi("forest", "forest"); bi("birch_forest", "birch_forest"); bi("dark_forest", "dark_forest"); bi("pale_garden", "pale_garden")
            bi("ocean", "ocean", "deep_ocean"); bi("coral_reef", "warm_ocean"); bi("mountains", "jagged_peaks", "frozen_peaks", "stony_peaks")
            bi("lush_caves", "lush_caves"); bi("deep_dark", "deep_dark"); bi("dripstone", "dripstone_caves")
            bi("beach", "beach"); bi("plains", "plains", "sunflower_plains"); bi("flowers", "flower_forest", "meadow")
        }

        private fun norm(q: String): String = q.replace("minecraft:", "").replace(" ", "_")

        private fun horiz(a: Location, b: Location): Double {
            val dx = b.x - a.x
            val dz = b.z - a.z
            return dx * dx + dz * dz
        }
    }

    /** blocks is null for structures and biomes. */
    private class Target(val label: String, val blocks: Set<Material>?, val loc: Location) {
        var beep = 0
        var refining = false            // stronghold: switched to scanning for the portal frame
    }

    private val tag = NamespacedKey(plugin, "detector")
    private val recipeKey = NamespacedKey(plugin, "metal_detector")
    private val targets = HashMap<UUID, Target>()
    private val last = HashMap<UUID, String>()

    init {
        val r = ShapedRecipe(recipeKey, item())
        r.shape("DIO", "IRI", " I ")
        r.setIngredient('D', Material.DIAMOND)
        r.setIngredient('I', Material.IRON_INGOT)
        r.setIngredient('O', Material.OBSIDIAN)
        r.setIngredient('R', Material.REDSTONE)
        Bukkit.removeRecipe(recipeKey)
        Bukkit.addRecipe(r)
        for (p in Pure.players()) p.discoverRecipe(recipeKey)
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { guide() }, 20L, 5L)
    }

    fun item(): ItemStack {
        val it = ItemStack(Material.COMPASS)
        val m = it.itemMeta
        m.persistentDataContainer.set(tag, PersistentDataType.BYTE, 1.toByte())
        it.itemMeta = m
        style(it)
        return it
    }

    /** Name, lore, glint and model of the detector (also used to update old items). */
    private fun style(it: ItemStack) {
        val m = it.itemMeta
        m.displayName(Component.text("Metal Detector", NamedTextColor.LIGHT_PURPLE).decoration(TextDecoration.ITALIC, false))
        m.lore(listOf(
            Component.text("/detector diamond, stronghold, village, jungle …", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
            Component.text("Right-click: search again · Sneak + right-click: stop", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)))
        m.setEnchantmentGlintOverride(true)
        m.setItemModel(null)
        val cmd = m.customModelDataComponent
        cmd.strings = listOf(MODEL)
        m.setCustomModelDataComponent(cmd)
        it.itemMeta = m
    }

    private fun isDetector(it: ItemStack?): Boolean {
        if (it == null || it.type != Material.COMPASS || !it.hasItemMeta()) return false
        val pdc = it.itemMeta.persistentDataContainer
        return pdc.has(tag, PersistentDataType.BYTE) || pdc.has(OLD_TAG, PersistentDataType.BYTE) || pdc.has(OLD_TAG2, PersistentDataType.BYTE)
    }

    private fun held(p: Player): ItemStack? {
        if (isDetector(p.inventory.itemInMainHand)) return p.inventory.itemInMainHand
        if (isDetector(p.inventory.itemInOffHand)) return p.inventory.itemInOffHand
        return null
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        e.player.discoverRecipe(recipeKey)
        for (it in e.player.inventory.contents) migrate(it)
        for (it in e.player.enderChest.contents) migrate(it)
    }

    /** Detectors from the old Skaper plugin (Norwegian name, key skaper:detektor, item_model) become new ones. */
    private fun migrate(it: ItemStack?) {
        if (it == null || !isDetector(it)) return
        val m = it.itemMeta
        val pdc = m.persistentDataContainer
        if (pdc.has(tag, PersistentDataType.BYTE) && !m.hasItemModel()) return
        pdc.remove(OLD_TAG)
        pdc.remove(OLD_TAG2)
        pdc.set(tag, PersistentDataType.BYTE, 1.toByte())
        it.itemMeta = m
        style(it)
    }

    @EventHandler
    fun onUse(e: PlayerInteractEvent) {
        if (e.action != Action.RIGHT_CLICK_AIR && e.action != Action.RIGHT_CLICK_BLOCK) return
        if (!isDetector(e.item)) return
        e.isCancelled = true                       // no lodestone binding with the detector
        if (e.hand != EquipmentSlot.HAND) return
        val p = e.player
        if (p.isSneaking) { stop(p, "The detector is off."); return }
        val q = last[p.uniqueId]
        if (q == null) { p.sendMessage("Type /detector <thing>, e.g. /detector diamond, /detector stronghold or /detector jungle."); return }
        search(p, q)
    }

    // --- Commands -----------------------------------------------------------------------------------

    fun register(r: Commands) {
        r.register("detector", "Metal detector: /detector <thing> (block, structure or biome)", listOf("d"), object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) {
                if (args.isNotEmpty() && args[0].equals("give", ignoreCase = true)) { give(src, args.getOrNull(1)); return }
                val p = src.executor as? Player
                if (p == null) { src.sender.sendMessage("Must be run by a player"); return }
                if (args.isEmpty()) {
                    p.sendMessage("Usage: /detector <thing>. Blocks: ${BLOCKS.keys.joinToString(", ")}. Structures: ${STRUCTS.keys.joinToString(", ")}" +
                        ". Biomes: ${BIOMES.keys.joinToString(", ")}. Minecraft ids work too.")
                    return
                }
                search(p, args.joinToString("_").lowercase(Locale.ROOT))
            }

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> {
                val q = if (args.isEmpty()) "" else args[args.size - 1].lowercase(Locale.ROOT)
                return (BLOCKS.keys + STRUCTS.keys + BIOMES.keys).filter { it.startsWith(q) }
            }
        })
        r.register("givedetector", "Gives you (or a player) a Metal Detector (op only)", BasicCommand { src, args -> give(src, args.getOrNull(0)) })
        r.register("detectoroff", "Turns the metal detector off", BasicCommand { src, _ ->
            (src.executor as? Player)?.let { stop(it, "The detector is off.") }
        })
    }

    /** /givedetector [player] or /d give [player]: op or console only. Without a name: yourself. */
    private fun give(src: CommandSourceStack, name: String?) {
        val sp = src.sender
        if (sp is Player && !sp.isOp) {
            sp.sendMessage("Only ops can give detectors. Craft one: diamond, iron, obsidian / iron, redstone, iron / _, iron, _.")
            return
        }
        val t = if (name != null) Bukkit.getPlayerExact(name) else src.executor as? Player
        if (t == null) { sp.sendMessage(if (name == null) "Usage: givedetector <player>" else "Could not find $name"); return }
        t.inventory.addItem(item())
        t.sendMessage("You got a Metal Detector. Hold it and type /d diamond (or stronghold, village, jungle …).")
        if (t != sp) sp.sendMessage("Gave ${t.name} a Metal Detector.")
    }

    // --- Search -------------------------------------------------------------------------------------

    private fun search(p: Player, query: String) {
        if (held(p) == null) {
            p.sendMessage("You must hold a Metal Detector. Recipe: diamond, iron, obsidian / iron, redstone, iron / _, iron, _.")
            return
        }
        val q = norm(query)
        last[p.uniqueId] = q
        val w = p.world
        val from = p.location
        // 1) blocks
        val mats: MutableSet<Material> = EnumSet.noneOf(Material::class.java)
        val named = BLOCKS[q]
        if (named != null) mats.addAll(named)
        else {
            val m = Material.matchMaterial(q)
            if (m != null && m.isBlock) mats.add(m)
            for (v in arrayOf("${q}_ore", "deepslate_${q}_ore", "deepslate_$q")) {
                val o = Material.matchMaterial(v)
                if (o != null && o.isBlock && (m == null || !m.isBlock || v.startsWith("deepslate_$q"))) mats.add(o)
            }
        }
        if (mats.isNotEmpty()) { scan(p, q, mats, false); return }
        // 2) structures
        val structReg = RegistryAccess.registryAccess().getRegistry(RegistryKey.STRUCTURE)
        val sk = STRUCTS[q] ?: if (structReg.get(NamespacedKey.minecraft(q)) != null) listOf(q) else emptyList()
        if (sk.isNotEmpty()) {
            var best: Location? = null
            for (k in sk) {
                val st = structReg.get(NamespacedKey.minecraft(k)) ?: continue
                val res = w.locateNearestStructure(from, st, 100, false) ?: continue
                val was = best
                if (was == null || res.location.distanceSquared(from) < was.distanceSquared(from)) best = res.location
            }
            val at = best
            if (at == null) { p.sendMessage("No $q nearby (in this world)."); return }
            at.y = from.y
            point(p, q, at)
            return
        }
        // 3) biomes
        val biomeReg = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME)
        val bk = BIOMES[q] ?: if (biomeReg.get(NamespacedKey.minecraft(q)) != null) listOf(q) else emptyList()
        if (bk.isNotEmpty()) {
            val biomes = bk.mapNotNull { biomeReg.get(NamespacedKey.minecraft(it)) }
            val res = if (biomes.isEmpty()) null else w.locateNearestBiome(from, 6400, *biomes.toTypedArray())
            if (res == null) { p.sendMessage("No $q biome within 6400 blocks."); return }
            val l = res.location
            l.y = from.y
            point(p, q, l)
            return
        }
        p.sendMessage("Unknown target \"$query\". Press Tab after /detector for suggestions.")
    }

    private fun point(p: Player, label: String, l: Location) {
        targets[p.uniqueId] = Target(label, null, l)
        needle(p, l)
        p.sendMessage("The detector points to $label, ${Math.sqrt(horiz(p.location, l)).toInt()} blocks away.")
    }

    /** Scans chunk snapshots within RANGE asynchronously and guides to the nearest block.
     *  keep = true: stay on the current target if nothing is found (used when refining a stronghold to its portal). */
    private fun scan(p: Player, label: String, mats: Set<Material>, keep: Boolean) {
        val w = p.world
        val from = p.location
        val cx = from.blockX shr 4
        val cz = from.blockZ shr 4
        val cr = (RANGE shr 4) + 1
        val snaps = ArrayList<org.bukkit.ChunkSnapshot>()
        for (x in cx - cr..cx + cr)
            for (z in cz - cr..cz + cr)
                if (w.isChunkLoaded(x, z)) snaps.add(w.getChunkAt(x, z).getChunkSnapshot(false, false, false))
        val minY = w.minHeight
        val maxY = w.maxHeight
        val fx = from.x
        val fy = from.y
        val fz = from.z
        Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
            var best = Double.MAX_VALUE
            var bx = 0
            var by = 0
            var bz = 0
            for (s in snaps)
                for (x in 0 until 16)
                    for (z in 0 until 16) {
                        val ax = (s.x shl 4) + x
                        val az = (s.z shl 4) + z
                        val dx = ax + 0.5 - fx
                        val dz = az + 0.5 - fz
                        if (dx * dx + dz * dz > RANGE * RANGE) continue
                        for (y in minY until maxY) {
                            if (!mats.contains(s.getBlockType(x, y, z))) continue
                            val dy = y + 0.5 - fy
                            val d = dx * dx + dy * dy + dz * dz
                            if (d < best) { best = d; bx = ax; by = y; bz = az }
                        }
                    }
            val found = best < Double.MAX_VALUE
            val hit = Location(w, bx + 0.5, by + 0.5, bz + 0.5)
            Bukkit.getScheduler().runTask(plugin, Runnable {
                if (!p.isOnline) return@Runnable
                if (!found && keep) return@Runnable
                if (!found) { stop(p, "No $label within $RANGE blocks. Move and right-click with the detector to search again."); return@Runnable }
                targets[p.uniqueId] = Target(label, mats, hit)
                needle(p, hit)
                p.playSound(p.location, Sound.BLOCK_NOTE_BLOCK_CHIME, 1f, 1.6f)
            })
        })
    }

    // --- Guiding ------------------------------------------------------------------------------------

    private fun guide() {
        for (p in Pure.players()) {
            val t = targets[p.uniqueId]
            if (t == null || held(p) == null) continue
            if (t.loc.world != p.world) { stop(p, "The detector turned off because you changed worlds."); continue }
            val blocks = t.blocks
            if (blocks != null && !blocks.contains(t.loc.block.type)) {      // mined: find the next one
                p.playSound(p.location, Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.8f)
                p.sendActionBar(Component.text("Found! Looking for the next ${t.label} …", NamedTextColor.GREEN))
                targets.remove(p.uniqueId)
                scan(p, t.label, blocks, false)
                continue
            }
            if (blocks == null && !t.refining && STRUCT_OF[t.label] == "stronghold" && horiz(p.location, t.loc) < 40 * 40) {
                t.refining = true    // close to the stronghold: look for the end portal frame itself
                scan(p, "endportal", EnumSet.of(Material.END_PORTAL_FRAME), true)
            }
            val eye = p.eyeLocation
            val dx = t.loc.x - eye.x
            val dy = t.loc.y - eye.y
            val dz = t.loc.z - eye.z
            val hd = Math.sqrt(dx * dx + dz * dz)
            val dist = Math.sqrt(dx * dx + dy * dy + dz * dz)
            var ang = Math.toDegrees(Math.atan2(-dx, dz)) - p.location.yaw
            ang = ((ang % 360) + 540) % 360 - 180     // -180..180, 0 = straight ahead
            val arrow = ARROWS[Math.round(((ang + 360) % 360) / 45.0).toInt() % 8]
            val vert = if (blocks == null) "" else if (Math.abs(dy) < 1.5) " · at your level" else " · ${Math.abs(dy).toInt()}${if (dy < 0) " below you" else " above you"}"
            p.sendActionBar(Component.text("$arrow ${t.label} · ${(if (blocks == null) hd else dist).toInt()} blocks$vert", NamedTextColor.AQUA))
            val every = Math.max(1.0, Math.min(8.0, if (blocks == null) hd / 64 else dist / 6)).toInt()   // in 5-tick steps
            if (++t.beep >= every) {
                t.beep = 0
                val pitch = Math.max(0.6, Math.min(2.0, 2.0 - (if (blocks == null) hd / 400 else dist / 40))).toFloat()
                p.playSound(p.location, Sound.BLOCK_NOTE_BLOCK_PLING, 0.5f, pitch)
            }
            if (blocks != null && dist < 12) {
                for (i in 1..3) {
                    val k = i / 4.0
                    p.spawnParticle(Particle.END_ROD, eye.x + dx * k, eye.y + dy * k, eye.z + dz * k, 1, 0.0, 0.0, 0.0, 0.0)
                }
                p.spawnParticle(Particle.GLOW, t.loc, 4, 0.3, 0.3, 0.3, 0.0)
            }
        }
    }

    private fun needle(p: Player, l: Location) {
        val it = held(p) ?: return
        val m = it.itemMeta as CompassMeta
        m.lodestone = l
        m.isLodestoneTracked = false
        it.itemMeta = m
    }

    private fun stop(p: Player, msg: String) {
        targets.remove(p.uniqueId)
        val it = held(p)
        if (it != null) {
            val m = it.itemMeta as CompassMeta
            m.clearLodestone()
            it.itemMeta = m
        }
        p.sendMessage(msg)
    }
}
