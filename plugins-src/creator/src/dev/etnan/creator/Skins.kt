package dev.etnan.creator

import com.destroystokyo.paper.profile.ProfileProperty
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.datacomponent.item.ResolvableProfile
import java.io.File
import java.io.FileReader
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import net.kyori.adventure.key.Key
import net.kyori.adventure.resource.ResourcePackInfo
import net.kyori.adventure.resource.ResourcePackRequest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.profile.PlayerTextures

/**
 * Skins imported by skins.py (the skins/ folder on the host, through the AI bridge). Each one is described in
 * plugins/Creator/skins/<name>.json: "model" (slim|classic), "pack": true when the PNG is in the resource pack
 * (for helpers, via the profile skin patch), and "value"/"signature" when mineskin.org has signed it (for players).
 *
 * /skin <name> | reset | list    your own skin (remembered, put back on when you join). Every skin a helper can
 *                                wear can be chosen: one that is not signed yet is signed first by the chat bridge
 *                                (log line SKIN_SIGN <player>|<skin>), which then runs /skin for the player again
 * /sendpack                      (op/console) sends the current resource pack to everyone online, so a new
 *                                skin or item look shows up without a restart
 */
class Skins(private val plugin: JavaPlugin) : Listener {
    companion object {
        @JvmStatic
        fun slug(name: String): String {
            val s = name.lowercase(Locale.ROOT).replace("æ", "ae").replace("ø", "o").replace("å", "a").replace(Regex("\\.png\$"), "")
                .replace(Regex("[^a-z0-9_-]"), "_").replace(Regex("_+"), "_").replace(Regex("^[_-]+|[_-]+\$"), "")
            return if (s.length > 40) s.substring(0, 40) else s
        }

        /** The pack's address for this build: ?v=<sha1> in place of the old one, so a host that keeps the old file
         *  for a while (GitHub after a replace) hands out the new one at once. */
        @JvmStatic
        fun packUrl(url: String, hash: String): String = url.substringBefore('?') + "?v=" + hash
    }

    private val dir = File(plugin.dataFolder, "skins")
    private val stateFile = File(plugin.dataFolder, "skins-state.yml")
    private val state = YamlConfiguration.loadConfiguration(stateFile)
    private var hash: String? = null
    private var stamp = -1L
    private val asked = HashMap<String, Long>()                     // skin -> when signing was asked for

    private fun info(slug: String): JsonObject? {
        val f = File(dir, "$slug.json")
        if (slug.isEmpty() || !f.isFile) return null
        return try {
            FileReader(f).use { JsonParser.parseReader(it).asJsonObject }
        } catch (e: Exception) {
            null
        }
    }

    fun names(): MutableList<String> =
        (dir.list() ?: emptyArray()).filter { it.endsWith(".json") }.map { it.dropLast(5) }.sorted().toMutableList()

    private fun inPack(j: JsonObject?): Boolean = j != null && j.has("pack") && j.get("pack").asBoolean

    private fun model(j: JsonObject): PlayerTextures.SkinModel =
        if (j.has("model") && j.get("model").asString == "slim") PlayerTextures.SkinModel.SLIM else PlayerTextures.SkinModel.CLASSIC

    /** Profile for a helper/mannequin that uses the PNG from the resource pack, or null if that skin is not in the pack. */
    fun packProfile(slug: String): ResolvableProfile? {
        val j = info(slug)
        if (j == null || !inPack(j)) return null
        return ResolvableProfile.resolvableProfile()
            .skinPatch { b -> b.body(Key.key("supermann", "entity/skins/$slug")).model(model(j)) }
            .build()
    }

    /** Profile for a statue of a mob with this skin: the skin carved in stone (statue_pack.py), or null. */
    fun statueProfile(slug: String, look: String): ResolvableProfile? {
        val j = info(slug)
        if (j == null || !inPack(j)) return null
        return ResolvableProfile.resolvableProfile()
            .skinPatch { b -> b.body(Key.key("supermann", "entity/statue/$look/skins/$slug")).model(model(j)) }
            .build()
    }

    /** The Mojang-signed texture of a skin (value, signature), when it has been signed. */
    fun signed(slug: String): Array<String>? {
        val j = info(slug)
        return if (j == null || !j.has("value") || !j.has("signature")) null else arrayOf(j.get("value").asString, j.get("signature").asString)
    }

    // --- Player skins ----------------------------------------------------------------------------------

    /** Remembers the skin Mojang gave the player, so /skin reset can put it back. */
    private fun keepOriginal(p: Player) {
        val id = p.uniqueId.toString()
        for (pp in p.playerProfile.properties)
            if (pp.name == "textures") {
                state.set("$id.original.value", pp.value)
                state.set("$id.original.signature", pp.signature)
            }
    }

    private fun wear(p: Player, slug: String): Boolean {
        val tex = signed(slug) ?: return false
        val id = p.uniqueId.toString()
        if (!state.contains("$id.original")) keepOriginal(p)
        val prof = p.playerProfile
        prof.setProperty(ProfileProperty("textures", tex[0], tex[1]))
        p.playerProfile = prof
        state.set("$id.skin", slug)
        save()
        return true
    }

