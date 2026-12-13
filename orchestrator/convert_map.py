"""Convert a saved map world from the modern format (Minecraft 1.18+) to Minecraft 1.9.

    python3 -m orchestrator.convert_map <modern world folder> <new world folder>
    python3 -m orchestrator.convert_map --stats <world folder>

The orchestrator converts the saved maps of an older installation by itself at startup (Maps).
A saved map keeps only its region files (orchestrator/maps.py WORLD_PARTS): blocks and block
entities. The 1.9 chunks get the heightmap and the sky and block light that Minecraft 1.9 would
compute, so game servers never relight a map. An unknown block stops the conversion and is
listed: add it to the table below. Chest contents are not converted (the maps have none).
"""
import gzip
import struct
import sys
import time
import zlib
from collections import Counter, defaultdict
from pathlib import Path

DATA_VERSION = 184  # Minecraft 1.9.4.
PLAINS = 1  # Biome of the chunks the game servers generate (level-type FLAT).
AIR = ('minecraft:air', 'minecraft:cave_air', 'minecraft:void_air')


class ConversionError(ValueError):
    pass

# --- NBT -----------------------------------------------------------------------------------------
END, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BYTES, STRING, LIST, COMPOUND, INTS, LONGS = range(13)
SCALARS = {BYTE: 'b', SHORT: 'h', INT: 'i', LONG: 'q', FLOAT: 'f', DOUBLE: 'd'}


class Tag:
    """A typed NBT value: a compound is a dict of Tag, a list is (element type, [Tag])."""
    __slots__ = ('type', 'value')

    def __init__(self, type_, value):
        self.type, self.value = type_, value


class Reader:
    def __init__(self, data):
        self.data, self.pos = data, 0

    def take(self, n):
        chunk = self.data[self.pos:self.pos + n]
        if len(chunk) != n:
            raise ValueError('NBT tronqué')
        self.pos += n
        return chunk

    def unpack(self, fmt):
        return struct.unpack('>' + fmt, self.take(struct.calcsize('>' + fmt)))[0]

    def string(self):
        return self.take(self.unpack('H')).decode('utf-8', 'replace')

    def payload(self, t):
        if t in SCALARS:
            return self.unpack(SCALARS[t])
        if t == BYTES:
            return self.take(self.unpack('i'))
        if t == STRING:
            return self.string()
        if t == LIST:
            element, n = self.unpack('b'), self.unpack('i')
            return (element, [Tag(element, self.payload(element)) for _ in range(max(n, 0))])
        if t == COMPOUND:
            out = {}
            while True:
                child = self.unpack('b')
                if child == END:
                    return out
                name = self.string()
                out[name] = Tag(child, self.payload(child))
        if t in (INTS, LONGS):
            n, kind = self.unpack('i'), 'i' if t == INTS else 'q'
            return list(struct.unpack(f'>{n}{kind}', self.take(n * struct.calcsize(kind))))
        raise ValueError(f'Type NBT inconnu : {t}')


def read_nbt(data):
    r = Reader(data)
    if r.unpack('b') != COMPOUND:
        raise ValueError('NBT : compound racine attendu')
    r.string()
    return r.payload(COMPOUND)


def plain(tag):
    """Tag -> plain Python values (dict, list, int, str...)."""
    if tag.type == COMPOUND:
        return {k: plain(v) for k, v in tag.value.items()}
    if tag.type == LIST:
        return [plain(v) for v in tag.value[1]]
    return tag.value


def write_payload(out, tag):
    t, v = tag.type, tag.value
    if t in SCALARS:
        out += struct.pack('>' + SCALARS[t], v)
    elif t == BYTES:
        out += struct.pack('>i', len(v)) + bytes(v)
    elif t == STRING:
        raw = v.encode('utf-8')
        out += struct.pack('>H', len(raw)) + raw
    elif t == LIST:
        element, items = v
        out += struct.pack('>bi', element if items else END, len(items))
        for item in items:
            write_payload(out, item)
    elif t == COMPOUND:
        for name, child in v.items():
            raw = name.encode('utf-8')
            out += struct.pack('>bH', child.type, len(raw)) + raw
            write_payload(out, child)
        out += b'\x00'
    elif t in (INTS, LONGS):
        out += struct.pack(f'>i{len(v)}{"i" if t == INTS else "q"}', len(v), *v)
    else:
        raise ValueError(f'Type NBT inconnu : {t}')


