package dev.etnan.creator

import com.destroystokyo.paper.profile.ProfileProperty
import java.util.ArrayDeque
import java.util.Locale
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.block.BlockFace
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType

/** The helper and its owner moving together: merging (the helper inside you, with its size, strength, light and
 *  flight, and its jobs done on autopilot), and bridges or steps under your feet. */
class Movement(@JvmField val core: Helper) {

    /** A block from the bag (cobblestone when it has none) where the owner is about to step: under the next step
     *  when walking straight ahead, as a step up when looking up. Not when looking down, so you can still climb down. */
    fun bridge(p: Player, h: Helper.H) {
        if (p.isFlying || p.isGliding || p.isInsideVehicle || p.isSwimming || p.isDead || Helper.dist2(h.w, p.location) > 24 * 24) return
        val l = p.location
        if (l.pitch > 40 || !l.clone().subtract(0.0, 0.1, 0.0).block.type.isSolid) return    // only with ground under you
        val d = l.direction.setY(0)
        if (d.lengthSquared() < 0.01) return
        val feet = l.block
        val ahead = l.clone().add(d.normalize()).block
        if (ahead == feet) return
        val spot = if (l.pitch < -30) ahead else ahead.getRelative(BlockFace.DOWN)
        if (!(spot.isEmpty || spot.isLiquid)) return
        if (l.pitch < -30 && !(spot.getRelative(BlockFace.UP).isPassable && spot.getRelative(0, 2, 0).isPassable)) return
        var m = Material.COBBLESTONE
        val bag = core.bag(p.uniqueId)
        for (i in 0 until bag.size) {
            val it = bag.getItem(i)
            if (it == null || Helper.empty(it) || !it.type.isBlock || !it.type.isOccluding || it.type.hasGravity()) continue
            m = it.type
            it.amount -= 1
            bag.setItem(i, if (it.amount > 0) it else null)
            core.dirty.add(p.uniqueId)
            break
        }
        spot.type = m
        spot.world.playSound(spot.location, spot.blockSoundGroup.placeSound, 0.7f, 1f)
        core.swing(p, h)
    }

    fun merged(e: Entity): Boolean = core.helpers[e.uniqueId]?.merged == true

    /** The owner's own speed while merged follows the helper's size too. */
    fun speedBoost(p: Player, on: Boolean) {
        val a = p.getAttribute(Attribute.MOVEMENT_SPEED) ?: return
        a.removeModifier(core.speedKey)
        val f = core.speed(p.uniqueId) - 1
        if (on && f > 0.01) a.addModifier(AttributeModifier(core.speedKey, f, AttributeModifier.Operation.MULTIPLY_SCALAR_1))
    }

    /** Merged: a shining being, with light that drifts around the body (no outline), and the helper's own looks. */
    fun shine(p: Player, on: Boolean) {
        val t = Bukkit.getScoreboardManager().mainScoreboard.getTeam("helper_shine")
        if (t != null && t.hasEntry(p.name)) t.removeEntry(p.name)
        p.isGlowing = false
        if (on) core.wearSkin(p, true)
    }

    fun resize(p: Player, h: Helper.H, size: Double, show: Boolean) {
        val id = p.uniqueId
        var v = size.coerceIn(Helper.MIN_SIZE, Helper.MAX_SIZE)
        if (Math.abs(v - 1.0) < 0.1) v = 1.0
        core.conf.set(core.path(id, "size"), v)
        core.save()
        h.fit = v
        Helper.set(h.m, Attribute.SCALE, v)
        Helper.set(h.w, Attribute.MOVEMENT_SPEED, 0.38 * core.speed(id))
        if (h.merged) { Helper.set(p, Attribute.SCALE, v); speedBoost(p, true) }
        if (core.tiny(id)) core.forget(p, h)
        if (!show) return
        val who: Entity = if (h.merged) p else h.m
        p.spawnParticle(Particle.WITCH, who.location.add(0.0, who.height / 2, 0.0), 30, 0.4, 0.6, 0.4, 0.0)
        Helper.bar(p, String.format(Locale.ROOT, "Size: %.2f× · hits for %.0f · speed +%.0f %%%s", v, core.damage(id), (core.speed(id) - 1) * 100,
            if (core.tiny(id)) " · monsters don't notice " + (if (h.merged) "you" else "it") else ""))
    }

    /** The owner gets their own size back and stops glowing (after a split, a logout or a crash while merged). */
    fun ownBody(p: Player) {
        val id = p.uniqueId
        val k = core.path(id, "ownsize")
        if (!core.conf.contains(k)) return
        Helper.set(p, Attribute.SCALE, core.conf.getDouble(k, 1.0))
        speedBoost(p, false)
        shine(p, false)
        val ov = core.conf.getString(core.path(id, "ownskin.value"))
        val os = core.conf.getString(core.path(id, "ownskin.signature"))
        core.conf.set(core.path(id, "ownskin"), null)
        if (ov != null && p.isOnline) {
            val prof = p.playerProfile
            prof.setProperty(ProfileProperty("textures", ov, os))
            p.playerProfile = prof
        }
        p.flySpeed = 0.1f
        val own = core.conf.getBoolean(core.path(id, "ownflight"))          // had flight already (fly power)
        core.conf.set(core.path(id, "ownflight"), null)
        if (!own && p.gameMode != GameMode.CREATIVE && p.gameMode != GameMode.SPECTATOR) {
            if (p.isFlying) p.addPotionEffect(PotionEffect(PotionEffectType.SLOW_FALLING, 300, 0))   // a soft landing
            p.isFlying = false
            p.allowFlight = false
        }
        core.conf.set(k, null)
        core.save()
    }

