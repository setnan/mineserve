package dev.etnan.creator;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.type.Door;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * Magic Wand: a craftable wand (blaze rods, diamonds, eye of ender) with spells chosen by /wand <spell> (alias /wa).
 * Right-click casts, sneak + right-click opens the spell grid (most used first), sneak + scroll steps through the spells. The tip colour follows the spell
 * (custom_model_data strings "magic_wand" + spell name, models in resourcepack-extra from wand_pack.py).
 * Wands from the old Skaper plugin (Norwegian spell names, skaper:stav keys) are converted on join.
 */
final class Wand implements Listener {
    private final JavaPlugin plugin;
    private final NamespacedKey tag, modeKey, recipeKey, lampKey, cloneKey, helperKey, biomeKey;
    private final WandNature nature = new WandNature();
    private final Possession possession;
    private final Apport apport;
    private final NamespacedKey apportKey, riftKey, rewindKey;
    private Rewind rewinder;
    private final Rift rift;
    private Statue statue;
    private final NamespacedKey statueKey, elementKey;
    private final NamespacedKey skinKey;
    private MobSkin mobSkin;
    private MobFun mobFun;
    private Elementals elementals;
    private final Soar soar;
    private MobEgg mobEgg;
    private Pocket pocket;
    private Transform transform;
    private final NamespacedKey itemKey, treeKey, landKey;
    private Landform landform;
    private final WaterMagic water = new WaterMagic();
    private final NamespacedKey fallKey, radiusKey, seasonKey, bridgeKey;
    private Terrain terrain;
    private Wonders wonders;
    private SpellMenu spellMenu;
    private final Clones clones;
    private final WandMobs mobs;
    private static final NamespacedKey OLD_TAG = new NamespacedKey("skaper", "stav"), OLD_MODE = new NamespacedKey("skaper", "stav_modus"),
            OLD_LAMP = new NamespacedKey("skaper", "stav_lykt"), OLD_CLONE = new NamespacedKey("skaper", "stav_klon");

    /** spell -> [description] (no cooldowns: every spell can be cast as often as you like) */
    private static final Map<String, Object[]> SPELLS = new LinkedHashMap<>();
    static {
        sp("floor", "Floor or ceiling inside the frame (the block in your off hand)");
        sp("wall", "Extends the surface you point at with the same block (up to 64)");
        sp("sow", "Sows 5×5 with seeds from your inventory");
        sp("friendly", "Turns a monster into a friendly animal");
        sp("hostile", "Turns an animal into a monster");
        sp("variant", "Next look of the animal you point at: sheep colour, cat, wolf, horse, parrot, frog, axolotl, cow, pig, chicken …");
        sp("gold", "Turns a chicken into a Golden Chicken (lays golden eggs)");
        sp("zombify", "Villager <-> zombie villager (cured by you = cheap trades), piglin <-> zombified piglin, hoglin <-> zoglin, horse <-> zombie horse, zombie -> villager");
        sp("tame", "Tames a wolf, cat, parrot, horse, llama, fox or ocelot at once");
        sp("ally", "The mob fights monsters for you for 60 s and never hurts players");
        sp("pet", "Any mob becomes your faithful pet: it follows you everywhere and fights for you with its own strengths (cast again to let it go)");
        sp("ride", "You ride the mob: WASD to steer, space = jump/up, sneak = off. Flying mobs fly where you look");
        sp("outfit", "Gives the villager you point at the next look (plains, desert, jungle, savanna, snow, swamp, taiga)");
        sp("big", "Makes what you point at bigger (up to 3×): more health, hits harder, drops and gives more (a giant sheep gives lots of wool)");
        sp("small", "Makes what you point at smaller (down to ¼): less health, weaker hits, drops and gives less");
        sp("normal", "Gives what you point at its normal size again (after big or small); at nothing: you");
        sp("blink", "Teleports you up to 15 blocks forward");
        sp("lift", "What you point at floats up");
        sp("fetch", "Pulls what you point at to you");
        sp("freeze", "What you point at stands completely still for 10 s");
        sp("disarm", "The monster drops what it is holding");
        sp("shield", "A shield around you for 10 s");
        sp("duplicate", "Doubles what you point at: a mob, an item on the ground, a whole tree or a block (/wand undo for blocks and trees)");
        sp("guardian", "Summons an iron golem that guards you for 60 s");
        sp("invisible", "Invisible for 30 s");
        sp("apport", "Sends the mob you point at to a place you saved: /wa apport set <name>, /wa apport <name>, /wa apport list");
        sp("possess", "Take over the mob you point at and be it: monsters and animals take you for one of their own. Cast again to leave it; if you die, you are yourself again");
        sp("light", "Turns the wand's lantern off or on (glows while you hold the wand)");
        sp("radar", "Monsters within 32 blocks glow through walls");
        sp("reveal", "Players within 100 blocks glow through walls");
        sp("open", "Opens or closes doors and trapdoors, iron ones too");
        sp("water", "Water where you point");
        sp("fire", "Fire where you point");
        sp("repair", "Repairs what you hold in your off hand");
        sp("day", "Turns night into day, and day into night");
        sp("item", "The mob you point at becomes a heap of the item you choose, more the bigger it is (/wa item <item>)");
        sp("tree", "The mob you point at becomes a tree and sleeps in it; cast at the tree to wake it (/wa tree <kind|auto>)");
        sp("land", "The mob you point at becomes a hill (earth), a mountain (stone) or a lake (water), as big as it is (/wa land <kind>)");
        sp("drain", "Takes away the water (or lava) you point at, all that hangs together within 48 blocks: lakes, rivers, the sea");
        sp("flood", "Fills the hole you point at with water up to its rim (or up to the side you point at); else one bucket");
        sp("waterfall", "A great waterfall (or lava fall) down the mountain or hill you point at, far away too (/wa waterfall <water|lava> [width])");
        sp("flatten", "Flattens the ground you point at into a round plot at that height, hills and trees cut away, holes filled (/wa radius <n>)");
        sp("canyon", "A long, deep canyon with a river in the bottom, from where you point, the way you look");
        sp("cave", "A winding cave into the mountain you point at, with dripstone, glow lichen and some ore");
        sp("crater", "A meteor strikes where you point: a crater with a rim, burnt ground and rare blocks (/wa radius <n>)");
        sp("river", "Cast where a river begins, then where it ends: a winding river with sand banks between");
        sp("island", "A floating island with a tree rises above where you point (/wa radius <n>)");
        sp("volcano", "A volcano with a lava lake, lava running down and smoke (/wa radius <n>: half its size)");
        sp("erode", "Makes what you point at old: mossy and cracked bricks, worn rock, vines, grass (/wa radius <n>)");
        sp("season", "Winter (snow and ice) or spring (melting, grass and flowers) where you point (/wa season <winter|spring>)");
        sp("ore", "The stone around what you point at gets ore, rarer deeper down (/wa radius <n>)");
        sp("raise", "The ground you point at rises 2 blocks, softly to the edge; cast again for more (/wa radius <n>)");
        sp("lower", "The ground you point at sinks 2 blocks, softly to the edge; cast again for more (/wa radius <n>)");
        sp("bridge", "Stand at the edge and point at the other side: an arched bridge with railing and lanterns (/wa bridge <stone|wood>)");
        sp("split", "Point at a mountain: a narrow path right through it. Point at water: it parts for 10 s so you can walk across");
        sp("storm", "Lightning where you point and a short storm around it (/wa radius <n>)");
        sp("aurora", "Northern lights over you for two minutes");
        sp("stairs", "Point at a mountainside: a staircase cut up into it, with torches");
        sp("roof", "Point at the wall of a house: a gable roof of stairs of the same wood or stone, with overhang and gable ends");
        sp("path", "Point far away: a path from you to there that follows the land, with steps, plank bridges and lanterns");
        sp("cozy", "Point into a dark cave or bare room: a home, different each time and after its size: lights, furniture, beds, a garden and a tree (/wa radius <n>, at least 12)");
        sp("harvest", "Ripe crops around you are picked and planted again, berries, melons, pumpkins, cane: all into your inventory (/wa radius <n>)");
        sp("pocket", "Point at a place: it shrinks into your pocket, houses, chests and animals too (/wa radius <n>). Right-click the ground with the pocket to set it up there");
        sp("forest", "A whole forest fit for the biome, twice the radius (/wa radius <n>)");
        sp("garden", "A fenced garden with rows of crops, water, a path and a gate (/wa radius <n>)");
        sp("reef", "Point at the sea floor: a coral reef with fans, pickles, kelp and tropical fish (/wa radius <n>)");
        sp("meadow", "Flowers, tall grass and beehives with bees (/wa radius <n>)");
        sp("gravity", "Everything natural where you point falls like sand: mountains slide down. No undo (/wa radius <n>)");
        sp("antigravity", "The ground where you point comes loose and rises slowly, and stays floating; mobs float up with it (/wa radius <n>)");
        sp("rewind", "Turns time back where you point: all the wand changed there in the last hour (/wa rewind 10m|1h|1d|1w, /wa radius <n>) goes back to how it was");
        sp("time", "A hundred years go by: crops ripe, saplings trees, bricks weathered, young animals grown (/wa radius <n>)");
        sp("glow", "Soft invisible lights on the ground where you point (/wa radius <n>); unglow puts them out");
        sp("unglow", "Puts out the invisible lights where you point (/wa radius <n>)");
        sp("herd", "Point at an animal: its kind nearby follows you. Then point at a place: they go there");
        sp("warm", "It gets warm where you point: snow and ice melt, the biome loses its snow. Further away covers more");
        sp("cold", "It gets cold where you point: water freezes, snow settles, the biome turns snowy. Further away covers more");
        sp("egg", "The mob you point at becomes a spawn egg to pick up; right-click a block with it to let that very mob out");
        sp("soar", "Fly as with an elytra: right-click shoots you where you look like a rocket, glide and steer by looking, sneak to drop");
        sp("element", "Turns the mob you point at into water, fire, wood, ice, earth or air, with the powers of it (/wa element <kind>); again to undo");
        sp("scare", "Every mob that can see you is scared stiff of you and runs for its life for 15 s");
        sp("dance", "The mobs around you dance for 12 s: they spin, hop and the notes fly");
        sp("conga", "The mobs around you line up behind you and follow you in a long line for 30 s");
        sp("pinata", "The mob you point at floats up, spins and goes POFF in confetti; what it drops lies scattered on the ground");
        sp("bounce", "The mobs around you bounce like rubber balls for 10 s");
        sp("skin", "The mob you point at looks like a person with a skin, and goes on being itself (/wa skin <name>); again to take it off");
        sp("statue", "Turns the mob you point at into a statue of stone, gold, ice … (/wa statue <block>); cast it on a statue to wake it");
        sp("home", "Opens a way home for 2 s: walk through and you are at your home in this world, where most of the chests you placed here stand (or your bed here)");
        sp("rift", "Opens a window to the nether, the end, Haven or the overworld for 5 s: walk through (/wa rift <place>)");
        sp("biome", "The land where you point becomes a biome: colours, ground and plants (/wa biome <name>)");
        sp("grow", "Plants, flowers and trees grow where you point, as the biome has them; crops ripen, saplings become trees");
    }

    /** Norwegian spell names stored on wands from the old Skaper plugin. */
    private static final Map<String, String> OLD_SPELLS = Map.ofEntries(
            Map.entry("flate", "floor"), Map.entry("vegg", "wall"), Map.entry("så", "sow"), Map.entry("snill", "friendly"),
            Map.entry("slem", "hostile"), Map.entry("stor", "big"), Map.entry("liten", "small"), Map.entry("løft", "lift"),
            Map.entry("hent", "fetch"), Map.entry("frys", "freeze"), Map.entry("avvæpne", "disarm"), Map.entry("skjold", "shield"),
            Map.entry("klon", "duplicate"), Map.entry("vokter", "guardian"), Map.entry("usynlig", "invisible"), Map.entry("lys", "light"),
            Map.entry("avslør", "reveal"), Map.entry("åpne", "open"), Map.entry("vann", "water"), Map.entry("ild", "fire"),
            Map.entry("reparer", "repair"), Map.entry("dag", "day"));