def write_nbt(root):
    out = bytearray(b'\x0a\x00\x00')  # Unnamed root compound.
    write_payload(out, Tag(COMPOUND, root))
    return bytes(out)


def compound(**values):
    return Tag(COMPOUND, values)


# --- Region files --------------------------------------------------------------------------------
def read_region(path):
    """Yield (chunk x, chunk z, root compound) for every chunk of a region file."""
    path = Path(path)
    data = path.read_bytes()
    if len(data) < 8192:
        return
    rx, rz = (int(v) for v in path.name.split('.')[1:3])
    for i in range(1024):
        entry = struct.unpack('>I', data[i * 4:i * 4 + 4])[0]
        offset, count = entry >> 8, entry & 255
        if not offset or not count:
            continue
        start = offset * 4096
        length, kind = struct.unpack('>IB', data[start:start + 5])
        body = data[start + 5:start + 4 + length]
        cx, cz = rx * 32 + i % 32, rz * 32 + i // 32
        if kind & 128:  # Oversized chunk, stored next to the region file.
            body, kind = (path.parent / f'c.{cx}.{cz}.mcc').read_bytes(), kind & 127
        if kind == 1:
            raw = gzip.decompress(body)
        elif kind == 2:
            raw = zlib.decompress(body)
        elif kind == 3:
            raw = body
        else:
            raise ValueError(f'{path}: compression {kind} non gérée (region-file-compression=deflate)')
        yield cx, cz, read_nbt(raw)