    private fun reset(p: Player) {
        val id = p.uniqueId.toString()
        val v = state.getString("$id.original.value")
        val sig = state.getString("$id.original.signature")
        state.set("$id.skin", null)
        save()
        if (v == null) return
        val prof = p.playerProfile
        prof.setProperty(ProfileProperty("textures", v, sig))
        p.playerProfile = prof
    }

    private fun save() {
        try { state.save(stateFile) } catch (e: IOException) { plugin.logger.warning("Could not save skins-state.yml: ${e.message}") }
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {
        val p = e.player
        // Mojang hands out the real skin on every login: remember it fresh, then put the chosen one back on.
        keepOriginal(p)
        val chosen = state.getString("${p.uniqueId}.skin")
        if (chosen != null) Bukkit.getScheduler().runTaskLater(plugin, Runnable { if (p.isOnline) wear(p, chosen) }, 20L)
        // The pack may have changed since the server started (new skins): then the hash in server.properties is old.
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            val sp = Bukkit.getServerResourcePack()
            val now = packHash()
            if (p.isOnline && sp != null && now != null && !now.equals(sp.hash, ignoreCase = true)) sendPack(listOf(p))
        }, 60L)
    }

    // --- Resource pack ---------------------------------------------------------------------------------

    /** The pack file the server's URL points at, in the folder the mc-pack web server serves (data/resourcepack). */
    private fun packFile(): File? {
        val url: String = Bukkit.getServerResourcePack()?.url ?: return null
        val f = File(File(Bukkit.getWorldContainer(), "resourcepack"), url.substringAfterLast('/'))
        return if (f.isFile) f else null
    }

    private fun packHash(): String? {
        val f = packFile() ?: return null
        if (f.lastModified() == stamp && hash != null) return hash
        return try {
            Files.newInputStream(f.toPath()).use { ins ->
                val md = MessageDigest.getInstance("SHA-1")
                val buf = ByteArray(65536)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
                hash = HexFormat.of().formatHex(md.digest())
                stamp = f.lastModified()
                hash
            }
        } catch (e: Exception) {
            null
        }
    }

    fun sendPack(to: Collection<Player>): Int {
        val sp = Bukkit.getServerResourcePack()
        val h = packHash()
        if (sp == null || h == null) return 0
        val req = ResourcePackRequest.resourcePackRequest()
            .packs(ResourcePackInfo.resourcePackInfo(sp.id, URI.create(packUrl(sp.url, h)), h))
            .replace(true).required(sp.isRequired).build()
        for (p in to) p.sendResourcePacks(req)
        return to.size
    }

    // --- Commands --------------------------------------------------------------------------------------

    fun register(r: Commands) {
        r.register("skin", "Your skin: /skin <name> | reset | list (the same skins as /helper skin)", object : BasicCommand {
            override fun execute(src: CommandSourceStack, args: Array<String>) {
                val p = src.executor as? Player
                if (p == null) { src.sender.sendMessage("Run it as a player."); return }
                val a = if (args.isEmpty()) "list" else slug(args.joinToString("_"))
                if (a == "list") {
                    p.sendMessage(Component.text("Skins: ${names().joinToString(", ")}. /skin <name> puts one on, /skin reset gives you your own back.", NamedTextColor.GOLD))
                } else if (a == "reset") {
                    reset(p)
                    p.sendMessage(Component.text("Your normal skin is back.", NamedTextColor.GOLD))
                } else if (wear(p, a)) {
                    p.sendMessage(Component.text("You now have the skin $a. /skin reset gives you your own back.", NamedTextColor.GOLD))
                } else if (info(a) == null) {
                    p.sendMessage(Component.text("No skin called $a. /skin list shows them, Tab completes the name.", NamedTextColor.RED))
                } else {                                                    // in the pack, but Minecraft only shows a signed skin on a player
                    val was = asked[a]
                    val now = System.currentTimeMillis()
                    if (was == null || now - was > 60_000) {
                        asked[a] = now
                        plugin.logger.info("SKIN_SIGN ${p.name}|$a")
                    }
                    p.sendMessage(Component.text("Getting the skin $a ready, it is on you in a few seconds.", NamedTextColor.GRAY))
                }
            }

            override fun suggest(src: CommandSourceStack, args: Array<String>): Collection<String> {
                val part = if (args.isEmpty()) "" else args[args.size - 1].lowercase(Locale.ROOT)   // "boy" also finds blueboy
                return (names() + "reset").filter { it.contains(part) }
            }
        })
        r.register("sendpack", "Sends the current resource pack to everyone online (op)", BasicCommand { src, _ ->
            if (!src.sender.hasPermission("creator.sendpack")) { src.sender.sendMessage("Only ops."); return@BasicCommand }
            src.sender.sendMessage("Sent the resource pack to ${sendPack(Pure.players())} players.")
        })
    }
}
