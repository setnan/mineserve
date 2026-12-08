#!/usr/bin/env python3
"""Builds the looks of statues (Creator plugin, wand spell statue) in resourcepack-extra/ and the datapack.

A statue keeps the look of what it was made from, in stone: every pixel of the skin or mob texture becomes the
texture of the block (each opaque block of the statue spell's suggestions: stone, gold, diamond, wool …), lighter or darker after how light the pixel
was, and where the picture changes (eyes, mouth, spots, clothes) the darker side gets a dark line, so the outline
of the look is carved into the stone.

  skins      every skin in the resource pack (textures/entity/skins/) -> textures/entity/statue/<look>/skins/<skin>.png,
             worn by a Mannequin (for mobs with a skin from the wand's skin spell)
  zombies    zombie, husk and drowned (their textures are player skins) -> textures/entity/statue/<look>/zombie/<name>.png
  animals    every cow, pig, chicken, cat, wolf and frog variant -> a variant supermann:statue_<look>_<variant> in the
             datapack (never spawns by itself), so a statue of a cow is a cow that does not move, in stone

Needs the Minecraft 26.3 client (block and mob textures, see heads.client_jar). heads.py runs this before it builds
the pack, so new skins get their statue looks too. New variants need a restart (the datapack is read at start).
    python3 statue_pack.py && python3 heads.py && ./mc.sh restart
"""
import json
import os
import zipfile

import heads

MC = os.path.dirname(os.path.abspath(__file__))
VERSION = "26.3"
SUPER = os.path.join(MC, "resourcepack-extra", "assets", "supermann", "textures", "entity")
DATA = os.path.join(MC, "data", "world", "datapacks", "supermann", "data", "supermann")
# The opaque blocks of Statue.SUGGESTED (Statue.kt): a statue of one of these is carved in it exactly, any other
# block takes the nearest in colour. Keep the two lists the same.
LOOKS = ["stone", "gold_block", "iron_block", "diamond_block", "emerald_block", "netherite_block", "copper_block",
         "oxidized_copper", "quartz_block", "obsidian", "amethyst_block", "sandstone", "mossy_cobblestone", "deepslate",
         "prismarine", "snow_block", "white_wool", "pink_wool", "glowstone", "sea_lantern", "redstone_block",
         "lapis_block", "gilded_blackstone", "crying_obsidian", "calcite", "tuff", "polished_andesite", "terracotta",
         "moss_block"]
ZOMBIES = ["zombie", "husk", "drowned"]
ANIMALS = ["cow", "pig", "chicken", "cat", "wolf", "frog"]


def lum(p):
    return (0.3 * p[0] + 0.59 * p[1] + 0.11 * p[2]) / 255


def carve(src, block):
    """The picture src in the stone of block (16x16, tiled)."""
    h, w = len(src), len(src[0])
    out = []
    for y in range(h):
        row = []
        for x in range(w):
            p = src[y][x]
            if not p[3]:
                row.append((0, 0, 0, 0))
                continue
            l = lum(p)
            k = 0.38 + 0.95 * l
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):     # an edge in the picture, on its dark side: a groove
                nx, ny = x + dx, y + dy
                if 0 <= nx < w and 0 <= ny < h and src[ny][nx][3] and lum(src[ny][nx]) - l > 0.16:
                    k *= 0.68
                    break
            t = block[y % len(block)][x % len(block[0])]
            row.append(tuple(max(0, min(255, int(t[i] * k))) for i in range(3)) + (p[3],))
        out.append(row)
    return out


def texture(jar, block):
    """The block's texture in the client (quartz_block -> quartz_block_side, snow_block -> snow)."""
    names = set(jar.namelist())
    for c in (block, block + "_side", block.replace("_block", ""), block.replace("_block", "") + "_side", block + "_front"):
        if f"assets/minecraft/textures/block/{c}.png" in names:
            return heads.png_read(jar.read(f"assets/minecraft/textures/block/{c}.png"))[:16]   # first frame if animated
    raise SystemExit(f"no texture for {block}")


