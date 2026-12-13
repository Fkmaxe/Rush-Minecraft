"""Rush MDT assertions exercised through real 1.9.4 clients by smoke_network.py.

The match runs on the built-in MDT map (maps/mdt): 2 spawn bases (one per team), 6 normal islands, a mid.
Bots have no physics: positions are set with console teleports. The servers run Paper 1.9.4: console commands
use the 1.9 syntax (effect, replaceitem, summon Item, scoreboard tags instead of nbt= selectors) and events carry
1.9 Bukkit material names (CLAY_BRICK, IRON_SPADE...).
"""
import json
import math
import time
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FACING = {'south': (0, 1), 'north': (0, -1), 'east': (1, 0), 'west': (-1, 0)}


def check_gameplay(exchange, console, events, core, mid, wait_for):
    mdt = json.loads((ROOT / 'maps/mdt/map.json').read_text())
    rules = json.loads((ROOT / 'config/gameplay.json').read_text())
    offers = json.loads((ROOT / 'config/shop.json').read_text())
    a_uid, b_uid = core.target('RushBotA'), core.target('RushBotB')
    side = next(i for i, t in enumerate(core.active[mid]['teams']) if a_uid in t)
    other = 1 - side
    own = [b for b in mdt['beds'] if b['type'] == 'main' and b['owner'] == side]
    enemy = [b for b in mdt['beds'] if b['type'] == 'main' and b['owner'] == other]

    def spot(bed, back, lateral=0):
        """Block of the bed's platform `back` blocks behind the foot (away from the head)."""
        f = FACING[bed['facing']]; l = (-f[1], f[0])
        return bed['x'] - back * f[0] + lateral * l[0], bed['z'] - back * f[1] + lateral * l[1]

    def tp(name, bed, back=3, lateral=0):
        x, z = spot(bed, back, lateral); console(f'tp {name} {x + .5} 64 {z + .5}')

    def at(name, bed, tolerance=1.5):
        pos = exchange('state', name=name)['position']
        return math.hypot(pos['x'] - bed['spawn'][0], pos['z'] - bed['spawn'][2]) < tolerance

    def last(kind, **match):
        return next((e for e in reversed(events()) if e['event'] == kind and all(e.get(k) == v for k, v in match.items())), None)

    def heal(name):
        console(f'effect {name} minecraft:instant_health 1 10'); time.sleep(.4)

    def light(x, y, z, expect=True, actor="RushBotA"):
        """A lights the TNT block at x y z; the server must record the priming (or its refusal)."""
        wait_for(lambda: exchange('block', name=actor, position=[x, y, z])['name'] == 'tnt', timeout=10, label='TNT visible to the client')
        before = len([e for e in events() if e['event'] == 'tnt_prime'])
        exchange('equip', name=actor, item='flint_and_steel'); exchange('ignite', name=actor, position=[x, y, z])
        try:
            prime = wait_for(lambda: next((e for e in events()[::-1] if e['event'] == 'tnt_prime' and e['block'] == f'{x}:{y}:{z}'), None)
                             if len([e for e in events() if e['event'] == 'tnt_prime']) > before else None, timeout=5, label='TNT primed')
        except AssertionError:
            raise AssertionError(('no priming', [e for e in events() if e['event'] == 'tnt_interact'][-2:]))
        assert prime['cancelled'] != expect, prime
        return prime

    def ignite(bed, actor="RushBotA"):
        """A lights a TNT next to a bed then leaves before the blast (no launch into the void)."""
        x, z = spot(bed, 1)
        # Teleport first: a distant island is not loaded until a player stands near it.
        tp(actor, bed, 3, 2); time.sleep(1.5); console(f'setblock {x} 64 {z} minecraft:tnt')
        light(x, 64, z, actor=actor); tp(actor, own[0] if actor=='RushBotA' else enemy[0])

    def enchant_level(nbt, enchant_id):
        if isinstance(nbt, dict):
            if nbt.get('id', {}).get('value') == enchant_id:
                return nbt.get('lvl', {}).get('value', 0)
            return max((enchant_level(v, enchant_id) for v in nbt.values()), default=0)
        if isinstance(nbt, list):
            return max((enchant_level(v, enchant_id) for v in nbt), default=0)
        return 0

    # ---------------------------------------------------------------- round 1
    console('summon Item 1024.5 64.5 1021.5 {Item:{id:"minecraft:emerald",Count:1b}}')
    emerald_at = time.monotonic()
    for name in ('RushBotA', 'RushBotB'):
        initial = exchange('state', name=name)
        armor = initial['armor']
        assert [i['name'] if i else None for i in armor] == ['leather_helmet', None, 'leather_leggings', 'leather_boots'], armor
        assert all('color' in json.dumps(i['nbt']) for i in armor if i), armor
        assert enchant_level(armor[3]['nbt'], 2) == 3, armor[3]
        assert sum(i['count'] for i in initial['items'] if i['name'] == 'sandstone') == 20, initial
        pick = next(i for i in initial['items'] if i['name'] == 'iron_pickaxe')
        assert enchant_level(pick['nbt'], 32) == 3 and pick['metadata'] == 0, pick
        colors = {i['nbt']['value']['display']['value']['color']['value'] for i in armor if i}
        assert colors in ({0xFFA500}, {0xF38BAA}), colors
    print('PASS 20 sandstone, efficiency III pickaxe, orange/pink leather and first-spawn feather falling III', flush=True)

    # A block placed on a bed without sneaking; it must disappear with the round reset.
    tp('RushBotA', own[0]); console('give RushBotA minecraft:sandstone 4'); time.sleep(.6)
    exchange('equip', item='sandstone'); exchange('place', position=[own[0]['x'], 64, own[0]['z']]); time.sleep(.4)
    assert exchange('block', position=[own[0]['x'], 65, own[0]['z']])['name'] == 'sandstone'
    print('PASS block placement directly on bed without sneaking', flush=True)

    # 1.8 cadence and armor on A's platform, B unarmored.
    tp('RushBotA', own[0]); tp('RushBotB', own[0], 3, 2)
    for slot in ('head', 'chest', 'legs', 'feet'): console(f'replaceitem entity RushBotB slot.armor.{slot} minecraft:air')
    heal('RushBotB'); exchange('equip', item='iron_pickaxe'); time.sleep(1)
    before = len([e for e in events() if e['event'] == 'pvp_hit'])
    exchange('attack', target='RushBotB'); exchange('attack', target='RushBotB'); time.sleep(.8)
    exchange('attack', target='RushBotB'); time.sleep(.5)
    hits = [e for e in events() if e['event'] == 'pvp_hit'][before:]
    assert len(hits) == 2 and all(h['damage'] == 4 for h in hits), hits
    console('replaceitem entity RushBotB slot.armor.chest minecraft:iron_chestplate'); time.sleep(.5)
    exchange('attack', target='RushBotB'); time.sleep(.5)
    armored = [e for e in events() if e['event'] == 'pvp_hit'][-1]
    assert armored['armor'] == 6 and abs(armored['damage'] - 3.04) < .01, armored
    print('PASS 1.8 hit cadence and armor reduction', flush=True)

    # B respawns 5 s later on an initial base with an intact bed.
    console('kill RushBotB')
    death = wait_for(lambda: last('player_death', player=b_uid), timeout=5)
    born = wait_for(lambda: next((e for e in reversed(events()) if e['event'] == 'player_equipped' and e['player'] == b_uid and e['time'] > death['time']), None), timeout=10)
    delay = (datetime.fromisoformat(born['time']) - datetime.fromisoformat(death['time'])).total_seconds()
    assert 4.8 <= delay < 8 and not death['eliminated'], (delay, death)
    assert any(at('RushBotB', bed) for bed in enemy), exchange('state', name='RushBotB')['position']
    assert exchange('state', name='RushBotB')['health'] == 20
    assert enchant_level(exchange('state', name='RushBotB')['armor'][3]['nbt'], 2) == 2
    print('PASS respawn after 5 s on an own main base', flush=True)

    # NPCs at the center open the hub; the four lateral NPCs open their own shop.
    labels={'tout':'Boutique','blocs':'Le Bâtisseur','armes':'Le Terroriste','armures':'L’Armurier','equipement':'Le Tavernier'}
    for shop,label in labels.items():
        npc=min((n for n in mdt['npcs'] if n['side']==side and n['shop']==shop),key=lambda n:math.hypot(n['x']-own[0]['spawn'][0],n['z']-own[0]['spawn'][2]))
        console(f"tp RushBotA {npc['x']} {npc['y']} {npc['z']-1}");time.sleep(.7)
        exchange('npc',position=[npc['x'],npc['y'],npc['z']]);time.sleep(.4)
        assert label in exchange('state')['window'], (shop, exchange('state'))
        exchange('close')
    print('PASS central NPC hub and all four direct specialist shops', flush=True)

    # ---------------------------------------------------------------- shop
    categories = ['blocs', 'armes', 'armures', 'equipement']
    slots = [10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25]
    def available(o):
        req = o.get('requires')
        return not req or (rules[req] > 0 if req.startswith('max_') else rules[req])
    shown = [o for o in offers if available(o)]
    hub = min((n for n in mdt['npcs'] if n['side'] == side and n['shop'] == 'tout'), key=lambda n: math.hypot(n['x'] - own[0]['spawn'][0], n['z'] - own[0]['spawn'][2]))
    def open_hub():
        # No /shop command: the shop hub opens only from a central NPC of the base.
        console(f"tp RushBotA {hub['x']} {hub['y']} {hub['z'] - 1}"); time.sleep(.7)
        exchange('npc', position=[hub['x'], hub['y'], hub['z']]); time.sleep(.25)
    def buy(o):
        open_hub()
        exchange('click', slot=10 + 2 * categories.index(o['category'])); time.sleep(.25)
        same = [x for x in shown if x['category'] == o['category']]
        wait_for(lambda: exchange('state').get('tradeCount')==len(same),timeout=5,label='native merchant recipes')
        exchange('trade', index=same.index(o)); time.sleep(.25)
        exchange('close')
    def offer(id_): return next(o for o in offers if o['id'] == id_)
    def purchases(): return [e for e in events() if e['event'] == 'shop_purchase']
    def count(material): return sum(i['count'] for i in exchange('state')['items'] if i['name'] == material)
    armor_index = {'CHESTPLATE': 1, 'LEGGINGS': 2, 'BOOTS': 3}
    tp('RushBotA', own[0]); time.sleep(.4)
    for row in shown:
        console('clear RushBotA')
        for slot in ('chest', 'legs', 'feet'): console(f'replaceitem entity RushBotA slot.armor.{slot} minecraft:air')
        for material, amount in row['cost'].items(): console(f'give RushBotA minecraft:{material.lower()} {amount}')
        time.sleep(.25)
        before = len(purchases()); buy(row)
        assert len(purchases()) == before + 1 and purchases()[-1]['item'] == row['id'], (row, purchases()[-1:])
        state = exchange('state')
        if 'armor_tier' in row:
            assert state['armor'][1] is None and any(i['name']==row['material'].lower() for i in state['items']), state
        else:
            assert state['items'], row
        if row.get('enchantments'):
            nbt = json.dumps(state['items'] + state['armor'])
            assert 'ench' in nbt and 'Unbreakable' in nbt, (row, nbt)
        if row['id'] == 'flint':
            assert next(i for i in state['items'] if i['name'] == 'flint_and_steel')['metadata'] == 50, state
    assert not any(e['item'] in ('obsidian', 'bow', 'arrows') for e in purchases())
    print(f'PASS {len(shown)} native merchant trades; purchased chestplates returned as items', flush=True)
    def open_offer(id_):
        o=offer(id_)
        open_hub()
        exchange('click',slot=10+2*categories.index(o['category']))
        same=[x for x in shown if x['category']==o['category']]
        wait_for(lambda:exchange('state').get('tradeCount')==len(same),timeout=5)
        exchange('tradeSelect',index=same.index(o));time.sleep(.25)
    console('clear RushBotA'); console('give RushBotA minecraft:diamond 1'); time.sleep(.3)
    before=len(purchases());open_offer('sword_4')
    assert count('diamond')==1 and len(purchases())==before  # Opening/selecting is not a purchase.
    if not exchange('state')['windowSlots'][0]: exchange('deposit',item='diamond',count=1,slot=0)
    time.sleep(.3)
    assert exchange('state')['windowSlots'][2] is None
    exchange('click',slot=2);exchange('close');time.sleep(.3)
    assert len(purchases())==before and count('diamond')==1 and count('diamond_sword')==0
    for slot in [f'inventory.{i}' for i in range(27)]+[f'hotbar.{i}' for i in range(9)]:
        console(f'replaceitem entity RushBotA slot.{slot} minecraft:cobblestone 64')
    console('replaceitem entity RushBotA slot.hotbar.8 minecraft:gold_ingot 2');time.sleep(.3)
    before=len(purchases());open_offer('flint')
    if not exchange('state')['windowSlots'][0]:
        exchange('deposit',item='gold_ingot',count=1,slot=0)
    elif exchange('state')['windowSlots'][0]['count']==2:
        # Modern merchants auto-fill on selection; return one gold to the
        # vacated last hotbar slot so storage is genuinely full before taking.
        exchange('click',slot=0,button=1);exchange('click',slot=38)
    time.sleep(.3)
    exchange('click',slot=2,mode=1);time.sleep(.3)  # Shift-click cannot insert into a full inventory.
    assert len(purchases())==before
    exchange('close');time.sleep(.3)
    assert count('gold_ingot')==2 and count('flint_and_steel')==0
    console('clear RushBotA');console('replaceitem entity RushBotA slot.armor.chest minecraft:air')
    console('give RushBotA minecraft:iron_ingot 10');console('give RushBotA minecraft:gold_ingot 1');time.sleep(.3)
    buy(offer('chest_2'));buy(offer('chest_3'));buy(offer('chest_2'))
    assert exchange('state')['armor'][1] is None and count('leather_chestplate')==3 and count('iron_ingot')==6
    print('PASS trade selection is free; two currencies required; close returns inputs; full inventory protected',flush=True)

    # ---------------------------------------------------------------- death drops equipment
    console('give RushBotA minecraft:tnt 1'); console('give RushBotA minecraft:golden_apple 1')
    buy(offer('sword_1')); time.sleep(.3)
    console('tp RushBotA 1024.5 64 1021.5'); time.sleep(.5)
    console('kill RushBotA')
    death = wait_for(lambda: last('player_death', player=a_uid), timeout=5)
    for material in ('TNT:', 'GOLDEN_APPLE:', 'IRON_SWORD:', 'LEATHER_CHESTPLATE:'):
        assert any(x.startswith(material) for x in death['drops']), death
    assert not any(x.startswith(('LEATHER_HELMET:', 'LEATHER_LEGGINGS:', 'LEATHER_BOOTS:')) for x in death['drops']), death
    wait_for(lambda: next((e for e in reversed(events()) if e['event'] == 'player_equipped' and e['player'] == a_uid and e['time'] > death['time']), None), timeout=10)
    armor = exchange('state')['armor']
    assert armor[1] is None and armor[0]['name'] == 'leather_helmet', armor
    assert count('iron_sword') == 0 and count('iron_pickaxe') == 1, exchange('state')['items']
    print('PASS death drops purchased gear and restores only the starter kit', flush=True)
    # Collect the purchased chestplate dropped at the mid: it goes to the inventory, never equipped by itself.
    console('scoreboard players tag @e[type=Item] add chestplate {Item:{id:"minecraft:leather_chestplate"}}')
    console('tp @e[type=Item,tag=chestplate] RushBotA'); time.sleep(1)
    assert exchange('state')['armor'][1] is None and count('leather_chestplate') == 1, exchange('state')
    print('PASS picked-up chestplate stays in the inventory', flush=True)
    tp('RushBotA', own[0]); console('give RushBotA minecraft:iron_ingot 1'); time.sleep(.4)
    buy(offer('sword_1')); time.sleep(.4)

    # Sprint knockback and iron sword damage on a bare target.
    tp('RushBotA', own[0]); tp('RushBotB', own[0], 3, 2)
    for slot in ('head', 'chest', 'legs', 'feet'): console(f'replaceitem entity RushBotB slot.armor.{slot} minecraft:air')
    heal('RushBotB'); time.sleep(.3)
    exchange('equip', item='iron_sword'); exchange('ground', name='RushBotB'); exchange('sprint'); exchange('attack', target='RushBotB'); time.sleep(.6)
    hit = [e for e in events() if e['event'] == 'pvp_hit'][-1]
    assert hit['sprint'] and hit['damage'] == 7.25 and abs(math.hypot(hit['velocity'][0], hit['velocity'][2]) - .38) < .001, hit
    print('PASS sprint knockback 0.38 and iron sword damage', flush=True)
    console('kill RushBotB'); time.sleep(.5)

    # ---------------------------------------------------------------- utilities limits
    console('clear RushBotA'); console('give RushBotA minecraft:ender_pearl 2'); console('tp RushBotA 1024.5 64 1021.5'); time.sleep(.6)
    exchange('equip', item='ender_pearl'); exchange('throw'); time.sleep(.6); exchange('throw'); time.sleep(.6)
    assert count('ender_pearl') == 1, exchange('state')['items']
    print('PASS one ender pearl per life', flush=True)
    console('give RushBotA minecraft:flint_and_steel'); console('tp RushBotA 1016.5 64 1021.5')
    for x in (1014, 1016, 1018): console(f'setblock {x} 64 1024 minecraft:tnt')
    time.sleep(.6)
    for x in (1014, 1016, 1018): light(x, 64, 1024, True)  # No limit on lit TNT.
    import re
    assert re.search(r'[0-3]\.[0-9]{2}s', json.dumps(exchange('entities'))), exchange('entities')
    tp('RushBotA', own[0]); time.sleep(.3)
    time.sleep(4.5)
    print('PASS TNT countdown visible to 1.9.4; three TNT lit at once', flush=True)

    console('tp RushBotA 1024.5 64 1021.5'); console('setblock 1024 63 1023 minecraft:stone'); time.sleep(.5)
    exchange('equip', item='flint_and_steel'); exchange('ignite', position=[1024,63,1023]); time.sleep(.5)
    assert exchange('block', position=[1024,64,1023])['name'] == 'air'
    print('PASS flint lights TNT but cannot create fire', flush=True)

    assert not re.search(r'[0-3]\.[0-9]{2}s', json.dumps(exchange('entities'))), 'TNT label survived explosion'
    # The upper boundary is inclusive: bridge Y=63 + 9 = 72, but 73 is refused.
    # 1.9 has no cut sandstone: the modern one is the smooth sandstone, data 2.
    console('give RushBotA minecraft:sandstone 4 2'); console('setblock 1024 71 1024 minecraft:stone')
    console('tp RushBotA 1024.5 72 1022.5'); time.sleep(.5)
    exchange('equip', item='sandstone'); exchange('place', position=[1024,71,1024]); time.sleep(.4)
    assert exchange('block', position=[1024,72,1024])['name'] == 'sandstone'
    try: exchange('place', position=[1024,72,1024])
    except AssertionError: pass  # Mineflayer can report that the rejected block never appeared.
    time.sleep(.4)
    assert exchange('block', position=[1024,73,1024])['name'] == 'air'
    assert any(e['event']=='block_place' and e['block']=='1024:73:1024' and e['cancelled'] for e in events())
    console('setblock 1024 71 1024 minecraft:air'); tp('RushBotA',own[0])
    print('PASS build boundary: Y=72 accepted, Y=73 refused', flush=True)

    # ---------------------------------------------------------------- beds
    console('give RushBotA minecraft:flint_and_steel'); heal('RushBotA')
    lx,lz=spot(own[0],2)
    console(f'summon Item {lx+.5} 64.5 {lz+.5} {{Item:{{id:"minecraft:iron_shovel",Count:1b}}}}')
    ignite(own[0])
    blast = wait_for(lambda: next((e for e in events() if e['event'] == 'tnt_explode' and own[0]['id'] in e['beds']), None), timeout=8, label='blast reaches own bed')
    time.sleep(.5)
    assert not any(e['event'] in ('bed_destroyed', 'bed_captured') for e in events()), 'own bed hit by ally TNT'
    assert any(e['event']=='item_explosion_protected' and e['material']=='IRON_SPADE' for e in events()), 'TNT did not exercise loot protection'
    console('scoreboard players tag @e[type=Item] add shovel {Item:{id:"minecraft:iron_shovel"}}')
    console('tp @e[type=Item,tag=shovel] RushBotA')
    wait_for(lambda:count('iron_shovel')==1,timeout=5,label='exploded loot remains collectible')
    print('PASS ally TNT spares own bed; dropped gear survives and remains collectible', flush=True)
    # Neutral beds are destroyed once and never become respawn points.
    flank = next(b for b in mdt['beds'] if b['type'] != 'main')
    heal('RushBotA'); ignite(flank)
    destroyed = wait_for(lambda: last('bed_destroyed', bed=flank['id']), timeout=10, label='neutral bed destroyed')
    assert destroyed['team'] == side and destroyed['max_health'] == 20 + rules['heart_bonus'], destroyed
    time.sleep(.5); assert exchange('state')['health'] > 20, exchange('state')
    console('tp RushBotA 1024.5 45.1 1024.5'); time.sleep(.5)
    exchange('moveTo', position=[1024.5,44.9,1024.5])
    wait_for(lambda: last('player_death', player=a_uid, void=True), timeout=5, label='instant void death with extra hearts')
    time.sleep(6)
    assert any(at('RushBotA',bed) for bed in own), exchange('state')['position']
    tp('RushBotA',flank);time.sleep(.5)
    assert exchange('block',position=[flank['x'],flank['y'],flank['z']])['name']=='air'
    print('PASS neutral bed stays destroyed; respawn remains on the spawn base',flush=True)
    console('give RushBotA minecraft:flint_and_steel')
    ignite(flank);time.sleep(4.5)
    assert sum(e['event']=='bed_destroyed' and e['bed']==flank['id'] for e in events())==1
    # B destroys a neutral bed, which must not save B after its spawn bed is lost.
    neutral=[b for b in mdt['beds'] if b['type']!='main'][1]
    console('give RushBotB minecraft:flint_and_steel');ignite(neutral,actor='RushBotB')
    wait_for(lambda:last('bed_destroyed',bed=neutral['id']),timeout=10)
    assert not any(e['event']=='bed_captured' for e in events())
    for bed in enemy:
        ignite(bed); wait_for(lambda: last('bed_destroyed', bed=bed['id']), timeout=10, label='enemy base destroyed')
    assert last('bed_destroyed', bed=enemy[-1]['id'])['max_health'] == 20 + rules['heart_bonus_cap']
    # All periods, including the first diamond at 3 minutes, use the actual default rules.
    wait_for(lambda: any(e['event'] == 'resource_spawn' and e['material'] == 'DIAMOND' for e in events()), timeout=190, label='first team diamond at 3 minutes')
    from orchestrator.maps import upgrade, island_of
    merged = upgrade(json.loads(json.dumps(mdt)))
    places = {(g['x'], g['y'], g['z']) for g in merged['generators']}
    diamonds = {(g['x'], g['y'], g['z']) for g in merged['generators']
                if (bed := island_of(merged['beds'], g['x'], g['z'])) and bed['type'] == 'main'}
    firsts = {'CLAY_BRICK': 1, 'IRON_INGOT': 15, 'GOLD_INGOT': 60, 'DIAMOND': 180}  # Events carry 1.9 Bukkit names.
    spawns = {}
    for e in events():
        if e['event'] == 'round_reset': break
        if e['event'] == 'resource_spawn': spawns.setdefault((tuple(e['at']), e['material']), []).append(e['elapsed_seconds'])
    assert {where for where, _ in spawns} == places, (len(spawns), len(places))
    for (where, material), times in spawns.items():
        assert abs(times[0] - firsts[material]) < .01, (where, material, times[:4])
    assert all(tuple(e['at']) in diamonds for e in events() if e['event'] == 'resource_spawn' and e['material'] == 'DIAMOND')
    print('PASS one generator kind 1/15/60 s; diamonds only on spawn islands, first at 180 s', flush=True)
    wait_for(lambda: time.monotonic() - emerald_at > 62, timeout=70, label='loot age')
    assert any(e['event'] == 'item_expired' and e['material'] == 'EMERALD' for e in events()), 'ground loot did not expire'
    print('PASS ground loot expires after 60 s', flush=True)
    console('kill RushBotB')
    wait_for(lambda: last('player_death', player=b_uid, eliminated=True), timeout=10, label='B eliminated')
    first = wait_for(lambda: last('round_finished', round=1), timeout=10, label='round 1 finished')
    assert first['winner'] == side and first['score'][side] == 1, first
    print('PASS enemy bases destroyed by TNT, elimination and round won', flush=True)

    # ---------------------------------------------------------------- round 2
    wait_for(lambda: last('round_started', round=2), timeout=30, label='round 2 started')
    assert exchange('block', position=[own[0]['x'], 65, own[0]['z']])['name'] == 'air', 'placed block survived the reset'
    assert exchange('state')['health'] == 20 and exchange('state', name='RushBotB')['health'] == 20
    assert any(at('RushBotA', bed, 3) for bed in own), exchange('state')['position']
    reset = last('round_reset', round=2)
    wait_for(lambda: reset['time'] < last('player_equipped', player=a_uid)['time'], timeout=10, label='round 2 equipment')
    tp('RushBotA', flank); time.sleep(1.5)
    assert exchange('block', position=[flank['x'], flank['y'], flank['z']])['name'] == 'bed', 'flank bed not restored'
    print('PASS round reset: blocks, beds, hearts, players', flush=True)
    console('give RushBotA minecraft:flint_and_steel')
    for bed in enemy:
        ignite(bed)
        wait_for(lambda: sum(e['event'] == 'bed_destroyed' and e['bed'] == bed['id'] for e in events()) == 2, timeout=10, label='round 2 base destroyed')
    console('kill RushBotB')
    done = wait_for(lambda: last('game_finished'), timeout=15, label='match won')
    assert done['winner'] == side and done['rounds'][side] == 2 and done['rounds'][other] == 0, done
    print(f'PASS best of {rules["best_of"]} won 2-0', flush=True)