    private static void sp(String k, String d) { SPELLS.put(k, new Object[]{d}); }

    private static final List<org.bukkit.entity.Villager.Type> OUTFITS = List.of(org.bukkit.entity.Villager.Type.PLAINS,
            org.bukkit.entity.Villager.Type.DESERT, org.bukkit.entity.Villager.Type.JUNGLE, org.bukkit.entity.Villager.Type.SAVANNA,
            org.bukkit.entity.Villager.Type.SNOW, org.bukkit.entity.Villager.Type.SWAMP, org.bukkit.entity.Villager.Type.TAIGA);
    private static final List<String> OUTFIT_NAMES = List.of("plains", "desert", "jungle", "savanna", "snow", "swamp", "taiga");

    // monster -> friendly and back
    private static final Map<String, String> NICE = new HashMap<>(), MEAN = new HashMap<>();
    static {
        for (String[] p : new String[][]{{"zombie", "villager"}, {"zombie_villager", "villager"}, {"husk", "villager"}, {"drowned", "dolphin"},
                {"creeper", "pig"}, {"skeleton", "sheep"}, {"stray", "sheep"}, {"bogged", "sheep"}, {"wither_skeleton", "sheep"},
                {"spider", "cat"}, {"cave_spider", "cat"}, {"witch", "villager"}, {"pillager", "villager"}, {"vindicator", "villager"},
                {"evoker", "villager"}, {"slime", "frog"}, {"magma_cube", "frog"}, {"phantom", "parrot"}, {"enderman", "allay"},
                {"blaze", "chicken"}, {"ghast", "happy_ghast"}, {"silverfish", "rabbit"}, {"endermite", "rabbit"}, {"guardian", "squid"},
                {"hoglin", "pig"}, {"zoglin", "pig"}, {"piglin_brute", "pig"}, {"zombified_piglin", "pig"}, {"breeze", "allay"}, {"vex", "allay"}})
            NICE.put(p[0], p[1]);
        for (String[] p : new String[][]{{"pig", "creeper"}, {"sheep", "skeleton"}, {"cow", "zombie"}, {"mooshroom", "zombie"},
                {"chicken", "blaze"}, {"villager", "zombie_villager"}, {"cat", "spider"}, {"rabbit", "silverfish"}, {"squid", "guardian"},
                {"frog", "slime"}, {"parrot", "phantom"}, {"allay", "vex"}, {"dolphin", "drowned"}, {"horse", "zombie_horse"},
                {"goat", "ravager"}, {"fox", "spider"}, {"happy_ghast", "ghast"}, {"wandering_trader", "witch"}, {"iron_golem", "ravager"}})
            MEAN.put(p[0], p[1]);
    }

    private static final Set<EntityType> BOSSES = Set.of(EntityType.ENDER_DRAGON, EntityType.WITHER, EntityType.WARDEN, EntityType.ELDER_GUARDIAN);

    private final Map<UUID, List<Object[]>> undo = new HashMap<>();          // [Block, BlockData]
    private final Map<UUID, Long> lightUntil = new HashMap<>();
    private final Map<UUID, Block> lightAt = new HashMap<>();

    Wand(JavaPlugin plugin) {
        this.plugin = plugin;
        tag = new NamespacedKey(plugin, "wand");
        modeKey = new NamespacedKey(plugin, "wand_mode");
        lampKey = new NamespacedKey(plugin, "wand_light");
        cloneKey = new NamespacedKey(plugin, "wand_clone");          // only removed from old wands now
        helperKey = new NamespacedKey(plugin, "helper_owner");       // set by Helper on its wolf and figure
        biomeKey = new NamespacedKey(plugin, "wand_biome");          // the biome the biome spell makes
        clones = new Clones(plugin);
        Bukkit.getPluginManager().registerEvents(clones, plugin);
        possession = new Possession(plugin);
        apport = new Apport(plugin);
        rift = new Rift(plugin);
        rewinder = new Rewind(plugin);
        Bukkit.getPluginManager().registerEvents(rewinder, plugin);
        Bukkit.getPluginManager().registerEvents(rift, plugin);
        soar = new Soar(plugin, pl -> isWand(pl.getInventory().getItemInMainHand()));
        Bukkit.getPluginManager().registerEvents(soar, plugin);
        skinKey = new NamespacedKey(plugin, "wand_skin");             // the skin mobs get
        statueKey = new NamespacedKey(plugin, "wand_statue");        // the block statues are made of
        elementKey = new NamespacedKey(plugin, "wand_element");      // what the element spell makes
        itemKey = new NamespacedKey(plugin, "wand_item");            // what the item spell makes
        treeKey = new NamespacedKey(plugin, "wand_tree");            // what tree the tree spell makes
        landKey = new NamespacedKey(plugin, "wand_land");            // what the land spell makes
        radiusKey = new NamespacedKey(plugin, "wand_radius");        // how big the terrain spells are
        seasonKey = new NamespacedKey(plugin, "wand_season");
        bridgeKey = new NamespacedKey(plugin, "wand_bridge");
        fallKey = new NamespacedKey(plugin, "wand_fall");            // "water:9": what the waterfall spell pours, how wide
        rewindKey = new NamespacedKey(plugin, "wand_rewind");        // how far back rewind goes
        riftKey = new NamespacedKey(plugin, "wand_rift");            // where the rift spell opens to
        apportKey = new NamespacedKey(plugin, "wand_apport");       // the place the apport spell sends to
        Bukkit.getPluginManager().registerEvents(possession, plugin);
        mobs = new WandMobs(plugin);
        statue = new Statue(plugin, mobs::petLoaded);
        Bukkit.getPluginManager().registerEvents(statue, plugin);
        mobEgg = new MobEgg(plugin, mobs::petLoaded);
        transform = new Transform(plugin, mobs::petLoaded);
        landform = new Landform(plugin, mobs::petLoaded);
        terrain = new Terrain(plugin);
        wonders = new Wonders(plugin, terrain);
        pocket = new Pocket(plugin, terrain);
        mobSkin = new MobSkin(plugin);
        mobFun = new MobFun(plugin, e -> possession.isBody(e) || statue.isPart(e) || mobSkin.isFigure(e));
        Bukkit.getPluginManager().registerEvents(mobFun, plugin);
        Bukkit.getPluginManager().registerEvents(mobSkin, plugin);
        Bukkit.getPluginManager().registerEvents(pocket, plugin);
        Bukkit.getPluginManager().registerEvents(mobEgg, plugin);
        spellMenu = new SpellMenu(() -> {
            Map<String, String> m = new LinkedHashMap<>();
            SPELLS.forEach((k, v) -> m.put(k, (String) v[0]));
            return m;
        }, pl -> { ItemStack h = pl.getInventory().getItemInMainHand(); return isWand(h) ? modeOf(h) : null; }, (pl, sp) -> { choose(pl, sp); return kotlin.Unit.INSTANCE; }, this::usesOf,
                this::optionsFor, (pl, sp, args) -> {
                    if (!isWand(pl.getInventory().getItemInMainHand())) { pl.sendMessage("Hold the wand to choose."); return kotlin.Unit.INSTANCE; }
                    setMode(pl.getInventory().getItemInMainHand(), sp);
                    pl.performCommand("wand " + args);
                    return kotlin.Unit.INSTANCE;
                }, new NamespacedKey(plugin, "wand_stars"));
        Bukkit.getPluginManager().registerEvents(spellMenu, plugin);
        elementals = new Elementals(plugin, statue);
        Bukkit.getPluginManager().registerEvents(elementals, plugin);
        Bukkit.getPluginManager().registerEvents(mobs, plugin);
        recipeKey = new NamespacedKey(plugin, "magic_wand");
        ShapedRecipe r = new ShapedRecipe(recipeKey, item("floor"));
        r.shape(" DE", " BD", "B  ");
        r.setIngredient('E', Material.ENDER_EYE);
        r.setIngredient('D', Material.DIAMOND);
        r.setIngredient('B', Material.BLAZE_ROD);
        Bukkit.removeRecipe(recipeKey);
        Bukkit.addRecipe(r);
        for (Player p : Pure.players()) p.discoverRecipe(recipeKey);
        Bukkit.getScheduler().runTaskTimer(plugin, this::lightTick, 20L, 5L);
    }

    // --- Item ---------------------------------------------------------------------------------------