def write_region(path, chunks):
    """chunks: {(chunk x, chunk z): NBT bytes}, all in the region of path."""
    header, body, sector, now = bytearray(8192), bytearray(), 2, int(time.time())
    for (cx, cz), nbt in sorted(chunks.items()):
        data = zlib.compress(nbt)
        blob = struct.pack('>IB', len(data) + 1, 2) + data
        count = -(-len(blob) // 4096)
        if count > 255:
            raise ValueError(f'Chunk {cx},{cz} trop grand')
        index = (cx & 31) + (cz & 31) * 32
        struct.pack_into('>I', header, index * 4, sector << 8 | count)
        struct.pack_into('>I', header, 4096 + index * 4, now)
        body += blob + bytes(count * 4096 - len(blob))
        sector += count
    Path(path).write_bytes(bytes(header) + bytes(body))


def modern_blocks(root):
    """Yield ((x, y, z), name, properties) for every non-air block of a 1.18+ chunk."""
    cx, cz = root['xPos'].value, root['zPos'].value
    for section in root.get('sections', Tag(LIST, (COMPOUND, []))).value[1]:
        s = plain(section)
        states = s.get('block_states')
        if not states:
            continue
        palette = [(p['Name'], tuple(sorted((p.get('Properties') or {}).items()))) for p in states['palette']]
        if all(name in AIR for name, _ in palette):
            continue
        longs = states.get('data')
        if longs:
            bits = max(4, (len(palette) - 1).bit_length())
            per_long, mask, indices = 64 // bits, (1 << bits) - 1, []
            for value in longs:
                value &= (1 << 64) - 1
                for _ in range(per_long):
                    indices.append(value & mask)
                    value >>= bits
        else:
            indices = [0] * 4096
        for i in range(4096):
            name, props = palette[indices[i]]
            if name not in AIR:
                yield (cx * 16 + (i & 15), s['Y'] * 16 + (i >> 8), cz * 16 + ((i >> 4) & 15)), name, dict(props)


# --- Blocks --------------------------------------------------------------------------------------
COLORS = ('white', 'orange', 'magenta', 'light_blue', 'yellow', 'lime', 'pink', 'gray', 'light_gray', 'cyan',
          'purple', 'blue', 'brown', 'green', 'red', 'black')  # Data value of wool, glass, clay...
WOODS = ('oak', 'spruce', 'birch', 'jungle', 'acacia', 'dark_oak')
FACING = {'north': 2, 'south': 3, 'west': 4, 'east': 5}  # Chests, ender chests, wall banners.
BED_FACING = {'south': 0, 'west': 1, 'north': 2, 'east': 3}
FENCES = {'oak': 85, 'spruce': 188, 'birch': 189, 'jungle': 190, 'dark_oak': 191, 'acacia': 192}

# Full opaque blocks without properties: name -> (1.9 id, data).
SOLID = {
    'stone': (1, 0), 'granite': (1, 1), 'polished_granite': (1, 2), 'diorite': (1, 3), 'polished_diorite': (1, 4),
    'andesite': (1, 5), 'polished_andesite': (1, 6), 'dirt': (3, 0), 'cobblestone': (4, 0), 'bedrock': (7, 0),
    'sand': (12, 0), 'red_sand': (12, 1), 'gravel': (13, 0), 'lapis_block': (22, 0), 'sandstone': (24, 0),
    'chiseled_sandstone': (24, 1), 'cut_sandstone': (24, 2), 'gold_block': (41, 0), 'iron_block': (42, 0),
    'bricks': (45, 0), 'tnt': (46, 0), 'bookshelf': (47, 0), 'mossy_cobblestone': (48, 0), 'obsidian': (49, 0),
    'diamond_block': (57, 0), 'snow_block': (80, 0), 'clay': (82, 0), 'netherrack': (87, 0), 'soul_sand': (88, 0),
    'stone_bricks': (98, 0), 'mossy_stone_bricks': (98, 1), 'cracked_stone_bricks': (98, 2),
    'chiseled_stone_bricks': (98, 3), 'nether_bricks': (112, 0), 'end_stone': (121, 0), 'emerald_block': (133, 0),
    'redstone_block': (152, 0), 'quartz_block': (155, 0), 'chiseled_quartz_block': (155, 1), 'prismarine': (168, 0),
    'prismarine_bricks': (168, 1), 'dark_prismarine': (168, 2), 'terracotta': (172, 0), 'coal_block': (173, 0),
    'packed_ice': (174, 0), 'red_sandstone': (179, 0), 'chiseled_red_sandstone': (179, 1),
    'cut_red_sandstone': (179, 2), 'purpur_block': (201, 0), 'end_stone_bricks': (206, 0),
}
# Light opacity and emission in Minecraft 1.9, by block id; any other block is a full opaque cube.
LIGHT = {20: (0, 0), 95: (0, 0), 26: (0, 0), 54: (0, 0), 146: (0, 0), 130: (0, 7), 176: (0, 0), 177: (0, 0),
         85: (0, 0), 188: (0, 0), 189: (0, 0), 190: (0, 0), 191: (0, 0), 192: (0, 0), 89: (255, 15), 169: (255, 15)}
BANNER_PATTERNS = {
    'base': 'b', 'square_bottom_left': 'bl', 'square_bottom_right': 'br', 'square_top_left': 'tl',
    'square_top_right': 'tr', 'stripe_bottom': 'bs', 'stripe_top': 'ts', 'stripe_left': 'ls', 'stripe_right': 'rs',
    'stripe_center': 'cs', 'stripe_middle': 'ms', 'stripe_downright': 'drs', 'stripe_downleft': 'dls',
    'small_stripes': 'ss', 'cross': 'cr', 'straight_cross': 'sc', 'triangle_bottom': 'bt', 'triangle_top': 'tt',
    'triangles_bottom': 'bts', 'triangles_top': 'tts', 'diagonal_left': 'ld', 'diagonal_up_right': 'rd',
    'diagonal_up_left': 'lud', 'diagonal_right': 'rud', 'circle': 'mc', 'rhombus': 'mr', 'half_vertical': 'vh',
    'half_horizontal': 'hh', 'half_vertical_right': 'vhr', 'half_horizontal_bottom': 'hhb', 'border': 'bo',
    'curly_border': 'cbo', 'gradient': 'gra', 'gradient_up': 'gru', 'bricks': 'bri', 'creeper': 'cre',
    'skull': 'sku', 'flower': 'flo', 'mojang': 'moj'}


def dye(color):
    return 15 - COLORS.index(color)  # Banner colors are dye values: black 0 ... white 15.


def legacy_block(name, props):
    """(1.9 id, data) of a modern block state, or None when it has no conversion yet."""
    name = name.removeprefix('minecraft:')
    if name in SOLID:
        return SOLID[name]
    if name == 'sea_lantern':
        return 169, 0
    if name == 'glowstone':
        return 89, 0
    if name == 'glass':
        return 20, 0
    color, kind = '', ''
    for c in sorted(COLORS, key=len, reverse=True):  # light_blue before blue...
        if name.startswith(c + '_'):
            color, kind = c, name[len(c) + 1:]
            break
    if color:
        if kind in ('wool', 'stained_glass', 'terracotta'):
            return {'wool': 35, 'stained_glass': 95, 'terracotta': 159}[kind], COLORS.index(color)
        if kind == 'bed' and props.get('facing') in BED_FACING:
            return 26, BED_FACING[props['facing']] | (8 if props.get('part') == 'head' else 0)
        if kind == 'wall_banner' and props.get('facing') in FACING:
            return 177, FACING[props['facing']]
        if kind == 'banner':
            return 176, int(props.get('rotation', 0))
    for wood in sorted(WOODS, key=len, reverse=True):
        if name == wood + '_planks':
            return 5, WOODS.index(wood)
        if name == wood + '_fence':
            return FENCES[wood], 0
        if name == wood + '_slab':
            kind = props.get('type', 'bottom')
            return (125, WOODS.index(wood)) if kind == 'double' else (126, WOODS.index(wood) | (8 if kind == 'top' else 0))
    if name in ('chest', 'trapped_chest', 'ender_chest') and props.get('facing') in FACING:
        return {'chest': 54, 'trapped_chest': 146, 'ender_chest': 130}[name], FACING[props['facing']]
    return None


def legacy_block_entity(block, x, y, z, modern, warnings):
    """1.9 block entity of a converted block, or None."""
    base = dict(x=Tag(INT, x), y=Tag(INT, y), z=Tag(INT, z))
    if block in (54, 146):
        if modern and plain(modern).get('Items'):
            warnings.add('contenu de coffre ignoré')
        return compound(id=Tag(STRING, 'Chest'), Items=Tag(LIST, (COMPOUND, [])), **base)
    if block == 130:
        return compound(id=Tag(STRING, 'EnderChest'), **base)
    return None


def banner_entity(color, x, y, z, modern, warnings):
    patterns = []
    for p in (plain(modern).get('patterns', []) if modern else []):
        code = BANNER_PATTERNS.get(str(p.get('pattern', '')).removeprefix('minecraft:'))
        if code is None or p.get('color') not in COLORS:
            warnings.add('motif de bannière ignoré : ' + str(p.get('pattern')))
            continue
        patterns.append(compound(Pattern=Tag(STRING, code), Color=Tag(INT, dye(p['color']))))
    return compound(id=Tag(STRING, 'Banner'), x=Tag(INT, x), y=Tag(INT, y), z=Tag(INT, z),
                    Base=Tag(INT, dye(color)), Patterns=Tag(LIST, (COMPOUND, patterns)))


# --- Light (Minecraft 1.9: World.c and Chunk.initLighting) ---------------------------------------
NEIGHBOURS = ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1))


