import copy
import json
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path
from orchestrator.maps import Maps, CLASSIC, sanitize, problems, upgrade, island_of

ROOT = Path(__file__).resolve().parents[1]

class GameplayTests(unittest.TestCase):
    def test_rush_timing_and_heart_boundaries(self):
        with tempfile.TemporaryDirectory() as out:
            subprocess.run(['javac','-d',out,str(ROOT/'plugins/paper/src/main/java/fr/rush/paper/RushRules.java'),str(ROOT/'tests/java/RushRulesCheck.java')],check=True,capture_output=True)
            subprocess.run(['java','-cp',out,'fr.rush.paper.RushRulesCheck'],check=True,capture_output=True)

    def test_combat_impulse(self):
        with tempfile.TemporaryDirectory() as out:
            subprocess.run(['javac','-d',out,str(ROOT/'plugins/paper/src/main/java/fr/rush/paper/CombatPhysics.java'),str(ROOT/'tests/java/CombatPhysicsCheck.java')],check=True,capture_output=True)
            subprocess.run(['java','-cp',out,'fr.rush.paper.CombatPhysicsCheck'],check=True,capture_output=True)

    def test_tnt_launch(self):
        with tempfile.TemporaryDirectory() as out:
            subprocess.run(['javac','-d',out,str(ROOT/'plugins/paper/src/main/java/fr/rush/paper/TntPhysics.java'),str(ROOT/'tests/java/TntPhysicsCheck.java')],check=True,capture_output=True)
            subprocess.run(['java','-cp',out,'fr.rush.paper.TntPhysicsCheck'],check=True,capture_output=True)

    def test_anticheat_rules(self):
        # Reach, faces, lines of sight, aim, knockback, windows, and the cost of a check (in cells looked at).
        with tempfile.TemporaryDirectory() as out:
            subprocess.run(['javac','-d',out,str(ROOT/'plugins/paper/src/main/java/fr/rush/paper/CheatRules.java'),str(ROOT/'tests/java/CheatRulesCheck.java')],check=True,capture_output=True)
            result=subprocess.run(['java','-cp',out,'fr.rush.paper.CheatRulesCheck'],capture_output=True,text=True)
            self.assertEqual(0,result.returncode,result.stderr+result.stdout)

    def test_typed_generators_merge_into_one_per_island(self):
        # Before the single generator kind: four typed generators per base, two at the mid.
        with tempfile.TemporaryDirectory() as out:
            maps=Maps(out);old=copy.deepcopy(CLASSIC)
            old['generators']=[{'x':base+dx,'y':65.5,'z':0.5,'type':kind,'side':side} for side,base in enumerate((-32,32))
                               for dx,kind in ((-3.5,'diamant'),(0.5,'bronze'),(2.5,'fer'),(-1.5,'or'))]
            old['generators']+=[{'x':0.5,'y':65.5,'z':0.5,'type':'or'},{'x':2.5,'y':65.5,'z':0.5,'type':'fer','period':15}]
            old['enabled']=False;old['modes']=['2v2'];maps._write('classic',old)
            updated=Maps(out).load('classic')
            self.assertEqual(updated['generators'],CLASSIC['generators'])  # At each bronze, plus one at the mid.
            self.assertFalse(updated['enabled']);self.assertEqual(updated['modes'],['2v2'])
            self.assertEqual(upgrade(copy.deepcopy(updated)),updated)  # Idempotent.

    def test_editor_roundtrip(self):
        saved=sanitize('test',copy.deepcopy(CLASSIC))
        self.assertEqual(saved['generators'],CLASSIC['generators'])
        self.assertTrue(all(g['type']=='tout' for g in saved['generators']))

    def test_partial_gameplay_override_keeps_other_rules(self):
        from orchestrator.cli import read_settings
        with tempfile.TemporaryDirectory() as out:
            root=Path(out);(root/'config').symlink_to(ROOT/'config');(root/'runtime').mkdir()
            (root/'runtime/settings.json').write_text(json.dumps({'gameplay':{'respawn_seconds':7,'generator_seconds':{'or':42}}}))
            with patch('orchestrator.cli.ROOT',root):settings=read_settings()
            self.assertEqual(settings['gameplay']['respawn_seconds'],7)
            self.assertEqual(settings['gameplay']['generator_seconds'],{'bronze':1,'fer':15,'or':42,'diamant':300})
            self.assertEqual(len(settings['shop']),17)

