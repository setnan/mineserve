package dev.etnan.creator

import java.io.File
import java.lang.reflect.Method
import java.util.Optional
import java.util.UUID
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffectType

/**
 * Players in another dimension on the locator bar. The game only shows players of the dimension you are in; here a
 * player in the nether or the Haven of your world (or in its overworld, when you are the one away) is shown where they
 * would come out if there were a portal right where they stand: the nether is 8 blocks to one, Haven 16 to one.
 * The End has no place in the overworld and is left out.
 *
 * The server has no entity to show at that spot, so the mark is sent to each player directly, as the packet the game
 * itself sends for a waypoint. Paper has no API for it: the server's own classes are reached by name (they changed
 * names before and may again; then this logs one line and does nothing). The mark has the player's head, like the
 * game's own (the styles heads.py makes), and its own id, so it never gets in the way of the real one.
 */
class FarWaypoints(private val plugin: JavaPlugin) : Listener {
    private class Mark(val x: Int, val y: Int, val z: Int)

    private val shown = HashMap<UUID, HashMap<UUID, Mark>>()        // viewer -> player away -> where the mark is
    private val heads: Set<String> = headStyles()
    private var nms: Nms? = try { Nms() } catch (e: ReflectiveOperationException) {
        plugin.logger.warning("Players in other dimensions are not shown on the locator bar: " + e); null
    }

    init {
        if (nms != null) Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tick() }, 20L, PERIOD)
    }

    private fun scale(w: World): Double? = Haven.blocksPerBlock(w)

    private fun hidden(p: Player): Boolean =
        p.gameMode == GameMode.SPECTATOR || p.isSneaking || p.isInvisible || p.hasPotionEffect(PotionEffectType.INVISIBILITY)

    private fun tick() {
        val n = nms ?: return
        val players = Bukkit.getOnlinePlayers()
        try {
            for (v in players) {
                val mine = shown.getOrPut(v.uniqueId) { HashMap() }
                val sv = scale(v.world)
                val seen = HashSet<UUID>()
                if (sv != null) for (t in players) {
                    if (t === v || t.world === v.world || Haven.root(t.world) != Haven.root(v.world) || hidden(t) || !v.canSee(t)) continue
                    val k = (scale(t.world) ?: continue) / sv
                    val l = t.location
                    val m = Mark(Math.floor(l.x * k).toInt(), l.blockY, Math.floor(l.z * k).toInt())
                    seen += t.uniqueId
                    val old = mine[t.uniqueId]
                    if (old != null && old.x == m.x && old.y == m.y && old.z == m.z) continue
                    n.show(v, markId(t), style(t), m.x, m.y, m.z)
                    mine[t.uniqueId] = m
                }
                val gone = mine.keys.filter { it !in seen }
                for (id in gone) { n.hide(v, markId(id)); mine.remove(id) }
            }
        } catch (e: ReflectiveOperationException) {
            plugin.logger.warning("Players in other dimensions are no longer shown on the locator bar: " + (e.cause ?: e))
            nms = null
        }
    }

    private fun markId(t: Player): UUID = markId(t.uniqueId)

    private fun markId(id: UUID): UUID = UUID.nameUUIDFromBytes(("far:$id").toByteArray())

    /** The head of the player when heads.py made one, else the game's own dot. */
    private fun style(t: Player): String {
        val key = t.name.lowercase().replace(Regex("[^a-z0-9_]"), "_")
        return if (key in heads) "supermann:$key" else "minecraft:default"
    }

    private fun headStyles(): Set<String> {
        val f = File(Bukkit.getWorldContainer(), Bukkit.getWorlds()[0].name + "/datapacks/supermann/data/supermann/function/heads_style.mcfunction")
        if (!f.exists()) return emptySet()
        return Regex("style set supermann:([a-z0-9_]+)").findAll(f.readText()).map { it.groupValues[1] }.toSet()
    }

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) {
        shown.remove(e.player.uniqueId)                              // the marks others have of them go in the next tick
    }

    fun shutdown() {
        val n = nms ?: return
        try {
            for ((viewer, marks) in shown) Bukkit.getPlayer(viewer)?.let { v -> for (id in marks.keys) n.hide(v, markId(id)) }
        } catch (e: ReflectiveOperationException) { /* the server is stopping anyway */ }
        shown.clear()
    }

    /** The server's own waypoint packet, by name. */
    private class Nms {
        private val packet = Class.forName("net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket")
        private val iconClass = Class.forName("net.minecraft.world.waypoints.Waypoint\$Icon")
        private val vec = Class.forName("net.minecraft.core.Vec3i").getConstructor(Int::class.java, Int::class.java, Int::class.java)
        private val add: Method = packet.getMethod("addWaypointPosition", UUID::class.java, iconClass, vec.declaringClass)
        private val remove: Method = packet.getMethod("removeWaypoint", UUID::class.java)
        private val styleField = iconClass.getField("style")
        private val colorField = iconClass.getField("color")
        private val identifier: Method = Class.forName("net.minecraft.resources.Identifier").getMethod("parse", String::class.java)
        private val resourceKey = Class.forName("net.minecraft.resources.ResourceKey")
        private val keyOf: Method = resourceKey.getMethod("create", resourceKey, identifier.declaringClass)
        private val styles: Any = Class.forName("net.minecraft.world.waypoints.WaypointStyleAssets").getField("ROOT_ID").get(null)
        private val handle: Method = Class.forName("org.bukkit.craftbukkit.entity.CraftPlayer").getMethod("getHandle")
        private val connection = Class.forName("net.minecraft.server.level.ServerPlayer").getField("connection")
        private val send: Method = Class.forName("net.minecraft.server.network.ServerCommonPacketListenerImpl")
            .getMethod("send", Class.forName("net.minecraft.network.protocol.Packet"))

        fun show(to: Player, id: UUID, style: String, x: Int, y: Int, z: Int) {
            val icon = iconClass.getConstructor().newInstance()
            styleField.set(icon, keyOf.invoke(null, styles, identifier.invoke(null, style)))
            colorField.set(icon, Optional.of(0xFFFFFF))              // white: the head is not tinted
            send(to, add.invoke(null, id, icon, vec.newInstance(x, y, z)))
        }

        fun hide(to: Player, id: UUID) = send(to, remove.invoke(null, id))

        private fun send(to: Player, p: Any) {
            val c = connection.get(handle.invoke(to)) ?: return
            send.invoke(c, p)
        }
    }

    private companion object {
        const val PERIOD = 10L                                        // ticks between looks: twice a second
    }
}