def light(blocks):
    """Heightmap, sky light and block light of a set of blocks {(x, y, z): (id, data)}.

    Positions at or above the heightmap see the sky (15). Below, a position takes the brightest
    neighbour minus its opacity (at least 1); opaque blocks stay dark, except light sources, which
    Minecraft counts as opacity 1."""
    opacity, sources, height = {}, [], {}
    for (x, y, z), (block, _data) in blocks.items():
        o, e = LIGHT.get(block, (255, 0))
        if o:
            opacity[(x, y, z)] = o
            height[(x, z)] = max(height.get((x, z), 0), y + 1)
        if e:
            sources.append(((x, y, z), e))
    emitting = {pos for pos, _ in sources}

    def cost(pos):
        o = opacity.get(pos, 0)
        if o >= 15:
            return 1 if pos in emitting else None
        return max(1, o)

    def spread(values, buckets, dark):
        for v in range(15, 0, -1):
            for pos in buckets[v]:
                if values.get(pos) != v:
                    continue
                x, y, z = pos
                for dx, dy, dz in NEIGHBOURS:
                    n = (x + dx, y + dy, z + dz)
                    if not 0 <= n[1] <= 255 or not dark(n):
                        continue
                    c = cost(n)
                    if c is not None and v - c > values.get(n, 0):
                        values[n] = v - c
                        buckets[v - c].append(n)
        return values

    def below_sky(pos):
        return pos[1] < height.get((pos[0], pos[2]), 0)

    sky, buckets = {}, [[] for _ in range(16)]
    for (x, z), h in height.items():
        for y in range(h):
            pos = (x, y, z)
            c = cost(pos)
            if c is None:
                continue
            if any(0 <= y + dy <= 255 and not below_sky((x + dx, y + dy, z + dz)) for dx, dy, dz in NEIGHBOURS):
                sky[pos] = 15 - c
                buckets[15 - c].append(pos)
    spread(sky, buckets, below_sky)
    glow, buckets = {}, [[] for _ in range(16)]
    for pos, e in sources:
        if e > glow.get(pos, 0):
            glow[pos] = e
            buckets[e].append(pos)
    spread(glow, buckets, lambda pos: True)
    return height, sky, glow


