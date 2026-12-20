"""End-to-end check of the Paper 1.9.4 servers with two minimal Minecraft 1.9.4 clients written here
(protocol 110, no Node.js nor mineflayer needed). Requires the EULA accepted via CLI init and a build.

    python3 scripts/smoke_legacy.py [map folder saved by the 1.21 servers, installed as mdt]

Isolated like scripts/smoke_network.py: loopback-only offline proxy, its own ports, database, API token and
forwarding secret, in .cache/network-legacy-*. Nothing else is touched. Covers the lobby menu and queue,
deployment and transfer, custom PvP knockback, TNT launch, the shop hub and a 1.9 merchant purchase (no
experience, as in 1.21), the 1.9 console commands used by tests_gameplay.py, the item merge radius of the
1.21 servers, respawn, a bed destroyed by TNT, the end of the game (both players hold the item back to the
spawn, even the one killed by the last blow), the map editor (1.9 world saved) and deploy-test. With a 1.21
map, its automatic conversion is checked too.
Exits with 1 if a step fails. "Connection reset by peer" and "Control plane unavailable" lines at the very
end come from the test clients and the API stopping first.
"""
import json
import math
import re
import secrets
import shutil
import socket
import struct
import sys
import tempfile
import threading
import time
import traceback
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from orchestrator.cli import read_settings  # noqa: E402
from orchestrator.convert_map import is_modern  # noqa: E402
from orchestrator.core import Core  # noqa: E402
from orchestrator.history import History  # noqa: E402
from orchestrator.maps import Maps  # noqa: E402
from orchestrator.processes import Processes  # noqa: E402
from orchestrator.protocol import ping  # noqa: E402
from orchestrator.server import serve, make_logger  # noqa: E402

RESULTS = []


def varint(n):
    n &= 0xFFFFFFFF
    out = bytearray()
    while True:
        b = n & 127
        n >>= 7
        out.append(b | (128 if n else 0))
        if not n:
            return bytes(out)


def read_varint(data, pos):
    value = 0
    for shift in range(0, 35, 7):
        b = data[pos]
        pos += 1
        value |= (b & 127) << shift
        if not b & 128:
            return (value - (1 << 32) if value & (1 << 31) else value), pos
    raise ValueError('VarInt')


def string(s):
    raw = s.encode()
    return varint(len(raw)) + raw


def read_string(data, pos):
    n, pos = read_varint(data, pos)
    return data[pos:pos + n].decode('utf-8', 'replace'), pos + n


def position(x, y, z):
    return struct.pack('>Q', ((x & 0x3FFFFFF) << 38) | ((y & 0xFFF) << 26) | (z & 0x3FFFFFF))


def flatten(component):
    if isinstance(component, str):
        return component
    if isinstance(component, list):
        return ''.join(flatten(c) for c in component)
    if not isinstance(component, dict):
        return ''
    text = component.get('text', '')
    if 'translate' in component:
        text += component['translate'] + ' ' + ' '.join(flatten(w) for w in component.get('with', []))
    return text + ''.join(flatten(c) for c in component.get('extra', []))


def skip_nbt(data, pos, tag=None):
    """Position after an NBT value of type tag, or after a named tag (a lone 0 when absent) if tag is None."""
    if tag is None:
        tag, pos = data[pos], pos + 1
        if tag == 0:
            return pos
        pos += 2 + struct.unpack('>H', data[pos:pos + 2])[0]
    if tag in (1, 2, 3, 4, 5, 6):
        return pos + (0, 1, 2, 4, 8, 4, 8)[tag]
    if tag in (7, 11):  # Byte array, int array.
        return pos + 4 + struct.unpack('>i', data[pos:pos + 4])[0] * (1 if tag == 7 else 4)
    if tag == 8:
        return pos + 2 + struct.unpack('>H', data[pos:pos + 2])[0]
    if tag == 9:
        inner, count = data[pos], struct.unpack('>i', data[pos + 1:pos + 5])[0]
        pos += 5
        for _ in range(count):
            pos = skip_nbt(data, pos, inner)
        return pos
    if tag == 10:
        while data[pos]:
            pos = skip_nbt(data, pos)
        return pos + 1
    raise ValueError(f'NBT tag {tag}')


def read_slot(data, pos):
    """((item id, count), position after) of a 1.9 slot; None instead of the pair when empty."""
    item = struct.unpack('>h', data[pos:pos + 2])[0]
    if item == -1:
        return None, pos + 2
    return (item, data[pos + 2]), skip_nbt(data, pos + 5)  # Then the damage (short) and the NBT.