class MdtMapTests(unittest.TestCase):
    def test_builtin_mdt_map_replaces_classic_in_queues(self):
        with tempfile.TemporaryDirectory() as out:
            maps=Maps(out);mdt=maps.load('mdt')
            self.assertTrue(mdt['enabled']);self.assertEqual(problems(mdt),[])
            self.assertFalse(maps.load('classic')['enabled'])
            self.assertTrue(maps.world('mdt'))
            self.assertEqual(sorted(b['type'] for b in mdt['beds']),['island']*6+['main']*2)
            self.assertEqual(sorted(b['id'] for b in mdt['beds']),[f'ile_{i}' for i in range(1,7)]+['spawn_orange','spawn_rose'])
            self.assertEqual([sum(b['owner']==s for b in mdt['beds']) for s in (0,1,-1)],[1,1,6])  # 2 spawns, 6 islands.
            self.assertEqual(maps.choose('4v4')[0]['name'],'mdt')
            maps.set_enabled('classic',True);maps2=Maps(out)  # Installed once: admin choices stay.
            self.assertTrue(maps2.load('classic')['enabled'])

    def test_legacy_two_bed_map_becomes_main_beds(self):
        with tempfile.TemporaryDirectory() as out:
            maps=Maps(out);old=copy.deepcopy(CLASSIC)|{'name':'vieille','modes':['1v1','6v6']}
            old['beds']=[[-32,65,-3,'north'],[32,65,-3,'north']];maps._write('vieille',old)
            m=maps.load('vieille')
            self.assertEqual([(b['type'],b['owner'],b['spawn']) for b in m['beds']],[('main',0,old['spawns'][0]),('main',1,old['spawns'][1])])
            self.assertEqual(m['modes'],['1v1'])

    def test_island_template_map_survives_save(self):
        # Editor output: 2 spawn islands + 14 islands, 5 NPCs copied on each, one "tout" generator
        # above each ender chest. Nothing may be truncated and the map must be playable.
        data=copy.deepcopy(CLASSIC);data['beds']=[];data['npcs']=[];data['generators']=[]
        for i in range(16):
            owner=i if i<2 else -1
            data['beds'].append({'id':f'ile_{i}','type':'main' if owner>=0 else 'island','owner':owner,'x':i*64,'y':64,'z':0,
                                 'facing':'south','spawn':[i*64+.5,64.0,-2.5,0.0,0.0]})
            data['npcs']+=[{'x':i*64+dx,'y':64.0,'z':3.5,'yaw':180.0,'shop':shop,'side':-1}
                           for dx,shop in zip((-4.5,-2.5,.5,2.5,4.5),('blocs','armes','tout','armures','equipement'))]
            data['generators'].append({'x':i*64+.5,'y':65.2,'z':-4.5,'type':'tout','side':-1})
        saved=sanitize('iles',data)
        self.assertEqual(len(saved['npcs']),80);self.assertEqual(len(saved['generators']),16)
        self.assertEqual(sum(b['type']=='island' for b in saved['beds']),14)
        self.assertEqual(problems(saved),[])
        bad=copy.deepcopy(data);bad['beds'][5]['owner']=0  # A normal island cannot belong to a team.
        with self.assertRaises(ValueError):sanitize('iles',bad)

    def test_bed_roles_are_validated(self):
        base=copy.deepcopy(CLASSIC)
        for bad in ({'type':'main','owner':-1},{'type':'flank','owner':0},{'type':'tour','owner':-1}):
            data=copy.deepcopy(base);data['beds'][0].update(bad)
            with self.assertRaises(ValueError):sanitize('x',data)
        data=copy.deepcopy(base);data['beds'].append(dict(data['beds'][0]))
        with self.assertRaises(ValueError):sanitize('x',data)  # Duplicate id.


    def test_mdt_rule_migration_preserves_custom_maps_and_rotation(self):
        old=json.loads((ROOT/'maps/mdt/previous-map.json').read_text())
        new=json.loads((ROOT/'maps/mdt/map.json').read_text())
        with tempfile.TemporaryDirectory() as out:
            maps=Maps(out)
            maps._write('mdt',old|{'enabled':False,'modes':['2v2']})
            migrated=Maps(out).load('mdt')
            self.assertEqual(migrated,upgrade(new|{'enabled':False,'modes':['2v2']}))  # Loading merges typed generators.
            self.assertEqual(Maps(out).load('mdt'),migrated)
            customized=copy.deepcopy(old);customized['npcs'][0]['x']+=1
            maps._write('mdt',customized)
            self.assertEqual(Maps(out).load('mdt'),upgrade(copy.deepcopy(customized)))

    def test_beds_named_spawn_then_islands_clockwise(self):
        m=upgrade(json.loads((ROOT/'maps/mdt/previous-map.json').read_text()))
        self.assertEqual(upgrade(copy.deepcopy(m)),m)  # Stable names.
        import math
        cx,cz=m['border']['x'],m['border']['z'];angle=lambda b:math.atan2(b['z']+.5-cz,b['x']+.5-cx)
        start=angle(next(b for b in m['beds'] if b['id']=='spawn_orange'))
        order=[b['id'] for b in sorted((b for b in m['beds'] if b['type']!='main'),key=lambda b:(angle(b)-start)%(2*math.pi))]
        self.assertEqual(order,[f'ile_{i}' for i in range(1,7)])
        self.assertTrue(all(b['type'] in ('main','island') for b in m['beds']))

    def test_one_spawn_bed_per_team(self):
        # Older MDT saves had two spawn beds per team: the one nearest the start stays.
        m=json.loads((ROOT/'maps/mdt/previous-map.json').read_text())
        upgrade(m)
        mains={b['owner']:b['id'] for b in m['beds'] if b['type']=='main'}
        self.assertEqual(sum(b['type']=='main' for b in m['beds']),2)
        self.assertEqual(sorted(mains),[0,1])
        for side,bed in mains.items():
            start=m['spawns'][side];near=min((b for b in m['beds']),key=lambda b:(b['x']+.5-start[0])**2+(b['z']+.5-start[2])**2)
            self.assertEqual(bed,near['id'])
        self.assertTrue(all(b['owner']==-1 for b in m['beds'] if b['type']!='main'))
        bad=copy.deepcopy(m);extra=next(b for b in bad['beds'] if b['type']!='main');extra['type'],extra['owner']='main',0
        with self.assertRaises(ValueError):sanitize('mdt',bad)

    def test_mdt_one_generator_per_island_and_bridge_survive_editor_save(self):
        m=upgrade(json.loads((ROOT/'maps/mdt/map.json').read_text()))
        saved=sanitize('mdt',m)
        self.assertEqual(saved['generators'],m['generators'])
        self.assertEqual(saved['build']['max_y'],saved['build']['bridge_y']+9)
        self.assertTrue(all(g['type']=='tout' for g in saved['generators']))
        islands=[island_of(m['beds'],g['x'],g['z']) for g in saved['generators']]
        self.assertEqual(sorted(b['id'] for b in islands if b),sorted(b['id'] for b in m['beds']))  # One per island.
        self.assertEqual(islands.count(None),1)  # The mid.
        self.assertEqual(sorted(b['owner'] for b in islands if b and b['type']=='main'),[0,1])  # Diamonds + bed rewards.
        self.assertEqual(sum(b['type']!='main' for b in m['beds']),6)  # 6 normal islands, 2 spawns.
        bad=copy.deepcopy(m);bad['generators'][0]['type']='emeraude'
        with self.assertRaises(ValueError):sanitize('mdt',bad)

    def test_four_specialists_on_each_bed_island(self):
        m=json.loads((ROOT/'maps/mdt/map.json').read_text())
        facing={'south':(0,1),'north':(0,-1),'east':(1,0),'west':(-1,0)}
        for bed in m['beds']:
            x,_,z,*_=bed['spawn'];fx,fz=facing[bed['facing']]
            for shop,lateral,forward in [('armures',5,4),('blocs',5,-2),('armes',-5,-2),('equipement',-5,4)]:
                self.assertTrue(any(n['shop']==shop and n['side'] in (bed['owner'],-1) and n['x']==x+fx*forward-fz*lateral and n['z']==z+fz*forward+fx*lateral for n in m['npcs']))
