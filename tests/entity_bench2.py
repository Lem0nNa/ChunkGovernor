"""实体加速基准：用掉落物 Age 增速测实体 tick 倍率（ItemEntity 的 Age 会序列化）。"""

import re
import time

src = (__import__('pathlib').Path(__file__).with_name('cgtest.py')).read_text(encoding='utf-8')
head = src.split('# ---------------------------------------------------------------- setup')[0]
ns = {}
exec(compile(head, 'cgtest_head', 'exec'), ns)
Rcon = ns['Rcon']
r = Rcon()

POS = '0.5 12.0 0.5'
r.cmd('kill @e[type=item,tag=bench]')


def age():
    t = r.cmd('data get entity @e[type=item,tag=bench,limit=1] Age')
    m = re.search(r':\s*(-?\d+)', t)
    return int(m.group(1)) if m else -1


def run(speed, sec=4):
    r.cmd('kill @e[type=item,tag=bench]')
    r.cmd('cg speed g1 %d' % speed)
    r.cmd('cg always g1')
    time.sleep(1.0)
    r.cmd('summon minecraft:item %s {Item:{id:"minecraft:coal",count:1},Age:0s,PickupDelay:32767s,Tags:["bench"]}' % POS)
    time.sleep(0.5)
    a = age()
    t0 = time.time()
    time.sleep(sec)
    b = age()
    dt = time.time() - t0
    print('  %3d%%: %4.1fs  Age %d -> %d   %.1f tick/s' % (speed, dt, a, b, (b - a) / dt))
    return (b - a) / dt


print('== 实体 tick 速率（掉落物 Age）==')
t100 = run(100)
t200 = run(200)
t500 = run(500)
print('\n  100%%: %.1f/s | 200%%: %.1f/s (%.2fx) | 500%%: %.1f/s (%.2fx)'
      % (t100, t200, t200 / t100 if t100 else 0, t500, t500 / t100 if t100 else 0))

r.cmd('kill @e[type=item,tag=bench]')
r.cmd('cg speed g1 100')
r.cmd('cg pause g1')
r.close()