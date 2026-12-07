package dev.etnan.creator

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.EnderDragon
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import java.io.File

/**
 * The wand's apport spell: sends the mob you point at to one of your saved places (a pen, a stable, a pond …).
 *
 *  /wa apport set <name>     saves where you stand (and chooses it)
 *  /wa apport <name>         chooses the place the wand sends to
 *  /wa apport list | delete <name>
 *
 * Places are per player, in any world (not the pure worlds, lava or winter), kept in plugins/Creator/apport.yml.
 * A sent mob stays there: it is not removed when nobody is near. Your own pet stays too (it does not come back to you)
 * until you call it with the fetch spell. Not for players, helpers, the Lion, angels, builders, the Ender Dragon, a
 * possessed body or another player's pet.
 */
class Apport(private val plugin: JavaPlugin) {

    companion object { const val MAX = 50 }

    private val file = File(plugin.dataFolder, "apport.yml")
    private val yml = YamlConfiguration.loadConfiguration(file)
    private val stayKey = NamespacedKey(plugin, "pet_stay")

    private fun path(p: Player, name: String) = "players.${p.uniqueId}.${name.lowercase()}"

    fun names(p: Player): List<String> = yml.getConfigurationSection("players.${p.uniqueId}")?.getKeys(false)?.sorted() ?: emptyList()

    fun place(p: Player, name: String): Location? {
        val s = yml.getString(path(p, name)) ?: return null
        val a = s.split(",")
        val w = Bukkit.getWorld(a[0]) ?: return null
        return Location(w, a[1].toDouble(), a[2].toDouble(), a[3].toDouble(), a[4].toFloat(), 0f)
    }

    private fun allowed(w: org.bukkit.World) = !Pure.isPure(w) && !LavaRise.isLava(w) && !WinterGame.isWinter(w)

    /** Saves where p stands. False (with a message) when it cannot. */
    fun save(p: Player, name: String): Boolean {
        val n = name.lowercase()
        if (!n.matches(Regex("[a-z0-9_\\-æøå]{1,24}"))) { p.sendMessage("A place name is letters, digits, - and _ (up to 24)."); return false }
        if (n in setOf("set", "delete", "list")) { p.sendMessage("Choose another name."); return false }
        if (!allowed(p.world)) { p.sendMessage("No apport places in this world."); return false }
        if (place(p, n) == null && names(p).size >= MAX) { p.sendMessage("You have $MAX places already: delete one first."); return false }
        val l = p.location
        yml.set(path(p, n), "${l.world.name},${l.blockX + 0.5},${l.y},${l.blockZ + 0.5},${l.yaw}")
        yml.save(file)
        p.sendMessage(Component.text("Saved the place \"$n\" here. Point the wand (apport) at a mob to send it here.", NamedTextColor.GOLD))
        return true
    }

    fun delete(p: Player, name: String) {
        if (place(p, name) == null && yml.getString(path(p, name)) == null) { p.sendMessage("You have no place \"$name\"."); return }
        yml.set(path(p, name), null)
        yml.save(file)
        p.sendMessage("Deleted the place \"${name.lowercase()}\".")
    }

    fun list(p: Player) {
        val ns = names(p)
        if (ns.isEmpty()) { p.sendMessage("No places yet. Stand where mobs should go and type /wa apport set <name>."); return }
        val sb = StringBuilder("Your apport places:")
        for (n in ns) {
            val l = place(p, n)
            sb.append("\n  $n – ").append(if (l == null) "(world gone)" else "${l.world.name} ${l.blockX} ${l.blockY} ${l.blockZ}")
        }
        p.sendMessage(sb.toString())
    }

    /** Sends t to p's place [name]. */
    fun send(p: Player, t: LivingEntity?, name: String?, isBody: (LivingEntity) -> Boolean): Boolean {
        fun no(msg: String): Boolean { p.sendActionBar(Component.text(msg, NamedTextColor.RED)); return false }
        if (name == null) return no("Choose a place first: /wa apport <name> (or /wa apport set <name>)")
        val to = place(p, name) ?: return no("You have no place \"$name\" (or its world is gone)")
        if (!allowed(to.world)) return no("That place is in a world without powers")
        val m = t as? Mob ?: return no("Point at a mob")
        val pdc = m.persistentDataContainer
        if (m is EnderDragon || isBody(m) || pdc.has(NamespacedKey(plugin, "helper_owner")) || pdc.has(NamespacedKey(plugin, "the_lion"))
            || pdc.get(NamespacedKey(plugin, "haven_role"), PersistentDataType.STRING) != null) return no("That one cannot be sent")
        val owner = pdc.get(NamespacedKey(plugin, "pet_owner"), PersistentDataType.STRING)
        if (owner != null && owner != p.uniqueId.toString()) return no("That is someone else's pet")
        val at = to.clone()
        for (i in 0 until 4) {                                    // a block put there since: go up a little
            if (at.block.isPassable && at.clone().add(0.0, 1.0, 0.0).block.isPassable) break
            at.add(0.0, 1.0, 0.0)
        }
        if (m.isInsideVehicle) m.leaveVehicle()
        m.eject()
        m.world.spawnParticle(Particle.PORTAL, m.location.add(0.0, m.height / 2, 0.0), 60, 0.4, m.height / 2, 0.4, 0.3)
        m.world.playSound(m.location, Sound.ENTITY_ENDERMAN_TELEPORT, 0.8f, 1.0f)
        m.target = null
        if (!m.teleport(at)) return no("It could not be sent")
        m.isPersistent = true
        m.removeWhenFarAway = false
        if (owner != null) pdc.set(stayKey, PersistentDataType.BYTE, 1)       // your pet stays there
        at.world.spawnParticle(Particle.REVERSE_PORTAL, at.clone().add(0.0, m.height / 2, 0.0), 60, 0.4, m.height / 2, 0.4, 0.05)
        at.world.playSound(at, Sound.ENTITY_ENDERMAN_TELEPORT, 0.8f, 1.2f)
        p.sendActionBar(Component.text("Sent to \"${name.lowercase()}\"" + if (owner != null) " – your pet stays there until you fetch it" else "", NamedTextColor.GOLD))
        return true
    }
}
