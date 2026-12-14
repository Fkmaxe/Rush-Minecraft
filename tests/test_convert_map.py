import json
import tempfile
import unittest
from pathlib import Path

from orchestrator import convert_map as cm
from orchestrator.maps import Maps

T = cm.Tag


def modern_chunk(cx, cz, blocks, entities=()):
    """A 1.18+ chunk: blocks {(x, y, z) world position: (name, properties)}, all in this chunk."""
    sections = {}
    for (x, y, z), state in blocks.items():
        sections.setdefault(y >> 4, {})[(y & 15) << 8 | (z & 15) << 4 | (x & 15)] = state
    out = []
    for sy, cells in sorted(sections.items()):
        palette = [('minecraft:air', {})] + sorted({(n, tuple(sorted(p.items()))) for n, p in cells.values()})
        palette = [palette[0]] + [(n, dict(p)) for n, p in palette[1:]]
        index = {(n, tuple(sorted(p.items()))): i for i, (n, p) in enumerate(palette)}
        bits = max(4, (len(palette) - 1).bit_length())
        per_long = 64 // bits
        longs = []
        for start in range(0, 4096, per_long):
            value = 0
            for k in range(per_long):
                i = start + k
                if i < 4096 and i in cells:
                    n, p = cells[i]
                    value |= index[(n, tuple(sorted(p.items())))] << (k * bits)
            longs.append(value - (1 << 64) if value >= 1 << 63 else value)
        entries = [cm.compound(Name=T(cm.STRING, n), **({'Properties': cm.compound(**{k: T(cm.STRING, v) for k, v in p.items()})} if p else {}))
                   for n, p in palette]
        out.append(cm.compound(Y=T(cm.BYTE, sy), block_states=cm.compound(palette=T(cm.LIST, (cm.COMPOUND, entries)), data=T(cm.LONGS, longs))))
    root = {'DataVersion': T(cm.INT, 4671), 'xPos': T(cm.INT, cx), 'zPos': T(cm.INT, cz), 'yPos': T(cm.INT, -4),
            'sections': T(cm.LIST, (cm.COMPOUND, out)),
            'block_entities': T(cm.LIST, (cm.COMPOUND, [cm.compound(id=T(cm.STRING, i), x=T(cm.INT, x), y=T(cm.INT, y), z=T(cm.INT, z))
                                                         for i, (x, y, z) in entities]))}
    return cm.write_nbt(root)


def nibble(data, i):
    return data[i >> 1] >> (4 * (i & 1)) & 15


def index(x, y, z):
    return (y & 15) << 8 | (z & 15) << 4 | (x & 15)


class ConvertMapTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def world(self, name, blocks, entities=()):
        world = self.root / name
        (world / 'region').mkdir(parents=True)
        cm.write_region(world / 'region' / 'r.0.0.mca', {(0, 0): modern_chunk(0, 0, blocks, entities)})
        return world

    def test_blocks_entities_heightmap_and_light(self):
        world = self.world('moderne', {
            (1, 64, 1): ('minecraft:obsidian', {}),
            (2, 64, 1): ('minecraft:sea_lantern', {}),
            (5, 64, 5): ('minecraft:red_bed', {'facing': 'east', 'part': 'foot', 'occupied': 'false'}),
            (6, 64, 5): ('minecraft:red_bed', {'facing': 'east', 'part': 'head', 'occupied': 'false'}),
            (8, 64, 8): ('minecraft:ender_chest', {'facing': 'south', 'waterlogged': 'false'}),
            (9, 65, 9): ('minecraft:black_wall_banner', {'facing': 'west'}),
            (10, 64, 10): ('minecraft:cut_sandstone', {}),
            (11, 64, 11): ('minecraft:light_blue_wool', {}),
        }, entities=[('minecraft:ender_chest', (8, 64, 8)), ('minecraft:banner', (9, 65, 9))])
        self.assertTrue(cm.is_modern(world))
        summary = cm.convert(world, self.root / 'legacy')
        self.assertIn('8 blocs', summary)
        self.assertFalse(cm.is_modern(self.root / 'legacy'))
        (cx, cz, root), = cm.read_region(self.root / 'legacy' / 'region' / 'r.0.0.mca')
        self.assertEqual((0, 0, 184), (cx, cz, root['DataVersion'].value))
        level = cm.plain(root['Level'])
        section, = level['Sections']
        self.assertEqual(4, section['Y'])
        blocks = {pos: (section['Blocks'][index(*pos)], nibble(section['Data'], index(*pos)))
                  for pos in ((1, 64, 1), (2, 64, 1), (5, 64, 5), (6, 64, 5), (8, 64, 8), (9, 65, 9), (10, 64, 10), (11, 64, 11))}
        self.assertEqual({(1, 64, 1): (49, 0), (2, 64, 1): (169, 0), (5, 64, 5): (26, 3), (6, 64, 5): (26, 11),
                          (8, 64, 8): (130, 3), (9, 65, 9): (177, 4), (10, 64, 10): (24, 2), (11, 64, 11): (35, 3)}, blocks)
        self.assertEqual({'EnderChest': (8, 64, 8), 'Banner': (9, 65, 9)},
                         {e['id']: (e['x'], e['y'], e['z']) for e in level['TileEntities']})
        self.assertEqual(0, next(e for e in level['TileEntities'] if e['id'] == 'Banner')['Base'])  # Black.
        heights = level['HeightMap']
        self.assertEqual((65, 65, 65, 0), (heights[1 << 4 | 1], heights[1 << 4 | 2], heights[10 << 4 | 10], heights[8 << 4 | 8]))
        sky, glow = section['SkyLight'], section['BlockLight']
        self.assertEqual(0, nibble(sky, index(1, 64, 1)))  # Opaque, under its own top.
        self.assertEqual(14, nibble(sky, index(2, 64, 1)))  # Light sources let light through (opacity 1).
        self.assertEqual(15, nibble(sky, index(1, 65, 1)))  # Above the heightmap.
        self.assertEqual(15, nibble(glow, index(2, 64, 1)))
        self.assertEqual(14, nibble(glow, index(3, 64, 1)))
        self.assertEqual(0, nibble(glow, index(1, 64, 1)))  # Obsidian stays dark.
        self.assertEqual(13, nibble(glow, index(1, 65, 1)))  # Around it: 15 -> 14 -> 13.
        self.assertEqual(7, nibble(glow, index(8, 64, 8)))  # Ender chest.

    def test_unknown_block_stops_the_conversion(self):
        world = self.world('inconnu', {(1, 64, 1): ('minecraft:oak_sign', {'rotation': '0'})})
        with self.assertRaises(cm.ConversionError) as error:
            cm.convert(world, self.root / 'legacy')
        self.assertIn('minecraft:oak_sign', str(error.exception))

    def test_maps_converts_old_worlds_once_and_keeps_them(self):
        maps = Maps(self.root / 'maps')
        folder = maps.dir / 'ancienne'
        folder.mkdir()
        (folder / 'map.json').write_text(json.dumps(maps.load('classic') | {'name': 'ancienne', 'layout': None, 'enabled': True}))
        world = folder / 'world'
        (world / 'region').mkdir(parents=True)
        cm.write_region(world / 'region' / 'r.0.0.mca', {(0, 0): modern_chunk(0, 0, {(1, 64, 1): ('minecraft:obsidian', {})})})
        (world / 'poi').mkdir()
        Maps(maps.dir)
        self.assertFalse(cm.is_modern(world))
        self.assertTrue(cm.is_modern(folder / 'world.modern'))
        self.assertEqual({'region'}, {p.name for p in world.iterdir()})
        self.assertTrue(maps.load('ancienne')['enabled'])
        bad = maps.dir / 'cassee'
        bad.mkdir()
        (bad / 'map.json').write_text(json.dumps(maps.load('classic') | {'name': 'cassee', 'layout': None, 'enabled': True}))
        (bad / 'world' / 'region').mkdir(parents=True)
        cm.write_region(bad / 'world' / 'region' / 'r.0.0.mca', {(0, 0): modern_chunk(0, 0, {(1, 64, 1): ('minecraft:oak_sign', {})})})
        Maps(maps.dir)
        self.assertFalse(maps.load('cassee')['enabled'])
        self.assertTrue(cm.is_modern(bad / 'world'))  # Left as is, to convert once the table knows the block.


if __name__ == '__main__':
    unittest.main()