    ItemStack item(String mode) {
        ItemStack it = new ItemStack(Material.BLAZE_ROD);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text("Magic Wand", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        m.setEnchantmentGlintOverride(false);
        m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        setMode(it, mode);
        return it;
    }

    private void setMode(ItemStack it, String mode) {
        ItemMeta m = it.getItemMeta();
        m.getPersistentDataContainer().set(modeKey, PersistentDataType.STRING, mode);
        CustomModelDataComponent c = m.getCustomModelDataComponent();
        c.setStrings(List.of("magic_wand", ascii(mode)));
        m.setItemModel(null);
        m.setCustomModelDataComponent(c);
        String place = m.getPersistentDataContainer().get(apportKey, PersistentDataType.STRING);
        String to = m.getPersistentDataContainer().getOrDefault(riftKey, PersistentDataType.STRING, "nether");
        String stone = m.getPersistentDataContainer().getOrDefault(statueKey, PersistentDataType.STRING, Statue.DEFAULT);
        String skn = m.getPersistentDataContainer().getOrDefault(skinKey, PersistentDataType.STRING, MobSkin.DEFAULT);
        String elem = m.getPersistentDataContainer().getOrDefault(elementKey, PersistentDataType.STRING, Elementals.DEFAULT);
        String itm = m.getPersistentDataContainer().getOrDefault(itemKey, PersistentDataType.STRING, Transform.DEFAULT_ITEM);
        String tre = m.getPersistentDataContainer().getOrDefault(treeKey, PersistentDataType.STRING, "auto");
        String lnd = m.getPersistentDataContainer().getOrDefault(landKey, PersistentDataType.STRING, Landform.DEFAULT);
        String fall = m.getPersistentDataContainer().getOrDefault(fallKey, PersistentDataType.STRING, "water:9");
        int rad = m.getPersistentDataContainer().getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS);
        String sea = m.getPersistentDataContainer().getOrDefault(seasonKey, PersistentDataType.STRING, "winter");
        String brg = m.getPersistentDataContainer().getOrDefault(bridgeKey, PersistentDataType.STRING, "stone");
        String shown = mode.equals("season") ? mode + " (" + sea + ", radius " + rad + ")" : mode.equals("bridge") ? mode + " (" + brg + ")"
                : Terrain.Companion.getSIZED().contains(mode) || Wonders.Companion.getSIZED().contains(mode) ? mode + " (radius " + rad + ")" : mode.equals("waterfall") ? mode + " (" + fall.replace(":", ", ") + " wide)" : mode.equals("land") ? mode + " (" + lnd + ")" : mode.equals("item") ? mode + " (" + itm + ")" : mode.equals("tree") ? mode + " (" + tre + ")" : mode.equals("element") ? mode + " (" + elem + ")" : mode.equals("statue") ? mode + " (" + stone + ")" : mode.equals("skin") ? mode + " (" + skn + ")" : mode.equals("rift") ? mode + " (" + to + ")" : mode.equals("biome") ? mode + " (" + biomeOf(m) + ")" : mode.equals("apport") ? mode + " (" + (place == null ? "no place chosen" : place) + ")" : mode;
        m.lore(List.of(
                Component.text("Spell: " + shown, NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false),
                Component.text((String) SPELLS.get(mode)[0], NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                Component.text("Right-click: cast · Sneak + scroll: change spell · /wa <spell>", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)));
        it.setItemMeta(m);
    }

    /** /wa apport [set|delete <name> | list | <name>]: the places the apport spell sends mobs to. */
    private void apportCommand(Player p, ItemStack w, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        String name = null;
        switch (sub) {
            case "": apport.list(p); break;
            case "list": apport.list(p); return;
            case "delete":
                if (args.length < 3) { p.sendMessage("Usage: /wa apport delete <name>"); return; }
                apport.delete(p, args[2]);
                return;
            case "set":
                if (args.length < 3) { p.sendMessage("Usage: /wa apport set <name> (saves where you stand)"); return; }
                if (!apport.save(p, args[2])) return;
                name = args[2].toLowerCase(Locale.ROOT);
                break;
            default:
                if (apport.place(p, sub) == null) { p.sendMessage("You have no place \"" + sub + "\". /wa apport set " + sub + " saves where you stand."); return; }
                name = sub;
        }
        if (name != null) {
            ItemMeta m = w.getItemMeta();
            m.getPersistentDataContainer().set(apportKey, PersistentDataType.STRING, name);
            w.setItemMeta(m);
        }
        setMode(w, "apport");
        if (name != null) p.sendActionBar(Component.text("Magic Wand: apport to " + name, NamedTextColor.GOLD));
    }

    private String biomeOf(ItemMeta m) {
        String b = m.getPersistentDataContainer().get(biomeKey, PersistentDataType.STRING);
        return b != null && nature.biome(b) != null ? b : WandNature.DEFAULT_BIOME;
    }

    /** Lower-case ASCII form of a name, used for model strings and command matching. */
    static String ascii(String s) {
        return s.toLowerCase(Locale.ROOT).replace("å", "a").replace("ø", "o").replace("æ", "ae");
    }

    private boolean isWand(ItemStack it) {
        if (it == null || it.getType() != Material.BLAZE_ROD || !it.hasItemMeta()) return false;
        var pdc = it.getItemMeta().getPersistentDataContainer();
        return pdc.has(tag, PersistentDataType.BYTE) || pdc.has(OLD_TAG, PersistentDataType.BYTE);
    }

    private String modeOf(ItemStack it) {
        var pdc = it.getItemMeta().getPersistentDataContainer();
        String m = pdc.get(modeKey, PersistentDataType.STRING);
        if (m == null) { String old = pdc.get(OLD_MODE, PersistentDataType.STRING); if (old != null) m = OLD_SPELLS.get(old); }
        return m != null && SPELLS.containsKey(m) ? m : "floor";
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        e.getPlayer().discoverRecipe(recipeKey);
        for (ItemStack it : e.getPlayer().getInventory().getContents()) migrate(it);
        for (ItemStack it : e.getPlayer().getEnderChest().getContents()) migrate(it);
    }

    /** Converts wands from the old Skaper plugin (skaper:stav* keys, Norwegian spell, item_model) to the new keys and look. */
    private void migrate(ItemStack it) {
        if (!isWand(it)) return;
        ItemMeta m = it.getItemMeta();
        var pdc = m.getPersistentDataContainer();
        boolean old = pdc.has(OLD_TAG, PersistentDataType.BYTE);
        if (!old && !m.hasItemModel()) return;
        String mode = modeOf(it);
        if (old) {
            if (pdc.has(OLD_LAMP, PersistentDataType.BYTE)) pdc.set(lampKey, PersistentDataType.BYTE, (byte) 1);
            for (NamespacedKey k : List.of(OLD_TAG, OLD_MODE, OLD_LAMP, OLD_CLONE)) pdc.remove(k);
            pdc.set(tag, PersistentDataType.BYTE, (byte) 1);
            m.displayName(Component.text("Magic Wand", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        }
        m.setItemModel(null);
        it.setItemMeta(m);
        setMode(it, mode);
    }

    // --- Commands -----------------------------------------------------------------------------------

    void register(Commands r) {
        BasicCommand cmd = new BasicCommand() {
            @Override
            public void execute(CommandSourceStack src, String[] args) {
                if (args.length >= 1 && args[0].equalsIgnoreCase("give")) { give(src, args.length > 1 ? args[1] : null); return; }
                if (!(src.getExecutor() instanceof Player p)) { src.getSender().sendMessage("Must be run by a player"); return; }
                if (args.length >= 1 && args[0].equalsIgnoreCase("undo")) { undo(p); return; }
                if (args.length >= 1 && args[0].equalsIgnoreCase("menu")) {
                    if (!isWand(p.getInventory().getItemInMainHand())) { p.sendMessage("Hold the wand first."); return; }
                    spellMenu.open(p); return;
                }
                ItemStack w = p.getInventory().getItemInMainHand();
                if (args.length == 0 || !isWand(w)) {
                    if (!isWand(w)) p.sendMessage("Hold the Magic Wand in your hand. Recipe: _ diamond eye_of_ender / _ blaze_rod diamond / blaze_rod _ _.");
                    StringBuilder sb = new StringBuilder("Spells:");
                    for (var e : SPELLS.entrySet()) sb.append("\n  ").append(e.getKey()).append(" – ").append(e.getValue()[0]);
                    sb.append("\n  undo – undoes the last floor, wall, duplicate, biome or grow");
                    p.sendMessage(sb.toString());
                    return;
                }
                if (args.length >= 2 && args[0].equalsIgnoreCase("light")) {
                    String v = args[1].toLowerCase(Locale.ROOT);
                    if (v.equals("off") || v.equals("on")) { setLamp(p, w, v.equals("on")); return; }
                }
                if (args[0].equalsIgnoreCase("apport")) { apportCommand(p, w, args); return; }
                if (args[0].equalsIgnoreCase("radius") && args.length >= 2) {
                    int n;
                    try { n = Math.max(3, Math.min(24, Integer.parseInt(args[1]))); } catch (NumberFormatException ex) { p.sendMessage("The radius is a number, 3 to 24"); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(radiusKey, PersistentDataType.INTEGER, n);
                    w.setItemMeta(m);
                    setMode(w, modeOf(w));
                    p.sendActionBar(Component.text("Magic Wand: terrain radius " + n, NamedTextColor.GOLD));
                    return;
                }
                if ((args[0].equalsIgnoreCase("season") || args[0].equalsIgnoreCase("bridge")) && args.length >= 2) {
                    boolean isSeason = args[0].equalsIgnoreCase("season");
                    String k = args[1].toLowerCase(Locale.ROOT);
                    if (!(isSeason ? Terrain.Companion.getSEASONS() : Terrain.Companion.getBRIDGES()).contains(k)) {
                        p.sendMessage(isSeason ? "Seasons: winter, spring" : "Bridges: stone, wood"); return;
                    }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(isSeason ? seasonKey : bridgeKey, PersistentDataType.STRING, k);
                    w.setItemMeta(m);
                    setMode(w, isSeason ? "season" : "bridge");
                    p.sendActionBar(Component.text("Magic Wand: " + (isSeason ? k : k + " bridges"), NamedTextColor.GOLD));
                    return;
                }
                if (args[0].equalsIgnoreCase("waterfall") && args.length >= 2) {
                    String k = args[1].toLowerCase(Locale.ROOT);
                    if (!k.equals("water") && !k.equals("lava")) { p.sendMessage("Usage: /wa waterfall <water|lava> [width 1-32]"); return; }
                    int wd = 9;
                    if (args.length >= 3) try { wd = Math.max(1, Math.min(32, Integer.parseInt(args[2]))); } catch (NumberFormatException ex) { p.sendMessage("The width is a number, 1 to 32"); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(fallKey, PersistentDataType.STRING, k + ":" + wd);
                    w.setItemMeta(m);
                    setMode(w, "waterfall");
                    p.sendActionBar(Component.text("Magic Wand: " + (k.equals("lava") ? "lava falls " : "waterfalls ") + wd + " wide", NamedTextColor.GOLD));
                    return;
                }
                if (args[0].equalsIgnoreCase("land") && args.length >= 2) {
                    String k = args[1].toLowerCase(Locale.ROOT);
                    if (!Landform.Companion.getKINDS().contains(k)) { p.sendMessage("Land: earth (a hill), stone (a mountain), water (a lake)"); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(landKey, PersistentDataType.STRING, k);
                    w.setItemMeta(m);
                    setMode(w, "land");
                    p.sendActionBar(Component.text("Magic Wand: mobs into " + (k.equals("earth") ? "hills" : k.equals("stone") ? "mountains" : "lakes"), NamedTextColor.GOLD));
                    return;
                }
                if ((args[0].equalsIgnoreCase("item") || args[0].equalsIgnoreCase("tree")) && args.length >= 2) {
                    boolean isItem = args[0].equalsIgnoreCase("item");
                    String v = args[1].toLowerCase(Locale.ROOT).replace("minecraft:", "");
                    if (isItem ? Transform.Companion.item(v) == null : !Transform.Companion.getTREES().contains(v)) {
                        p.sendMessage(isItem ? "\"" + args[1] + "\" is not an item. Press Tab for suggestions." : "Trees: " + String.join(", ", Transform.Companion.getTREES()));
                        return;
                    }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(isItem ? itemKey : treeKey, PersistentDataType.STRING, v);
                    w.setItemMeta(m);
                    setMode(w, isItem ? "item" : "tree");
                    p.sendActionBar(Component.text("Magic Wand: " + (isItem ? "mobs into " : "mobs into trees: ") + v.replace('_', ' '), NamedTextColor.GOLD));
                    return;
                }
                if (args[0].equalsIgnoreCase("element") && args.length >= 2) {
                    String k = args[1].toLowerCase(Locale.ROOT);
                    if (!Elementals.Companion.getKINDS().contains(k)) { p.sendMessage("Elements: " + String.join(", ", Elementals.Companion.getKINDS())); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(elementKey, PersistentDataType.STRING, k);
                    w.setItemMeta(m);
                    setMode(w, "element");
                    p.sendActionBar(Component.text("Magic Wand: " + k + " elementals", NamedTextColor.GOLD));
                    return;
                }
                if (args[0].equalsIgnoreCase("skin") && args.length >= 2) {
                    String k = args[1];
                    String found = null;
                    for (String n : mobSkin.names()) if (n.equalsIgnoreCase(k)) found = n;
                    if (found == null) { p.sendMessage("No skin called \"" + k + "\". Press Tab for the skins (from skins/ and the players online)."); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(skinKey, PersistentDataType.STRING, found);
                    w.setItemMeta(m);
                    setMode(w, "skin");
                    p.sendActionBar(Component.text("Magic Wand: mobs get the skin " + found, NamedTextColor.GOLD));
                    return;
                }
                if (args[0].equalsIgnoreCase("statue") && args.length >= 2) {
                    String b = args[1].toLowerCase(Locale.ROOT).replace("minecraft:", "");
                    if (Statue.Companion.material(b) == null) { p.sendMessage("\"" + args[1] + "\" is not a block a statue can be made of. Press Tab for suggestions."); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(statueKey, PersistentDataType.STRING, b);
                    w.setItemMeta(m);
                    setMode(w, "statue");
                    p.sendActionBar(Component.text("Magic Wand: statues of " + b.replace('_', ' '), NamedTextColor.GOLD));
                    return;
                }
                if (args[0].equalsIgnoreCase("rewind") && args.length >= 2) {
                    String t = args[1].toLowerCase(Locale.ROOT);
                    if (!Rewind.Companion.getTIMES().containsKey(t)) { p.sendMessage("Rewind: " + String.join(", ", Rewind.Companion.getTIMES().keySet()) + " (10 minutes, an hour, a day, a week)"); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(rewindKey, PersistentDataType.STRING, t);
                    w.setItemMeta(m);
                    setMode(w, "rewind");
                    p.sendActionBar(Component.text("Magic Wand: rewind " + t, NamedTextColor.GOLD));
                    return;
                }
                if (args[0].equalsIgnoreCase("rift") && args.length >= 2) {
                    String place = args[1].toLowerCase(Locale.ROOT);
                    if (!Rift.Companion.getPLACES().contains(place)) { p.sendMessage("Rift to: " + String.join(", ", Rift.Companion.getPLACES())); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(riftKey, PersistentDataType.STRING, place);
                    w.setItemMeta(m);
                    setMode(w, "rift");
                    p.sendActionBar(Component.text("Magic Wand: rift to the " + place, NamedTextColor.GOLD));
                    return;
                }
                if (args[0].equalsIgnoreCase("biome") && args.length >= 2) {
                    if (nature.biome(args[1]) == null) { p.sendMessage("Unknown biome \"" + args[1] + "\". Press Tab for the list."); return; }
                    ItemMeta m = w.getItemMeta();
                    m.getPersistentDataContainer().set(biomeKey, PersistentDataType.STRING, args[1].toLowerCase(Locale.ROOT));
                    w.setItemMeta(m);
                    setMode(w, "biome");
                    p.sendActionBar(Component.text("Magic Wand: biome " + args[1].toLowerCase(Locale.ROOT), NamedTextColor.GOLD));
                    return;
                }
                String want = ascii(args[0]);
                String mode = SPELLS.containsKey(want) ? want : OLD_SPELLS.get(args[0].toLowerCase(Locale.ROOT));
                if (mode == null) for (var en : OLD_SPELLS.entrySet()) if (ascii(en.getKey()).equals(want)) mode = en.getValue();
                if (mode == null) { p.sendMessage("Unknown spell \"" + args[0] + "\". Press Tab for suggestions."); return; }
                setMode(w, mode);
                p.sendActionBar(Component.text("Magic Wand: " + mode, NamedTextColor.GOLD));
            }

            @Override
            public Collection<String> suggest(CommandSourceStack src, String[] args) {
                String q = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
                if (args.length >= 2 && args[0].equalsIgnoreCase("light")) return List.of("on", "off");
                if (args.length >= 2 && args[0].equalsIgnoreCase("apport") && src.getExecutor() instanceof Player ap) {
                    List<String> opts = new ArrayList<>();
                    if (args.length == 2) { opts.addAll(List.of("set", "delete", "list")); opts.addAll(apport.names(ap)); }
                    else if (args.length == 3 && args[1].equalsIgnoreCase("delete")) opts.addAll(apport.names(ap));
                    return opts.stream().filter(n -> n.startsWith(q)).toList();
                }
                if (args.length == 2 && args[0].equalsIgnoreCase("radius")) return List.of("3", "5", "8", "12", "16", "24");
                if (args.length == 2 && args[0].equalsIgnoreCase("season")) return Terrain.Companion.getSEASONS().stream().filter(n -> n.startsWith(q)).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("bridge")) return Terrain.Companion.getBRIDGES().stream().filter(n -> n.startsWith(q)).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("waterfall")) return List.of("water", "lava").stream().filter(n -> n.startsWith(q)).toList();
                if (args.length == 3 && args[0].equalsIgnoreCase("waterfall")) return List.of("5", "9", "15", "25", "32");
                if (args.length == 2 && args[0].equalsIgnoreCase("land")) return Landform.Companion.getKINDS().stream().filter(n -> n.startsWith(q)).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("item")) return Transform.Companion.getITEMS().stream().filter(n -> n.startsWith(q)).limit(200).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("tree")) return Transform.Companion.getTREES().stream().filter(n -> n.startsWith(q)).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("element")) return Elementals.Companion.getKINDS().stream().filter(n -> n.startsWith(q)).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("skin")) return mobSkin.names().stream().filter(n -> n.toLowerCase(Locale.ROOT).startsWith(q)).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("statue"))
                    return (q.isEmpty() ? Statue.Companion.getSUGGESTED() : Statue.Companion.getBLOCKS()).stream().filter(n -> n.startsWith(q)).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("rewind")) return Rewind.Companion.getTIMES().keySet().stream().filter(n -> n.startsWith(q)).toList();
                if (args.length == 2 && args[0].equalsIgnoreCase("rift")) return Rift.Companion.getPLACES().stream().filter(n -> n.startsWith(q)).toList();
                if (args.length >= 2 && args[0].equalsIgnoreCase("biome")) return nature.biomeNames().stream().filter(n -> n.startsWith(q)).toList();
                List<String> out = new ArrayList<>();
                for (String k : SPELLS.keySet()) if (k.startsWith(q)) out.add(k);
                if ("undo".startsWith(q)) out.add("undo");
                return out;
            }
        };
        r.register("wand", "The Magic Wand: /wand <spell>, /wand undo", List.of("wa"), cmd);
        r.register("clones", "Clones of you that do what you do: /clones <count> <seconds>, /clones off", (BasicCommand) new BasicCommand() {
            @Override
            public void execute(CommandSourceStack src, String[] args) {
                if (!(src.getExecutor() instanceof Player p)) { src.getSender().sendMessage("Must be run by a player"); return; }
                if (args.length >= 1 && args[0].equalsIgnoreCase("off")) { clones.dismiss(p, true); return; }
                int[] nt = parseClones(p, args);
                if (nt != null) clones.summon(p, nt[0], nt[1]);
            }

            @Override
            public Collection<String> suggest(CommandSourceStack src, String[] args) {
                return args.length <= 1 ? List.of("5", "10", "20", "off") : List.of("10", "40", "100", "300");
            }
        });
        r.register("givewand", "Gives you (or a player) a Magic Wand (op only)", (BasicCommand) (src, args) -> give(src, args.length > 0 ? args[0] : null));
    }

    /** Parses "<count> [t<secs>|<secs>]" (default 5 clones for 10 s); null after a usage message. */
    private int[] parseClones(Player p, String[] args) {
        int n = 5, t = 10, plain = 0;
        for (String arg : args) {
            String a = arg.toLowerCase(Locale.ROOT).replace("s", "");
            try {
                if (a.startsWith("t")) t = Integer.parseInt(a.substring(1));
                else if (plain++ == 0) n = Integer.parseInt(a);
                else t = Integer.parseInt(a);
            } catch (NumberFormatException ex) { p.sendMessage("Usage: /clones <count> <seconds>, e.g. /clones 10 100 (or /clones 10 t100)"); return null; }
        }
        return new int[]{Math.max(1, Math.min(Clones.MAX, n)), Math.max(1, Math.min(Clones.MAX_SECS, t))};
    }

    private void give(CommandSourceStack src, String name) {
        if (src.getSender() instanceof Player sp && !sp.isOp()) {
            sp.sendMessage("Only ops can give wands. Craft one: _ diamond eye_of_ender / _ blaze_rod diamond / blaze_rod _ _.");
            return;
        }
        Player t = name != null ? Bukkit.getPlayerExact(name) : src.getExecutor() instanceof Player p ? p : null;
        if (t == null) { src.getSender().sendMessage(name == null ? "Usage: givewand <player>" : "Could not find " + name); return; }
        t.getInventory().addItem(item("floor"));
        t.sendMessage("You got a Magic Wand! /wa <spell> chooses, right-click casts, sneak + right-click opens the spell grid, sneak + scroll steps.");
        if (!t.equals(src.getSender())) src.getSender().sendMessage("Gave " + t.getName() + " a Magic Wand.");
    }

    // --- Casting ------------------------------------------------------------------------------------

    /** The choices of a spell for the menu: [value, the /wa arguments that choose it, "1" if the wand in hand has it now]. */
    private List<String[]> optionsFor(Player p, String spell) {
        ItemStack h = p.getInventory().getItemInMainHand();
        var pdc = isWand(h) ? h.getItemMeta().getPersistentDataContainer() : null;
        java.util.function.BiFunction<NamespacedKey, String, String> now = (k, d) -> pdc == null ? d : pdc.getOrDefault(k, PersistentDataType.STRING, d);
        List<String[]> out = new ArrayList<>();
        java.util.function.BiConsumer<Collection<String>, String> each = (vals, cur) -> {
            for (String v : vals) out.add(new String[]{v, spell + " " + v, v.equals(cur) ? "1" : "0"});
        };
        switch (spell) {
            case "biome" -> each.accept(nature.biomeNames(), isWand(h) ? biomeOf(h.getItemMeta()) : "");
            case "item" -> each.accept(Transform.Companion.getITEMS(), now.apply(itemKey, Transform.DEFAULT_ITEM));
            case "tree" -> each.accept(Transform.Companion.getTREES(), now.apply(treeKey, "auto"));
            case "land" -> each.accept(Landform.Companion.getKINDS(), now.apply(landKey, Landform.DEFAULT));
            case "element" -> each.accept(Elementals.Companion.getKINDS(), now.apply(elementKey, Elementals.DEFAULT));
            case "rift" -> each.accept(rift.places(p.getWorld()), now.apply(riftKey, "nether"));
            case "rewind" -> each.accept(Rewind.Companion.getTIMES().keySet(), now.apply(rewindKey, Rewind.DEFAULT));
            case "apport" -> each.accept(apport.names(p), now.apply(apportKey, ""));
            case "season" -> each.accept(Terrain.Companion.getSEASONS(), now.apply(seasonKey, "winter"));
            case "bridge" -> each.accept(Terrain.Companion.getBRIDGES(), now.apply(bridgeKey, "stone"));
            case "skin" -> each.accept(mobSkin.names(), now.apply(skinKey, MobSkin.DEFAULT));
            case "statue" -> {
                List<String> all = new ArrayList<>(Statue.Companion.getSUGGESTED());
                for (String b : Statue.Companion.getBLOCKS()) if (!all.contains(b)) all.add(b);
                each.accept(all, now.apply(statueKey, Statue.DEFAULT));
            }
            case "waterfall" -> {
                String cur = now.apply(fallKey, "water:9");
                for (String f : List.of("water", "lava")) for (String wd : List.of("5", "9", "15", "25", "32"))
                    out.add(new String[]{f + " " + wd, "waterfall " + f + " " + wd, (f + ":" + wd).equals(cur) ? "1" : "0"});
            }
            default -> { }
        }
        if (Terrain.Companion.getSIZED().contains(spell) || Wonders.Companion.getSIZED().contains(spell)) {
            int r = pdc == null ? Terrain.DEFAULT_RADIUS : pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS);
            for (int n : new int[]{3, 5, 8, 12, 16, 20, 24}) out.add(new String[]{"radius " + n, "radius " + n, n == r ? "1" : "0"});
        }
        return out;
    }

    /** How often p has cast each spell, kept on the player ("floor=12;tree=3"). */
    private Map<String, Integer> usesOf(Player p) {
        Map<String, Integer> m = new HashMap<>();
        String s = p.getPersistentDataContainer().get(new NamespacedKey(plugin, "wand_uses"), PersistentDataType.STRING);
        if (s == null || s.isEmpty()) return m;
        for (String part : s.split(";")) {
            int i = part.indexOf('=');
            if (i > 0) try { m.put(part.substring(0, i), Integer.parseInt(part.substring(i + 1))); } catch (NumberFormatException ignored) { }
        }
        return m;
    }

    private void countUse(Player p, String spell) {
        Map<String, Integer> m = usesOf(p);
        m.merge(spell, 1, Integer::sum);
        StringBuilder b = new StringBuilder();
        m.forEach((k, v) -> { if (b.length() > 0) b.append(';'); b.append(k).append('=').append(v); });
        p.getPersistentDataContainer().set(new NamespacedKey(plugin, "wand_uses"), PersistentDataType.STRING, b.toString());
    }

    /** The spell menu chose a spell for the wand in hand. */
    private void choose(Player p, String spell) {
        ItemStack h = p.getInventory().getItemInMainHand();
        if (!isWand(h)) { p.sendMessage("Hold the wand to choose a spell."); return; }
        setMode(h, spell);
        p.sendActionBar(Component.text(spell.toUpperCase(Locale.ROOT), NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text(" – " + SPELLS.get(spell)[0], NamedTextColor.GOLD)));
        p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.5f);
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getHand() != EquipmentSlot.HAND || !isWand(e.getItem())) return;
        e.setCancelled(true);
        use(e.getPlayer(), e.getItem());
    }

