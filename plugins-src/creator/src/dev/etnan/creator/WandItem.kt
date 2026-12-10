package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin

/**
 * The Magic Wand as an item: a blaze rod with its spell and the choices of the spells kept on it. The tip colour follows
 * the spell (custom_model_data strings "magic_wand" + spell name, models in resourcepack-extra from wand_pack.py).
 * Wands from the old Skaper plugin (Norwegian spell names, skaper:stav keys) are converted by migrate.
 */
class WandItem(plugin: JavaPlugin, private val nature: WandNature) {
    private val tag = NamespacedKey(plugin, "wand")
    private val modeKey = NamespacedKey(plugin, "wand_mode")
    private val lampKey = NamespacedKey(plugin, "wand_light")
    val recipeKey = NamespacedKey(plugin, "magic_wand")
    val helperKey = NamespacedKey(plugin, "helper_owner")       // set by Helper on its wolf and figure
    val biomeKey = NamespacedKey(plugin, "wand_biome")          // the biome the biome spell makes
    val skinKey = NamespacedKey(plugin, "wand_skin")            // the skin mobs get
    val statueKey = NamespacedKey(plugin, "wand_statue")        // the block statues are made of
    val elementKey = NamespacedKey(plugin, "wand_element")      // what the element spell makes
    val itemKey = NamespacedKey(plugin, "wand_item")            // what the item spell makes
    val morphKey = NamespacedKey(plugin, "wand_morph")          // the mob the morph spell makes
    val foodKey = NamespacedKey(plugin, "wand_food")            // what the foodrain spell rains
    val weatherKey = NamespacedKey(plugin, "wand_weather")      // the weather the weather spell makes
    val treeKey = NamespacedKey(plugin, "wand_tree")            // what tree the tree spell makes
    val landKey = NamespacedKey(plugin, "wand_land")            // what the land spell makes
    val radiusKey = NamespacedKey(plugin, "wand_radius")        // how big the terrain spells are
    val seasonKey = NamespacedKey(plugin, "wand_season")
    val bridgeKey = NamespacedKey(plugin, "wand_bridge")
    val fallKey = NamespacedKey(plugin, "wand_fall")            // "water:9": what the waterfall spell pours, how wide
    val rewindKey = NamespacedKey(plugin, "wand_rewind")        // how far back rewind goes
    val riftKey = NamespacedKey(plugin, "wand_rift")            // where the rift spell opens to
    val apportKey = NamespacedKey(plugin, "wand_apport")        // the place the apport spell sends to

    fun item(mode: String): ItemStack {
        val it = ItemStack(Material.BLAZE_ROD)
        val m = it.itemMeta
        m.displayName(line("Magic Wand", NamedTextColor.GOLD))
        m.setEnchantmentGlintOverride(false)
        m.persistentDataContainer.set(tag, PersistentDataType.BYTE, 1.toByte())
        it.itemMeta = m
        setMode(it, mode)
        return it
    }