def check_bed_rewards(exchange, console, events, core, mid, wait_for):
    """Check real drops after four destructions, including the no-reward boundary."""
    mdt = json.loads((ROOT / 'maps/mdt/map.json').read_text())
    uid = core.target('RushBotA')
    side = next(i for i, t in enumerate(core.active[mid]['teams']) if uid in t)
    from orchestrator.maps import upgrade, island_of
    merged = upgrade(json.loads(json.dumps(mdt)))
    bases = [g for g in merged['generators']
             if (bed := island_of(merged['beds'], g['x'], g['z'])) and bed['type'] == 'main' and bed['owner'] == side]
    assert len(bases) == 1
    console('give RushBotA minecraft:flint_and_steel')
    for number, bed in enumerate((b for b in mdt['beds'] if b['type'] != 'main'), 1):
        fx, fz = FACING[bed['facing']]
        x, y, z = bed['x'] - fx, bed['y'], bed['z'] - fz
        console(f"tp RushBotA {bed['x']-3*fx-2*fz+.5} {y} {bed['z']-3*fz+2*fx+.5}")
        time.sleep(1)
        console(f'setblock {x} {y} {z} minecraft:tnt')
        wait_for(lambda: exchange('block', position=[x,y,z])['name'] == 'tnt', timeout=10)
        exchange('equip', item='flint_and_steel'); exchange('ignite', position=[x,y,z])
        console('tp RushBotA 1024.5 64 1021.5')
        destroyed = wait_for(lambda: next((e for e in events() if e['event']=='bed_destroyed' and e['bed']==bed['id']), None), timeout=10)
        assert destroyed['max_health'] == (24 if number==1 else 28), destroyed
        rewards = [e for e in events() if e['event']=='extra_bed_rewards']
        assert len(rewards) == max(0,number-2), rewards
        if number <= 2:
            continue
        assert rewards[-1]['team']==side and rewards[-1]['rewards']=={'TNT':8}, rewards[-1]
        for gen in bases:
            before = sum(i['count'] for i in exchange('state')['items'] if i['name']=='tnt')
            # 1.9 selectors: integer coordinates, r= radius, no nbt= (a scoreboard tag filtered on the NBT instead).
            console(f"scoreboard players tag @e[type=Item,x={math.floor(gen['x'])},y={math.floor(gen['y'])},z={math.floor(gen['z'])},r=3] add reward_{number} {{Item:{{id:\"minecraft:tnt\"}}}}")
            console(f'tp @e[type=Item,tag=reward_{number}] RushBotA')
            collected = wait_for(lambda: sum(i['count'] for i in exchange('state')['items'] if i['name']=='tnt')-before, timeout=6, label='reward TNT picked up')
            assert collected==8, (number,gen,collected)
        total=sum(i['count'] for i in exchange('state')['items'] if i['name']=='tnt')
        assert total==8*(number-2), total
        print(f'PASS bed {number}: 8 TNT on the spawn base, health capped at 14 hearts',flush=True)