# --- Conversion ----------------------------------------------------------------------------------
def nibbles(values):
    out = bytearray(2048)
    for i in range(0, 4096, 2):
        out[i >> 1] = (values[i] & 15) | (values[i + 1] & 15) << 4
    return bytes(out)


def is_modern(world):
    """True when the first stored chunk of a world uses the modern format (no 'Level' compound)."""
    for region in sorted((Path(world) / 'region').glob('r.*.*.mca')):
        for _cx, _cz, root in read_region(region):
            return 'Level' not in root
    return False


def convert(source, target):
    """Write the 1.9 version of the modern world source into target/region; return a summary."""
    source, target = Path(source), Path(target)
    regions = sorted((source / 'region').glob('r.*.*.mca'))
    if (target / 'region').exists() and any((target / 'region').iterdir()):
        raise ConversionError(f'{target}/region existe déjà : choisir un dossier vide')
    blocks, entities, missing, warnings = {}, {}, Counter(), set()
    for region in regions:
        for cx, cz, root in read_region(region):
            if 'Level' in root:
                raise ConversionError(f'{region} : monde déjà au format 1.9 (ou plus ancien)')
            modern_entities = {(e.value['x'].value, e.value['y'].value, e.value['z'].value): e
                               for e in root.get('block_entities', Tag(LIST, (COMPOUND, []))).value[1]}
            for pos, name, props in modern_blocks(root):
                legacy = legacy_block(name, props)
                if legacy is None:
                    missing[name + ('[' + ','.join(f'{k}={v}' for k, v in sorted(props.items())) + ']' if props else '')] += 1
                    continue
                if not 0 <= pos[1] <= 255:
                    raise ConversionError(f'bloc hors des hauteurs 1.9 (0-255) : {name} en {pos}')
                blocks[pos] = legacy
                modern = modern_entities.get(pos)
                if legacy[0] in (176, 177):
                    color = next(c for c in sorted(COLORS, key=len, reverse=True) if name.removeprefix('minecraft:').startswith(c + '_'))
                    entities[pos] = banner_entity(color, *pos, modern, warnings)
                else:
                    entity = legacy_block_entity(legacy[0], *pos, modern, warnings)
                    if entity is not None:
                        entities[pos] = entity
    if missing:
        raise ConversionError('blocs sans conversion 1.9 (à ajouter dans orchestrator/convert_map.py) : ' +
                              ', '.join(f'{state} ×{n}' for state, n in missing.most_common()))
    for (x, y, z), (block, _) in blocks.items():
        if block in (54, 146) and any(blocks.get((x + dx, y, z + dz), (0,))[0] == block
                                      for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1))):
            warnings.add('coffres voisins : Minecraft 1.9 les fusionne en coffre double')
    height, sky, glow = light(blocks)
    sections = defaultdict(dict)  # (cx, cz) -> {section y: {index: (id, data)}}
    for (x, y, z), legacy in blocks.items():
        sections[(x >> 4, z >> 4)].setdefault(y >> 4, {})[(y & 15) << 8 | (z & 15) << 4 | (x & 15)] = legacy
    by_region = defaultdict(dict)
    for (cx, cz), chunk_sections in sections.items():
        level_sections = []
        for sy, cells in sorted(chunk_sections.items()):
            ids, data, skies, glows = bytearray(4096), [0] * 4096, [0] * 4096, [0] * 4096
            for i in range(4096):
                x, y, z = cx * 16 + (i & 15), sy * 16 + (i >> 8), cz * 16 + ((i >> 4) & 15)
                if i in cells:
                    ids[i], data[i] = cells[i]
                skies[i] = 15 if y >= height.get((x, z), 0) else sky.get((x, y, z), 0)
                glows[i] = glow.get((x, y, z), 0)
            level_sections.append(compound(Y=Tag(BYTE, sy), Blocks=Tag(BYTES, bytes(ids)), Data=Tag(BYTES, nibbles(data)),
                                           BlockLight=Tag(BYTES, nibbles(glows)), SkyLight=Tag(BYTES, nibbles(skies))))
        heightmap = [height.get((cx * 16 + (i & 15), cz * 16 + (i >> 4)), 0) for i in range(256)]
        chunk_entities = [e for (x, _, z), e in entities.items() if (x >> 4, z >> 4) == (cx, cz)]
        level = compound(xPos=Tag(INT, cx), zPos=Tag(INT, cz), LastUpdate=Tag(LONG, 0), LightPopulated=Tag(BYTE, 1),
                         TerrainPopulated=Tag(BYTE, 1), InhabitedTime=Tag(LONG, 0),
                         Biomes=Tag(BYTES, bytes([PLAINS]) * 256), HeightMap=Tag(INTS, heightmap),
                         Sections=Tag(LIST, (COMPOUND, level_sections)), Entities=Tag(LIST, (COMPOUND, [])),
                         TileEntities=Tag(LIST, (COMPOUND, chunk_entities)))
        by_region[(cx >> 5, cz >> 5)][(cx, cz)] = write_nbt({'Level': level, 'DataVersion': Tag(INT, DATA_VERSION)})
    (target / 'region').mkdir(parents=True, exist_ok=True)
    for (rx, rz), chunks in sorted(by_region.items()):
        write_region(target / 'region' / f'r.{rx}.{rz}.mca', chunks)
    return (f'{len(blocks)} blocs, {len(entities)} entités de bloc, {len(sections)} chunks'
            + ''.join(f' ; attention : {w}' for w in sorted(warnings)))