    fun merge(p: Player, h: Helper.H) {
        if (h.merged) { core.say(p, "We already are one."); return }
        core.release(h)
        h.merged = true
        h.goal = null
        h.w.isAware = false
        h.w.target = null
        h.m.isVisibleByDefault = false
        p.hideEntity(core.plugin, h.w)
        p.hideEntity(core.plugin, h.m)
        val own = p.getAttribute(Attribute.SCALE)
        core.conf.set(core.path(p.uniqueId, "ownsize"), own?.baseValue ?: 1.0)
        core.conf.set(core.path(p.uniqueId, "ownflight"), p.allowFlight)
        core.save()
        Helper.set(p, Attribute.SCALE, core.size(p.uniqueId))                // the owner takes the helper's size and speed, and shines
        speedBoost(p, true)
        if (core.tiny(p.uniqueId)) core.forget(p, h)
        shine(p, true)
        val l = p.location.add(0.0, 1.0, 0.0)
        p.spawnParticle(Particle.TOTEM_OF_UNDYING, l, 60, 0.4, 0.8, 0.4, 0.3)
        p.playSound(l, Sound.BLOCK_BEACON_ACTIVATE, 0.8f, 1.4f)
        core.say(p, "We are one now. Nothing can hurt you, and you hit as hard as I do. You can fly: double-tap jump. Tell me what to do and your body does it; move or swing and you are in control again. Say split to let me out.")
    }

    fun split(p: Player, h: Helper.H) {
        if (!h.merged) { core.say(p, "We are not merged."); return }
        core.release(h)
        h.merged = false
        h.goal = null
        if (h.gliding) { h.gliding = false; p.isGliding = false }
        ownBody(p)
        h.w.isAware = true
        h.w.teleport(p.location.add(p.location.direction.setY(0).normalize().multiply(-1.5)))
        h.m.isVisibleByDefault = core.flag(p.uniqueId, "show", false)
        p.showEntity(core.plugin, h.w)
        p.showEntity(core.plugin, h.m)
        val l = h.w.location.add(0.0, 1.0, 0.0)
        p.spawnParticle(Particle.CLOUD, l, 25, 0.3, 0.6, 0.3, 0.03)
        p.playSound(l, Sound.BLOCK_BEACON_DEACTIVATE, 0.8f, 1.4f)
        core.say(p, "I am out again.")
    }

    /** The owner takes over from the autopilot. */
    fun control(p: Player, h: Helper.H) {
        h.job = Helper.Job.NONE
        h.queue = ArrayDeque()
        h.goal = null
        Helper.bar(p, "You are in control again")
    }

    /** Every tick while merged: the hidden wolf stays on the owner (everything else measures from it), a movement
     *  key ends the job, and otherwise the owner is walked towards where the job needs them. */
    fun autopilot(p: Player, h: Helper.H) {
        val at = p.location
        if (h.w.world !== at.world || h.w.location.distanceSquared(at) > 0.01) h.w.teleport(at)
        if (!p.allowFlight) p.allowFlight = true                             // merged you fly (the fly power turns it off on world changes)
        val fly = Math.min(0.3, 0.1 * core.speed(p.uniqueId)).toFloat()
        if (Math.abs(p.flySpeed - fly) > 0.001) p.flySpeed = fly
        val keys = p.currentInput                                            // sprint forward in the air: glide where you look
        if (!h.gliding && p.isFlying && keys.isSprint && keys.isForward) {
            h.gliding = true
            p.isFlying = false
        }
        if (h.gliding) {
            if (!keys.isSprint || p.isOnGround || p.isInWater) {
                h.gliding = false
                p.isGliding = false
                if (!p.isOnGround) p.isFlying = true                         // back to hovering
            } else {
                if (!p.isGliding) p.isGliding = true
                p.velocity = at.direction.multiply(1.1 * core.speed(p.uniqueId))
            }
        }
        if (h.job == Helper.Job.NONE) return
        val inp = p.currentInput
        if (inp.isForward || inp.isBackward || inp.isLeft || inp.isRight) { control(p, h); return }
        val goal = h.goal
        if (goal == null || goal.world !== at.world) return
        val d = goal.toVector().subtract(at.toVector()).setY(0)
        if (d.lengthSquared() < 1) return
        val last = h.last
        val moved = last == null || last.world !== at.world || last.distanceSquared(at) > 0.0004
        h.still = if (moved) 0 else h.still + 1
        h.last = at
        d.normalize().multiply(0.24)
        d.setY(if (h.still > 3 && p.isOnGround) 0.42 else p.velocity.y)     // something in the way: jump
        p.velocity = d
    }

    /** Merged, monsters within four blocks are struck twice a second (the helper fighting through its owner). */
    fun aura(p: Player, h: Helper.H) {
        if (!h.defend || core.flag(p.uniqueId, "passive", false) || p.isDead) return     // merged, the owner fights for themself unless they say defend
        for (e in p.getNearbyEntities(4.0, 3.0, 4.0))
            if (core.foe(e) && e is LivingEntity) {
                e.damage(core.damage(p.uniqueId), p)
                p.swingMainHand()
                return
            }
    }
}
