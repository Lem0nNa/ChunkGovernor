"""Legacy ChunkGroups command cases and shared RCON client.

Runs the 交界文档 §8 cases against the live server and prints PASS/FAIL per case.
"""

import os
import re
import socket
import struct
import sys
import time

HOST = os.environ.get('CG_RCON_HOST', '127.0.0.1')
PORT = int(os.environ.get('CG_RCON_PORT', '25591'))
PASSWORD = os.environ.get('CG_RCON_PASSWORD', '')

if not PASSWORD:
    raise SystemExit('set CG_RCON_PASSWORD before running RCON tests')


def pack(rid, typ, body):
    data = struct.pack('<ii', rid, typ) + body.encode('utf-8') + b'\x00\x00'
    return struct.pack('<i', len(data)) + data


def recv(s):
    raw = s.recv(4)
    if len(raw) < 4:
        return None
    ln = struct.unpack('<i', raw)[0]
    buf = b''
    while len(buf) < ln:
        chunk = s.recv(ln - len(buf))
        if not chunk:
            break
        buf += chunk
    rid, typ = struct.unpack('<ii', buf[:8])
    return buf[8:-2].decode('utf-8', 'replace')


class Rcon:
    def __init__(self):
        self.s = socket.create_connection((HOST, PORT), 10)
        self.s.sendall(pack(1, 3, PASSWORD))
        recv(self.s)
        self.rid = 10

    def cmd(self, c):
        self.rid += 1
        self.s.sendall(pack(self.rid, 2, c))
        r = recv(self.s)
        return r if r is not None else ''

    def close(self):
        try:
            self.s.close()
        except Exception:
            pass


r = Rcon()
results = []


def cmd(c, quiet=False):
    out = r.cmd(c)
    if not quiet:
        print('  >', c, '=>', out)
    return out


def wait(seconds):
    time.sleep(seconds)


def status(name):
    return cmd('cg status ' + name, quiet=True)


def levels(text):
    """('1000,1000') -> 'ENTITY_TICKING'"""
    return {f'{a},{b}': v for a, b, v in re.findall(r'\((-?\d+),(-?\d+)\)=([A-Za-z_/]+)', text)}


def check(name, ok, detail):
    results.append((name, ok, detail))
    print(('  PASS ' if ok else '  FAIL ') + name + ' | ' + detail)


def all_are(lv, prefix):
    return bool(lv) and all(v.upper().startswith(prefix) for v in lv.values())


def any_is(lv, prefix):
    return any(v.upper().startswith(prefix) for v in lv.values())


# ---------------------------------------------------------------- setup
print('== setup ==')
cmd('gamerule randomTickSpeed 3', quiet=True)
cmd('player Press spawn at 0 70 0')
wait(1.0)
for g in ('t', 'n', 'a'):
    cmd('cg delete ' + g, quiet=True)
# group t: 2x2 at chunk 1000..1001 / 1000..1001  (block center ~ 16008)
cmd('cg create t', quiet=True)
for x in (1000, 1001):
    for z in (1000, 1001):
        cmd(f'cg addat t {x} {z}', quiet=True)
# group n: 1x2 NORMAL at 1100..1101 / 1100
cmd('cg create n', quiet=True)
for x in (1100, 1101):
    cmd(f'cg addat n {x} 1100', quiet=True)
# group a: ALWAYS 1 chunk at 1200,1200
cmd('cg create a', quiet=True)
cmd('cg addat a 1200 1200', quiet=True)

# ------------------------------------------------------- T1 PAUSED far
print('== T1 PAUSED far -> 33 ==')
cmd('tp Press 0 70 0')
wait(0.5)
cmd('cg pause t')
wait(2.0)
s = status('t')
lv = levels(s)
print('   ', s)
check('T1 PAUSED 远处整组 33', all_are(lv, 'FULL'), str(lv))

# ------------------------------------------------------ T2 PAUSED near
print('== T2 PAUSED near -> 31 ==')
cmd('tp Press 16008 70 16008')
wait(1.5)
s = status('t')
lv = levels(s)
print('   ', s)
check('T2 玩家进组 -> 整组 31', all_are(lv, 'ENTITY_TICKING'), str(lv))

# -------------------------------------------------- T3 PAUSED adjacent
print('== T3 PAUSED adjacent (player 1 chunk outside) ==')
cmd('tp Press 16040 70 16008')  # chunk 1002,1000 -> outside group, adjacent
wait(1.5)
s = status('t')
lv = levels(s)
print('   ', s)
check('T3 组内不得出现 32', not any_is(lv, 'BLOCK_TICKING'), str(lv))
check('T3 相邻触发整组 31', all_are(lv, 'ENTITY_TICKING'), str(lv))

# --------------------------------------------------- T4 PAUSED far again
print('== T4 离开 40t -> 33 ==')
cmd('tp Press 0 70 0')
wait(3.5)
s = status('t')
lv = levels(s)
print('   ', s)
check('T4 离开后整组回 33', all_are(lv, 'FULL'), str(lv))

