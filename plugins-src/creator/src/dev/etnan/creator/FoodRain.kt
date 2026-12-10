package dev.etnan.creator

import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector

/**
 * The foodrain spell of the Magic Wand: for a few seconds the food you chose falls from a small cloud over where you
 * point (or over you). The food is real: pick it up and eat it. One rain per player at a time.
 */
class FoodRain(private val plugin: JavaPlugin) {
    private val raining = HashSet<UUID>()

    fun cast(p: Player, food: String): Boolean {
        val m = FOODS[food] ?: return say(p, "Choose a dish first: /wa foodrain <food>")
        if (p.uniqueId in raining) return say(p, "It is raining already")
        val hit = p.rayTraceBlocks(RANGE, FluidCollisionMode.ALWAYS)
        val centre = (hit?.hitPosition?.toLocation(p.world) ?: p.location).add(0.0, 1.0, 0.0)
        val top = minOf(centre.y + HEIGHT, p.world.maxHeight - 1.0)
        val w = p.world
        val rnd = ThreadLocalRandom.current()
        raining += p.uniqueId
        w.playSound(centre, Sound.WEATHER_RAIN_ABOVE, 1.5f, 1.2f)
        p.sendActionBar(Component.text("It is raining " + food.replace('_', ' ') + "!", NamedTextColor.GOLD))
        var n = 0
        Bukkit.getScheduler().runTaskTimer(plugin, { task ->
            if (n++ >= DROPS || !p.isOnline || p.world !== w) { raining -= p.uniqueId; task.cancel(); return@runTaskTimer }
            val a = rnd.nextDouble(Math.PI * 2)
            val d = RADIUS * Math.sqrt(rnd.nextDouble())
            val at = centre.clone().add(Math.cos(a) * d, 0.0, Math.sin(a) * d)
            at.y = top
            if (!at.block.isPassable) return@runTaskTimer             // a roof or a mountain is in the way there
            w.dropItem(at, ItemStack(m)) { it.velocity = Vector(0.0, -0.1, 0.0); it.pickupDelay = 10 }
            if (n % 4 == 0) w.spawnParticle(Particle.CLOUD, centre.x, top + 0.5, centre.z, 20, RADIUS / 2, 0.3, RADIUS / 2, 0.0)
            if (n % 10 == 0) w.playSound(at, Sound.ENTITY_CHICKEN_EGG, 0.8f, 1.4f)
        }, 5L, 2L)
        return true
    }

    private fun say(p: Player, text: String): Boolean {
        p.sendActionBar(Component.text(text, NamedTextColor.RED))
        return false
    }

    companion object {
        const val DEFAULT = "cookie"
        private const val RANGE = 64.0
        private const val RADIUS = 5.0
        private const val HEIGHT = 14.0
        private const val DROPS = 80                                  // one every other tick: eight seconds

        /** Everything that can be eaten, and cake: name -> item, from a to z. */
        @Suppress("DEPRECATION")
        val FOODS: Map<String, Material> = Material.entries
            .filter { !it.isLegacy && it.isItem && (it.isEdible || it == Material.CAKE) }
            .sortedBy { it.key.key }
            .associateTo(LinkedHashMap()) { it.key.key to it }
    }
}
