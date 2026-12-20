"""Summarize structured deployment, combat and anti-cheat logs without extra packages."""
import collections
import json
import math
import statistics
import sys
from pathlib import Path

root=Path(sys.argv[1] if len(sys.argv)>1 else 'runtime')
counts=collections.Counter()
hits=[]
refusals,alerts=collections.Counter(),collections.Counter()
cost={'games':0,'cpu_ms':0.0,'max_ms':0.0,'calls':0}
players={}
SUMMED=('refused','hits','far_hits','no_swing','knockback_air','knockback_air_low','knockback_ground','aims','aim_misses','flights')
for path in root.rglob('*.jsonl*'):
    game=path.parent.name=='Rush'  # A game's own log; the API's repeats its alerts.
    for line in path.read_text(errors='replace').splitlines():
        try:
            event=json.loads(line)
        except json.JSONDecodeError:
            continue
        kind=event.get('event','unknown')
        counts[kind]+=1
        if kind=='pvp_hit':hits.append(event)
        elif kind=='cheat_refused':refusals[f"{event.get('action')} {event.get('reason')}"]+=1
        elif kind=='cheat_alert' and game:alerts[event.get('check')]+=1
        elif kind=='anticheat_cost':
            cost['games']+=1;cost['cpu_ms']+=event.get('cpu_ms') or 0;cost['calls']+=event.get('calls') or 0
            cost['max_ms']=max(cost['max_ms'],event.get('max_ms') or 0)
        elif kind=='anticheat_summary':
            # One line per player and game: added up per player, to set the thresholds of settings.json "anticheat".
            p=players.setdefault(event['player'],collections.Counter())
            p['games']+=1
            for key in SUMMED:p[key]+=event.get(key) or 0
            for key in ('reach_max','cps_max'):p[key]=max(p[key],event.get(key) or 0)
            if event.get('knockback_air'):
                p['share_sum']+=(event.get('knockback_air_mean') or 0)*event['knockback_air']
                p['knockback_air_min']=min(p.get('knockback_air_min',math.inf),event.get('knockback_air_min') or 0)

def player(p):
    out={k:v for k,v in p.items() if k!='share_sum'}
    out['knockback_air_mean']=round(p['share_sum']/p['knockback_air'],3) if p['knockback_air'] else None
    return out

print(json.dumps({'events':dict(counts),'pvp':{
    'hits':len(hits),
    'average_damage':statistics.mean(h['damage'] for h in hits) if hits else None,
    'average_distance':statistics.mean(h['distance'] for h in hits) if hits else None,
    'sprint_hits':sum(bool(h.get('sprint')) for h in hits),
    'average_horizontal_impulse':statistics.mean(math.hypot(h['velocity'][0],h['velocity'][2]) for h in hits) if hits else None,
    'max_horizontal_impulse':max((math.hypot(h['velocity'][0],h['velocity'][2]) for h in hits),default=None),
    'max_vertical_impulse':max((h['velocity'][1] for h in hits),default=None),
    'average_attacker_ping_ms':statistics.mean(h['attacker_ping'] for h in hits) if hits else None,
},'anticheat':{
    'refusals':dict(refusals),
    'alerts':dict(alerts),
    'cost':{**cost,'cpu_ms_per_game':round(cost['cpu_ms']/cost['games'],3) if cost['games'] else None},
    'players':{uid:player(p) for uid,p in players.items()},
}},indent=2))