# ------------------------------------------------------------ T5 NORMAL
print('== T5 NORMAL = 原版 ==')
cmd('cg normal n')
cmd('tp Press 0 70 0')
wait(1.0)
s = status('n')
lv = levels(s)
print('   ', s)
check('T5a NORMAL 远处由原版卸载', all_are(lv, 'UNLOADED'), str(lv))
cmd('tp Press 17700 70 17700')  # chunk 1106,1106 -> 5-6 chunks away, within view/sim
wait(1.5)
cmd('tp Press 17608 70 17608')  # chunk 1100,1100 inside group
wait(1.5)
s = status('n')
lv = levels(s)
print('   ', s)
check('T5b NORMAL 靠近为原版 31/32（允许 32）',
      any_is(lv, 'ENTITY_TICKING') or any_is(lv, 'BLOCK_TICKING'), str(lv))

# --------------------------------------------------------- T6/T7/T8 speed
print('== T6 speed 0 (ALWAYS, 31 但冻结) ==')
cmd('tp Press 19208 70 19208')
cmd('cg always a')
wait(2.0)
cmd('cg speed a 0')
wait(1.0)
s = status('a')
lv = levels(s)
print('   ', s)
check('T6a speed 0 仍为 31（不是 33）', all_are(lv, 'ENTITY_TICKING'), str(lv))
cmd('kill @e[tag=cgtest]', quiet=True)
cmd('summon minecraft:armor_stand 19208 250 19208 {Tags:["cgtest"]}', quiet=True)
wait(0.5)
y_a = cmd('data get entity @e[tag=cgtest,limit=1] Pos[1]', quiet=True)
wait(1.2)
y_b = cmd('data get entity @e[tag=cgtest,limit=1] Pos[1]', quiet=True)


def get_y(text):
    m = re.search(r'(-?\d+(?:\.\d+)?)d?$', text.strip())
    return float(m.group(1)) if m else None


ya, yb = get_y(y_a), get_y(y_b)
dy0 = None if (ya is None or yb is None) else abs(yb - ya)
check('T6b speed 0 实体完全不动', dy0 is not None and dy0 < 0.01, f'y {ya} -> {yb} dy={dy0}')

print('== T7 speed 50 ==')
cmd('cg speed a 50')
wait(1.0)
cmd('kill @e[tag=cgtest]', quiet=True)
cmd('summon minecraft:armor_stand 19208 250 19208 {Tags:["cgtest"]}', quiet=True)
wait(0.5)
y_a = cmd('data get entity @e[tag=cgtest,limit=1] Pos[1]', quiet=True)
wait(1.2)
y_b = cmd('data get entity @e[tag=cgtest,limit=1] Pos[1]', quiet=True)
ya, yb = get_y(y_a), get_y(y_b)
dy50 = None if (ya is None or yb is None) else abs(yb - ya)
check('T7 speed 50 下落约为满速 1/4-3/4', dy50 is not None and 5 < dy50 < 30, f'y {ya} -> {yb} dy={dy50}')

print('== T8 speed 100 ==')
cmd('cg speed a 100')
wait(1.0)
cmd('kill @e[tag=cgtest]', quiet=True)
cmd('summon minecraft:armor_stand 19208 250 19208 {Tags:["cgtest"]}', quiet=True)
wait(0.5)
y_a = cmd('data get entity @e[tag=cgtest,limit=1] Pos[1]', quiet=True)
wait(1.2)
y_b = cmd('data get entity @e[tag=cgtest,limit=1] Pos[1]', quiet=True)
ya, yb = get_y(y_a), get_y(y_b)
dy100 = None if (ya is None or yb is None) else abs(yb - ya)
check('T8 speed 100 满速（明显快于 50）',
      dy100 is not None and dy100 > (dy50 or 0), f'y {ya} -> {yb} dy={dy100}')

# ------------------------------------------------------ T9 outside intact
print('== T9 组外不干预 ==')
cmd('tp Press 19208 70 19208')
wait(0.5)
d0 = cmd('cg debug 5 5', quiet=True)
cmd('cg speed a 0')
wait(1.5)
d1 = cmd('cg debug 5 5', quiet=True)
cmd('cg speed a 100')
wait(1.5)
d2 = cmd('cg debug 5 5', quiet=True)
check('T9 组外区块等级不受组操作影响', d0 == d1 == d2, f'{d0} | {d1} | {d2}')

# ------------------------------------------------------------ cleanup
cmd('cg delete t', quiet=True)
cmd('cg delete n', quiet=True)
cmd('cg delete a', quiet=True)
cmd('kill @e[tag=cgtest]', quiet=True)
cmd('player Press kill', quiet=True)

print()
bad = [x for x in results if not x[1]]
print(f'SUMMARY: {len(results) - len(bad)}/{len(results)} passed')
for name, ok, detail in results:
    print(('  PASS ' if ok else '  FAIL ') + name)
r.close()
sys.exit(1 if bad else 0)