package dev.etnan.creator

import java.util.Locale

/** The spells of the Magic Wand: what they are called, what they do and what the old Skaper plugin called them. */
object WandSpells {
    /** spell -> description (no cooldowns: every spell can be cast as often as you like) */
    val SPELLS: Map<String, String> = linkedMapOf(
        "floor" to "Floor or ceiling inside the frame (the block in your off hand)",
        "wall" to "Extends the surface you point at with the same block (up to 64)",
        "sow" to "Sows 5×5 with seeds from your inventory",
        "friendly" to "Turns a monster into a friendly animal",
        "hostile" to "Turns an animal into a monster",
        "morph" to "The mob you point at becomes the mob you choose, friendly or monster; it keeps its name and size, and a pet stays your pet (/wa morph <mob>)",
        "variant" to "Next look of the animal you point at: sheep colour, cat, wolf, horse, parrot, frog, axolotl, cow, pig, chicken …",
        "gold" to "Turns a chicken into a Golden Chicken (lays golden eggs)",
        "zombify" to "Villager <-> zombie villager (cured by you = cheap trades), piglin <-> zombified piglin, hoglin <-> zoglin, horse <-> zombie horse, zombie -> villager",
        "tame" to "Tames a wolf, cat, parrot, horse, llama, fox or ocelot at once",
        "ally" to "The mob fights monsters for you for 60 s and never hurts players",
        "pet" to "Any mob becomes your faithful pet: it follows you everywhere and fights for you with its own strengths (cast again to let it go)",
        "ride" to "You ride the mob: WASD to steer, space = jump/up, sneak = off. Flying mobs fly where you look",
        "outfit" to "Gives the villager you point at the next look (plains, desert, jungle, savanna, snow, swamp, taiga)",
        "big" to "Makes what you point at bigger (up to 3×): more health, hits harder, drops and gives more (a giant sheep gives lots of wool)",
        "small" to "Makes what you point at smaller (down to ¼): less health, weaker hits, drops and gives less",
        "normal" to "Gives what you point at its normal size again (after big or small); at nothing: you",
        "blink" to "Teleports you up to 15 blocks forward",
        "lift" to "What you point at floats up",
        "fetch" to "Pulls what you point at to you",
        "freeze" to "What you point at stands completely still for 10 s",
        "disarm" to "The monster drops what it is holding",
        "shield" to "A shield around you for 10 s",
        "duplicate" to "Doubles what you point at: a mob, an item on the ground, a whole tree or a block (/wand undo for blocks and trees)",
        "guardian" to "Summons an iron golem that guards you for 60 s",
        "invisible" to "Invisible for 30 s",
        "apport" to "Sends the mob you point at to a place you saved: /wa apport set <name>, /wa apport <name>, /wa apport list",
        "possess" to "Take over the mob you point at and be it: monsters and animals take you for one of their own. Cast again to leave it; if you die, you are yourself again",
        "light" to "Turns the wand's lantern off or on (glows while you hold the wand)",
        "radar" to "Monsters within 32 blocks glow through walls",
        "reveal" to "Players within 100 blocks glow through walls",
        "open" to "Opens or closes doors and trapdoors, iron ones too",
        "water" to "Water where you point",
        "fire" to "Fire where you point",
        "repair" to "Repairs what you hold in your off hand",
        "day" to "Turns night into day, and day into night",
        "item" to "The mob you point at becomes a heap of the item you choose, more the bigger it is (/wa item <item>)",
        "tree" to "The mob you point at becomes a tree and sleeps in it; cast at the tree to wake it (/wa tree <kind|auto>)",
        "land" to "The mob you point at becomes a hill (earth), a mountain (stone) or a lake (water), as big as it is (/wa land <kind>)",
        "drain" to "Takes away the water (or lava) you point at, all that hangs together within 48 blocks: lakes, rivers, the sea",
        "flood" to "Fills the hole you point at with water up to its rim (or up to the side you point at); else one bucket",
        "waterfall" to "A great waterfall (or lava fall) down the mountain or hill you point at, far away too (/wa waterfall <water|lava> [width])",
        "flatten" to "Flattens the ground you point at into a round plot at that height, hills and trees cut away, holes filled (/wa radius <n>)",
        "canyon" to "A long, deep canyon with a river in the bottom, from where you point, the way you look",
        "cave" to "A winding cave into the mountain you point at, with dripstone, glow lichen and some ore",
        "crater" to "A meteor strikes where you point: a crater with a rim, burnt ground and rare blocks (/wa radius <n>)",
        "river" to "Cast where a river begins, then where it ends: a winding river with sand banks between",
        "island" to "A floating island with a tree rises above where you point (/wa radius <n>)",
        "volcano" to "A volcano with a lava lake, lava running down and smoke (/wa radius <n>: half its size)",
        "erode" to "Makes what you point at old: mossy and cracked bricks, worn rock, vines, grass (/wa radius <n>)",
        "season" to "Winter (snow and ice) or spring (melting, grass and flowers) where you point (/wa season <winter|spring>)",
        "ore" to "The stone around what you point at gets ore, rarer deeper down (/wa radius <n>)",
        "raise" to "The ground you point at rises 2 blocks, softly to the edge; cast again for more (/wa radius <n>)",
        "lower" to "The ground you point at sinks 2 blocks, softly to the edge; cast again for more (/wa radius <n>)",
        "bridge" to "Stand at the edge and point at the other side: an arched bridge with railing and lanterns (/wa bridge <stone|wood>)",
        "split" to "Point at a mountain: a narrow path right through it. Point at water: it parts for 10 s so you can walk across",
        "storm" to "Lightning where you point and a short storm around it (/wa radius <n>)",
        "weather" to "The weather of the whole world: clear, rain or thunder (/wa weather <kind>). It snows instead of rains where it is cold",
        "foodrain" to "It rains the food you choose where you point, or over you: real food to pick up and eat (/wa foodrain <food>)",
        "aurora" to "The real northern lights every night in this world, whatever the biome (cast again to turn them off). Needs the Complementary shaders with Aurora Condition on Full Moon or Snowy Biome",
        "stairs" to "Point at a mountainside: a staircase cut up into it, with torches",
        "roof" to "Point at the wall of a house: a gable roof of stairs of the same wood or stone, with overhang and gable ends",
        "path" to "Point far away: a path from you to there that follows the land, with steps, plank bridges and lanterns",
        "cozy" to "Point into a dark cave or bare room: a home, different each time and after its size: lights, furniture, beds, a garden and a tree (/wa radius <n>, at least 12)",
        "harvest" to "Ripe crops around you are picked and planted again, berries, melons, pumpkins, cane: all into your inventory (/wa radius <n>)",
        "pocket" to "Point at a place: it shrinks into your pocket, houses, chests and animals too (/wa radius <n>). Right-click the ground with the pocket to set it up there",
        "forest" to "A whole forest fit for the biome, twice the radius (/wa radius <n>)",
        "garden" to "A fenced garden with rows of crops, water, a path and a gate (/wa radius <n>)",
        "reef" to "Point at the sea floor: a coral reef with fans, pickles, kelp and tropical fish (/wa radius <n>)",
        "meadow" to "Flowers, tall grass and beehives with bees (/wa radius <n>)",
        "gravity" to "Everything natural where you point falls like sand: mountains slide down. No undo (/wa radius <n>)",
        "antigravity" to "The ground where you point comes loose and rises slowly, and stays floating; mobs float up with it (/wa radius <n>)",
        "rewind" to "Turns time back where you point: all the wand changed there in the last hour (/wa rewind 10m|1h|1d|1w, /wa radius <n>) goes back to how it was. /wa rewind all: everything the wand changed in this world",
        "time" to "A hundred years go by: crops ripe, saplings trees, bricks weathered, young animals grown (/wa radius <n>)",
        "glow" to "Soft invisible lights on the ground where you point (/wa radius <n>); unglow puts them out",
        "unglow" to "Puts out the invisible lights where you point (/wa radius <n>)",
        "herd" to "Point at an animal: its kind nearby follows you. Then point at a place: they go there",
        "warm" to "It gets warm where you point: snow and ice melt, the biome loses its snow. Further away covers more",
        "cold" to "It gets cold where you point: water freezes, snow settles, the biome turns snowy. Further away covers more",
        "egg" to "The mob you point at becomes a spawn egg to pick up; right-click a block with it to let that very mob out",
        "soar" to "Fly as with an elytra: right-click shoots you where you look like a rocket, glide and steer by looking, sneak to drop",
        "element" to "Turns the mob you point at into water, fire, wood, ice, earth or air, with the powers of it (/wa element <kind>); again to undo",
        "scare" to "Every mob that can see you is scared stiff of you and runs for its life for 15 s",
        "dance" to "The mobs around you dance for 12 s: they spin, hop and the notes fly",
        "conga" to "The mobs around you line up behind you and follow you in a long line for 30 s",
        "pinata" to "The mob you point at floats up, spins and goes POFF in confetti; what it drops lies scattered on the ground",
        "bounce" to "The mobs around you bounce like rubber balls for 10 s",
        "skin" to "The mob you point at looks like a person with a skin, and goes on being itself (/wa skin <name>); again to take it off",
        "statue" to "Turns the mob you point at into a statue of stone, gold, ice … (/wa statue <block>); cast it on a statue to wake it",
        "home" to "Opens a way home for 2 s: walk through and you are at your home in this world, where most of the chests you placed here stand (or your bed here)",
        "rift" to "Opens a window to the nether, the end, Haven or the overworld for 5 s: walk through (/wa rift <place>)",
        "biome" to "The land where you point becomes a biome: colours, ground and plants (/wa biome <name>)",
        "grow" to "Plants, flowers and trees grow where you point, as the biome has them; crops ripen, saplings become trees",
    )