class Bot:
    """Logs in through the proxy, answers keep-alives, confirms teleports, records what it receives."""

    def __init__(self, name, port):
        self.name, self.port = name, port
        self.sock = socket.create_connection(('127.0.0.1', port), timeout=10)
        self.sock.settimeout(None)
        self.lock = threading.Lock()
        self.threshold, self.state = -1, 'login'
        self.eid = self.pos = self.health = self.kicked = self.dimension = None
        self.chat, self.velocities, self.explosions, self.windows, self.channels, self.titles = [], [], [], [], [], []
        self.players, self.mobs, self.joins, self.respawns, self.header, self.refused = {}, {}, 0, 0, None, 0
        self.healths = []
        self.orbs, self.experience = 0, None
        self.inventory, self.held = {}, 0  # Player inventory window (hotbar: slots 36-44), selected hotbar slot.
        self.send(0x00, varint(110) + string('127.0.0.1') + struct.pack('>H', port) + varint(2), raw=True)
        self.send(0x00, string(name), raw=True)
        threading.Thread(target=self.reader, daemon=True).start()
        threading.Thread(target=self.heartbeat, daemon=True).start()

    def send(self, pid, payload, raw=False):
        data = varint(pid) + payload
        if not raw and self.threshold >= 0:
            data = varint(len(data)) + zlib.compress(data) if len(data) >= self.threshold else varint(0) + data
        with self.lock:
            self.sock.sendall(varint(len(data)) + data)

    def recv_exact(self, n):
        out = bytearray()
        while len(out) < n:
            chunk = self.sock.recv(n - len(out))
            if not chunk:
                raise EOFError
            out += chunk
        return bytes(out)

    def read_frame(self):
        length, shift = 0, 0
        while True:
            b = self.recv_exact(1)[0]
            length |= (b & 127) << shift
            shift += 7
            if not b & 128:
                break
        data = self.recv_exact(length)
        if self.threshold >= 0:
            size, pos = read_varint(data, 0)
            data = zlib.decompress(data[pos:]) if size else data[pos:]
        pid, pos = read_varint(data, 0)
        return pid, data[pos:]

    def reader(self):
        try:
            while True:
                pid, d = self.read_frame()
                if self.state == 'login':
                    if pid == 0x03:
                        self.threshold = read_varint(d, 0)[0]
                    elif pid == 0x02:
                        self.state = 'play'
                    elif pid == 0x00:
                        self.kicked = flatten(json.loads(read_string(d, 0)[0]))
                    continue
                self.handle(pid, d)
        except (EOFError, OSError) as error:
            self.kicked = self.kicked or f'connection closed ({error})'

    def handle(self, pid, d):
        if pid == 0x1F:  # Keep alive.
            self.send(0x0B, varint(read_varint(d, 0)[0]))
        elif pid == 0x23:  # Join game (also on each server switch through Velocity): the client drops every entity.
            self.eid, _, self.dimension = struct.unpack('>iBi', d[:9])
            self.joins += 1
            self.players.clear()
            self.mobs.clear()
            self.send(0x04, string('fr_FR') + bytes([4]) + varint(0) + b'\x01' + bytes([0x7F]) + varint(1))
        elif pid == 0x33:  # Respawn: a new client world, without entities, when the dimension changes.
            self.respawns += 1
            self.inventory, self.held = {}, 0  # The 1.9 client creates a new player, with an empty inventory.
            dimension = struct.unpack('>i', d[:4])[0]
            if dimension != self.dimension:
                self.players.clear()
                self.mobs.clear()
            self.dimension = dimension
        elif pid == 0x2E:  # Position and look: absolute or relative fields, then confirm.
            x, y, z, yaw, pitch, flags = struct.unpack('>dddffb', d[:33])
            tid = read_varint(d, 33)[0]
            old = self.pos or (0, 0, 0, 0, 0)
            values = [x, y, z, yaw, pitch]
            self.pos = tuple(old[i] + values[i] if flags & (1 << i) else values[i] for i in range(5))
            self.send(0x00, varint(tid))
            self.send(0x0D, struct.pack('>dddff?', *self.pos, True))
        elif pid == 0x0F:
            self.chat.append(flatten(json.loads(read_string(d, 0)[0])))
        elif pid == 0x1A:
            self.kicked = flatten(json.loads(read_string(d, 0)[0]))
        elif pid == 0x3E:
            self.health = struct.unpack('>f', d[:4])[0]
            self.healths.append((time.monotonic(), self.health))
        elif pid == 0x3B:
            eid, pos = read_varint(d, 0)
            if eid == self.eid:
                vx, vy, vz = struct.unpack('>hhh', d[pos:pos + 6])
                self.velocities.append((time.monotonic(), vx / 8000, vy / 8000, vz / 8000))
        elif pid == 0x1C:
            x, y, z, r, n = struct.unpack('>ffffi', d[:20])
            mx, my, mz = struct.unpack('>fff', d[20 + 3 * n:32 + 3 * n])
            self.explosions.append((time.monotonic(), (x, y, z), (mx, my, mz)))
        elif pid == 0x05:
            eid, pos = read_varint(d, 0)
            uid = d[pos:pos + 16].hex()
            self.players[uid] = eid
        elif pid == 0x03:
            eid, pos = read_varint(d, 0)
            kind = d[pos + 16]
            x, y, z = struct.unpack('>ddd', d[pos + 17:pos + 41])
            self.mobs[eid] = (kind, x, y, z)
        elif pid == 0x49:
            eid, pos = read_varint(d, 0)
            if eid in self.mobs:
                self.mobs[eid] = (self.mobs[eid][0],) + struct.unpack('>ddd', d[pos:pos + 24])
        elif pid == 0x30:
            n, pos = read_varint(d, 0)
            for _ in range(n):
                eid, pos = read_varint(d, pos)
                self.mobs.pop(eid, None)
                for uid, value in list(self.players.items()):
                    if value == eid:
                        del self.players[uid]
        elif pid == 0x01:  # Spawn experience orb.
            self.orbs += 1
        elif pid == 0x3D:  # Set experience: bar, level, total.
            level, pos = read_varint(d, 4)
            self.experience = read_varint(d, pos)[0]
        elif pid == 0x14 and d[0] == 0:  # Window items of the player's own inventory.
            count, pos = struct.unpack('>h', d[1:3])[0], 3
            for slot in range(count):
                self.inventory[slot], pos = read_slot(d, pos)
        elif pid == 0x16 and d[0] == 0:  # Set slot in the player's own inventory.
            self.inventory[struct.unpack('>h', d[1:3])[0]] = read_slot(d, 3)[0]
        elif pid == 0x37:  # Held item change.
            self.held = d[0]
        elif pid == 0x11:  # Confirm transaction: a refused click locks the window until the client acknowledges it.
            wid, action, accepted = d[0], struct.unpack('>h', d[1:3])[0], d[3]
            self.refused += not accepted
            if not accepted:
                self.send(0x05, bytes([wid]) + struct.pack('>h', action) + b'\x01')
        elif pid == 0x13:
            wid = d[0]
            kind, pos = read_string(d, 1)
            title, pos = read_string(d, pos)
            self.windows.append((wid, kind, flatten(json.loads(title)), d[pos]))
        elif pid == 0x18:
            self.channels.append(read_string(d, 0)[0])
        elif pid == 0x45:
            action, pos = read_varint(d, 0)
            if action in (0, 1):
                self.titles.append(flatten(json.loads(read_string(d, pos)[0])))
        elif pid == 0x47:
            self.header = flatten(json.loads(read_string(d, 0)[0]))

    def heartbeat(self):
        while self.kicked is None:
            time.sleep(0.5)
            if self.state == 'play' and self.pos:
                try:
                    self.send(0x0F, b'\x01')  # On ground.
                except OSError:
                    return

    def say(self, message):
        self.send(0x02, string(message))

    def attack(self, eid, swing=True):
        self.send(0x0A, varint(eid) + varint(1))
        if swing:  # As a 1.9 client does, right after the attack.
            self.swing()

    def swing(self):
        self.send(0x1A, varint(0))  # Animation, main hand.

    def move(self, x, y, z, on_ground=False):
        self.pos = (x, y, z) + tuple(self.pos[3:])
        self.send(0x0C, struct.pack('>ddd?', x, y, z, on_ground))

    def look(self, yaw, pitch):
        self.pos = tuple(self.pos[:3]) + (yaw, pitch)
        self.send(0x0E, struct.pack('>ff?', yaw, pitch, False))

    def look_at(self, x, y, z, eye=1.62):
        dx, dy, dz = x - self.pos[0], y - (self.pos[1] + eye), z - self.pos[2]
        self.look(math.degrees(math.atan2(-dx, dz)), math.degrees(-math.atan2(dy, math.hypot(dx, dz))))

    def interact(self, eid):
        self.send(0x0A, varint(eid) + varint(0) + varint(0))

    def dig(self, x, y, z, seconds=0.8):
        self.send(0x13, varint(0) + position(x, y, z) + b'\x01')
        time.sleep(seconds)
        self.send(0x13, varint(2) + position(x, y, z) + b'\x01')

    def hold(self, slot):
        self.send(0x17, struct.pack('>h', slot))  # Held item change: hotbar slot 0-8.
        self.held = slot

    def use_on_block(self, x, y, z, face=1):
        # Player block placement, main hand, on a face (0 bottom, 1 top, 2-5 sides); 1.9 sends the cursor as bytes
        # (sixteenths of a block).
        self.send(0x1C, position(x, y, z) + varint(face) + varint(0) + bytes([8, {0: 0, 1: 16}.get(face, 8), 8]))

    def click(self, wid, slot):
        self.send(0x07, bytes([wid]) + struct.pack('>hbh', slot, 0, 1) + varint(0) + struct.pack('>h', -1))

    def close_window(self, wid):
        self.send(0x08, bytes([wid]))

    def quit(self):
        try:
            self.sock.close()
        except OSError:
            pass