    /** Sets the spell of the wand and writes its lore, with the choice of the spell in brackets. */
    fun setMode(it: ItemStack, mode: String) {
        val m = it.itemMeta
        val pdc = m.persistentDataContainer
        pdc.set(modeKey, PersistentDataType.STRING, mode)
        val c = m.customModelDataComponent
        c.strings = listOf("magic_wand", Wand.ascii(mode))
        m.setItemModel(null)
        m.setCustomModelDataComponent(c)
        val rad = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS)
        fun text(key: NamespacedKey, def: String): String = pdc.getOrDefault(key, PersistentDataType.STRING, def)
        val choice = when {
            mode == "season" -> "${text(seasonKey, "winter")}, radius $rad"
            mode == "bridge" -> text(bridgeKey, "stone")
            mode in Terrain.SIZED || mode in Wonders.SIZED -> "radius $rad"
            mode == "waterfall" -> text(fallKey, "water:9").replace(":", ", ") + " wide"
            mode == "land" -> text(landKey, Landform.DEFAULT)
            mode == "item" -> text(itemKey, Transform.DEFAULT_ITEM)
            mode == "tree" -> text(treeKey, "auto")
            mode == "weather" -> text(weatherKey, WandCharms.DEFAULT_WEATHER)
            mode == "foodrain" -> text(foodKey, FoodRain.DEFAULT).replace('_', ' ')
            mode == "morph" -> text(morphKey, WandMobs.DEFAULT_MORPH).replace('_', ' ')
            mode == "element" -> text(elementKey, Elementals.DEFAULT)
            mode == "statue" -> text(statueKey, Statue.DEFAULT)
            mode == "skin" -> text(skinKey, MobSkin.DEFAULT)
            mode == "rift" -> text(riftKey, "nether")
            mode == "biome" -> biomeOf(m)
            mode == "apport" -> pdc.get(apportKey, PersistentDataType.STRING) ?: "no place chosen"
            else -> null
        }
        m.lore(listOf(
            line("Spell: " + if (choice == null) mode else "$mode ($choice)", NamedTextColor.YELLOW),
            line(WandSpells.describe(mode), NamedTextColor.GRAY),
            line("Right-click: cast · Sneak + scroll: change spell · /wa <spell>", NamedTextColor.DARK_GRAY)))
        it.itemMeta = m
    }

    /** The biome the biome spell of this wand makes: the one chosen if it still exists, else the default. */
    fun biomeOf(m: ItemMeta): String {
        val b = m.persistentDataContainer.get(biomeKey, PersistentDataType.STRING)
        return if (b != null && nature.biome(b) != null) b else WandNature.DEFAULT_BIOME
    }

    fun isWand(it: ItemStack?): Boolean {
        if (it == null || it.type != Material.BLAZE_ROD || !it.hasItemMeta()) return false
        val pdc = it.itemMeta.persistentDataContainer
        return pdc.has(tag, PersistentDataType.BYTE) || pdc.has(OLD_TAG, PersistentDataType.BYTE)
    }

    /** True when p holds a wand in the main hand. */
    fun holds(p: Player): Boolean = isWand(p.inventory.itemInMainHand)

    fun modeOf(it: ItemStack): String {
        val pdc = it.itemMeta.persistentDataContainer
        val m = pdc.get(modeKey, PersistentDataType.STRING) ?: pdc.get(OLD_MODE, PersistentDataType.STRING)?.let { WandSpells.OLD_SPELLS[it] }
        return if (m != null && WandSpells.SPELLS.containsKey(m)) m else "floor"
    }

    /** What is kept on the item in p's main hand, or null when it has nothing kept. */
    private fun kept(p: Player): PersistentDataContainer? = p.inventory.itemInMainHand.itemMeta?.persistentDataContainer

    /** A choice kept on the wand in p's hand, or def. */
    fun text(p: Player, key: NamespacedKey, def: String): String = kept(p)?.getOrDefault(key, PersistentDataType.STRING, def) ?: def

    /** A choice kept on the wand in p's hand, or null when none is made. */
    fun text(p: Player, key: NamespacedKey): String? = kept(p)?.get(key, PersistentDataType.STRING)

    /** The radius of the terrain spells of the wand in p's hand. */
    fun radius(p: Player): Int = kept(p)?.getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS) ?: Terrain.DEFAULT_RADIUS

    fun keep(w: ItemStack, key: NamespacedKey, value: String) {
        val m = w.itemMeta
        m.persistentDataContainer.set(key, PersistentDataType.STRING, value)
        w.itemMeta = m
    }

    fun keepRadius(w: ItemStack, n: Int) {
        val m = w.itemMeta
        m.persistentDataContainer.set(radiusKey, PersistentDataType.INTEGER, n)
        w.itemMeta = m
    }

    /** Converts wands from the old Skaper plugin (skaper:stav* keys, Norwegian spell, item_model) to the new keys and look. */
    fun migrate(it: ItemStack?) {
        if (it == null || !isWand(it)) return
        val m = it.itemMeta
        val pdc = m.persistentDataContainer
        val old = pdc.has(OLD_TAG, PersistentDataType.BYTE)
        if (!old && !m.hasItemModel()) return
        val mode = modeOf(it)
        if (old) {
            if (pdc.has(OLD_LAMP, PersistentDataType.BYTE)) pdc.set(lampKey, PersistentDataType.BYTE, 1.toByte())
            for (k in listOf(OLD_TAG, OLD_MODE, OLD_LAMP, OLD_CLONE)) pdc.remove(k)
            pdc.set(tag, PersistentDataType.BYTE, 1.toByte())
            m.displayName(line("Magic Wand", NamedTextColor.GOLD))
        }
        m.setItemModel(null)
        it.itemMeta = m
        setMode(it, mode)
    }

    // --- The lantern --------------------------------------------------------------------------------

    fun lampOn(it: ItemStack?): Boolean = it != null && isWand(it) && !it.itemMeta.persistentDataContainer.has(lampKey, PersistentDataType.BYTE)

    fun setLamp(p: Player, it: ItemStack, on: Boolean) {
        if (!isWand(it)) return
        val m = it.itemMeta
        if (on) m.persistentDataContainer.remove(lampKey)
        else m.persistentDataContainer.set(lampKey, PersistentDataType.BYTE, 1.toByte())
        it.itemMeta = m
        p.sendActionBar(Component.text("The wand's lantern is " + if (on) "on" else "off", if (on) NamedTextColor.YELLOW else NamedTextColor.GRAY))
    }

    companion object {
        private val OLD_TAG = NamespacedKey("skaper", "stav")
        private val OLD_MODE = NamespacedKey("skaper", "stav_modus")
        private val OLD_LAMP = NamespacedKey("skaper", "stav_lykt")
        private val OLD_CLONE = NamespacedKey("skaper", "stav_klon")

        private fun line(s: String, color: TextColor): Component = Component.text(s, color).decoration(TextDecoration.ITALIC, false)
    }
}