def legacy_stats(world):
    """Block counts of a 1.9 world (check of a conversion)."""
    counts, chunks = Counter(), 0
    for region in sorted((Path(world) / 'region').glob('r.*.*.mca')):
        for cx, cz, root in read_region(region):
            chunks += 1
            level = plain(root['Level'])
            for s in level['Sections']:
                for i, block in enumerate(s['Blocks']):
                    if block:
                        counts[(block, s['Data'][i >> 1] >> (4 * (i & 1)) & 15)] += 1
    print(f'{chunks} chunks, {sum(counts.values())} blocs')
    for (block, data), n in sorted(counts.items()):
        print(f'{n:8d}  {block}:{data}')


def stats(world):
    counts, chunks, entities = Counter(), 0, Counter()
    for region in sorted((Path(world) / 'region').glob('r.*.*.mca')):
        for cx, cz, root in read_region(region):
            if 'Level' in root:
                return legacy_stats(world)
            chunks += 1
            for be in root.get('block_entities', Tag(LIST, (COMPOUND, []))).value[1]:
                entities[be.value['id'].value] += 1
            for _pos, name, props in modern_blocks(root):
                counts[name + ('[' + ','.join(f'{k}={v}' for k, v in sorted(props.items())) + ']' if props else '')] += 1
    print(f'{chunks} chunks, {sum(counts.values())} blocs')
    for state, n in sorted(counts.items()):
        print(f'{n:8d}  {state}')
    print('entités de bloc :', dict(entities))


if __name__ == '__main__':
    if len(sys.argv) == 3 and sys.argv[1] == '--stats':
        stats(sys.argv[2])
    elif len(sys.argv) == 3 and not sys.argv[1].startswith('-'):
        try:
            print(convert(sys.argv[1], sys.argv[2]), '->', Path(sys.argv[2]) / 'region')
        except ConversionError as error:
            sys.exit(f'Conversion impossible : {error}')
    else:
        sys.exit(__doc__)