def load_blocks(world):
    """{(x, y, z): block id} of a 1.9 world, read with the converter's own region reader."""
    from orchestrator.convert_map import plain, read_region
    blocks = {}
    for region in sorted((Path(world) / 'region').glob('r.*.*.mca')):
        for cx, cz, root in read_region(region):
            for s in plain(root['Level'])['Sections']:
                for i, block in enumerate(s['Blocks']):
                    if block:
                        blocks[(cx * 16 + (i & 15), s['Y'] * 16 + (i >> 8), cz * 16 + ((i >> 4) & 15))] = block
    return blocks


def standable(blocks, p):
    """Air at the feet and the head, a block below."""
    return p not in blocks and (p[0], p[1] + 1, p[2]) not in blocks and (p[0], p[1] - 1, p[2]) in blocks


def free_spot(blocks, x, y, z, radius=4, min_distance=0):
    """Nearest place to stand near (x, y, z), at least min_distance away."""
    x, y, z = int(math.floor(x)), int(math.floor(y)), int(math.floor(z))
    around = sorted(((dx, dy, dz) for dx in range(-radius, radius + 1) for dz in range(-radius, radius + 1) for dy in range(-1, 4)
                     if (dx, dz) != (0, 0) and dx * dx + dz * dz >= min_distance ** 2), key=lambda d: (d[0] ** 2 + d[2] ** 2 + 2 * d[1] ** 2))
    for dx, dy, dz in around:
        p = (x + dx, y + dy, z + dz)
        if standable(blocks, p):
            return p[0] + .5, p[1], p[2] + .5
    raise AssertionError(f'no free spot near {(x, y, z)}')


def free_pair(blocks, x, y, z, gap=2, radius=6, min_distance=2.5):
    """Two free places gap blocks apart on one level, like two generators, both at least min_distance from (x, y, z)."""
    x, y, z = int(math.floor(x)), int(math.floor(y)), int(math.floor(z))
    around = sorted(((dx, dy, dz) for dx in range(-radius, radius + 1) for dz in range(-radius, radius + 1) for dy in range(-1, 4)),
                    key=lambda d: (d[0] ** 2 + d[2] ** 2 + 2 * d[1] ** 2))
    far = lambda p: (p[0] - x) ** 2 + (p[2] - z) ** 2 >= min_distance ** 2  # noqa: E731
    for dx, dy, dz in around:
        p = (x + dx, y + dy, z + dz)
        for q in ((p[0] + gap, p[1], p[2]), (p[0], p[1], p[2] + gap)):
            if far(p) and far(q) and standable(blocks, p) and standable(blocks, q):
                return (p[0] + .5, p[1], p[2] + .5), (q[0] + .5, q[1], q[2] + .5)
    raise AssertionError(f'no two free spots {gap} blocks apart near {(x, y, z)}')


def wait_for(check, timeout=60, label='condition', interval=0.25):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = check()
        if result:
            return result
        time.sleep(interval)
    raise AssertionError('Timeout: ' + label)


def ok(label, detail=''):
    RESULTS.append(('PASS', label, detail))
    print('PASS', label, detail, flush=True)