    /** Norwegian spell names stored on wands from the old Skaper plugin. */
    val OLD_SPELLS: Map<String, String> = mapOf(
        "flate" to "floor", "vegg" to "wall", "så" to "sow", "snill" to "friendly",
        "slem" to "hostile", "stor" to "big", "liten" to "small", "løft" to "lift",
        "hent" to "fetch", "frys" to "freeze", "avvæpne" to "disarm", "skjold" to "shield",
        "klon" to "duplicate", "vokter" to "guardian", "usynlig" to "invisible", "lys" to "light",
        "avslør" to "reveal", "åpne" to "open", "vann" to "water", "ild" to "fire",
        "reparer" to "repair", "dag" to "day",
    )

    /** Spells cast at a mob: pointed at the Lion of Haven they do nothing. */
    val AT_SOMETHING: Set<String> = setOf("friendly", "hostile", "morph", "outfit", "big", "small", "lift", "fetch", "freeze",
        "disarm", "duplicate", "variant", "gold", "zombify", "tame", "ally", "pet", "ride", "possess", "apport", "statue", "skin",
        "pinata", "element", "egg", "item", "tree", "land")

    /** Spells that change the land so much that the place is made safe for rewind first. */
    val GUARDED: Set<String> = setOf("gravity", "antigravity", "storm", "forest", "garden", "reef", "meadow", "warm", "cold", "stairs",
        "roof", "path", "cozy")

    fun describe(spell: String): String = SPELLS.getValue(spell)

    /** The spell a player typed: its name, or the old Norwegian one with or without å, ø and æ. Null when there is none. */
    fun find(typed: String): String? {
        val want = Wand.ascii(typed)
        if (SPELLS.containsKey(want)) return want
        return OLD_SPELLS[typed.lowercase(Locale.ROOT)] ?: OLD_SPELLS.entries.lastOrNull { Wand.ascii(it.key) == want }?.value
    }
}
