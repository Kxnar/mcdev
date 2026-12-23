#!/usr/bin/env python3
"""Draws Heliograph's textures and writes its models and data. Run it from anywhere; needs Pillow."""
import json
import random
from pathlib import Path

from PIL import Image, ImageDraw

RES = Path(__file__).resolve().parent.parent / "src/main/resources"
ASSETS, DATA = RES / "assets/heliograph", RES / "data/heliograph"

# Verdigris, brass and light.
V0, V1, V2, V3, V4 = "#0e1f23", "#173136", "#20444a", "#2e5d62", "#447f7f"
B0, B1, B2, B3, B4 = "#5a3b18", "#8d6428", "#c8963e", "#e6c06a", "#fbe9b0"
GLOW, HOT = "#ffe39a", "#fffbe6"


def rgba(color, alpha=255):
    color = color.lstrip("#")
    return tuple(int(color[i:i + 2], 16) for i in (0, 2, 4)) + (alpha,)


def shade(color, by):
    return tuple(max(0, min(255, c + by)) for c in color[:3]) + (color[3],)


class Tile:
    def __init__(self, base=None, size=(16, 16), noise=0, seed=0):
        self.image = Image.new("RGBA", size, (0, 0, 0, 0) if base is None else rgba(base))
        self.draw = ImageDraw.Draw(self.image)
        if noise:
            rng = random.Random(seed)
            for x in range(size[0]):
                for y in range(size[1]):
                    self.image.putpixel((x, y), shade(rgba(base), rng.choice((-noise, 0, 0, 0, noise))))

    def box(self, x, y, w, h, color, alpha=255):
        self.draw.rectangle((x, y, x + w - 1, y + h - 1), fill=rgba(color, alpha))
        return self

    def frame(self, x, y, w, h, light, dark):
        """A bevel: lit from the top left."""
        self.box(x, y, w, 1, light).box(x, y, 1, h, light)
        return self.box(x, y + h - 1, w, 1, dark).box(x + w - 1, y, 1, h, dark)

    def dots(self, color, *points, alpha=255):
        for point in points:
            self.image.putpixel(point, rgba(color, alpha))
        return self

    def save(self, path):
        path = ASSETS / "textures" / (path + ".png")
        path.parent.mkdir(parents=True, exist_ok=True)
        self.image.save(path)


def rivets(tile, inset=2):
    for x in (inset, 14 - inset):
        for y in (inset, 14 - inset):
            tile.box(x, y, 2, 2, B2).dots(B4, (x, y)).dots(B0, (x + 1, y + 1))
    return tile


def disc(tile, radius, color, alpha=255, centre=7.5):
    for x in range(16):
        for y in range(16):
            if (x - centre) ** 2 + (y - centre) ** 2 <= radius ** 2:
                tile.image.putpixel((x, y), rgba(color, alpha))
    return tile