def main():
    settings = read_settings()
    assert settings['eula'], 'EULA not accepted (cli init --accept-eula)'
    settings.update(api_port=18798, proxy_port=25585, lobby_port=25586, first_match_port=25630,
                    max_instances=2, test_offline=True, diagnostic=True)
    root = Path(tempfile.mkdtemp(prefix='network-legacy-', dir=ROOT / '.cache'))
    (root / 'artifacts').symlink_to(ROOT / 'artifacts', target_is_directory=True)
    (root / 'config').symlink_to(ROOT / 'config', target_is_directory=True)
    (root / 'runtime').mkdir()
    (root / 'runtime/settings.json').write_text(json.dumps({'api_port': settings['api_port']}))
    token = secrets.token_hex(32)
    (root / 'runtime/api.token').write_text(token)
    print('Test workspace:', root, flush=True)
    if len(sys.argv) > 1:  # A map saved by the 1.21 servers: converted when the maps load.
        shutil.copytree(sys.argv[1], root / 'runtime/maps/mdt')
    maps = Maps(root / 'runtime/maps')
    world = root / 'runtime/maps/mdt/world'
    assert not is_modern(world), 'mdt map not converted'
    if len(sys.argv) > 1:
        assert is_modern(root / 'runtime/maps/mdt/world.modern')
        ok('1.21 map converted automatically when the maps load', str(sorted(p.name for p in world.iterdir())))
    maps.set_enabled('classic', False)
    log = make_logger(root / 'runtime/events.jsonl')
    processes = Processes(root, settings, token, secrets.token_hex(32), log)
    history = History(root / 'runtime/history')
    core = Core(root / 'runtime/rush.sqlite3', processes, log, maps=maps, history=history)
    server = serve(core, settings, token)
    stop = threading.Event()
    threading.Thread(target=lambda: [core.tick() for _ in iter(lambda: stop.wait(0.5), True)], daemon=True).start()
    bots = []
    try:
        started = time.monotonic()
        processes.start()
        processes.start_proxy()
        wait_for(lambda: processes.status('lobby') == 'ready' and processes.status('proxy') == 'ready', 240, 'lobby and proxy startup')
        ok('Paper 1.9.4 lobby and proxy ready', f'{time.monotonic() - started:.1f} s; proxy: {ping("127.0.0.1", settings["proxy_port"])["version"]}; lobby: {ping("127.0.0.1", settings["lobby_port"])["version"]}')
        a, b = Bot('RushBotA', settings['proxy_port']), Bot('RushBotB', settings['proxy_port'])
        bots += [a, b]
        wait_for(lambda: a.pos and b.pos and len(core.online) == 2, 45, '1.9.4 clients login')
        time.sleep(2)
        ok('two 1.9.4 clients in the lobby (BungeeGuard)', f'A at {tuple(round(v, 1) for v in a.pos[:3])}; tab: {a.header!r}; chat: {a.chat[-3:]}')
        a.say('/rush')
        window = wait_for(lambda: a.windows and a.windows[-1], 10, 'menu /rush')
        ok('/rush menu opened', str(window))
        a.click(window[0], 20)  # 1v1 button (Menus: slots 20 + i).
        time.sleep(1)
        b.say('/rush 1v1')
        mid = wait_for(lambda: next(iter(core.active), None), 30, 'matchmaking')
        wait_for(lambda: processes.status(mid) == 'ready', 240, 'game instance ready')
        logfile = root / 'runtime/servers' / mid / 'plugins/Rush/events-0.jsonl'

        def events():
            return [json.loads(line) for line in logfile.read_text().splitlines()] if logfile.exists() else []

        def last(kind):
            return next((e for e in reversed(events()) if e['event'] == kind), None)

        wait_for(lambda: last('game_started'), 90, 'transfer and game start')
        created = last('arena_created')
        ok('1v1 queue (menu click and command), deployment, transfer, start', json.dumps({k: created.get(k) for k in ('map', 'beds', 'npcs', 'generators')}, ensure_ascii=False))

        def console(cmd):
            p = processes.children[mid]['process']
            p.stdin.write((cmd + '\n').encode())
            p.stdin.flush()

        match = core.active[mid]
        game_map = match['map']
        a_uid, b_uid = core.target('RushBotA'), core.target('RushBotB')
        side = next(i for i, t in enumerate(match['teams']) if a_uid in t)
        time.sleep(3)
        a_spawn = a.pos[:3]  # A's base: the shop only serves a player near his own spawn.
        b_spawn = b.pos[:3]

        def console_says(command, timeout=5):
            """Runs a console command and returns the server's answer (the console.log lines it added)."""
            log = root / 'runtime/servers' / mid / 'console.log'
            size = log.stat().st_size
            console(command)
            time.sleep(0.6)
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                text = log.read_bytes()[size:].decode(errors='replace')
                if text.strip():
                    return ' | '.join(line.split(']: ', 1)[-1] for line in text.strip().splitlines())
                time.sleep(0.2)
            return ''

        # --- PvP: one fist hit, knockback as configured (0.3 / 0.28 on the ground).
        bx, by, bz = b.pos[:3]
        console(f'tp RushBotA {bx - 2:.3f} {by:.3f} {bz:.3f}')
        b_key = b_uid.replace('-', '')
        eid = wait_for(lambda: a.players.get(b_key), 15, 'B visible to A')
        time.sleep(1)
        hits = len([e for e in events() if e['event'] == 'pvp_hit'])
        received = len(b.velocities)

        def hit_once():
            if len([e for e in events() if e['event'] == 'pvp_hit']) > hits:
                return True
            a.attack(eid)
            return False

        wait_for(hit_once, 15, 'hit accepted', interval=1.0)
        hit = [e for e in events() if e['event'] == 'pvp_hit'][-1]
        velocity = wait_for(lambda: len(b.velocities) > received and b.velocities[received], 5, 'knockback received by B')
        ok('fist hit: custom damage and knockback', f"damage {hit['damage']:.2f}, armor {hit['armor']}, plugin velocity {[round(v, 3) for v in hit['velocity']]}, received by B {tuple(round(v, 3) for v in velocity[1:])}, B health {b.health}")
        assert abs(velocity[1] - hit['velocity'][0]) < 0.01 and abs(velocity[2] - hit['velocity'][1]) < 0.01, 'received velocity differs'
        # --- TNT near B: chain fuse, explosion, launch.
        before_v, before_e = len(b.velocities), len(b.explosions)
        bx, by, bz = b.pos[:3]
        console(f'summon PrimedTnt {bx + 1.2:.3f} {by:.3f} {bz:.3f} {{Fuse:20}}')
        prime = wait_for(lambda: last('tnt_prime'), 5, 'tnt_prime')
        boom = wait_for(lambda: last('tnt_explode'), 10, 'explosion')
        wait_for(lambda: len(b.explosions) > before_e, 5, 'explosion packet received by B')
        launch = last('tnt_launch')
        time.sleep(0.5)
        after = b.velocities[before_v:]
        ok('TNT: priming, explosion, launch', f"prime {json.dumps({k: v for k, v in prime.items() if k not in ('event', 'time', 'tick')}, ensure_ascii=False)[:160]}; launch {json.dumps({k: v for k, v in (launch or {}).items() if k not in ('event', 'time')}, ensure_ascii=False)[:200]}; B velocities {[(round(v[1], 3), round(v[2], 3), round(v[3], 3)) for v in after]}; explosion packet motion {tuple(round(v, 3) for v in b.explosions[-1][2])}; B health {b.health}")
        # --- Shop: the hub NPC of A's base, the "blocs" category as a 1.9 merchant, one purchase, close.
        blocks = load_blocks(match['world'])  # Static map source; the instance plays a copy.
        npc = min((n for n in game_map['npcs'] if n['shop'] == 'tout'), key=lambda n: math.hypot(n['x'] - a_spawn[0], n['z'] - a_spawn[2]))
        sx, sy, sz = free_spot(blocks, npc['x'], npc['y'], npc['z'], 3)
        console(f"tp RushBotA {sx:.3f} {sy:.3f} {sz:.3f}")
        console('replaceitem entity RushBotA slot.inventory.0 minecraft:brick 3')  # Merchant window slot 3.
        villager = wait_for(lambda: next((e for e, m in a.mobs.items() if m[0] == 120 and math.hypot(m[1] - npc['x'], m[3] - npc['z']) < 1.0), None), 15, 'NPC visible')
        time.sleep(1)
        windows = len(a.windows)
        a.interact(villager)
        try:
            hub = wait_for(lambda: len(a.windows) > windows and a.windows[-1], 10, 'shop hub')
        except AssertionError:
            print('NPC', npc, 'spot', (sx, sy, sz), 'villager', villager, a.mobs.get(villager), 'A chat', a.chat[-4:], flush=True)
            raise
        time.sleep(0.5)
        windows, channels, seen = len(a.windows), len(a.channels), len(events())
        a.click(hub[0], 10)  # First category: blocs.
        merchant = wait_for(lambda: next((w for w in a.windows[windows:] if w[1] == 'minecraft:villager'), None), 10, '1.9 merchant window')
        wait_for(lambda: 'MC|TrList' in a.channels[channels:], 5, 'MC|TrList offers')
        time.sleep(0.5)
        orbs, experience = a.orbs, a.experience
        for slot in (3, 0, 2):  # The bricks onto the cursor, into the payment slot, then take the result (recipe 0).
            a.click(merchant[0], slot)
            time.sleep(0.5)
        purchase = wait_for(lambda: next((e for e in events()[seen:] if e['event'] == 'shop_purchase'), None), 5, 'purchase recorded')
        assert purchase['item'] == 'sandstone', purchase

        def held(item):
            answer = console_says(f'clear RushBotA minecraft:{item} -1 0')  # Max count 0: counts without clearing.
            found = re.search(r'has (\d+) items', answer)
            return int(found.group(1)) if found else 0

        # Window still open, A above its base: generator loot no longer reaches him, a dropped stack would fall away.
        console(f'tp RushBotA {a_spawn[0]:.3f} {a_spawn[1] + 36:.3f} {a_spawn[2]:.3f}')
        time.sleep(1)
        bricks_open = held('brick')
        a.close_window(merchant[0])
        time.sleep(0.5)
        bricks, sandstone = held('brick'), held('sandstone')
        # The rest of the payment (at least 3 - 1 bricks) and the 4 bought sandstone held on the cursor come back.
        assert bricks >= bricks_open + 2 and sandstone == 24, (bricks_open, bricks, sandstone)
        # A 1.9.4 trade drops experience orbs at the merchant (here at the buyer) unless its recipe says otherwise.
        assert a.orbs == orbs and a.experience == experience, ('trade experience', a.orbs - orbs, 'orbs', experience, a.experience)
        ok('shop: hub, 1.9 merchant, purchase, close', f"hub {hub[1:3]}; merchant {merchant[1:3]}; purchase {json.dumps({k: v for k, v in purchase.items() if k not in ('event', 'time', 'instance')}, ensure_ascii=False)}; bricks {bricks_open} -> {bricks} on close, sandstone {sandstone}; experience orbs {a.orbs - orbs}; refused then resynchronized clicks: {a.refused}")
        # --- Console commands of tests_gameplay.py in their 1.9 syntax, on the real server with the players online.
        console(f'tp RushBotA {a_spawn[0]:.3f} {a_spawn[1]:.3f} {a_spawn[2]:.3f}')
        time.sleep(1)
        x, y, z = free_spot(blocks, *a_spawn, 5, 2.5)  # Items land on this free block, beyond A's pickup reach.
        checks = [
            ('effect RushBotA minecraft:instant_health 1 10', 'Given'),
            ('replaceitem entity RushBotB slot.armor.head minecraft:air', 'Replaced'),
            ('replaceitem entity RushBotB slot.armor.chest minecraft:iron_chestplate', 'Replaced'),
            ('replaceitem entity RushBotA slot.hotbar.8 minecraft:gold_ingot 2', 'Replaced'),
            ('give RushBotA minecraft:sandstone 4 2', 'Given'),
            ('give RushBotA minecraft:brick 1', 'Given'),
            (f'summon Item {x:.1f} {y + 0.5:.1f} {z:.1f} {{Item:{{id:"minecraft:iron_shovel",Count:1b}}}}', 'Object successfully summoned'),
            (f'summon Item {x:.1f} {y + 0.5:.1f} {z:.1f} {{Item:{{id:"minecraft:leather_chestplate",Count:1b}}}}', 'Object successfully summoned'),
            (f'summon Item {x:.1f} {y + 0.5:.1f} {z:.1f} {{Item:{{id:"minecraft:tnt",Count:8b}}}}', 'Object successfully summoned'),
            # No nbt= selector in 1.9 (nor dots in selector arguments): tag the matching item entities, then select the tag.
            ('scoreboard players tag @e[type=Item] add shovel {Item:{id:"minecraft:iron_shovel"}}', 'added'),
            ('tp @e[type=Item,tag=shovel] RushBotA', 'Teleported'),
            ('scoreboard players tag @e[type=Item] add chestplate {Item:{id:"minecraft:leather_chestplate"}}', 'added'),
            ('tp @e[type=Item,tag=chestplate] RushBotA', 'Teleported'),
            (f'scoreboard players tag @e[type=Item,x={math.floor(x)},y={math.floor(y)},z={math.floor(z)},r=3] add reward_3 {{Item:{{id:"minecraft:tnt"}}}}', 'added'),
            ('tp @e[type=Item,tag=reward_3] RushBotA', 'Teleported'),
            (f'summon Item {x:.1f} {y + 0.5:.1f} {z:.1f} {{Item:{{id:"minecraft:emerald",Count:1b}}}}', 'Object successfully summoned'),
            ('kill @e[type=Item]', 'Killed'),
        ]
        answers = []
        for command, expected in checks:
            answer = console_says(command)
            answers.append((command, answer))
            assert expected in answer, (command, answer)
        time.sleep(1)
        picked = {item: held(item) for item in ('iron_shovel', 'leather_chestplate', 'tnt')}
        assert picked['iron_shovel'] >= 1 and picked['leather_chestplate'] >= 1 and picked['tnt'] >= 8, picked
        ok('1.9 console commands of tests_gameplay.py', f"{len(checks)} commands accepted; picked up by A {picked}; e.g. '{answers[9][1][:120]}'")
        # --- Item merge radius of the 1.21 servers: items at one spot merge, items 2 blocks apart (two generators of
        # the MDT map) stay apart. Paper 1.9.4's default radius, 2.5 blocks, put them in one pile.
        here, there = free_pair(blocks, *a_spawn)
        for spot in (here, here, there):
            answer = console_says(f'summon Item {spot[0]:.1f} {spot[1] + 0.5:.1f} {spot[2]:.1f} {{Item:{{id:"minecraft:slime_ball",Count:1b}}}}')
            assert 'Object successfully summoned' in answer, answer
        time.sleep(4)  # Landing, then the merge pass of resting items (every 25 ticks).
        answer = console_says('scoreboard players tag @e[type=Item] add slime {Item:{id:"minecraft:slime_ball"}}')
        piles = answer.count('added')  # One "Tag slime added" line per item entity.
        console_says('kill @e[type=Item,tag=slime]')
        assert piles == 2, ('slime ball piles: 2 expected, from 2 balls at one spot and 1 two blocks away', answer)
        ok('item merge radius of the 1.21 servers', f'3 slime balls, 2 at {here} and 1 at {there}: {piles} piles')
        # --- Anti-cheat, in empty air off the wall between the spawns. What a legit client does is accepted and never
        # flagged; what only a cheat does is refused without a word (blocks) or reported to the staff online (B here).
        a_key = a_uid.replace('-', '')
        core.set_role(b_uid, 'moderator')
        border = game_map['border']
        cx, cz, half = border['x'], border['z'], border['size'] / 2
        mains = {bed['owner']: bed for bed in game_map['beds'] if bed['type'] == 'main'}
        mx, mz = (mains[0]['x'] + mains[1]['x']) / 2 + 0.5 - cx, (mains[0]['z'] + mains[1]['z']) / 2 + 0.5 - cz
        length = math.hypot(mx, mz)

        def walled(x, z):  # RushRules.betweenSpawns: no building on the wall between the two spawns.
            vx, vz = x - cx, z - cz
            return length >= 22 and (vx * mx + vz * mz) / length >= 22 and abs(vx * mz - vz * mx) / length <= 12

        columns = {(x, z) for (x, y, z) in blocks if 55 <= y < 95}

        def open_area(x0, z0):
            return all(not walled(x, z) and abs(x - cx) < half - 4 and abs(z - cz) < half - 4 and (x, z) not in columns
                       for x in range(x0 - 6, x0 + 11) for z in range(z0 - 6, z0 + 7))

        spots = sorted(((x, z) for x in range(int(cx - half), int(cx + half), 3) for z in range(int(cz - half), int(cz + half), 3)),
                       key=lambda p: math.hypot(p[0] - a_spawn[0], p[1] - a_spawn[2]))
        px, pz = next(p for p in spots if open_area(*p))
        build = game_map['build']
        top = build['bridge_y'] + 9 if build.get('bridge_y') is not None else build['max_y']  # GameMap.BUILD_ABOVE_BRIDGE
        py = min(top - 2, max(build['min_y'] + 2, 66))  # Blocks go on the platform (py + 1) and under it (py - 1).
        hx, hy, hz = px + 0.5, py + 14.0, pz + 0.5  # Where the fights happen, high above the platform.
        console(f'tp RushBotA {px + 0.5:.3f} {py + 1:.3f} {pz + 0.5:.3f}')
        time.sleep(1.5)
        assert 'filled' in console_says(f'fill {px - 3} {py} {pz - 3} {px + 7} {py} {pz + 3} minecraft:stone'), 'platform'
        console('effect RushBotA minecraft:instant_health 1 10')
        console('replaceitem entity RushBotA slot.hotbar.1 minecraft:sandstone 64')
        time.sleep(1)
        a.hold(1)
        time.sleep(0.5)
        seen = len(events())

        def placed(x, y, z):
            return next((e for e in events()[seen:] if e['event'] == 'block_place' and e['block'] == f'{x}:{y}:{z}'), None)

        def refused_at(x, y, z):
            return next((e for e in events()[seen:] if e['event'] == 'cheat_refused' and e['block'] == f'{x}:{y}:{z}'), None)

        a.look_at(px + 2.5, py + 1, pz + 0.5)
        time.sleep(0.3)
        a.use_on_block(px + 2, py, pz)  # In sight, in reach, looked at: a legit block.
        legit = wait_for(lambda: placed(px + 2, py + 1, pz), 5, 'legit placement')
        assert legit['cancelled'] is False and not refused_at(px + 2, py, pz), legit
        a.look(0, -90)  # Looking straight up, ten blocks placed without looking at them, as a scaffold cheat does.
        time.sleep(0.3)
        row = [(px - 2, pz + dz) for dz in (-2, -1, 0, 1, 2)] + [(px - 1, pz + dz) for dz in (-2, -1, 0, 1, 2)]
        for x, z in row:
            a.use_on_block(x, py, z)
            time.sleep(0.25)
        scaffold = wait_for(lambda: all(placed(x, py + 1, z) for x, z in row) and [placed(x, py + 1, z) for x, z in row], 5, 'scaffold placements')
        assert all(e['cancelled'] is False for e in scaffold), scaffold
        # A block at eye height 5.5 blocks away: out of the 5 allowed, and CraftBukkit still lets it through (it drops
        # without a word a click whose block corner is more than 6 blocks from the eyes).
        console(f'setblock {px + 6} {py + 2} {pz} minecraft:stone')
        time.sleep(0.5)
        a.look_at(px + 6.5, py + 3, pz + 0.5)
        time.sleep(0.3)
        a.use_on_block(px + 6, py + 2, pz)
        far = wait_for(lambda: refused_at(px + 6, py + 2, pz), 5, 'placement out of reach refused')
        a.use_on_block(px + 3, py, pz - 3, face=0)  # The face under the platform, from above it.
        hidden = wait_for(lambda: refused_at(px + 3, py, pz - 3), 5, 'placement on a hidden face refused')
        assert 'filled' in console_says(f'fill {px + 1} {py + 1} {pz - 3} {px + 1} {py + 3} {pz + 3} minecraft:stone'), 'wall'
        time.sleep(0.5)
        a.use_on_block(px + 3, py, pz)  # Behind the wall.
        wall = wait_for(lambda: refused_at(px + 3, py, pz), 5, 'placement through a wall refused')
        console(f'setblock {px + 3} {py + 1} {pz + 1} minecraft:tnt')
        time.sleep(0.5)
        a.dig(px + 3, py + 1, pz + 1, 0.2)  # A TNT breaks at once: behind the wall all the same.
        dug = wait_for(lambda: refused_at(px + 3, py + 1, pz + 1), 5, 'digging through a wall refused')
        reasons = [(e['action'], e['reason']) for e in (far, hidden, wall, dug)]
        assert reasons == [('place', 'reach'), ('place', 'face'), ('place', 'wall'), ('break', 'wall')], reasons
        assert all(placed(x, py + 1, z)['cancelled'] is False for x, z in [(px + 2, pz)] + row), 'an accepted block was undone'

        def knock_round(attacker, victim, follow):
            """The attacker hits the victim, both in the air; the victim moves every tick: with the push, as a legit client
            in the air (air friction 0.91), or strafing as if it never came, as an anti-KB cheat."""
            console(f'tp {attacker.name} {hx:.3f} {hy:.3f} {hz:.3f}')
            console(f'tp {victim.name} {hx + 2.5:.3f} {hy:.3f} {hz:.3f}')
            eid = wait_for(lambda: attacker.players.get(b_key if victim is b else a_key), 10, 'victim visible')
            time.sleep(1.0)
            x, y, z = victim.pos[:3]
            known, vx, vz = len(victim.velocities), 0.0, 0.0
            for tick in range(36):
                if tick == 2:
                    attacker.attack(eid)
                if follow:
                    if len(victim.velocities) > known:
                        _, vx, _, vz = victim.velocities[-1]
                        known = len(victim.velocities)
                    x, z, vx, vz = x + vx, z + vz, vx * 0.91, vz * 0.91
                else:
                    z += 0.05  # Across the push, which goes east.
                victim.move(x, y, z)
                time.sleep(0.05)

        def hit_from(gap, swing):
            console(f'tp RushBotA {hx:.3f} {hy:.3f} {hz:.3f}')
            console(f'tp RushBotB {hx + gap:.3f} {hy:.3f} {hz:.3f}')
            eid = wait_for(lambda: a.players.get(b_key), 10, 'B visible')
            time.sleep(1.2)
            count = len([e for e in events() if e['event'] == 'pvp_hit'])
            a.attack(eid, swing)
            wait_for(lambda: len([e for e in events() if e['event'] == 'pvp_hit']) > count, 5, 'hit accepted')

        mark = len(events())
        console('effect RushBotB minecraft:instant_health 1 10')
        for _ in range(6):
            knock_round(a, b, True)
        console('effect RushBotA minecraft:instant_health 1 10')
        for _ in range(7):  # The alert needs 6 of them; one more in case a round goes unjudged.
            knock_round(b, a, False)
        judged = [e for e in events()[mark:] if e['event'] == 'knockback_judged']
        follows = [e for e in judged if e['player'] == b_uid]
        ignores = [e for e in judged if e['player'] == a_uid]
        assert len(follows) >= 5 and all(e['air'] and e['share'] >= 0.9 for e in follows), ('legit knockback', follows)
        assert len(ignores) >= 5 and all(e['air'] and e['share'] < 0.6 for e in ignores), ('ignored knockback', ignores)
        console('effect RushBotB minecraft:instant_health 1 10')
        for _ in range(3):
            hit_from(4.5, True)  # Vanilla allows 6 blocks; a client reaches 3.
        reaches = [e['reach'] for e in events()[mark:] if e['event'] == 'pvp_hit' and e['attacker'] == a_uid][-3:]
        for _ in range(3):
            hit_from(2.5, False)  # No swing with the hit.
        a.look(0, -90)
        time.sleep(0.3)
        for _ in range(160):  # 50 clicks per second for about 3 s.
            a.swing()
            time.sleep(0.02)
        console(f'tp RushBotA {hx:.3f} {hy:.3f} {hz:.3f}')
        time.sleep(1.5)
        x, y, z = a.pos[:3]
        for _ in range(70):  # Hovering while moving, 3.5 s, nothing to explain it.
            x += 0.1
            a.move(x, y, z)
            time.sleep(0.05)

        def alerts(uid):
            return {e['check'] for e in events() if e['event'] == 'cheat_alert' and e['player'] == uid}

        expected = {'blocks', 'aim', 'knockback', 'reach', 'noswing', 'cps', 'fly'}
        wait_for(lambda: expected <= alerts(a_uid), 10, f'anti-cheat alerts about A (got {alerts(a_uid)})')
        assert not alerts(b_uid), ('B played legit', alerts(b_uid))
        shown = wait_for(lambda: (lambda m: len(m) >= len(expected) and m)([m for m in b.chat if 'Anti-triche' in m]), 20, 'alerts shown to the staff (B)')
        rows = core.db.execute("SELECT reason FROM reports WHERE reporter='Anti-triche' AND target=?", (a_uid,)).fetchall()
        assert len(rows) >= len(expected), rows
        console(f'tp RushBotA {a_spawn[0]:.3f} {a_spawn[1]:.3f} {a_spawn[2]:.3f}')
        console(f'tp RushBotB {b_spawn[0]:.3f} {b_spawn[1]:.3f} {b_spawn[2]:.3f}')
        time.sleep(1)
        ok('anti-cheat: legit actions untouched, impossible ones refused, cheats reported to the staff',
           f"area {(px, py, pz)}; legit block + 10 scaffold blocks accepted; refused {reasons}; knockback shares legit "
           f"{[e['share'] for e in follows]} vs ignored {[e['share'] for e in ignores]}; reaches from 4.5 blocks {reaches}; "
           f"alerts {sorted(alerts(a_uid))}; staff chat e.g. '{shown[0][:150]}'")
        # --- Respawn with the bed alive: auto-respawn, full health back.
        respawns, seen = a.respawns, len(events())
        console('kill RushBotA')
        wait_for(lambda: a.respawns > respawns and a.health == 20, 20, 'A respawn')
        # The client respawns at once; the plugin gives the player back to the game (kit, base) after its countdown.
        wait_for(lambda: any(e['event'] == 'player_equipped' and e['player'] == a_uid for e in events()[seen:]), 20, 'A back in the game')
        time.sleep(1)
        ok('death with a bed: automatic respawn', f"event {json.dumps({k: v for k, v in last('player_death').items() if k not in ('event', 'time')}, ensure_ascii=False)[:180]}; A at {tuple(round(v, 1) for v in a.pos[:3])}")
        # --- Enemy bed: digging it is refused (MDT rule), a TNT lit by A destroys it (as tests_gameplay.ignite).
        home = a.pos[:3]
        bed = next(x for x in game_map['beds'] if x['type'] == 'main' and x['owner'] == 1 - side)
        fx, fz = {'south': (0, 1), 'north': (0, -1), 'east': (1, 0), 'west': (-1, 0)}[bed['facing']]
        tx, ty, tz = bed['x'] - fx, bed['y'], bed['z'] - fz  # Behind the foot, away from the head.
        sx, sy, sz = free_spot(blocks, tx, ty, tz, 3)
        console(f"tp RushBotA {sx:.3f} {sy:.3f} {sz:.3f}")
        time.sleep(1.5)
        chats = len(a.chat)
        a.dig(bed['x'], bed['y'], bed['z'])
        refusal = wait_for(lambda: next((m for m in a.chat[chats:] if 'TNT' in m), None), 5, 'bed digging refused')
        time.sleep(0.5)
        assert not last('bed_destroyed'), 'bed broken by hand'
        console(f'setblock {tx} {ty} {tz} minecraft:tnt')
        console('replaceitem entity RushBotA slot.hotbar.0 minecraft:flint_and_steel')
        time.sleep(1)
        a.hold(0)
        seen = len(events())

        def lit():
            prime = next((e for e in events()[seen:] if e['event'] == 'tnt_prime' and e['block'] == f'{tx}:{ty}:{tz}'), None)
            if prime is None:
                a.use_on_block(tx, ty, tz)
            return prime

        prime = wait_for(lit, 10, 'TNT lit by A', interval=1.0)
        console(f'tp RushBotA {home[0]:.3f} {home[1]:.3f} {home[2]:.3f}')  # Away before the blast.
        destroyed = wait_for(lambda: last('bed_destroyed'), 15, 'enemy bed destroyed')
        assert prime['cause'] == 'PLAYER' and prime['player'] == a_uid, prime
        ok('enemy bed: digging refused, destroyed by a TNT lit by A', f"refusal '{refusal}'; {json.dumps({k: v for k, v in destroyed.items() if k not in ('event', 'time')}, ensure_ascii=False)[:200]}")
        # --- B dies without bed: game over, both back to the lobby. This last death ends the game within the death
        # event: B must still respawn at once, then both hold the item back to the spawn, without reconnecting.
        bed_item = 355  # RushItems.leaveItem, in hotbar slot 4 (window slot 40).
        respawns, joins = b.respawns, (a.joins, b.joins)
        console('kill RushBotB')
        wait_for(lambda: last('game_finished'), 30, 'game end')

        def hands():
            return {name: ((bot.inventory.get(40) or (None,))[0], bot.held) for name, bot in (('A', a), ('B', b))}

        seen = {}

        def end_items():
            now = {'hands': hands(), 'B respawns': b.respawns - respawns, 'B health': b.health}
            # Read on the game map: the transfer back to the lobby (a join game first) replaces the inventory.
            assert (a.joins, b.joins) == joins, ('back in the lobby before the end items; last seen on the map', seen)
            seen.update(now)
            return now['B respawns'] > 0 and all(hand == (bed_item, 4) for hand in now['hands'].values())

        deadline = time.monotonic() + 10
        while not end_items():
            assert time.monotonic() < deadline, ('item back to the spawn (bed, hotbar slot 4) after the last death', seen)
            time.sleep(0.1)
        ends = seen['hands']
        # The anti-cheat's account of the game: the four refusals asked for and no other (the TNT lit at the bed, the
        # blocks placed, every hit went through), each player's numbers, and what the checks cost the server.
        refusals = sorted((e['player'] == a_uid, e['action'], e['reason']) for e in events() if e['event'] == 'cheat_refused')
        assert refusals == sorted([(True, 'place', 'reach'), (True, 'place', 'face'), (True, 'place', 'wall'), (True, 'break', 'wall')]), refusals
        cost = wait_for(lambda: last('anticheat_cost'), 15, 'anti-cheat account of the game')
        summaries = {e['player']: e for e in events() if e['event'] == 'anticheat_summary'}
        sa, sb = summaries.get(a_uid), summaries.get(b_uid)
        assert sb and sb['refused'] == 0 and sb['knockback_air'] >= 5 and sb['knockback_air_low'] == 0 and sb['far_hits'] == 0, sb
        assert sa and sa['knockback_air_low'] >= 5 and sa['aim_misses'] >= 10 and sa['flights'] >= 1 and sa['cps_max'] >= 30, sa
        assert cost and cost['max_ms'] < 50, cost
        keys = ('refused', 'hits', 'reach_max', 'far_hits', 'no_swing', 'knockback_air', 'knockback_air_low', 'aims', 'aim_misses', 'cps_max', 'flights', 'cells')
        ok('anti-cheat: end-of-game account and cost', f"A {json.dumps({k: sa.get(k) for k in keys})}; B {json.dumps({k: sb.get(k) for k in keys})}; "
           f"cost {json.dumps({k: v for k, v in cost.items() if k not in ('event', 'time', 'instance')})}")
        wait_for(lambda: core.db.execute('SELECT state FROM matches WHERE id=?', (mid,)).fetchone()[0] == 'finished', 30, 'result received')
        wait_for(lambda: all(abs(bot.pos[0] - 0.5) < 3 and abs(bot.pos[2] - 0.5) < 3 for bot in (a, b)), 60, 'back to the lobby')
        rows = core.db.execute("SELECT * FROM stats WHERE mode='global'").fetchall()
        ok('game end, ranked result, back to the lobby', f"{json.dumps({k: v for k, v in last('game_finished').items() if k not in ('event', 'time')}, ensure_ascii=False)[:160]}; wins {sum(r['wins'] for r in rows)}; B respawned, (item, held slot) {ends}")
        # --- Map editor: create from classic, save a 1.9 world, leave.
        wait_for(lambda: not core.active, 30, 'match released')
        core.set_role(a_uid, 'admin')
        a.say('/map create arene classic')
        wait_for(lambda: (root / 'runtime/maps/arene/map.json').exists(), 10, 'map created')
        a.say('/map edit arene')
        editor = wait_for(lambda: next(iter(core.editors), None), 10, 'editor deployed')
        wait_for(lambda: processes.status(editor) == 'ready', 240, 'editor ready')
        wait_for(lambda: any('Éditeur de' in c for c in a.chat), 40, 'transfer to the editor')
        time.sleep(1)
        a.say('/map gen')
        time.sleep(0.5)
        a.say('/map pnj armes')
        time.sleep(0.5)
        a.say('/map save')
        saved = wait_for(lambda: (lambda m: m['layout'] is None and (root / 'runtime/maps/arene/world/region').is_dir() and m)(
            json.loads((root / 'runtime/maps/arene/map.json').read_text())), 40, 'map saved')
        regions = list((root / 'runtime/maps/arene/world/region').glob('*.mca'))
        assert regions and all(r.stat().st_size % 4096 == 0 for r in regions)
        assert not is_modern(root / 'runtime/maps/arene/world'), 'world saved in the wrong format'
        wait_for(lambda: sum('Éditeur de' in c for c in a.chat) >= 2, 60, 'editor reopened after saving')
        time.sleep(1)
        a.say('/map quitter')
        wait_for(lambda: not core.editors, 20, 'editor closed')
        ok('editor: create, save a 1.9 world, leave', f"{len(regions)} regions, {len(saved['generators'])} generators, {len(saved['npcs'])} NPCs; last chat {a.chat[-2:]}")
        # --- CLI deploy-test (status ping of a game instance, protocol 110).
        import contextlib
        import io
        import orchestrator.cli as cli
        original = cli.ROOT, sys.argv
        try:
            cli.ROOT, sys.argv = root, ['rush', 'deploy-test', '--mode', '1v1']
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                cli.main()
            ok('rush deploy-test --mode 1v1', output.getvalue().replace('\n', ' '))
        finally:
            cli.ROOT, sys.argv = original
    except BaseException:
        traceback.print_exc()
        RESULTS.append(('FAIL', traceback.format_exc().strip().splitlines()[-1], ''))
    finally:
        for bot in bots:
            print(f'{bot.name}: disconnected={bot.kicked!r}, chats={len(bot.chat)}, titles={bot.titles[-3:]}', flush=True)
            bot.quit()
        stop.set()
        server.shutdown()
        server.server_close()
        processes.close()
        core.db.close()
        problems = []
        for consolelog in sorted((root / 'runtime').rglob('console.log')):
            lines = consolelog.read_text(errors='replace').splitlines()
            bad = [l for l in lines if any(k in l for k in ('Exception', 'ERROR]', 'Could not pass', 'Error occurred', 'SEVERE'))]
            if bad:
                problems.append((str(consolelog.relative_to(root)), len(bad), bad[:6]))
        print(json.dumps({'results': RESULTS, 'console_problems': problems, 'workspace': str(root)}, indent=1, ensure_ascii=False), flush=True)
    return all(status == 'PASS' for status, _, _ in RESULTS)


if __name__ == '__main__':
    sys.exit(0 if main() else 1)