    /** Right-clicking a mob up close (no air/block click then) casts too, so the wand works on helpers and animals next to you. */
    @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    public void onUseEntity(org.bukkit.event.player.PlayerInteractEntityEvent e) {
        ItemStack it = e.getPlayer().getInventory().getItemInMainHand();
        if (e.getHand() != EquipmentSlot.HAND || !isWand(it)) return;
        e.setCancelled(true);
        use(e.getPlayer(), it);
    }

    private void use(Player p, ItemStack w) {
        String mode = modeOf(w);
        if (p.isSneaking()) { spellMenu.open(p); return; }        // sneak + right-click: the spell grid
        tryCast(p, mode);
    }

    private final Map<UUID, Long> lastStep = new HashMap<>();

    /**
     * Moves the wand dir spells on (-1 = back) and shows "◀ before   SPELL   after ▶"; when the player stops for a
     * moment, the action bar shows what the spell does.
     */
    private void step(Player p, ItemStack w, int dir) {
        List<String> keys = new ArrayList<>(SPELLS.keySet());
        int n = keys.size();
        int i = Math.floorMod(keys.indexOf(modeOf(w)) + dir, n);
        String cur = keys.get(i);
        setMode(w, cur);
        p.sendActionBar(Component.text("◀ " + keys.get(Math.floorMod(i - 1, n)) + "   ", NamedTextColor.GRAY)
                .append(Component.text(cur.toUpperCase(Locale.ROOT), NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text("   " + keys.get((i + 1) % n) + " ▶", NamedTextColor.GRAY)));
        p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.5f, 1.2f + 0.8f * i / n);
        long at = System.currentTimeMillis();
        lastStep.put(p.getUniqueId(), at);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline() || lastStep.getOrDefault(p.getUniqueId(), 0L) != at) return;
            ItemStack h = p.getInventory().getItemInMainHand();
            if (isWand(h) && modeOf(h).equals(cur)) p.sendActionBar(Component.text(cur + " – " + SPELLS.get(cur)[0], NamedTextColor.GOLD));
        }, 16L);
    }

    /**
     * Sneak + scroll while holding the wand goes through the choices of its spell (down = next, up = back), or, for a
     * spell with no choices, changes the spell; the wand stays in hand.
     * While soaring, scroll without sneaking sets the speed (up = faster).
     */
    @EventHandler(ignoreCancelled = true)
    public void onScroll(org.bukkit.event.player.PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        boolean flying = soar.isSoaring(p);
        if (!p.isSneaking() && !flying) return;
        ItemStack w = p.getInventory().getItem(e.getPreviousSlot());
        if (!isWand(w)) return;
        int d = e.getNewSlot() - e.getPreviousSlot();
        if (d > 4) d -= 9; else if (d < -4) d += 9;             // 8 -> 0 is one step down, 0 -> 8 one step up
        if (Math.abs(d) != 1) return;                           // a number key, not the wheel: the slot changes as usual
        e.setCancelled(true);
        if (flying && !p.isSneaking()) soar.changeSpeed(p, d > 0 ? -1 : 1);   // soaring: wheel up = faster
        else if (!stepOption(p, w, d > 0 ? 1 : -1)) step(p, w, d > 0 ? 1 : -1);
    }

    /** Sneak + scroll on a spell with no choices: the spells of its part of the menu (Size: big, small, normal). */
    private boolean stepSibling(Player p, ItemStack w, String mode, int dir) {
        var sib = spellMenu.siblings(mode);
        if (sib == null || sib.getSecond().size() < 2) return false;
        List<String> list = sib.getSecond();
        int n = list.size();
        int i = Math.floorMod(list.indexOf(mode) + dir, n);
        String cur = list.get(i);
        setMode(w, cur);
        p.sendActionBar(Component.text(sib.getFirst() + ":  ", NamedTextColor.GRAY)
                .append(Component.text("◀ " + list.get(Math.floorMod(i - 1, n)) + "   ", NamedTextColor.GRAY))
                .append(Component.text(cur.toUpperCase(Locale.ROOT), NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text("   " + list.get((i + 1) % n) + " ▶", NamedTextColor.GRAY))
                .append(Component.text("   " + (i + 1) + "/" + n, NamedTextColor.DARK_GRAY)));
        p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.5f, 1.2f + 0.6f * i / n);
        return true;
    }

    /**
     * Sneak + scroll on a spell with choices goes through its choices (statue: the stones, skin: the skins, tree: the
     * trees …; a spell whose only choice is its size: the radius). False when the spell has none.
     */
    private boolean stepOption(Player p, ItemStack w, int dir) {
        String mode = modeOf(w);
        List<String[]> all = optionsFor(p, mode);
        List<String[]> opts = new ArrayList<>();
        for (String[] o : all) if (!o[0].startsWith("radius ")) opts.add(o);
        if (mode.equals("statue")) opts.removeIf(o -> !Statue.Companion.getSUGGESTED().contains(o[0]));
        if (opts.isEmpty()) opts = all;
        if (opts.isEmpty()) return stepSibling(p, w, mode, dir);
        int n = opts.size();
        int i = 0;
        for (int k = 0; k < n; k++) if ("1".equals(opts.get(k)[2])) { i = Math.floorMod(k + dir, n); break; }
        String[] o = opts.get(i);
        p.performCommand("wand " + o[1]);
        java.util.function.Function<String[], String> label = x -> x[0].replace('_', ' ');
        p.sendActionBar(Component.text(mode + ":  ", NamedTextColor.GRAY)
                .append(Component.text("◀ " + label.apply(opts.get(Math.floorMod(i - 1, n))) + "   ", NamedTextColor.GRAY))
                .append(Component.text(label.apply(o).toUpperCase(Locale.ROOT), NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text("   " + label.apply(opts.get((i + 1) % n)) + " ▶", NamedTextColor.GRAY))
                .append(Component.text("   " + (i + 1) + "/" + n, NamedTextColor.DARK_GRAY)));
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f + 0.6f * i / Math.max(1, n));
        return true;
    }

    /** Casts with effects and error handling (right-click and /clones). No cooldown. */
    private void tryCast(Player p, String mode) {
        boolean ok;
        try {
            ok = cast(p, mode);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("Magic Wand " + mode + ": " + ex);
            p.sendMessage("The spell failed.");
            ok = false;
        }
        if (ok) {
            countUse(p, mode);                                   // the menu puts the most used first
            Location eye = p.getEyeLocation();
            p.getWorld().spawnParticle(Particle.FLAME, eye.add(eye.getDirection().multiply(0.8)), 6, 0.1, 0.1, 0.1, 0.02);
            p.playSound(p.getLocation(), Sound.ENTITY_EVOKER_CAST_SPELL, 0.6f, 1.4f);
        }
    }

    private RayTraceResult blockHit(Player p, double range) {
        return p.rayTraceBlocks(range, FluidCollisionMode.NEVER);
    }

    /** The Lion of Haven: the wand does nothing to it at all. */
    private boolean lion(Entity e) {
        return e.getPersistentDataContainer().has(new NamespacedKey(plugin, "the_lion"));
    }

    private boolean beyond(Player p, Entity e) {
        if (!lion(e)) return false;
        p.sendActionBar(Component.text("The wand has no power over the Lion", NamedTextColor.GOLD));
        return true;
    }

    private LivingEntity living(Player p, double range, boolean players) {
        RayTraceResult r = p.getWorld().rayTraceEntities(p.getEyeLocation(), p.getEyeLocation().getDirection(), range, 0.4,
                e -> e != p && !possession.isBody(e) && !mobSkin.isFigure(e) && !statue.isPart(e) && e instanceof LivingEntity && (players || !(e instanceof Player)));
        if (r == null || r.getHitEntity() == null) return null;
        RayTraceResult wall = blockHit(p, range);
        if (wall != null && wall.getHitPosition().distanceSquared(p.getEyeLocation().toVector())
                < r.getHitPosition().distanceSquared(p.getEyeLocation().toVector())) return null;
        return (LivingEntity) r.getHitEntity();
    }

    private static final Set<String> AT_SOMETHING = Set.of("friendly", "hostile", "outfit", "big", "small", "lift", "fetch", "freeze",
            "disarm", "duplicate", "variant", "gold", "zombify", "tame", "ally", "pet", "ride", "possess", "apport", "statue", "skin", "pinata", "element", "egg", "item", "tree", "land");

    private boolean cast(Player p, String mode) {
        if (AT_SOMETHING.contains(mode)) {                     // pointed at the Lion: nothing happens
            RayTraceResult r = p.getWorld().rayTraceEntities(p.getEyeLocation(), p.getEyeLocation().getDirection(), 32, 0.6, e -> e != p && !possession.isBody(e) && !mobSkin.isFigure(e));
            if (r != null && r.getHitEntity() != null && beyond(p, r.getHitEntity())) return false;
            if (r != null && r.getHitEntity() != null && (mode.equals("disarm") || mode.equals("ride") || mode.equals("fetch"))) {
                String role = r.getHitEntity().getPersistentDataContainer().get(new NamespacedKey(plugin, "haven_role"), PersistentDataType.STRING);
                if ("angel".equals(role) || "builder".equals(role)) {      // big, small and lift are fine; these are not
                    p.sendActionBar(Component.text(("angel".equals(role) ? "An angel" : "A builder") + " is not yours to " + mode, NamedTextColor.GOLD));
                    return false;
                }
            }
        }
        if (mode.equals("fire") && p.getWorld().getName().toLowerCase(Locale.ROOT).endsWith("_haven")) {
            p.sendActionBar(Component.text("No fire in Haven", NamedTextColor.GOLD)); return false;
        }
        if ((mode.equals("biome") || mode.equals("grow")) && (LavaRise.isLava(p.getWorld()) || WinterGame.isWinter(p.getWorld()))) {
            p.sendActionBar(Component.text("Nature does not listen to the wand here", NamedTextColor.GOLD)); return false;
        }
        switch (mode) {
            case "biome": case "grow": {
                var b = mode.equals("grow") ? null : nature.biome(biomeOf(p.getInventory().getItemInMainHand().getItemMeta()));
                List<Object[]> u = mode.equals("grow") ? nature.grow(p) : nature.changeBiome(p, b);
                if (u == null) return false;
                if (!u.isEmpty()) remember(p, new ArrayList<>(u));
                return true;
            }
            case "floor": return floor(p);
            case "wall": return wall(p);
            case "sow": return sow(p);
            case "friendly": case "hostile": return morph(p, mode.equals("friendly"));
            case "outfit": {
                LivingEntity t = living(p, 32, false);
                if (!(t instanceof org.bukkit.entity.Villager) && !(t instanceof org.bukkit.entity.ZombieVillager)) {
                    p.sendActionBar(Component.text("Point at a villager", NamedTextColor.RED)); return false;
                }
                org.bukkit.entity.Villager.Type cur = t instanceof org.bukkit.entity.Villager v ? v.getVillagerType()
                        : ((org.bukkit.entity.ZombieVillager) t).getVillagerType();
                int i = (OUTFITS.indexOf(cur) + 1) % OUTFITS.size();
                org.bukkit.entity.Villager.Type next = OUTFITS.get(i);
                if (t instanceof org.bukkit.entity.Villager v) v.setVillagerType(next);
                else ((org.bukkit.entity.ZombieVillager) t).setVillagerType(next);
                t.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, t.getLocation().add(0, t.getHeight() / 2, 0), 20, 0.4, 0.6, 0.4, 0);
                p.sendActionBar(Component.text("Look: " + OUTFIT_NAMES.get(i), NamedTextColor.GOLD));
                return true;
            }
            case "big": case "small": {
                LivingEntity t = living(p, 32, true);
                if (t == null) { p.sendActionBar(Component.text("Point at an animal, monster or player", NamedTextColor.RED)); return false; }
                AttributeInstance a = t.getAttribute(Attribute.SCALE);
                if (a == null) return false;
                double v = mode.equals("big") ? Math.min(3.0, a.getBaseValue() * 1.5) : Math.max(0.25, a.getBaseValue() / 1.5);
                if (Math.abs(v - 1.0) < 0.1) v = 1.0;
                a.setBaseValue(v);
                mobs.sizeHealth(t, v);                         // bigger takes more, smaller takes less
                t.getWorld().spawnParticle(Particle.WITCH, t.getLocation().add(0, t.getHeight() / 2, 0), 30, 0.4, 0.6, 0.4, 0);
                p.sendActionBar(Component.text(String.format(Locale.ROOT, "Size: %.2f×", v), NamedTextColor.GOLD));
                return true;
            }
            case "normal": {
                LivingEntity t = living(p, 32, true);
                if (t == null) t = p;
                AttributeInstance a = t.getAttribute(Attribute.SCALE);
                if (a == null) return false;
                if (Math.abs(a.getBaseValue() - 1.0) < 0.01) { p.sendActionBar(Component.text(t == p ? "You are your normal size" : "It is its normal size already", NamedTextColor.GRAY)); return false; }
                a.setBaseValue(1.0);
                mobs.sizeHealth(t, 1.0);
                t.getWorld().spawnParticle(Particle.WITCH, t.getLocation().add(0, t.getHeight() / 2, 0), 30, 0.4, 0.6, 0.4, 0);
                t.getWorld().playSound(t.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_RESONATE, 1f, 1f);
                p.sendActionBar(Component.text(t == p ? "You are your normal size again" : "Normal size again", NamedTextColor.GOLD));
                return true;
            }
            case "blink": {
                Location eye = p.getEyeLocation();
                Vector dir = eye.getDirection();
                RayTraceResult r = blockHit(p, 15);
                double dist = r == null ? 15 : r.getHitPosition().distance(eye.toVector()) - 1.0;
                if (dist < 1.5) { p.sendActionBar(Component.text("No room", NamedTextColor.RED)); return false; }
                Location to = eye.clone().add(dir.multiply(dist)).subtract(0, 1.62, 0);
                for (int i = 0; i < 3 && !(to.getBlock().isPassable() && to.clone().add(0, 1, 0).getBlock().isPassable()); i++) to.add(0, 1, 0);
                p.getWorld().spawnParticle(Particle.PORTAL, p.getLocation().add(0, 1, 0), 40, 0.3, 0.6, 0.3, 0.2);
                p.teleport(to);
                p.setFallDistance(0);
                p.getWorld().spawnParticle(Particle.REVERSE_PORTAL, to.clone().add(0, 1, 0), 40, 0.3, 0.6, 0.3, 0.05);
                p.playSound(to, Sound.ENTITY_ENDERMAN_TELEPORT, 0.7f, 1.2f);
                return true;
            }
            case "lift": {
                LivingEntity t = living(p, 32, true);
                if (t == null) return miss(p);
                t.addPotionEffect(new PotionEffect(PotionEffectType.LEVITATION, 60, 1));
                return true;
            }
            case "fetch": {
                RayTraceResult r = p.getWorld().rayTraceEntities(p.getEyeLocation(), p.getEyeLocation().getDirection(), 32, 0.6,
                        e -> e != p && !possession.isBody(e) && !mobSkin.isFigure(e) && !(e instanceof Player));
                if (r == null || r.getHitEntity() == null) return miss(p);
                Entity t = r.getHitEntity();
                if (beyond(p, t)) return false;
                Location to = p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(1.5));
                to.setYaw(t.getLocation().getYaw());
                t.teleport(to);
                t.getPersistentDataContainer().remove(new NamespacedKey(plugin, "pet_stay"));   // a pet sent off with apport comes along again
                t.getWorld().spawnParticle(Particle.ENCHANT, to.clone().add(0, 0.5, 0), 30, 0.3, 0.3, 0.3, 0.5);
                return true;
            }
            case "freeze": {
                LivingEntity t = living(p, 32, false);
                if (!(t instanceof Mob m)) return miss(p);
                m.setAI(false);
                m.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 200, 0));
                m.getWorld().spawnParticle(Particle.SNOWFLAKE, m.getLocation().add(0, 1, 0), 40, 0.4, 0.8, 0.4, 0);
                Bukkit.getScheduler().runTaskLater(plugin, () -> { if (m.isValid()) m.setAI(true); }, 200L);
                return true;
            }
            case "disarm": {
                LivingEntity t = living(p, 32, false);
                if (t == null || t.getEquipment() == null) return miss(p);
                ItemStack h = t.getEquipment().getItemInMainHand();
                if (h.getType().isAir()) { p.sendActionBar(Component.text("It is not holding anything", NamedTextColor.GRAY)); return false; }
                t.getEquipment().setItemInMainHand(null);
                t.getWorld().dropItemNaturally(t.getLocation().add(0, 1, 0), h);
                return true;
            }
            case "shield": {
                p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 200, 3));
                for (int i = 0; i < 20; i++) {
                    final int n = i;
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        if (!p.isOnline()) return;
                        p.getWorld().spawnParticle(Particle.END_ROD, p.getLocation().add(0, 1, 0), 12, 1.2, 1.0, 1.2, 0);
                        for (Entity e : p.getNearbyEntities(4, 3, 4))
                            if (e instanceof Enemy && e instanceof LivingEntity)
                                e.setVelocity(e.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0).normalize().multiply(0.9).setY(0.3));
                    }, n * 10L);
                }
                return true;
            }
            case "guardian": {
                Location at = p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(2));
                IronGolem g = p.getWorld().spawn(at, IronGolem.class, x -> {
                    x.setPlayerCreated(true);
                    x.customName(Component.text("Guardian (" + p.getName() + ")", NamedTextColor.AQUA));
                    x.setGlowing(true);
                    x.setPersistent(false);
                });
                p.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, at.clone().add(0, 1.5, 0), 60, 0.5, 1, 0.5, 0.3);
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (g.isValid()) { g.getWorld().spawnParticle(Particle.CLOUD, g.getLocation().add(0, 1.5, 0), 40, 0.5, 1, 0.5, 0.05); g.remove(); }
                }, 1200L);
                return true;
            }
            case "duplicate": return duplicate(p);
            case "variant": case "gold": case "zombify": case "tame": case "ally": case "pet": case "ride": {
                LivingEntity t = living(p, 32, false);
                if (t == null) { p.sendActionBar(Component.text("Point at a mob", NamedTextColor.RED)); return false; }
                return switch (mode) {
                    case "variant" -> mobs.variant(p, t);
                    case "gold" -> mobs.gold(p, t);
                    case "zombify" -> mobs.zombify(p, t);
                    case "tame" -> mobs.tame(p, t);
                    case "ally" -> mobs.ally(p, t);
                    case "pet" -> mobs.pet(p, t);
                    default -> mobs.ride(p, t);
                };
            }
            case "apport":
                return apport.send(p, living(p, 64, false),
                        p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer().get(apportKey, PersistentDataType.STRING),
                        e -> possession.isBody(e));
            case "soar": return soar.cast(p);
            case "scare": case "dance": case "conga": case "bounce": return mobFun.cast(p, mode);
            case "pinata": return mobFun.pinata(p, living(p, 32, false));
            case "rewind": {
                var pdc = p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer();
                List<Object[]> u = rewinder.cast(p, pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS),
                        pdc.getOrDefault(rewindKey, PersistentDataType.STRING, Rewind.DEFAULT));
                if (u == null) return false;
                undo.put(p.getUniqueId(), new ArrayList<>(u));          // not in the journal: rewinding is not a change to rewind
                return true;
            }
            case "pocket": return pocket.cast(p, p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                    .getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS));
            case "egg": return mobEgg.cast(p, living(p, 32, false), e -> possession.isBody(e));
            case "flatten": case "canyon": case "cave": case "crater": case "river": case "island": case "volcano":
            case "erode": case "season": case "ore": case "raise": case "lower": case "bridge": case "split": {
                var pdc = p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer();
                rewinder.guard(p, pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS) + (mode.equals("volcano") ? 16 : 4));
                List<Object[]> u = terrain.cast(p, mode, pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS),
                        pdc.getOrDefault(seasonKey, PersistentDataType.STRING, "winter"), pdc.getOrDefault(bridgeKey, PersistentDataType.STRING, "stone"));
                if (u == null) return false;
                if (!u.isEmpty()) remember(p, new ArrayList<>(u));
                return true;
            }
            case "storm": case "aurora": case "stairs": case "forest": case "garden": case "reef": case "meadow":
            case "gravity": case "antigravity": case "time": case "glow": case "unglow": case "herd": case "warm": case "cold":
            case "roof": case "path": case "harvest": case "cozy": {
                int rr = p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                        .getOrDefault(radiusKey, PersistentDataType.INTEGER, Terrain.DEFAULT_RADIUS);
                if (Set.of("gravity", "antigravity", "storm", "forest", "garden", "reef", "meadow", "warm", "cold", "stairs", "roof", "path", "cozy").contains(mode)) rewinder.guard(p, rr + 4);
                List<Object[]> u = wonders.cast(p, mode, rr, mode.equals("herd") ? living(p, 48, false) : null);
                if (u == null) return false;
                if (!u.isEmpty()) remember(p, new ArrayList<>(u));
                return true;
            }
            case "waterfall": {
                String[] f = p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                        .getOrDefault(fallKey, PersistentDataType.STRING, "water:9").split(":");
                rewinder.guard(p, 16);
                List<Object[]> u = water.waterfall(p, f[0].equals("lava"), f.length > 1 ? Integer.parseInt(f[1]) : 9);
                if (u == null) return false;
                remember(p, new ArrayList<>(u));
                return true;
            }
            case "drain": case "flood": {
                rewinder.guard(p, 24);
                List<Object[]> u = mode.equals("drain") ? water.drain(p) : water.flood(p);
                if (u == null) return false;
                if (!u.isEmpty()) remember(p, new ArrayList<>(u));
                return true;
            }
            case "land": {
                List<Object[]> u = landform.cast(p, living(p, 48, false), p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                        .getOrDefault(landKey, PersistentDataType.STRING, Landform.DEFAULT), e -> possession.isBody(e));
                if (u == null) return false;
                remember(p, new ArrayList<>(u));
                return true;
            }
            case "item": return transform.toItem(p, living(p, 32, false), p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                    .getOrDefault(itemKey, PersistentDataType.STRING, Transform.DEFAULT_ITEM), e -> possession.isBody(e));
            case "tree": return transform.tree(p, living(p, 32, false), p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                    .getOrDefault(treeKey, PersistentDataType.STRING, "auto"), e -> possession.isBody(e));
            case "element":
                return elementals.cast(p, living(p, 32, false), p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                        .getOrDefault(elementKey, PersistentDataType.STRING, Elementals.DEFAULT));
            case "skin":
                return mobSkin.cast(p, living(p, 32, false), p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                        .getOrDefault(skinKey, PersistentDataType.STRING, MobSkin.DEFAULT));
            case "statue":
                return statue.cast(p, living(p, 32, false), p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                        .getOrDefault(statueKey, PersistentDataType.STRING, Statue.DEFAULT), e -> possession.isBody(e));
            case "home": return rift.openHome(p);
            case "rift":
                return rift.open(p, p.getInventory().getItemInMainHand().getItemMeta().getPersistentDataContainer()
                        .getOrDefault(riftKey, PersistentDataType.STRING, "nether"));
            case "possess":
                if (possession.isPossessing(p)) { possession.release(p, false); return true; }
                return possession.possess(p, living(p, 32, false));
            case "invisible":
                p.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, 600, 0));
                return true;
            case "light":
                setLamp(p, p.getInventory().getItemInMainHand(), !lampOn(p.getInventory().getItemInMainHand()));
                return true;
            case "radar": {
                int n = 0;
                for (Entity e : p.getNearbyEntities(32, 32, 32))
                    if (e instanceof Enemy && e instanceof LivingEntity le) { le.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 200, 0)); n++; }
                p.sendActionBar(Component.text(n + " monsters within 32 blocks", NamedTextColor.LIGHT_PURPLE));
                return true;
            }
            case "reveal": {
                int n = 0;
                for (Player o : p.getWorld().getPlayers())
                    if (o != p && o.getLocation().distanceSquared(p.getLocation()) < 100 * 100) { o.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 200, 0)); n++; }
                p.sendActionBar(Component.text(n + (n == 1 ? " player revealed" : " players revealed"), NamedTextColor.LIGHT_PURPLE));
                return true;
            }
            case "open": {
                RayTraceResult r = blockHit(p, 16);
                if (r == null || !(r.getHitBlock().getBlockData() instanceof Openable o)) { p.sendActionBar(Component.text("Point at a door or trapdoor", NamedTextColor.RED)); return false; }
                Block b = r.getHitBlock();
                boolean open = !o.isOpen();
                o.setOpen(open);
                b.setBlockData(o);
                if (o instanceof Door d) {
                    Block other = b.getRelative(d.getHalf() == org.bukkit.block.data.Bisected.Half.BOTTOM ? BlockFace.UP : BlockFace.DOWN);
                    if (other.getBlockData() instanceof Door od) { od.setOpen(open); other.setBlockData(od); }
                }
                p.playSound(b.getLocation(), open ? Sound.BLOCK_IRON_DOOR_OPEN : Sound.BLOCK_IRON_DOOR_CLOSE, 1f, 1f);
                return true;
            }
            case "water": case "fire": {
                RayTraceResult r = blockHit(p, 32);
                if (r == null || r.getHitBlockFace() == null) return miss(p);
                Block b = r.getHitBlock().getRelative(r.getHitBlockFace());
                if (!b.isEmpty()) return miss(p);
                if (mode.equals("water")) {
                    if (p.getWorld().isUltraWarm()) { p.sendActionBar(Component.text("Water evaporates here", NamedTextColor.RED)); return false; }
                    b.setType(Material.WATER);
                } else b.setType(Material.FIRE);
                return true;
            }
            case "repair": {
                ItemStack off = p.getInventory().getItemInOffHand();
                if (!(off.getItemMeta() instanceof Damageable d) || !d.hasDamage()) { p.sendActionBar(Component.text("Hold something worn in your off hand", NamedTextColor.RED)); return false; }
                d.setDamage(0);
                off.setItemMeta(d);
                p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 0.6f, 1.4f);
                return true;
            }
            case "day": {
                World w = p.getWorld();
                if (w.getEnvironment() != World.Environment.NORMAL) { p.sendActionBar(Component.text("There is no day or night here", NamedTextColor.GRAY)); return false; }
                boolean night = w.getTime() >= 12500 && w.getTime() < 23500;
                w.setTime(night ? 1000 : 13000);                        // morning, or the start of the night
                Bukkit.broadcast(Component.text(p.getName() + " conjured up the " + (night ? "day" : "night") + " in " + w.getName() + ".", night ? NamedTextColor.GOLD : NamedTextColor.DARK_PURPLE));
                return true;
            }
            default: return false;
        }
    }

    private boolean miss(Player p) {
        p.sendActionBar(Component.text("Missed – point at something", NamedTextColor.RED));
        return false;
    }

    // --- Morph --------------------------------------------------------------------------------------

    private boolean morph(Player p, boolean nice) {
        if (!nice && p.getWorld().getName().toLowerCase(Locale.ROOT).endsWith("_haven")) {
            p.sendActionBar(Component.text("Nothing turns evil in Haven", NamedTextColor.GOLD)); return false;
        }
        LivingEntity t = living(p, 32, false);
        if (t == null) return miss(p);
        if (BOSSES.contains(t.getType())) { p.sendActionBar(Component.text("Bosses are too strong for the wand", NamedTextColor.RED)); return false; }
        if (t instanceof Tameable tm && tm.isTamed()) { p.sendActionBar(Component.text("Tame animals are left alone", NamedTextColor.RED)); return false; }
        String from = t.getType().getKey().getKey();
        String to = (nice ? NICE : MEAN).get(from);
        if (to == null) { p.sendActionBar(Component.text("No transformation for " + from, NamedTextColor.GRAY)); return false; }
        Location l = t.getLocation();
        Component name = t.customName();
        if (!nice && t instanceof Villager v) {
            v.zombify();
        } else {
            EntityType type = Registry.ENTITY_TYPE.get(NamespacedKey.minecraft(to));
            if (type == null || type.getEntityClass() == null) return false;
            t.remove();
            Entity n = l.getWorld().spawnEntity(l, type);
            if (name != null) n.customName(name);
            if (n instanceof Mob m) m.setPersistent(true);
        }
        l.getWorld().spawnParticle(nice ? Particle.HEART : Particle.ANGRY_VILLAGER, l.clone().add(0, 1, 0), 12, 0.5, 0.6, 0.5, 0);
        l.getWorld().spawnParticle(Particle.WITCH, l.clone().add(0, 1, 0), 30, 0.4, 0.6, 0.4, 0);
        return true;
    }

    // --- Building -----------------------------------------------------------------------------------

    private static final int MAX_FLOOR = 4096;

    /** Floor (click the ground: the air layer above, enclosed by walls, decides the shape) or ceiling/layer (click a side). */
    private boolean floor(Player p) {
        ItemStack mat = p.getInventory().getItemInOffHand();
        if (mat.getType().isAir() || !mat.getType().isBlock() || !mat.getType().isSolid()) {
            p.sendActionBar(Component.text("Hold the block you want to use in your off hand (F swaps hands)", NamedTextColor.RED));
            return false;
        }
        RayTraceResult r = blockHit(p, 48);
        if (r == null || r.getHitBlockFace() == null) return miss(p);
        Block hit = r.getHitBlock();
        BlockFace face = r.getHitBlockFace();
        Block start = hit.getRelative(face);
        if (face == BlockFace.DOWN || !start.isEmpty()) { p.sendActionBar(Component.text("Point at the ground inside the room (floor) or at the wall from inside (ceiling)", NamedTextColor.RED)); return false; }
        // flood the air layer at start.y, bounded by anything solid
        List<Block> region = new ArrayList<>();
        Set<Block> seen = new HashSet<>(List.of(start));
        ArrayDeque<Block> q = new ArrayDeque<>(List.of(start));
        while (!q.isEmpty()) {
            Block c = q.poll();
            region.add(c);
            if (region.size() > MAX_FLOOR) {
                p.sendMessage("The frame is not closed (or over " + MAX_FLOOR + " blocks). Fill holes in the walls at that height and try again.");
                return false;
            }
            for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
                Block n = c.getRelative(f);
                if (seen.add(n) && (n.isEmpty() || n.isReplaceable() && !n.isLiquid())) q.add(n);
            }
        }
        List<Block> targets = new ArrayList<>();
        for (Block c : region) targets.add(face == BlockFace.UP ? c.getRelative(BlockFace.DOWN) : c);
        return place(p, targets, mat.getType(), face == BlockFace.UP ? "Floor" : "Ceiling");
    }

    /** Extends the clicked surface: every connected block of the same type on that plane gets a copy in front of it. */
    private boolean wall(Player p) {
        RayTraceResult r = blockHit(p, 32);
        if (r == null || r.getHitBlockFace() == null) return miss(p);
        Block hit = r.getHitBlock();
        BlockFace face = r.getHitBlockFace();
        Material m = hit.getType();
        List<Block> targets = new ArrayList<>();
        Set<Block> seen = new HashSet<>(List.of(hit));
        ArrayDeque<Block> q = new ArrayDeque<>(List.of(hit));
        List<BlockFace> sides = new ArrayList<>();
        for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN})
            if (f != face && f != face.getOppositeFace()) sides.add(f);
        while (!q.isEmpty() && targets.size() < 64) {
            Block c = q.poll();
            Block front = c.getRelative(face);
            if (!(front.isEmpty() || front.isReplaceable() && !front.isLiquid())) continue;
            targets.add(front);
            for (BlockFace f : sides) {
                Block n = c.getRelative(f);
                if (seen.add(n) && n.getType() == m) q.add(n);
            }
        }
        if (targets.isEmpty()) return miss(p);
        return place(p, targets, m, "Wall");
    }

    private boolean place(Player p, List<Block> targets, Material m, String what) {
        boolean free = p.getGameMode() == GameMode.CREATIVE;
        int have = free ? Integer.MAX_VALUE : count(p, m);
        if (have < targets.size()) {
            p.sendMessage(what + ": needs " + targets.size() + " " + m.getKey().getKey() + ", you have " + have + ".");
            return false;
        }
        List<Object[]> u = new ArrayList<>();
        for (Block b : targets) {
            u.add(new Object[]{b, b.getBlockData().clone()});
            b.setType(m);
        }
        if (!free) p.getInventory().removeItem(new ItemStack(m, targets.size()));
        remember(p, u);
        p.sendActionBar(Component.text(what + ": " + targets.size() + " blocks. /wand undo undoes it.", NamedTextColor.GOLD));
        return true;
    }

    private static int count(Player p, Material m) {
        int n = 0;
        for (ItemStack it : p.getInventory().getContents()) if (it != null && it.getType() == m && !it.hasItemMeta()) n += it.getAmount();
        return n;
    }

    /** The last change of p for /wand undo, and written in the journal for rewind (and its land made safe). */
    private void remember(Player p, List<Object[]> u) {
        undo.put(p.getUniqueId(), u);
        if (rewinder != null && !u.isEmpty() && u.get(0).length >= 2) rewinder.record(u);
    }

    private void undo(Player p) {
        List<Object[]> u = undo.remove(p.getUniqueId());
        if (u == null) { p.sendMessage("Nothing to undo."); return; }
        Material m = null;
        int back = 0;
        if (u.get(0).length != 2) {                        // from duplicate, biome, grow: no refund, only blocks that are still the copy
            for (Object[] o : u) {
                if (o.length == 1) { ((Runnable) o[0]).run(); continue; }      // the biomes back
                Block b = (Block) o[0];
                if (b.getType() == ((BlockData) o[2]).getMaterial()) { b.setBlockData((BlockData) o[1]); back++; }
            }
            p.sendMessage("Undid " + back + " blocks.");
            return;
        }
        for (Object[] o : u) {
            Block b = (Block) o[0];
            if (m == null) m = b.getType();
            if (b.getType() == m) { b.setBlockData((BlockData) o[1]); back++; }
        }
        if (m != null && p.getGameMode() != GameMode.CREATIVE && back > 0) {
            var left = p.getInventory().addItem(new ItemStack(m, back));
            left.values().forEach(i -> p.getWorld().dropItemNaturally(p.getLocation(), i));
        }
        p.sendMessage("Undid " + back + " blocks" + (p.getGameMode() != GameMode.CREATIVE ? " (the blocks are back in your inventory)." : "."));
    }

    // --- Duplicate ----------------------------------------------------------------------------------

    private static final int TREE_MAX = 4000;

    /** Doubles what the player points at: the nearest entity (mob, item, armour stand …), otherwise a tree or a
     *  block; pointing at nothing doubles the item in the off hand. */
    private boolean duplicate(Player p) {
        Location eye = p.getEyeLocation();
        RayTraceResult er = p.getWorld().rayTraceEntities(eye, eye.getDirection(), 32, 0.3,
                e -> e != p && !(e instanceof Player) && !(e instanceof org.bukkit.entity.Mannequin)
                        && !e.getPersistentDataContainer().has(helperKey, PersistentDataType.STRING));
        RayTraceResult br = blockHit(p, 32);
        boolean entityFirst = er != null && er.getHitEntity() != null && (br == null
                || er.getHitPosition().distanceSquared(eye.toVector()) < br.getHitPosition().distanceSquared(eye.toVector()));
        if (entityFirst) {
            Entity e = er.getHitEntity();
            if (beyond(p, e)) return false;
            if (e instanceof Item it) {
                ItemStack copy = it.getItemStack().clone();
                e.getWorld().dropItem(e.getLocation(), copy);
                p.sendActionBar(Component.text("Duplicated " + copy.getAmount() + " " + copy.getType().getKey().getKey().replace('_', ' '), NamedTextColor.GOLD));
            } else {
                Entity c = e.copy(e.getLocation().add(0.3, 0, 0.3));
                if (c == null) { p.sendActionBar(Component.text("That cannot be duplicated", NamedTextColor.RED)); return false; }
                p.sendActionBar(Component.text("Duplicated " + e.getType().getKey().getKey().replace('_', ' '), NamedTextColor.GOLD));
            }
            e.getWorld().spawnParticle(Particle.END_ROD, e.getLocation().add(0, e.getHeight() / 2, 0), 25, 0.4, 0.5, 0.4, 0.02);
            return true;
        }
        if (br != null && br.getHitBlock() != null) {
            Block b = br.getHitBlock();
            if (org.bukkit.Tag.LOGS.isTagged(b.getType())) return duplicateTree(p, b);
            if (b.getType().getHardness() < 0) { p.sendActionBar(Component.text("That block cannot be duplicated", NamedTextColor.RED)); return false; }
            BlockFace face = br.getHitBlockFace() == null ? BlockFace.UP : br.getHitBlockFace();
            Block to = b.getRelative(face);
            if (!(to.isEmpty() || to.isReplaceable())) { p.sendActionBar(Component.text("No room next to it", NamedTextColor.RED)); return false; }
            BlockData old = to.getBlockData().clone();
            b.getState().copy(to.getLocation()).update(true, false);
            remember(p, new ArrayList<>(List.<Object[]>of(new Object[]{to, old, to.getBlockData().clone()})));
            to.getWorld().spawnParticle(Particle.END_ROD, to.getLocation().add(0.5, 0.5, 0.5), 15, 0.3, 0.3, 0.3, 0.02);
            p.sendActionBar(Component.text("Duplicated " + b.getType().getKey().getKey().replace('_', ' '), NamedTextColor.GOLD));
            return true;
        }
        ItemStack off = p.getInventory().getItemInOffHand();
        if (off.getType().isAir()) {
            p.sendActionBar(Component.text("Point at a mob, an item, a tree or a block (or hold an item in your off hand)", NamedTextColor.RED));
            return false;
        }
        p.getInventory().addItem(off.clone()).values().forEach(x -> p.getWorld().dropItemNaturally(p.getLocation(), x));
        p.sendActionBar(Component.text("Duplicated " + off.getAmount() + " " + off.getType().getKey().getKey().replace('_', ' '), NamedTextColor.GOLD));
        return true;
    }

    /** Copies the whole tree (connected logs, then the leaves around them) and plants the copy beside it. */
    private boolean duplicateTree(Player p, Block start) {
        Set<Block> logs = new HashSet<>();
        ArrayDeque<Block> q = new ArrayDeque<>(List.of(start));
        while (!q.isEmpty() && logs.size() < 600) {
            Block b = q.poll();
            if (!logs.add(b)) continue;
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                Block n = b.getRelative(dx, dy, dz);
                if (!logs.contains(n) && org.bukkit.Tag.LOGS.isTagged(n.getType())
                        && Math.abs(n.getX() - start.getX()) <= 12 && Math.abs(n.getZ() - start.getZ()) <= 12) q.add(n);
            }
        }
        int x0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y0 = Integer.MAX_VALUE, y1 = Integer.MIN_VALUE, z0 = Integer.MAX_VALUE, z1 = Integer.MIN_VALUE;
        for (Block b : logs) {
            x0 = Math.min(x0, b.getX()); x1 = Math.max(x1, b.getX()); y0 = Math.min(y0, b.getY());
            y1 = Math.max(y1, b.getY()); z0 = Math.min(z0, b.getZ()); z1 = Math.max(z1, b.getZ());
        }
        List<Block> parts = new ArrayList<>(logs);
        World w = start.getWorld();
        for (int x = x0 - 4; x <= x1 + 4; x++) for (int y = y0; y <= y1 + 4; y++) for (int z = z0 - 4; z <= z1 + 4; z++) {
            Block b = w.getBlockAt(x, y, z);
            if (org.bukkit.Tag.LEAVES.isTagged(b.getType()) || b.getType() == Material.VINE || b.getType() == Material.BEE_NEST
                    || b.getType() == Material.COCOA) parts.add(b);
            if (parts.size() > TREE_MAX) break;
        }
        // beside the tree, to the side the player is not looking along
        var dir = p.getLocation().getDirection();
        boolean alongX = Math.abs(dir.getX()) > Math.abs(dir.getZ());
        int dx = alongX ? 0 : (x1 - x0 + 9) * (dir.getZ() > 0 ? -1 : 1);
        int dz = alongX ? (z1 - z0 + 9) * (dir.getX() > 0 ? 1 : -1) : 0;
        // put the copy on the ground there
        Block base = null;
        for (Block b : logs) if (b.getY() == y0) { base = b; break; }
        int bx = base.getX() + dx, bz = base.getZ() + dz, ground = Integer.MIN_VALUE;
        for (int y = y0 + 6; y >= y0 - 12; y--) {
            Material m = w.getBlockAt(bx, y, bz).getType();
            if (m.isSolid() && !org.bukkit.Tag.LEAVES.isTagged(m) && !org.bukkit.Tag.LOGS.isTagged(m)) { ground = y; break; }
        }
        int dy = ground == Integer.MIN_VALUE ? 0 : ground + 1 - y0;
        List<Object[]> u = new ArrayList<>();
        for (Block b : parts) {
            Block to = b.getRelative(dx, dy, dz);
            if (!(to.isEmpty() || to.isReplaceable() || org.bukkit.Tag.LEAVES.isTagged(to.getType()))) continue;
            BlockData old = to.getBlockData().clone();
            to.setBlockData(b.getBlockData().clone(), false);
            u.add(new Object[]{to, old, to.getBlockData().clone()});
        }
        if (u.isEmpty()) { p.sendActionBar(Component.text("No room for a copy of the tree", NamedTextColor.RED)); return false; }
        remember(p, u);
        Location at = w.getBlockAt(bx, y0 + dy, bz).getLocation().add(0.5, 1, 0.5);
        w.spawnParticle(Particle.HAPPY_VILLAGER, at, 60, 1.5, 2, 1.5, 0);
        p.sendActionBar(Component.text("Duplicated the tree (" + u.size() + " blocks). /wand undo removes the copy.", NamedTextColor.GOLD));
        return true;
    }

    // --- Seeds --------------------------------------------------------------------------------------

    private static final Map<Material, Material> CROPS = Map.of(Material.WHEAT_SEEDS, Material.WHEAT, Material.CARROT, Material.CARROTS,
            Material.POTATO, Material.POTATOES, Material.BEETROOT_SEEDS, Material.BEETROOTS, Material.NETHER_WART, Material.NETHER_WART);

    private boolean sow(Player p) {
        RayTraceResult r = blockHit(p, 16);
        if (r == null) return miss(p);
        Block c = r.getHitBlock();
        if (c.getType() != Material.FARMLAND && c.getType() != Material.SOUL_SAND) c = c.getRelative(BlockFace.DOWN);
        Material seed = null;
        ItemStack off = p.getInventory().getItemInOffHand();
        if (CROPS.containsKey(off.getType())) seed = off.getType();
        else for (Material s : CROPS.keySet()) if (p.getInventory().contains(s)) { seed = s; break; }
        if (seed == null) { p.sendActionBar(Component.text("No seeds in your inventory", NamedTextColor.RED)); return false; }
        Material soil = seed == Material.NETHER_WART ? Material.SOUL_SAND : Material.FARMLAND;
        boolean free = p.getGameMode() == GameMode.CREATIVE;
        int planted = 0;
        for (int dx = -2; dx <= 2; dx++)
            for (int dz = -2; dz <= 2; dz++) {
                Block s = c.getRelative(dx, 0, dz);
                Block above = s.getRelative(BlockFace.UP);
                if (s.getType() != soil || !above.isEmpty()) continue;
                if (!free && !p.getInventory().containsAtLeast(new ItemStack(seed), 1)) break;
                above.setType(CROPS.get(seed));
                if (above.getBlockData() instanceof Ageable a) { a.setAge(0); above.setBlockData(a); }
                if (!free) p.getInventory().removeItem(new ItemStack(seed, 1));
                planted++;
            }
        if (planted == 0) { p.sendActionBar(Component.text("No free farmland here", NamedTextColor.GRAY)); return false; }
        p.sendActionBar(Component.text("Sowed " + planted, NamedTextColor.GREEN));
        return true;
    }

    private boolean lampOn(ItemStack it) {
        return isWand(it) && !it.getItemMeta().getPersistentDataContainer().has(lampKey, PersistentDataType.BYTE);
    }

    private void setLamp(Player p, ItemStack it, boolean on) {
        if (!isWand(it)) return;
        ItemMeta m = it.getItemMeta();
        if (on) m.getPersistentDataContainer().remove(lampKey);
        else m.getPersistentDataContainer().set(lampKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        p.sendActionBar(Component.text("The wand's lantern is " + (on ? "on" : "off"), on ? NamedTextColor.YELLOW : NamedTextColor.GRAY));
    }

    // --- Light --------------------------------------------------------------------------------------

    private void lightTick() {
        long now = System.currentTimeMillis();
        for (Player p : Pure.players()) {
            UUID id = p.getUniqueId();
            Block old = lightAt.get(id);
            boolean on = !p.isDead() && (lightUntil.getOrDefault(id, 0L) > now
                    || lampOn(p.getInventory().getItemInMainHand()) || lampOn(p.getInventory().getItemInOffHand()));
            Block want = on ? p.getLocation().getBlock().getRelative(BlockFace.UP) : null;
            if (old != null && !old.equals(want) && old.getType() == Material.LIGHT) old.setType(Material.AIR);
            if (old != null && !old.equals(want)) lightAt.remove(id);
            if (want != null && (want.isEmpty() || want.getType() == Material.LIGHT)) {
                if (want.getType() != Material.LIGHT) {
                    want.setType(Material.LIGHT);
                }
                lightAt.put(id, want);

            }
            if (!on) lightUntil.remove(id);
        }
    }

    void shutdown() {
        clones.shutdown();
        if (mobSkin != null) mobSkin.shutdown();
        if (rewinder != null) rewinder.save();
        if (mobFun != null) mobFun.shutdown();
        mobs.shutdown();
        possession.releaseAll();
        if (elementals != null) elementals.shutdown();
        for (Block b : lightAt.values()) if (b.getType() == Material.LIGHT) b.setType(Material.AIR);
    }
}
