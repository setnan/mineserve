package dev.etnan.creator

import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.server.RemoteServerCommandEvent
import org.bukkit.event.server.ServerCommandEvent

/**
 * New worlds always get lower-case names: `/new Skog`, `/mv create Skog normal` and `mineserve new-world Skog` all make
 * the world `skog` (and with it `skog_nether`, `skog_the_end` and `skog_haven`). Existing worlds keep their names.
 *
 * A new normal world with a number or "one" in its name becomes a OneBlock world with that many blocks (see
 * [OneBlock]): the command gets `--generator Creator:oneblock` (or `oneblock3` and so on), unless it names a generator itself.
 */
class WorldNames : Listener {

    private val create = Regex("""^(/?)((?:multiverse-core:)?mv\s+create|mvcreate|new)(\s+)(\S+)(.*)$""", RegexOption.IGNORE_CASE)
    private val generator = Regex("""(^|\s)(-g|--generator)(\s|$)""")

    fun normalise(command: String): String {
        val m = create.matchEntire(command) ?: return command
        val (slash, verb, space, name, rest) = m.destructured
        val lower = name.lowercase()
        return "$slash$verb$space$lower$rest" + if (oneBlock(command)) " --generator Creator:${OneBlock.generatorId(OneBlock.blocksFor(lower))}" else ""
    }

    /** Does this command make a OneBlock world? /new is always a normal world; mv create says which kind. */
    private fun oneBlock(command: String): Boolean {
        val m = create.matchEntire(command) ?: return false
        val (_, verb, _, name, rest) = m.destructured
        val normal = verb.equals("new", true) || rest.trim().split(Regex("\\s+")).first().equals("normal", true)
        return normal && OneBlock.named(name) && !generator.containsMatchIn(rest)
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onPlayer(e: PlayerCommandPreprocessEvent) {
        val before = e.message
        val n = normalise(before)
        if (n == before) return
        e.message = n
        val was = create.matchEntire(before)!!.groupValues[4]
        if (was != was.lowercase()) e.player.sendMessage("World names are lower case: ${was.lowercase()}")
        if (oneBlock(before)) e.player.sendMessage("${was.lowercase()} becomes a OneBlock world with ${OneBlock.blocksFor(was)} block(s): the number in its name")
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onConsole(e: ServerCommandEvent) {
        e.command = normalise(e.command)
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onRcon(e: RemoteServerCommandEvent) = onConsole(e)               // RCON has a handler list of its own
}
