package dev.etnan.creator

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import java.util.concurrent.ThreadLocalRandom
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Keyed
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Chicken
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockCookEvent
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.entity.EntityBreedEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityDropItemEvent
import org.bukkit.event.inventory.PrepareItemCraftEvent
import org.bukkit.event.player.PlayerEggThrowEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerItemConsumeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.BlastingRecipe
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.FurnaceRecipe
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.inventory.ShapelessRecipe
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType

/**
 * Golden Chicken: a chicken that lays golden eggs, which smelt into a gold ingot (furnace or blast furnace) or hatch
 * golden chicks when thrown. You get one by feeding a chicken a golden apple; 2 % of new chickens are golden; two
 * golden parents give a golden chick (one gives 50 %). Golden chickens also follow a player holding glow berries. Golden chickens shed golden feathers (9 = a gold block) and
 * drop raw golden chicken: cooked it doubles your health, and in Golden Chicken Soup it gives max speed and strength.
 * The look is the chicken variant supermann:golden from the supermann datapack (no natural spawns) with textures
 * from golden_chicken_pack.py; without them it is a normal chicken that sparkles.
 */
class GoldenChicken(private val plugin: JavaPlugin) : Listener {
    companion object {
        private const val NATURAL_CHANCE = 0.02
        const val BOOST_SECS = 300
        const val SOUP_SECS = 300
        private val GOLD = TextColor.color(0xFFD23F)

        @JvmField
        var instance: GoldenChicken? = null             // for the Magic Wand spell "gold"

        private fun shedDelay(): Long = ThreadLocalRandom.current().nextLong(10 * 60_000L, 20 * 60_000L)

        private fun plain(text: String, color: TextColor): Component = Component.text(text, color).decoration(TextDecoration.ITALIC, false)
    }

    private val tag = NamespacedKey(plugin, "golden_chicken")
    private val eggTag = NamespacedKey(plugin, "golden_egg")
    private val featherTag = NamespacedKey(plugin, "golden_feather")
    private val smeltKey = NamespacedKey(plugin, "golden_egg_smelt")
    private val blastKey = NamespacedKey(plugin, "golden_egg_blast")
    private val blockKey = NamespacedKey(plugin, "golden_feather_block")
    private val shedKey = NamespacedKey(plugin, "golden_chicken_shed")
    private val foodTag = NamespacedKey(plugin, "golden_food")
    private val soupKey = NamespacedKey(plugin, "golden_soup")
    private val variant: Chicken.Variant? = try {
        RegistryAccess.registryAccess().getRegistry(RegistryKey.CHICKEN_VARIANT).get(NamespacedKey("supermann", "golden"))
    } catch (e: RuntimeException) {
        null
    }