def fresh(dest, *sources):
    """dest is there and newer than what it is made from (this script included): no need to carve it again."""
    return os.path.exists(dest) and os.path.getmtime(dest) >= max([os.path.getmtime(__file__)] + [os.path.getmtime(x) for x in sources])


def write(path, px):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    data = heads.png_bytes(px)
    if not os.path.exists(path) or open(path, "rb").read() != data:
        open(path, "wb").write(data)


def main():
    jar = zipfile.ZipFile(heads.client_jar(VERSION))
    jar_path = heads.client_jar(VERSION)
    blocks = {look: texture(jar, look) for look in LOOKS}
    # looks from earlier builds that are not in LOOKS any more go
    old = os.path.join(SUPER, "statue")
    if os.path.isdir(old):
        import shutil
        for d in os.listdir(old):
            if d not in LOOKS:
                shutil.rmtree(os.path.join(old, d))
    n = 0
    skins = os.path.join(SUPER, "skins")
    for fn in sorted(os.listdir(skins)) if os.path.isdir(skins) else []:
        if not fn.endswith(".png"):
            continue
        path = os.path.join(skins, fn)
        src = None
        for look in LOOKS:
            dest = os.path.join(SUPER, "statue", look, "skins", fn)
            n += 1
            if fresh(dest, path):
                continue
            src = src or heads.png_read(open(path, "rb").read())
            write(dest, carve(src, blocks[look]))
    for z in ZOMBIES:
        src = None
        for look in LOOKS:
            dest = os.path.join(SUPER, "statue", look, "zombie", z + ".png")
            n += 1
            if fresh(dest, jar_path):
                continue
            src = src or heads.png_read(jar.read(f"assets/minecraft/textures/entity/zombie/{z}.png"))
            write(dest, carve(src, blocks[look]))
    # the animals: a copy of every vanilla variant with its textures carved, and no spawning
    variants = 0
    done = set()
    made = set()
    for kind in ANIMALS:
        prefix = f"data/minecraft/{kind}_variant/"
        for entry in sorted(x for x in jar.namelist() if x.startswith(prefix) and x.endswith(".json")):
            name = entry[len(prefix):-5]
            v = json.loads(jar.read(entry))
            for look in LOOKS:
                def swap(o):
                    if isinstance(o, dict):
                        return {k: swap(x) for k, x in o.items()}
                    if isinstance(o, str) and o.startswith("minecraft:entity/"):
                        rel = o[len("minecraft:"):]
                        dest = os.path.join(SUPER, "statue", look, rel[len("entity/"):] + ".png")
                        if dest not in done and not fresh(dest, jar_path):
                            done.add(dest)
                            src = heads.png_read(jar.read(f"assets/minecraft/textures/{rel}.png"))
                            write(dest, carve(src, blocks[look]))
                        return f"supermann:entity/statue/{look}/{rel[len('entity/'):]}"
                    return o
                out = swap(v)
                out["spawn_conditions"] = []
                path = os.path.join(DATA, f"{kind}_variant", f"statue_{look}_{name}.json")
                made.add(path)
                os.makedirs(os.path.dirname(path), exist_ok=True)
                text = json.dumps(out, indent=2) + "\n"
                if not os.path.exists(path) or open(path).read() != text:
                    open(path, "w").write(text)
                variants += 1
    for kind in ANIMALS:                                                 # variants of looks no longer made
        vd = os.path.join(DATA, f"{kind}_variant")
        for fn in os.listdir(vd) if os.path.isdir(vd) else []:
            if fn.startswith("statue_") and os.path.join(vd, fn) not in made:
                os.remove(os.path.join(vd, fn))
    print(f"Statue looks: {n} skins and zombies, {variants} animal variants, in {len(LOOKS)} stones.")


if __name__ == "__main__":
    main()