def check_death_drops(exchange, console, events, core, mid, wait_for):
    """Observe dropped entities from the second client, then collect all loot."""
    uid=core.target('RushBotA')
    console('tp RushBotA 1024.5 64 1021.5')
    console('tp RushBotB 1024.5 64 1017.5')
    for material,amount in [('tnt',3),('golden_apple',2),('diamond',7),('leather_chestplate',1)]:
        console(f'give RushBotA minecraft:{material} {amount}')
    time.sleep(1)
    console('kill @e[type=Item]')
    console('kill RushBotA')
    death=wait_for(lambda:next((e for e in events() if e['event']=='player_death' and e['player']==uid),None),timeout=5)
    assert len(death['drops'])==6,death
    assert not any(d.startswith(('LEATHER_HELMET:','LEATHER_LEGGINGS:','LEATHER_BOOTS:')) for d in death['drops']),death
    def ground():
        return [e for e in exchange('entities',name='RushBotB') if e.get('name','').lower()=='item'
                and math.hypot(e['position']['x']-1024.5,e['position']['z']-1021.5)<2]
    wait_for(lambda:len(ground())==6,timeout=5,label='all six death stacks visible')
    for delay in (.2,1.5):
        time.sleep(delay)
        loot=ground();assert len(loot)==6,loot
        assert all(abs(e['position']['x']-1024.5)<=1.7 and abs(e['position']['z']-1021.5)<=1.7 for e in loot),loot  # 3x3 square.
    print('PASS six loot stacks land on the 3x3 square around the death block, without duplicates',flush=True)
    before={}
    for item in exchange('state',name='RushBotB')['items']:
        before[item['name']]=before.get(item['name'],0)+item['count']
    console('tp RushBotB 1024.5 64 1021.5')
    wait_for(lambda:not ground(),timeout=5,label='death loot collected')
    after={}
    for item in exchange('state',name='RushBotB')['items']:
        after[item['name']]=after.get(item['name'],0)+item['count']
    for material,amount in [('tnt',3),('golden_apple',2),('diamond',7),('leather_chestplate',1),('iron_pickaxe',1),('sandstone',20)]:
        assert after.get(material,0)-before.get(material,0)==amount,(material,before,after)
    print('PASS all death loot collected once; free leather armor excluded',flush=True)
