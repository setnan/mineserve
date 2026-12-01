package dev.etnan.creator;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;

/**
 * "fill water here" / "fill lava here": the owner looks at a hole, a pool or a moat and the helper fills it, one
 * block at a time, up to the rim. It carries a magic bucket: once it has scooped water or lava (from the nearest
 * source within 64 blocks, or from a bucket in the owner's inventory) the bucket never runs out for the helper.
 * In the player's own hands one touch fills the whole hole and leaves the bucket empty (open ground: one block, and it
 * stays full); sneaking and using it drains the whole pool looked at and leaves the bucket holding it. It holds one thing
 * at a time; "empty the bucket" pours it out so it can be filled with the other. What is in it is kept per player in
 * helpers.yml (bucket: water | lava).
 */
final class Pour implements org.bukkit.event.Listener {
    final Helper core;

    Pour(Helper core) { this.core = core; }

    static final Pattern FILL = Pattern.compile("(?:fill|pour|fyll|hell)\\b(.*)");
    static final Pattern EMPTY = Pattern.compile("(?:empty|pour out|tøm|tom)\\b.*\\b(?:bucket|bøtte|bøtta|bøtten)\\b.*");
    static final Pattern WHERE = Pattern.compile(".*\\b(?:here|her|this|that|there|hole|pool|pond|moat|pit|basin|dette|denne|der|hull|hullet|dam|dammen|basseng|bassenget|vollgrav|grop|gropa)\\b.*");
    static final int WIDE = 24, DEEP = 24, MOST = 6000, SEEK = 64;
    static final int BIG = 64, BIG_MOST = 60000, SIDE = 25, AHEAD = 200;            // the bucket in the player's own hands takes far more at a touch

    final class Job {
        UUID id; World w; Material liquid; Block source; int far, put, all;
        final Deque<Block> cells = new ArrayDeque<>();
        Helper.Stance stance; Location anchor;
        Block aim; Location stand;
        BukkitTask task;
    }

    final Map<UUID, Job> jobs = new HashMap<>();

    static String word(Material m) { return m == Material.LAVA ? "lava" : "water"; }

    Material holds(UUID id) {
        String s = core.conf.getString(core.path(id, "bucket"), "");
        return s.equals("lava") ? Material.LAVA : s.equals("water") ? Material.WATER : null;
    }

    // --- The magic bucket as a thing to hold: crafted from a bucket and four diamonds. It shares what is in it with the
    // helper's (one bucket per player, really): scoop water or lava once and it never runs out, for either of you. ---

    org.bukkit.NamespacedKey key() { return new org.bukkit.NamespacedKey(core.plugin, "magic_bucket"); }

    ItemStack item(Material holds) {
        ItemStack it = new ItemStack(holds == Material.LAVA ? Material.LAVA_BUCKET : holds == Material.WATER ? Material.WATER_BUCKET : Material.BUCKET);
        org.bukkit.inventory.meta.ItemMeta m = it.getItemMeta();
        m.displayName(net.kyori.adventure.text.Component.text(holds == null ? "Magic bucket" : "Magic bucket of " + word(holds), net.kyori.adventure.text.format.NamedTextColor.AQUA)
                .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        m.lore(List.of(net.kyori.adventure.text.Component.text(holds == null ? "Scoop water or lava with it" : "One touch fills a whole hole. Sneak and use: drains a pool", net.kyori.adventure.text.format.NamedTextColor.GRAY)
                .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)));
        m.setItemModel(new org.bukkit.NamespacedKey("supermann", holds == null ? "magic_bucket" : "magic_bucket_" + word(holds)));      // a bucket of diamond (magic_bucket_pack.py)
        m.setMaxStackSize(1);
        m.getPersistentDataContainer().set(key(), org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        return it;
    }

    boolean magic(ItemStack it) {
        return it != null && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(key(), org.bukkit.persistence.PersistentDataType.BYTE);
    }

    void recipe() {
        org.bukkit.inventory.ShapedRecipe r = new org.bukkit.inventory.ShapedRecipe(key(), item(null));
        r.shape(" D ", "DBD", " D ");
        r.setIngredient('D', Material.DIAMOND);
        r.setIngredient('B', Material.BUCKET);
        Bukkit.removeRecipe(key());
        Bukkit.addRecipe(r);
    }

    /** What the bucket holds now (null: nothing); the magic buckets the player carries are made to show it. */
    void setHolds(UUID id, Material m) {
        core.conf.set(core.path(id, "bucket"), m == null ? null : word(m));
        core.save();
        Player p = Bukkit.getPlayer(id);
        if (p != null) sync(p);
    }

    void sync(Player p) {
        Material want = item(holds(p.getUniqueId())).getType();
        org.bukkit.inventory.PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) { ItemStack it = inv.getItem(i); if (magic(it) && it.getType() != want) inv.setItem(i, item(holds(p.getUniqueId()))); }
    }