    init {
        instance = this
        if (variant == null) plugin.logger.warning("Chicken variant supermann:golden is missing (supermann datapack), golden chickens look like normal chickens")
        Bukkit.removeRecipe(smeltKey)
        Bukkit.removeRecipe(blastKey)
        Bukkit.addRecipe(FurnaceRecipe(smeltKey, ItemStack(Material.GOLD_INGOT), RecipeChoice.ExactChoice(egg()), 1.0f, 200))
        Bukkit.addRecipe(BlastingRecipe(blastKey, ItemStack(Material.GOLD_INGOT), RecipeChoice.ExactChoice(egg()), 1.0f, 100))
        Bukkit.removeRecipe(blockKey)
        val block = ShapedRecipe(blockKey, ItemStack(Material.GOLD_BLOCK))
        block.shape("FFF", "FFF", "FFF")
        block.setIngredient('F', RecipeChoice.ExactChoice(feather()))
        Bukkit.addRecipe(block)
        Bukkit.removeRecipe(soupKey)
        val soup = ShapelessRecipe(soupKey, food("soup"))
        soup.addIngredient(RecipeChoice.ExactChoice(food("cooked")))
        soup.addIngredient(Material.BOWL)
        soup.addIngredient(Material.CARROT)
        soup.addIngredient(Material.GLOW_BERRIES)
        Bukkit.addRecipe(soup)
        for (p in Pure.players()) { p.discoverRecipe(blockKey); p.discoverRecipe(soupKey) }
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { sparkle() }, 40L, 40L)
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { lure() }, 10L, 10L)
    }

    /** A vanilla item with a golden name, one line of lore, its own model and a mark that says what it is. */
    private fun <T : Any> golden(mat: Material, name: String, lore: String, model: String, key: NamespacedKey, type: PersistentDataType<*, T>, mark: T, glint: Boolean): ItemStack {
        val it = ItemStack(mat)
        val m = it.itemMeta
        m.displayName(plain(name, GOLD))
        m.lore(listOf(plain(lore, NamedTextColor.GRAY)))
        m.persistentDataContainer.set(key, type, mark)
        if (glint) m.setEnchantmentGlintOverride(true)
        val c = m.customModelDataComponent
        c.strings = listOf(model)
        m.setCustomModelDataComponent(c)
        it.itemMeta = m
        return it
    }

    fun feather(): ItemStack = golden(Material.FEATHER, "Golden Feather", "From a golden chicken. 9 golden feathers in a crafting table make a gold block.",
        "golden_feather", featherTag, PersistentDataType.BYTE, 1.toByte(), false)

    /** Food from the golden chicken: "raw" (raw chicken), "cooked" (cooked chicken) or "soup" (stew). */
    fun food(kind: String): ItemStack = when (kind) {
        "raw" -> golden(Material.CHICKEN, "Raw Golden Chicken", "Cook it in a furnace, smoker or campfire.", "golden_chicken_raw", foodTag, PersistentDataType.STRING, kind, false)
        "cooked" -> golden(Material.COOKED_CHICKEN, "Cooked Golden Chicken", "Double health (10 extra hearts) for 5 minutes. Or make Golden Chicken Soup: + bowl + carrot + glow berries.",
            "golden_chicken_cooked", foodTag, PersistentDataType.STRING, kind, true)
        else -> golden(Material.MUSHROOM_STEW, "Golden Chicken Soup", "The magic potion: max speed and strength for 5 minutes!", "golden_soup", foodTag, PersistentDataType.STRING, kind, true)
    }

    fun egg(): ItemStack = golden(Material.EGG, "Golden Egg", "Laid by a golden chicken. Smelt it into a gold ingot, or throw it: a golden chick may hatch.",
        "golden_egg", eggTag, PersistentDataType.BYTE, 1.toByte(), false)

    private fun foodOf(it: ItemStack?): String? =
        if (it == null || !it.hasItemMeta()) null else it.itemMeta.persistentDataContainer.get(foodTag, PersistentDataType.STRING)

    private fun marked(it: ItemStack?, mat: Material, key: NamespacedKey): Boolean =
        it != null && it.type == mat && it.hasItemMeta() && it.itemMeta.persistentDataContainer.has(key, PersistentDataType.BYTE)

    private fun isFeather(it: ItemStack?): Boolean = marked(it, Material.FEATHER, featherTag)

    fun isEgg(it: ItemStack?): Boolean = marked(it, Material.EGG, eggTag)

    fun isGolden(e: Entity?): Boolean = e is Chicken && e.persistentDataContainer.has(tag, PersistentDataType.BYTE)

    fun makeGolden(c: Chicken) {
        c.persistentDataContainer.set(tag, PersistentDataType.BYTE, 1.toByte())
        if (variant != null) c.variant = variant
        c.customName(Component.text("Golden Chicken", GOLD))
        c.isCustomNameVisible = false
        c.removeWhenFarAway = false
        c.world.spawnParticle(Particle.WAX_ON, c.location.add(0.0, 0.5, 0.0), 25, 0.4, 0.4, 0.4)
        c.world.playSound(c.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.4f)
    }

    // --- Food ---------------------------------------------------------------------------------------

    /** Raw golden chicken cooks into cooked golden chicken (furnace, smoker, campfire), not plain cooked chicken. */
    @EventHandler(ignoreCancelled = true)
    fun onCook(e: BlockCookEvent) {
        if (foodOf(e.source) == "raw") e.result = food("cooked")
    }

    @EventHandler(ignoreCancelled = true)
    fun onEat(e: PlayerItemConsumeEvent) {
        val kind = foodOf(e.item)
        if (kind == null || kind == "raw") return
        val p = e.player
        if (kind == "cooked") {
            p.addPotionEffect(PotionEffect(PotionEffectType.HEALTH_BOOST, BOOST_SECS * 20, 4))
            Bukkit.getScheduler().runTask(plugin, Runnable {
                val max = p.getAttribute(Attribute.MAX_HEALTH)
                if (max != null) p.health = max.value
            })
            p.sendActionBar(Component.text("Double health for 5 minutes!", GOLD))
        } else {
            p.addPotionEffect(PotionEffect(PotionEffectType.SPEED, SOUP_SECS * 20, 4))
            p.addPotionEffect(PotionEffect(PotionEffectType.STRENGTH, SOUP_SECS * 20, 4))
            p.world.spawnParticle(Particle.WAX_ON, p.location.add(0.0, 1.0, 0.0), 40, 0.5, 0.8, 0.5)
            p.world.playSound(p.location, Sound.ENTITY_PLAYER_LEVELUP, 1f, 0.7f)
            p.sendActionBar(Component.text("The magic potion works! Max speed and strength for 5 minutes.", GOLD))
        }
    }

    // --- How you get one ----------------------------------------------------------------------------

    @EventHandler(ignoreCancelled = true)
    fun onFeed(e: PlayerInteractEntityEvent) {
        val c = e.rightClicked as? Chicken ?: return
        if (e.hand != EquipmentSlot.HAND || isGolden(c)) return
        val p = e.player
        val hand = p.inventory.itemInMainHand
        if (hand.type != Material.GOLDEN_APPLE) return
        e.isCancelled = true
        if (p.gameMode != GameMode.CREATIVE) hand.amount -= 1
        makeGolden(c)
        p.sendActionBar(Component.text("The chicken became a golden chicken! It lays golden eggs.", GOLD))
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    fun onSpawn(e: CreatureSpawnEvent) {
        val c = e.entity as? Chicken ?: return
        val r = e.spawnReason
        if (r == CreatureSpawnEvent.SpawnReason.BREEDING || r == CreatureSpawnEvent.SpawnReason.CUSTOM || r == CreatureSpawnEvent.SpawnReason.COMMAND) return
        if (ThreadLocalRandom.current().nextDouble() < NATURAL_CHANCE) makeGolden(c)
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    fun onBreed(e: EntityBreedEvent) {
        val baby = e.entity as? Chicken ?: return
        val golden = (if (isGolden(e.mother)) 1 else 0) + (if (isGolden(e.father)) 1 else 0)
        if (golden == 2 || (golden == 1 && ThreadLocalRandom.current().nextBoolean())) makeGolden(baby)
    }

    // --- Eggs ---------------------------------------------------------------------------------------

    /** A golden chicken lays golden eggs instead of normal ones. */
    @EventHandler(ignoreCancelled = true)
    fun onLay(e: EntityDropItemEvent) {
        if (!isGolden(e.entity)) return
        val it = e.itemDrop
        val m = it.itemStack.type
        if (m != Material.EGG && m != Material.BLUE_EGG && m != Material.BROWN_EGG) return
        it.itemStack = egg()
        it.world.spawnParticle(Particle.WAX_ON, it.location, 12, 0.2, 0.2, 0.2)
    }

    /** A thrown golden egg hatches like a normal egg (vanilla odds: 1 in 8, sometimes 4), but the chicks are golden. */
    @EventHandler
    fun onHatch(e: PlayerEggThrowEvent) {
        if (!isEgg(e.egg.item) || !e.isHatching) return
        val n = e.numHatches.toInt()
        e.isHatching = false
        val l = e.egg.location
        repeat(n) {
            val c = l.world.spawn(l, Chicken::class.java)
            c.setBaby()
            makeGolden(c)
        }
    }

    /** Golden chickens drop golden feathers instead of normal ones when they die. */
    @EventHandler
    fun onDeath(e: EntityDeathEvent) {
        if (!isGolden(e.entity)) return
        for (i in e.drops.indices) {
            val d = e.drops[i]
            val f = when (d.type) {
                Material.FEATHER -> feather()
                Material.CHICKEN -> food("raw")
                Material.COOKED_CHICKEN -> food("cooked")
                else -> continue
            }
            f.amount = d.amount
            e.drops[i] = f
        }
    }

    /** Golden feathers only make gold blocks, they are not used up as plain feathers (arrows, books …). */
    @EventHandler
    fun onCraft(e: PrepareItemCraftEvent) {
        val k = (e.recipe as? Keyed)?.key
        if (k != null && (k == blockKey || k == soupKey)) return
        if (e.inventory.matrix.any { isFeather(it) || isEgg(it) }) e.inventory.result = null
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        e.player.discoverRecipe(blockKey)
        e.player.discoverRecipe(soupKey)
    }

    /** Golden chickens also follow a player who holds glow berries (besides the seeds every chicken follows). */
    private fun lure() {
        for (p in Pure.players()) {
            if (p.gameMode == GameMode.SPECTATOR) continue
            if (p.inventory.itemInMainHand.type != Material.GLOW_BERRIES && p.inventory.itemInOffHand.type != Material.GLOW_BERRIES) continue
            for (c in p.getNearbyEntities(10.0, 5.0, 10.0)) {
                if (c !is Chicken || !isGolden(c) || c.isLeashed) continue
                if (c.location.distanceSquared(p.location) > 2.5 * 2.5) c.pathfinder.moveTo(p, 1.1)
                c.lookAt(p)
            }
        }
    }

    /** Every 2 s: some sparkle, and grown golden chickens shed a golden feather every 10–20 minutes. */
    private fun sparkle() {
        val now = System.currentTimeMillis()
        for (w in Bukkit.getWorlds())
            for (c in w.getEntitiesByClass(Chicken::class.java)) {
                if (!isGolden(c)) continue
                if (ThreadLocalRandom.current().nextInt(3) == 0)
                    w.spawnParticle(Particle.WAX_ON, c.location.add(0.0, 0.6, 0.0), 3, 0.25, 0.25, 0.25)
                if (!c.isAdult) continue
                val next = c.persistentDataContainer.get(shedKey, PersistentDataType.LONG)
                if (next == null) {
                    c.persistentDataContainer.set(shedKey, PersistentDataType.LONG, now + shedDelay())
                } else if (next <= now) {
                    w.dropItemNaturally(c.location, feather())
                    w.playSound(c.location, Sound.ENTITY_CHICKEN_AMBIENT, 1f, 1.3f)
                    c.persistentDataContainer.set(shedKey, PersistentDataType.LONG, now + shedDelay())
                }
            }
    }

    // --- Commands -----------------------------------------------------------------------------------

    fun register(r: Commands) {
        r.register("goldenchicken", "Spawns a golden chicken where you stand (op only)", BasicCommand { src, _ ->
            val p = src.executor as? Player
            if (p == null) { src.sender.sendMessage("Must be run by a player"); return@BasicCommand }
            if (!p.isOp) { p.sendMessage("Op only. Feed a chicken a golden apple to make a golden chicken."); return@BasicCommand }
            makeGolden(p.world.spawn(p.location, Chicken::class.java))
        })
        r.register("givegoldenfood", "Gives golden chicken food (op only): /givegoldenfood <raw|cooked|soup> [player]", BasicCommand { src, args ->
            val sp = src.sender
            if (sp is Player && !sp.isOp) { sp.sendMessage("Op only."); return@BasicCommand }
            val k = if (args.isNotEmpty()) args[0].lowercase() else ""
            if (k !in listOf("raw", "cooked", "soup")) { sp.sendMessage("Usage: givegoldenfood <raw|cooked|soup> [player]"); return@BasicCommand }
            val t = if (args.size > 1) Bukkit.getPlayerExact(args[1]) else src.executor as? Player
            if (t == null) { sp.sendMessage("Player not found"); return@BasicCommand }
            t.inventory.addItem(food(k))
        })
        r.register("givegoldenegg", "Gives golden eggs (op only): /givegoldenegg [amount] [player]", BasicCommand { src, args ->
            val sp = src.sender
            if (sp is Player && !sp.isOp) { sp.sendMessage("Op only."); return@BasicCommand }
            val n = (args.getOrNull(0)?.toIntOrNull() ?: 1).coerceIn(1, 16)
            val t = if (args.size > 1) Bukkit.getPlayerExact(args[1]) else src.executor as? Player
            if (t == null) { sp.sendMessage("Usage: givegoldenegg [amount] <player>"); return@BasicCommand }
            val it = egg()
            it.amount = n
            t.inventory.addItem(it)
        })
    }
}