def textures():
    plate = lambda seed: Tile(V2, noise=5, seed=seed).frame(0, 0, 16, 16, V3, V0)

    frame = rivets(plate(1)).box(4, 4, 8, 8, B1).frame(4, 4, 8, 8, B3, B0).box(5, 5, 6, 6, V1).box(6, 6, 4, 4, V0)
    frame.save("block/chamber_frame")

    bar = Tile(B2, noise=7, seed=2)
    bar.box(0, 0, 16, 1, B4).box(0, 1, 16, 1, B3).box(0, 5, 16, 1, B1).box(0, 6, 16, 10, B2)
    for x in (3, 11):
        bar.box(x, 0, 1, 6, B0).box(x + 1, 0, 1, 6, B3)
    bar.save("block/chamber_bar")

    corner = Tile(B2, noise=6, seed=3).frame(0, 0, 16, 16, B4, B0).box(4, 4, 8, 8, V1).frame(4, 4, 8, 8, B0, B3).box(6, 6, 4, 4, GLOW).dots(HOT, (6, 6), (7, 6), (6, 7))
    corner.save("block/chamber_corner")

    glass = Tile("#a8e0da").box(0, 0, 16, 16, "#a8e0da", 46).frame(0, 0, 16, 16, B2, B1)
    glass.dots("#ffffff", (3, 6), (4, 5), (5, 4), (6, 3), (3, 8), (4, 7), alpha=150).dots("#ffffff", (10, 12), (11, 11), (12, 10), alpha=110)
    glass.save("block/chamber_glass")

    pane = Tile().box(0, 0, 16, 16, "#bdeee8", 26)
    pane.dots("#ffffff", (2, 5), (3, 4), (4, 3), (5, 2), alpha=80).dots("#ffffff", (11, 13), (12, 12), (13, 11), alpha=60)
    pane.save("block/chamber_pane")

    lens = rivets(plate(4), 1)
    disc(lens, 6.2, B1), disc(lens, 5.6, B2), disc(lens, 4.6, V0), disc(lens, 3.9, "#5fb3b0")
    lens.dots("#d8f6f0", (5, 6), (6, 5), (6, 6)).dots("#2f7f80", (9, 10), (10, 9), (9, 9))
    lens.save("block/prism_chamber_front")

    ring = Tile(B2, noise=6, seed=5).frame(0, 0, 16, 16, B4, B0).frame(2, 2, 12, 12, B0, B3)
    ring.save("block/lens_ring")
    disc(Tile(GLOW), 6, HOT).save("block/lens_glow")

    side = plate(6).box(0, 11, 16, 3, B1).box(0, 11, 16, 1, B3).box(0, 13, 16, 1, B0)
    for x in (2, 7, 12):
        side.dots(B4, (x, 12))
    for y in (3, 6):
        side.box(3, y, 10, 1, V0).box(3, y + 1, 10, 1, V3)
    side.save("block/kiln_side")

    top = rivets(plate(7), 1)
    top.box(4, 4, 8, 8, V0).frame(3, 3, 10, 10, B1, B3)
    for y in (5, 7, 9):
        top.box(4, y, 8, 1, V3)
    top.save("block/kiln_top")

    def kiln_front(lit):
        front = plate(8).box(0, 13, 16, 2, B1).box(0, 13, 16, 1, B3)
        front.box(2, 2, 12, 10, B1).frame(2, 2, 12, 10, B3, B0).box(3, 3, 10, 8, "#3a1a10" if lit else V0)
        for x in (5, 8, 11):
            front.box(x - 1, 3, 1, 8, B0 if lit else V1)
        return front

    kiln_front(False).save("block/kiln_front")
    kiln_front(True).save("block/kiln_front_lit")
    fire = Tile()
    for x in range(3, 13):
        if x in (4, 7, 10):
            continue
        height = (0, 0, 0, 3, 0, 5, 7, 0, 6, 4, 0, 5, 2)[x]
        for up in range(height):
            t = up / 7
            fire.box(x, 10 - up, 1, 1, "#ffe08a" if t < 0.2 else "#ffb545" if t < 0.5 else "#f47a24" if t < 0.75 else "#c9431a")
    fire.save("block/kiln_fire")

    metal = Tile(V2, noise=5, seed=9).frame(0, 0, 16, 16, V4, V0)
    metal.save("block/heliostat_metal")
    mirror = Tile(B2).frame(0, 0, 16, 16, B4, B0)
    for y in range(1, 15):
        for x in range(1, 15):
            t = (x + y) / 28
            a, b = rgba("#eefaff"), rgba("#6fb7d6")
            mirror.image.putpixel((x, y), tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3)) + (255,))
    for start in (4, 5, 11):
        mirror.dots("#ffffff", *[(x, start + 4 - x) for x in range(1, 15) if 1 <= start + 4 - x <= 14])
    mirror.save("block/heliostat_mirror")

    crystal = Tile("#ffffff")
    for y in range(16):
        for x in range(16):
            v = 255 - y * 4 - abs(x - 8) * 3
            crystal.image.putpixel((x, y), (v, v, v, 255))
    crystal.box(8, 0, 1, 16, "#ffffff")
    crystal.save("entity/crystal")


def gui():
    ui = Tile(size=(256, 256))
    ui.box(2, 0, 172, 166, V0).box(0, 2, 176, 162, V0).box(1, 1, 174, 164, V0)
    ui.box(2, 1, 172, 164, B2).box(1, 2, 174, 162, B2).box(2, 1, 172, 1, B4).box(1, 2, 1, 162, B4)
    ui.box(3, 2, 170, 162, V1).box(2, 3, 172, 160, V1)
    for y in range(3, 80):  # A little lighter at the top.
        ui.box(3, y, 170, 1, V2 if y < 16 else V1)
    ui.box(3, 16, 170, 1, B1).box(3, 80, 170, 1, V0).box(3, 81, 170, 1, V2)

    def well(x, y, w, h, light=V3):
        ui.box(x, y, w, h, V0).box(x, y + h - 1, w, 1, light).box(x + w - 1, y, 1, h, light).box(x + 1, y + 1, w - 2, h - 2, "#122a2f")

    def slot(x, y):
        well(x - 1, y - 1, 18, 18)

    ui.box(11, 17, 14, 54, B1).box(12, 18, 12, 52, V0)  # Light store.
    slot(48, 35)
    ui.box(107, 30, 26, 26, B1).box(107, 30, 26, 1, B3).box(107, 30, 1, 26, B3)
    well(108, 31, 24, 24, V2)
    for row in range(3):
        for column in range(9):
            slot(8 + column * 18, 84 + row * 18)
    for column in range(9):
        slot(8 + column * 18, 142)

    # Redstone mode icons: always, with a signal, without one.
    ui.box(177, 4, 8, 2, "#f3e3bc").box(178, 3, 6, 4, "#f3e3bc").box(180, 1, 2, 8, "#f3e3bc")
    for x, head in ((186, "#ff4a36"), (196, "#5c1f1a")):
        ui.box(x + 4, 4, 2, 6, "#8d6428").box(x + 3, 1, 4, 4, head).dots("#ffd0c4" if head == "#ff4a36" else "#7d2f27", (x + 4, 2))
    ui.save("gui/container/kiln")


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + "\n")


