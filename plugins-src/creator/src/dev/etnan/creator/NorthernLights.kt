package dev.etnan.creator

import java.io.File
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin

/**
 * The aurora spell of the Magic Wand: the real northern lights, every night, in the world where it was cast (cast again
 * to turn them off). The lights themselves are drawn by the players' shader pack (Complementary), which shows them at
 * full moon when its setting "Aurora Condition" is "Full Moon" or "Full Moon or Snowy Biome". So in a world with the
 * lights on, every player there is told a time that is whole days off, so that the moon they see is full every night.
 * Only the moon they see changes: the time of day, and the server's own moon (slimes), stay as they are.
 * The worlds are kept in aurora.txt.
 */
class NorthernLights(private val plugin: JavaPlugin) {
    private val file = File(plugin.dataFolder, "aurora.txt")
    private val worlds = HashSet<String>()

    init {
        if (file.exists()) worlds += file.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        Bukkit.getScheduler().runTaskTimer(plugin, Runnable { for (p in Bukkit.getOnlinePlayers()) adjust(p) }, 40L, 40L)
    }

    /** Turns the northern lights of p's world on or off. */
    fun toggle(p: Player): Boolean {
        val w = p.world
        if (w.environment != World.Environment.NORMAL) {
            p.sendActionBar(Component.text("There is no night sky here", NamedTextColor.RED))
            return false
        }
        val on = worlds.add(w.name)
        if (!on) worlds.remove(w.name)
        plugin.dataFolder.mkdirs()
        file.writeText(worlds.sorted().joinToString("\n"))
        for (q in w.players) adjust(q)
        w.playSound(p.location, Sound.BLOCK_AMETHYST_BLOCK_RESONATE, 1.5f, if (on) 0.5f else 0.8f)
        val night = w.time in 12500..23500
        p.sendActionBar(Component.text(when {
            !on -> "The northern lights are off in this world"
            night && !w.isClearWeather -> "Northern lights every night in this world, when the sky clears"
            night -> "Northern lights every night in this world. Look up!"
            else -> "Northern lights tonight, and every night in this world"
        }, NamedTextColor.GOLD))
        return true
    }

    /** The whole days p's clock is moved so that the moon is full (or not moved at all, where the lights are off). */
    private fun adjust(p: Player) {
        val w = p.world
        var want = 0L
        if (w.name in worlds && w.environment == World.Environment.NORMAL) {
            val clock = p.playerTime - p.playerTimeOffset            // the clock of the world, as the player would be told it
            val day = Math.floorMod(Math.floorDiv(clock, DAY), PHASES)
            want = Math.floorMod(PHASES - day, PHASES) * DAY
        }
        if (!p.isPlayerTimeRelative || p.playerTimeOffset != want) p.setPlayerTime(want, true)
    }

    fun shutdown() {
        for (p in Bukkit.getOnlinePlayers()) if (p.playerTimeOffset != 0L) p.resetPlayerTime()
    }

    private companion object {
        const val DAY = 24000L
        const val PHASES = 8L                                         // the moon is full on the first day of every eight
    }
}