    /** The client guesses what a bucket turns into, and guesses wrong for this one: show it what it really holds. */
    void show(Player p) { Bukkit.getScheduler().runTask(core.plugin, () -> { sync(p); p.updateInventory(); }); }

    /** The hole, pool or walled place around a block, up to its rim. Null: open or too big. Empty: full already. */
    List<Block> hole(Block start, Material liquid, int wide, int most) {
        if (!open(start, liquid) && !full(start, liquid)) return null;
        List<Block> best = flood(start, start.getY(), liquid, wide, most);
        if (best == null) return null;
        int lo = start.getY(), hi = start.getY() + DEEP;                    // the liquid rises to the rim: the highest level that still holds
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            List<Block> got = flood(start, mid, liquid, wide, most);
            if (got == null) hi = mid - 1; else { lo = mid; best = got; }
        }
        return best;
    }

    /** Sets many blocks without stopping the game: 4000 a tick. */
    void lay(List<Block> cells, Consumer<Block> each, Runnable done) {
        int[] at = {0};
        new org.bukkit.scheduler.BukkitRunnable() {
            @Override public void run() {
                for (int n = 0; n < 4000 && at[0] < cells.size(); n++) each.accept(cells.get(at[0]++));
                if (at[0] >= cells.size()) { cancel(); done.run(); }
            }
        }.runTaskTimer(core.plugin, 0L, 1L);
    }

    @org.bukkit.event.EventHandler(ignoreCancelled = true)
    public void onEmpty(org.bukkit.event.player.PlayerBucketEmptyEvent e) {       // one touch fills the whole hole, and the bucket is empty
        Player p = e.getPlayer();
        ItemStack in = p.getInventory().getItem(e.getHand());
        if (!magic(in)) return;
        Material liquid = in.getType() == Material.LAVA_BUCKET ? Material.LAVA : Material.WATER;
        if (refill(p, e.getBlock(), liquid)) {
            core.conf.set(core.path(p.getUniqueId(), "bucket"), null);
            core.save();
            e.setItemStack(item(null));
            show(p);
            return;
        }
        List<Block> hole = liquid == Material.WATER && p.getWorld().isUltraWarm() ? null : hole(e.getBlock(), liquid, BIG, BIG_MOST);
        if (hole == null || hole.isEmpty()) {                                    // open ground: one bucketful as always, and it is as full as before
            e.setItemStack(in.clone());
            Helper.bar(p, hole == null ? "Open, or wider than " + BIG + " blocks: one block only" : "It is full already");
            show(p);
            return;
        }
        lay(hole, b -> b.setType(liquid, false), () -> { });
        p.getWorld().playSound(e.getBlock().getLocation(), liquid == Material.LAVA ? Sound.ITEM_BUCKET_EMPTY_LAVA : Sound.ITEM_BUCKET_EMPTY, 1f, 0.8f);
        core.conf.set(core.path(p.getUniqueId(), "bucket"), null);
        core.save();
        e.setItemStack(item(null));
        Helper.bar(p, "Filled: " + hole.size() + (hole.size() == 1 ? " block" : " blocks") + " of " + word(liquid) + ". Sneak + use drains");
        show(p);
    }

    @org.bukkit.event.EventHandler(ignoreCancelled = true)
    public void onFill(org.bukkit.event.player.PlayerBucketFillEvent e) {
        ItemStack in = e.getPlayer().getInventory().getItem(e.getHand());
        if (!magic(in)) return;
        Material got = e.getItemStack() == null ? null : e.getItemStack().getType();
        Material m = got == Material.WATER_BUCKET ? Material.WATER : got == Material.LAVA_BUCKET ? Material.LAVA : null;
        if (m == null) { e.setCancelled(true); return; }                          // milk, powder snow: not for this bucket
        core.conf.set(core.path(e.getPlayer().getUniqueId(), "bucket"), word(m));
        core.save();
        e.setItemStack(item(m));
        Helper.bar(e.getPlayer(), "The magic bucket holds " + word(m) + ": one touch fills a whole hole");
        show(e.getPlayer());
    }

    static final Set<Material> WET = java.util.EnumSet.of(Material.WATER, Material.BUBBLE_COLUMN, Material.KELP, Material.KELP_PLANT, Material.SEAGRASS, Material.TALL_SEAGRASS);

    static Material liquidIn(Block b) {
        Material t = b.getType();
        if (t == Material.LAVA) return Material.LAVA;
        if (WET.contains(t) || b.getBlockData() instanceof org.bukkit.block.data.Waterlogged wl && wl.isWaterlogged()) return Material.WATER;
        return null;
    }

    /** All the water (or lava) that hangs together with a block. Null: more than the bucket can take (a sea, a river); with {@code near} over 0 it takes only what is that near instead. */
    List<Block> pool(Block start, Material liquid, int near) {
        List<Block> out = new ArrayList<>();
        Set<Block> seen = new HashSet<>(List.of(start));
        Deque<Block> todo = new ArrayDeque<>(List.of(start));
        while (!todo.isEmpty()) {
            Block b = todo.poll();
            if (liquidIn(b) != liquid) continue;
            if (near > 0) {                                                     // a part of something bigger: only what is this near
                if (Math.abs(b.getX() - start.getX()) > near || Math.abs(b.getZ() - start.getZ()) > near || Math.abs(b.getY() - start.getY()) > near || out.size() >= BIG_MOST) continue;
            } else if (Math.abs(b.getX() - start.getX()) > BIG || Math.abs(b.getZ() - start.getZ()) > BIG || Math.abs(b.getY() - start.getY()) > BIG || out.size() >= BIG_MOST) return null;
            out.add(b);
            for (BlockFace f : new BlockFace[] {BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP}) {
                Block n = b.getRelative(f);
                if (seen.add(n)) todo.add(n);
            }
        }
        return out;
    }

    @org.bukkit.event.EventHandler(priority = org.bukkit.event.EventPriority.HIGH)
    public void onDrain(org.bukkit.event.player.PlayerInteractEvent e) {          // sneaking: the bucket takes all of it, the whole pool
        if (e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR && e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!p.isSneaking() || !magic(e.getItem())) return;
        e.setCancelled(true);
        show(p);
        Location eye = p.getEyeLocation();
        RayTraceResult hit = p.getWorld().rayTraceBlocks(eye, eye.getDirection(), 6, FluidCollisionMode.ALWAYS, false);
        Block at = hit == null ? null : hit.getHitBlock();
        if (at != null && liquidIn(at) == null && hit.getHitBlockFace() != null && liquidIn(at.getRelative(hit.getHitBlockFace())) != null) at = at.getRelative(hit.getHitBlockFace());
        Material liquid = at == null ? null : liquidIn(at);
        if (liquid == null) { Helper.bar(p, "Sneaking drains: look at the water or the lava"); return; }
        List<Block> pool = pool(at, liquid, 0);
        if (pool == null) { sea(p, at, liquid); return; }                    // a sea, a river: a lane straight ahead
        List<Block> all = pool;
        lay(all, b -> dry(b), () -> { });
        p.getWorld().playSound(at.getLocation(), liquid == Material.LAVA ? Sound.ITEM_BUCKET_FILL_LAVA : Sound.ITEM_BUCKET_FILL, 1f, 0.8f);
        core.conf.set(core.path(p.getUniqueId(), "bucket"), word(liquid));
        core.save();
        Helper.bar(p, "Drained: " + pool.size() + (pool.size() == 1 ? " block" : " blocks") + " of " + word(liquid));
    }

    static void dry(Block b) {
        if (b.getBlockData() instanceof org.bukkit.block.data.Waterlogged wl) { wl.setWaterlogged(false); b.setBlockData(wl, false); }
        else b.setType(Material.AIR, false);
    }

    // --- A sea: the bucket takes a lane through it, 25 blocks to each side and 200 ahead, down to the bottom. The walls
    // of water stand (nothing is told to flow). The lane is remembered (helpers.yml, seas:) with the columns that held
    // water, so a touch of the full bucket inside it puts exactly that water back. ---

    record Sea(String world, int x1, int z1, int x2, int z2, int top, Material liquid, java.util.BitSet wet) {
        int nx() { return x2 - x1 + 1; }
        boolean holds(Block b) { return b.getWorld().getName().equals(world) && b.getX() >= x1 - 1 && b.getX() <= x2 + 1 && b.getZ() >= z1 - 1 && b.getZ() <= z2 + 1 && b.getY() <= top + 2; }
        String text() { return world + ";" + x1 + ";" + z1 + ";" + x2 + ";" + z2 + ";" + top + ";" + word(liquid) + ";" + java.util.Base64.getEncoder().encodeToString(wet.toByteArray()); }
        static Sea of(String t) {
            try {
                String[] a = t.split(";");
                return new Sea(a[0], Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]), Integer.parseInt(a[4]), Integer.parseInt(a[5]),
                        a[6].equals("lava") ? Material.LAVA : Material.WATER, java.util.BitSet.valueOf(java.util.Base64.getDecoder().decode(a[7])));
            } catch (RuntimeException e) { return null; }
        }
    }

    final Set<UUID> atSea = new HashSet<>();                               // a lane is being drained or filled for them right now

    List<Sea> seas(UUID id) {
        List<Sea> out = new ArrayList<>();
        for (String t : core.conf.getStringList(core.path(id, "seas"))) { Sea s = Sea.of(t); if (s != null) out.add(s); }
        return out;
    }

    void seas(UUID id, List<Sea> all) {
        List<String> out = new ArrayList<>();
        for (Sea s : all) out.add(s.text());
        core.conf.set(core.path(id, "seas"), out.isEmpty() ? null : out);
        core.save();
    }

    /** The columns of a lane, the nearest to a place first, a hundred a tick. */
    void columns(Sea s, Location from, java.util.function.IntConsumer each, Runnable done) {
        int nx = s.nx(), nz = s.z2 - s.z1 + 1;
        Integer[] order = new Integer[nx * nz];
        for (int i = 0; i < order.length; i++) order[i] = i;
        int fx = from.getBlockX(), fz = from.getBlockZ();
        java.util.Arrays.sort(order, Comparator.comparingInt(i -> { int dx = s.x1 + i % nx - fx, dz = s.z1 + i / nx - fz; return dx * dx + dz * dz; }));
        int[] at = {0};
        new org.bukkit.scheduler.BukkitRunnable() {
            @Override public void run() {
                for (int n = 0; n < 100 && at[0] < order.length; n++) each.accept(order[at[0]++]);
                if (at[0] >= order.length) { cancel(); done.run(); }
            }
        }.runTaskTimer(core.plugin, 0L, 1L);
    }

    void sea(Player p, Block at, Material liquid) {
        UUID id = p.getUniqueId();
        if (!atSea.add(id)) { Helper.bar(p, "The bucket is busy with the last lane"); return; }
        World w = at.getWorld();
        int top = at.getY();
        while (top < w.getMaxHeight() - 1 && liquidIn(w.getBlockAt(at.getX(), top + 1, at.getZ())) == liquid) top++;
        BlockFace f = p.getFacing();
        int ax = at.getX(), az = at.getZ(), bx = ax + f.getModX() * (AHEAD - 1), bz = az + f.getModZ() * (AHEAD - 1);
        int sx = f.getModX() == 0 ? SIDE : 0, sz = f.getModZ() == 0 ? SIDE : 0;
        Sea s = new Sea(w.getName(), Math.min(ax, bx) - sx, Math.min(az, bz) - sz, Math.max(ax, bx) + sx, Math.max(az, bz) + sz, top, liquid, new java.util.BitSet());
        int[] took = {0};
        int low = w.getMinHeight(), nx = s.nx(), up = top;
        Helper.bar(p, "The bucket takes a lane through it: " + (SIDE * 2 + 1) + " wide, " + AHEAD + " ahead");
        w.playSound(at.getLocation(), liquid == Material.LAVA ? Sound.ITEM_BUCKET_FILL_LAVA : Sound.ITEM_BUCKET_FILL, 1f, 0.6f);
        columns(s, at.getLocation(), i -> {
            int x = s.x1 + i % nx, z = s.z1 + i / nx;
            for (int y = up; y >= low; y--) {
                Block b = w.getBlockAt(x, y, z);
                if (liquidIn(b) == liquid) { dry(b); took[0]++; s.wet.set(i); }
                else if (!b.getType().isAir()) break;                          // the bottom
            }
        }, () -> {
            atSea.remove(id);
            List<Sea> all = seas(id);
            all.add(s);
            while (all.size() > 8) all.remove(0);
            seas(id, all);
            core.conf.set(core.path(id, "bucket"), word(liquid));
            core.save();
            Player q = Bukkit.getPlayer(id);
            if (q != null) { sync(q); Helper.bar(q, "Drained a lane: " + took[0] + " blocks of " + word(liquid) + ". A touch of the bucket in it fills it again"); }
        });
    }

    /** The full bucket is used inside a drained lane: all of it comes back. */
    boolean refill(Player p, Block at, Material liquid) {
        UUID id = p.getUniqueId();
        List<Sea> all = seas(id);
        Sea found = null;
        for (Sea s : all) if (s.liquid == liquid && s.holds(at)) found = s;
        if (found == null) return false;
        if (!atSea.add(id)) return false;
        Sea s = found;
        World w = at.getWorld();
        int low = w.getMinHeight(), nx = s.nx();
        int[] put = {0};
        columns(s, at.getLocation(), i -> {
            if (!s.wet.get(i)) return;
            int x = s.x1 + i % nx, z = s.z1 + i / nx;
            for (int y = s.top; y >= low; y--) {
                Block b = w.getBlockAt(x, y, z);
                if (full(b, liquid)) continue;
                if (!open(b, liquid)) break;
                b.setType(liquid, false);
                put[0]++;
            }
        }, () -> {
            atSea.remove(id);
            List<Sea> left = seas(id);
            left.removeIf(o -> o.text().equals(s.text()));
            seas(id, left);
            Player q = Bukkit.getPlayer(id);
            if (q != null) Helper.bar(q, "The lane is full again: " + put[0] + " blocks of " + word(liquid));
        });
        return true;
    }

    @org.bukkit.event.EventHandler(ignoreCancelled = true)
    public void onFish(org.bukkit.event.player.PlayerBucketEntityEvent e) { if (magic(e.getOriginalBucket())) e.setCancelled(true); }

    @org.bukkit.event.EventHandler(ignoreCancelled = true)
    public void onCauldron(org.bukkit.event.player.PlayerInteractEvent e) {       // a cauldron would hand back a plain bucket
        if (e.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null
                && e.getClickedBlock().getType().name().endsWith("CAULDRON") && magic(e.getItem())) e.setCancelled(true);
    }

    @org.bukkit.event.EventHandler(ignoreCancelled = true)
    public void onBurn(org.bukkit.event.inventory.FurnaceBurnEvent e) { if (magic(e.getFuel())) e.setCancelled(true); }

    @org.bukkit.event.EventHandler(ignoreCancelled = true)
    public void onDispense(org.bukkit.event.block.BlockDispenseEvent e) { if (magic(e.getItem())) e.setCancelled(true); }

    @org.bukkit.event.EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent e) { sync(e.getPlayer()); }

    @org.bukkit.event.EventHandler
    public void onHeld(org.bukkit.event.player.PlayerItemHeldEvent e) { sync(e.getPlayer()); }

    /** True when the words were about filling or the bucket (answered here), false when they mean something else. */
    boolean order(Player p, String t, Consumer<String> tell) {
        UUID id = p.getUniqueId();
        if (EMPTY.matcher(t).matches()) {
            Material was = holds(id);
            cancel(id);
            setHolds(id, null);
            Helper.H h = core.helpers.get(id);
            if (was != null && h != null) h.w.getWorld().playSound(h.w.getLocation(), was == Material.LAVA ? Sound.ITEM_BUCKET_EMPTY_LAVA : Sound.ITEM_BUCKET_EMPTY, 1f, 1f);
            tell.accept(was == null ? "The magic bucket is empty already." : "I poured the " + word(was) + " out. The magic bucket is empty: tell me what to fill it with.");
            return true;
        }
        Matcher m = FILL.matcher(t);
        if (!m.matches()) return false;
        String rest = m.group(1);
        Material liquid = rest.matches(".*\\blava\\b.*") ? Material.LAVA : rest.matches(".*\\b(?:water|vann)\\b.*") ? Material.WATER : null;
        if (liquid == null && !WHERE.matcher(rest).matches() && !rest.isBlank()) return false;      // "fill the chest": not for the bucket
        Material has = holds(id);
        if (liquid == null) liquid = has;
        if (liquid == null) { tell.accept("With what? Say fill water here or fill lava here."); return true; }
        Helper.H h = core.helpers.get(id);
        if (h == null) { tell.accept("I am not here right now."); return true; }
        if (has != null && has != liquid) { tell.accept("My magic bucket holds " + word(has) + " and never runs out. Say empty the bucket and I fetch " + word(liquid) + " instead."); return true; }
        World w = p.getWorld();
        if (liquid == Material.WATER && w.isUltraWarm()) { tell.accept("Water boils away here."); return true; }
        Location eye = p.getEyeLocation();
        RayTraceResult hit = w.rayTraceBlocks(eye, eye.getDirection(), 48, FluidCollisionMode.NEVER, true);
        if (hit == null || hit.getHitBlock() == null || hit.getHitBlockFace() == null) { tell.accept("Look at the hole I should fill, then say it again."); return true; }
        Block start = hit.getHitBlock().getRelative(hit.getHitBlockFace());
        if (!open(start, liquid)) start = hit.getHitBlock().getRelative(BlockFace.UP);
        if (!open(start, liquid) && !full(start, liquid)) { tell.accept("There is no room there. Look at the bottom or the side of the hole."); return true; }
        List<Block> best = hole(start, liquid, WIDE, MOST);
        if (best == null) { tell.accept("That place is open or too big: the " + word(liquid) + " would run away. I fill holes and walled places up to " + WIDE + " blocks from where you point."); return true; }
        if (best.isEmpty()) { tell.accept("It is full already."); return true; }
        cancel(id);
        Job j = new Job();
        j.id = id; j.w = w; j.liquid = liquid; j.all = best.size();
        Location near = h.w.getLocation();
        best.sort(Comparator.<Block>comparingInt(Block::getY).thenComparingDouble(b -> b.getLocation().distanceSquared(near)));
        j.cells.addAll(best);
        String first = "";
        if (has == null) {
            Material full = liquid == Material.LAVA ? Material.LAVA_BUCKET : Material.WATER_BUCKET;
            int slot = p.getInventory().first(full);
            if (slot >= 0) {                                                   // a bucket of it in the owner's hands will do
                p.getInventory().setItem(slot, new ItemStack(Material.BUCKET));
                scooped(j, h, null);
                first = " I took the " + word(liquid) + " from your bucket: the magic bucket never runs out now.";
            } else {
                j.source = nearest(near, liquid);
                if (j.source == null) { tell.accept("I see no " + word(liquid) + " within " + SEEK + " blocks to fill the magic bucket with. Take me to some, or carry a bucket of it."); return true; }
                first = " First I fetch " + word(liquid) + " in the magic bucket, " + (int) Math.sqrt(j.source.getLocation().distanceSquared(near)) + " blocks away.";
            }
        }
        j.stance = h.stance; j.anchor = h.anchor;
        jobs.put(id, j);
        j.task = Bukkit.getScheduler().runTaskTimer(core.plugin, () -> { try { step(j); } catch (RuntimeException e) { core.plugin.getLogger().warning("Filling stopped: " + e); end(j); } }, 4L, 4L);
        tell.accept("I fill it with " + word(liquid) + ": " + j.all + (j.all == 1 ? " block" : " blocks") + ", up to the rim." + first + " Say stop if you change your mind.");
        return true;
    }

    /** Room for the liquid: air, plants and the like, running water or lava. */
    static boolean open(Block b, Material liquid) {
        Material t = b.getType();
        if (t.isAir()) return true;
        if (t == Material.WATER || t == Material.LAVA) return !(t == liquid && b.getBlockData() instanceof Levelled l && l.getLevel() == 0);
        return b.isReplaceable() || !t.isSolid() && b.isPassable() && t.getHardness() == 0;
    }

    static boolean full(Block b, Material liquid) {
        return b.getType() == liquid && b.getBlockData() instanceof Levelled l && l.getLevel() == 0;
    }

    /** Everything the liquid reaches from the start without rising over {@code top}. Null: it runs out or is too big. */
    List<Block> flood(Block start, int top, Material liquid, int wide, int most) {
        List<Block> out = new ArrayList<>();
        Set<Block> seen = new HashSet<>(List.of(start));
        Deque<Block> todo = new ArrayDeque<>(List.of(start));
        int floor = Math.max(start.getWorld().getMinHeight(), start.getY() - DEEP);
        while (!todo.isEmpty()) {
            Block b = todo.poll();
            boolean full = full(b, liquid);
            if (!full && !open(b, liquid)) continue;
            if (Math.abs(b.getX() - start.getX()) > wide || Math.abs(b.getZ() - start.getZ()) > wide || b.getY() < floor || seen.size() > most * 2) return null;
            if (!full) out.add(b);
            if (out.size() > most) return null;
            for (BlockFace f : new BlockFace[] {BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP}) {
                Block n = b.getRelative(f);
                if (n.getY() <= top && seen.add(n)) todo.add(n);
            }
        }
        return out;
    }

    /** The nearest still water or lava (a source block with air over it first) in the land that is loaded around. */
    Block nearest(Location from, Material liquid) {
        World w = from.getWorld();
        int fx = from.getBlockX(), fy = from.getBlockY(), fz = from.getBlockZ();
        int lo = Math.max(w.getMinHeight(), fy - 48), hi = Math.min(w.getMaxHeight() - 2, fy + 32);
        Block best = null;
        double bd = Double.MAX_VALUE;
        for (int cx = (fx - SEEK) >> 4; cx <= (fx + SEEK) >> 4; cx++) for (int cz = (fz - SEEK) >> 4; cz <= (fz + SEEK) >> 4; cz++) {
            if (!w.isChunkLoaded(cx, cz)) continue;
            ChunkSnapshot snap = w.getChunkAt(cx, cz).getChunkSnapshot();
            for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = lo; y <= hi; y++) {
                if (snap.getBlockType(bx, y, bz) != liquid || !(snap.getBlockData(bx, y, bz) instanceof Levelled l) || l.getLevel() != 0) continue;
                double dx = cx * 16 + bx - fx, dy = y - fy, dz = cz * 16 + bz - fz;
                double d = dx * dx + dy * dy * 4 + dz * dz + (snap.getBlockType(bx, y + 1, bz).isAir() ? 0 : 400);      // open to the air beats deep down
                if (d < bd) { bd = d; best = w.getBlockAt(cx * 16 + bx, y, cz * 16 + bz); }
            }
        }
        return best;
    }

    void scooped(Job j, Helper.H h, Block from) {
        setHolds(j.id, j.liquid);
        if (from != null && j.liquid == Material.LAVA) from.setType(Material.AIR, true);       // a bucketful of lava is gone from where it lay
        Location at = from != null ? from.getLocation() : h.w.getLocation();
        at.getWorld().playSound(at, j.liquid == Material.LAVA ? Sound.ITEM_BUCKET_FILL_LAVA : Sound.ITEM_BUCKET_FILL, 1f, 1f);
        j.source = null;
    }

    /** The figure goes to the block. False while it is on its way (after five seconds it is fetched). */
    boolean reach(Job j, Helper.H h, Block b) {
        if (h.merged) return true;
        Location l = b.getLocation().add(0.5, 0, 0.5);
        if (j.aim != b) { j.aim = b; j.stand = standBy(b); }
        h.stance = Helper.Stance.GUARD;
        h.anchor = j.stand != null ? j.stand : l;                           // beside it, not in it
        Location at = h.w.getLocation();
        if (at.getWorld() == j.w && Math.abs(at.getX() - l.getX()) <= 7 && Math.abs(at.getZ() - l.getZ()) <= 7 && Math.abs(at.getY() - l.getY()) <= 14) { j.far = 0; return true; }
        if (++j.far > 25) {
            j.far = 0;
            Player p = Bukkit.getPlayer(j.id);
            Location stand = j.stand;
            h.w.teleport(stand != null ? stand : p != null && p.getWorld() == j.w ? p.getLocation() : at);
            return stand == null;                                           // nowhere to stand: it reaches from where it is
        }
        return false;
    }

    /** Dry ground with headroom within five blocks of a block, as near as there is. */
    static Location standBy(Block b) {
        Location best = null;
        double bd = Double.MAX_VALUE;
        for (int dx = -5; dx <= 5; dx++) for (int dz = -5; dz <= 5; dz++) for (int dy = -3; dy <= 6; dy++) {
            Block f = b.getRelative(dx, dy, dz);
            if (!f.getType().isSolid() || !f.getRelative(0, 1, 0).isPassable() || f.getRelative(0, 1, 0).isLiquid() || !f.getRelative(0, 2, 0).isPassable() || f.getRelative(0, 2, 0).isLiquid()) continue;
            double d = dx * dx + dz * dz + dy * dy;
            if (d < bd) { bd = d; best = f.getLocation().add(0.5, 1, 0.5); }
        }
        return best;
    }

    void step(Job j) {
        Helper.H h = core.helpers.get(j.id);
        if (h == null || h.w == null || h.w.isDead() || h.w.getWorld() != j.w || jobs.get(j.id) != j) { end(j); return; }
        if (core.paused()) return;
        Material held = j.source != null ? Material.BUCKET : j.liquid == Material.LAVA ? Material.LAVA_BUCKET : Material.WATER_BUCKET;
        core.wield(h, held);
        if (j.source != null) {                                            // the magic bucket is empty: to the water or the lava first
            if (!full(j.source, j.liquid)) {
                j.source = nearest(h.w.getLocation(), j.liquid);
                if (j.source == null) { note(j, "The " + word(j.liquid) + " I was going for is gone, and I see no other."); end(j); }
                return;
            }
            if (!reach(j, h, j.source)) return;
            scooped(j, h, j.source);
            swing(h);
            note(j, "The magic bucket is full of " + word(j.liquid) + ". It never runs out now. Say empty the bucket when you want something else in it.");
            return;
        }
        for (int n = 0; n < 2; n++) {                                      // ten blocks a second
            Block b = j.cells.peek();
            while (b != null && !open(b, j.liquid)) { j.cells.poll(); b = j.cells.peek(); }
            if (b == null) {
                note(j, "Done: " + j.put + (j.put == 1 ? " block" : " blocks") + " of " + word(j.liquid) + ".");
                end(j);
                return;
            }
            if (!reach(j, h, b)) return;
            j.cells.poll();
            b.setType(j.liquid, true);
            j.put++;
            if (j.put % 4 == 1) { b.getWorld().playSound(b.getLocation(), j.liquid == Material.LAVA ? Sound.ITEM_BUCKET_EMPTY_LAVA : Sound.ITEM_BUCKET_EMPTY, 0.7f, 1f); swing(h); }
        }
        Player p = Bukkit.getPlayer(j.id);
        if (p != null) Helper.bar(p, "Your helper pours " + word(j.liquid) + ": " + j.put + " of " + j.all);
    }

    static void swing(Helper.H h) { try { h.m.swingMainHand(); } catch (RuntimeException ignored) { } }

    void note(Job j, String text) {
        Player p = Bukkit.getPlayer(j.id);
        if (p != null) core.say(p, text);
    }

    void end(Job j) {
        if (j.task != null) j.task.cancel();
        if (jobs.get(j.id) != j) return;
        jobs.remove(j.id);
        Helper.H h = core.helpers.get(j.id);
        if (h != null && h.stance == Helper.Stance.GUARD) { h.stance = j.stance == null ? Helper.Stance.FOLLOW : j.stance; h.anchor = j.anchor; }
    }

    boolean cancel(UUID id) {
        Job j = jobs.get(id);
        if (j == null) return false;
        if (j.task != null) j.task.cancel();
        jobs.remove(id);
        return true;
    }

    /** The helper was called off (stop, come, follow, a new job): the filling ends where it is. */
    void cancel(Helper.H h) {
        for (UUID id : new ArrayList<>(jobs.keySet())) if (core.helpers.get(id) == h) cancel(id);
    }
}