def cube(start, end, texture, faces="north south east west up down", uv=None, **more):
    face = lambda: {"texture": texture, **({"uv": uv} if uv else {})}
    return {"from": start, "to": end, **more, "faces": {name: face() for name in faces.split()}}


def b(name):
    return "heliograph:block/" + name


def clear(name):
    return {"force_translucent": True, "sprite": b(name)}


def models():
    model = lambda name, value: write(ASSETS / "models/block" / (name + ".json"), value)
    every = lambda name, texture: model(name, {"parent": "minecraft:block/cube_all", "textures": {"all": texture}})
    every("chamber_frame", b("chamber_frame"))
    every("chamber_glass", clear("chamber_glass"))

    model("chamber_corner", {"parent": "minecraft:block/block", "textures": {"all": b("chamber_corner"), "particle": b("chamber_corner")},
                             "elements": [cube([4, 4, 4], [12, 12, 12], "#all", uv=[0, 0, 16, 16])]})
    # Bars and panes reach into the neighbouring blocks to close the cage. They are drawn along x and turned.
    bar = cube([-4, 5, 5], [20, 11, 11], "#all", "north south up down", uv=[0, 0, 16, 6])
    model("chamber_bar", {"parent": "minecraft:block/block", "textures": {"all": b("chamber_bar"), "particle": b("chamber_bar")}, "elements": [bar]})
    pane = lambda texture: cube([-11, -11, 7.75], [27, 27, 8.25], texture, "north south", uv=[0, 0, 16, 16], shade=False)
    model("chamber_pane", {"parent": "minecraft:block/block", "textures": {"pane": clear("chamber_pane"), "particle": b("chamber_glass")}, "elements": [pane("#pane")]})

    model("prism_chamber", {"parent": "minecraft:block/orientable", "textures": {"front": b("prism_chamber_front"), "side": b("chamber_frame"), "top": b("chamber_frame")}})
    ring = [cube([2, 2, 5], [14, 4, 11], "#ring"), cube([2, 12, 5], [14, 14, 11], "#ring"), cube([2, 4, 5], [4, 12, 11], "#ring"), cube([12, 4, 5], [14, 12, 11], "#ring")]
    lens = cube([4, 4, 7], [12, 12, 9], "#lens", "north south", uv=[0, 0, 16, 16], shade=False, light_emission=15)
    model("prism_chamber_formed", {"parent": "minecraft:block/block", "textures": {"ring": b("lens_ring"), "lens": b("lens_glow"), "pane": clear("chamber_pane"), "particle": b("lens_ring")},
                                   "elements": ring + [lens, pane("#pane")]})

    model("kiln", {"parent": "minecraft:block/orientable", "textures": {"front": b("kiln_front"), "side": b("kiln_side"), "top": b("kiln_top")}})
    whole = {"north": "#front", "south": "#side", "east": "#side", "west": "#side", "up": "#top", "down": "#top"}
    model("kiln_lit", {"parent": "minecraft:block/block", "textures": {"front": b("kiln_front_lit"), "side": b("kiln_side"), "top": b("kiln_top"), "fire": b("kiln_fire"), "particle": b("kiln_side")},
                       "elements": [{"from": [0, 0, 0], "to": [16, 16, 16], "faces": {side: {"texture": texture, "cullface": side} for side, texture in whole.items()}},
                                    cube([0, 0, 0], [16, 16, 16], "#fire", "north", shade=False, light_emission=15)]})

    tilt = {"origin": [8, 9, 8], "axis": "x", "angle": 22.5}
    model("heliostat", {"parent": "minecraft:block/block", "textures": {"metal": b("heliostat_metal"), "mirror": b("heliostat_mirror"), "brass": b("lens_ring"), "particle": b("heliostat_metal")},
                        "elements": [cube([3, 0, 3], [13, 2, 13], "#metal"), cube([5, 2, 5], [11, 3, 11], "#brass"), cube([7, 3, 8], [9, 9, 10], "#metal"),
                                     cube([1, 8, 8.5], [15, 10, 9.5], "#brass", rotation=tilt),
                                     {"from": [2, 3, 7], "to": [14, 15, 8.5], "rotation": tilt,
                                      "faces": {"north": {"texture": "#mirror", "uv": [0, 0, 16, 16]}, **{side: {"texture": "#brass"} for side in ("south", "east", "west", "up", "down")}}}]})

    turns = {"north": {}, "east": {"y": 90}, "south": {"y": 180}, "west": {"y": 270}}
    states = lambda name, variants: write(ASSETS / "blockstates" / (name + ".json"), {"variants": variants})
    states("heliostat", {"facing=" + side: {"model": b("heliostat"), **turn} for side, turn in turns.items()})
    for name, key, on in (("kiln", "lit", "kiln_lit"), ("prism_chamber", "formed", "prism_chamber_formed")):
        states(name, {f"facing={side},{key}={value}": {"model": b(on if value == "true" else name), **turn} for side, turn in turns.items() for value in ("false", "true")})
    plain = {"model": b("chamber_frame")}
    states("chamber_frame", {"shape=plain": plain, "shape=corner": {"model": b("chamber_corner")}, "shape=x": {"model": b("chamber_bar")},
                             "shape=y": {"model": b("chamber_bar"), "z": 90}, "shape=z": {"model": b("chamber_bar"), "y": 90}})
    glass = {"model": b("chamber_glass")}
    states("chamber_glass", {"shape=plain": glass, "shape=corner": glass, "shape=x": {"model": b("chamber_pane"), "y": 90},
                             "shape=y": {"model": b("chamber_pane"), "x": 90}, "shape=z": {"model": b("chamber_pane")}})
    for name in BLOCKS:
        write(ASSETS / "items" / (name + ".json"), {"model": {"type": "minecraft:model", "model": b(name)}})


BLOCKS = {
    "heliostat": ("Heliostat", ["GGG", " C ", "CCC"], {"G": "minecraft:glass_pane", "C": "minecraft:copper_ingot"}, 1),
    "chamber_frame": ("Chamber Frame", ["CIC", "I I", "CIC"], {"C": "minecraft:copper_ingot", "I": "minecraft:iron_nugget"}, 4),
    "chamber_glass": ("Chamber Glass", ["GCG", "C C", "GCG"], {"G": "minecraft:glass", "C": "minecraft:copper_ingot"}, 4),
    "prism_chamber": ("Prism Chamber", ["FAF", "AGA", "FAF"], {"F": "heliograph:chamber_frame", "A": "minecraft:amethyst_shard", "G": "minecraft:glass"}, 1),
    "kiln": ("Light Kiln", ["CCC", "CFC", "BGB"], {"C": "minecraft:copper_ingot", "F": "minecraft:furnace", "B": "minecraft:bricks", "G": "minecraft:glass"}, 1),
}


def data():
    for name, (_, pattern, key, count) in BLOCKS.items():
        result = {"id": "heliograph:" + name, **({"count": count} if count > 1 else {})}
        write(DATA / "recipe" / (name + ".json"), {"type": "minecraft:crafting_shaped", "category": "misc", "pattern": pattern, "key": key, "result": result})
        write(DATA / "loot_table/blocks" / (name + ".json"), {"type": "minecraft:block", "pools": [{"rolls": 1, "entries": [{"type": "minecraft:item", "name": "heliograph:" + name}]}]})
    write(RES / "data/minecraft/tags/block/mineable/pickaxe.json", {"values": ["heliograph:" + name for name in BLOCKS]})
    write(ASSETS / "lang/en_us.json", {
        **{"block.heliograph." + name: entry[0] for name, entry in BLOCKS.items()},
        "itemGroup.heliograph": "Heliograph", "container.heliograph.kiln": "Light Kiln",
        "light.heliograph.white": "White", "light.heliograph.amber": "Amber", "light.heliograph.cyan": "Cyan", "light.heliograph.violet": "Violet",
        "redstone_mode.heliograph.always": "Always works", "redstone_mode.heliograph.powered": "Works with a redstone signal", "redstone_mode.heliograph.unpowered": "Works without a redstone signal",
        "gui.heliograph.lumens": "%s / %s lumens", "gui.heliograph.progress": "%s%% done", "gui.heliograph.light": "%s light: speed \u00d7%s, %s lumens per tick",
        "gui.heliograph.missing": "Missing blocks: %s", "gui.heliograph.shining": "Shining", "gui.heliograph.dark": "Needs daylight and open sky",
        "message.heliograph.lens": "Lens: %s", "message.heliograph.missing": "Missing blocks: %s, first at %s", "message.heliograph.checking": "Checking the chamber",
    })


textures()
gui()
models()
data()
