"""cgtest_v1.py — 31+门控 语义的完整回归套件（v1.0 发版门禁）

覆盖：
  A. 三态语义（暂停/常加载/原版/未加载）
  B. 冻结正确性（熔炉不烧、恢复续烧、全程无 32）
  C. 速度倍率（0 / 200 / 500）与实体加速
  D. 半径（离开/靠近的判定距离）
  E. 跨维度（下界/末地）
  F. /reload 后仍生效
用法：python cgtest_v1.py
"""

import re
import time

src = (__import__('pathlib').Path(__file__).with_name('cgtest.py')).read_text(encoding='utf-8')
head = src.split('# ---------------------------------------------------------------- setup')[0]
ns = {}
exec(compile(head, 'cgtest_head', 'exec'), ns)
Rcon = ns['Rcon']

r = Rcon()
P = 'Press'
RESULTS = []


# ------------------------------------------------------------------ 工具
def cmd(c, verbose=False):
    out = r.cmd(c)
    if verbose:
        print('    >', c, '=>', out[:160])
    return out


def ok(name, cond, detail=''):
    RESULTS.append((name, bool(cond), detail))
    print('  %s %s %s' % ('PASS' if cond else 'FAIL', name, detail))


def status_raw(name):
    return cmd('cg status %s' % name)


def parse(name):
    """解析 cg status -> (mode, {chunk: label})"""
    s = status_raw(name)
    m = re.search(r'\[([^\]]+)\]', s)
    mode = m.group(1) if m else '?'
    chunks = {}
    for cx, cz, lab in re.findall(r'\((-?\d+),(-?\d+)\)=([^\s]+)', s):
        chunks[(int(cx), int(cz))] = lab
    return mode, chunks, s


def probe(cx, cz):
    s = cmd('cg probe %d %d' % (cx, cz))
    lvl = re.search(r'holderLvl=(-?\d+)', s)
    held = 'held=true' in s
    run = 'run=true' in s
    gate = 'gate=true' in s
    return {'lvl': int(lvl.group(1)) if lvl else -1, 'held': held, 'run': run, 'gate': gate, 'raw': s}


def wait_mode(name, want, timeout=8.0):
    t0 = time.time()
    while time.time() - t0 < timeout:
        mode, chunks, _ = parse(name)
        if want in mode:
            return True, time.time() - t0
        time.sleep(0.1)
    return False, time.time() - t0


def press(x, y, z):
    cmd('player %s kill' % P)
    cmd('player %s spawn at %d %d %d' % (P, x, y, z))
    time.sleep(0.6)


def press_kill():
    cmd('player %s kill' % P)
    time.sleep(0.4)


def furnace_state(x, y, z):
    t = cmd('data get block %d %d %d' % (x, y, z))
    lit = re.search(r'lit_time_remaining: (\d+)', t)
    cook = re.search(r'cooking_time_spent: (\d+)', t)
    rec = 0
    m = re.search(r'RecipesUsed: \{([^}]*)\}', t)
    if m:
        rec = sum(int(v) for v in re.findall(r': (\d+)', m.group(0)))
    return (int(lit.group(1)) if lit else 0, int(cook.group(1)) if cook else 0, rec)


def item_age():
    t = cmd('data get entity @e[type=item,tag=bench,limit=1] Age')
    m = re.search(r':\s*(-?\d+)', t)
    return int(m.group(1)) if m else -1


def put_furnace(x, y, z):
    cmd('setblock %d %d %d minecraft:furnace' % (x, y, z))
    cmd('data merge block %d %d %d {Items:[{Slot:0b,id:"minecraft:raw_iron",count:64},'
        '{Slot:1b,id:"minecraft:coal",count:64}]}' % (x, y, z))


# ------------------------------------------------------------------ 准备
print('== 准备：清场 + 建测试组 ==')
for g in ('t1', 'n1', 'e1'):
    cmd('cg delete %s' % g)
press_kill()
cmd('cg testnearclear')
cmd('cg create t1')
cmd('cg addat t1 100 100')
cmd('cg addat t1 101 100')
cmd('cg radius t1 2')
cmd('cg pause t1')
time.sleep(2.0)

# 熔炉放在 t1 的 (100,100) 区块里
FX, FY, FZ = 1602, 80, 1602
put_furnace(FX, FY, FZ)
time.sleep(0.5)

# ------------------------------------------------------------- A. 三态语义
print('\n== A. 模式语义 ==')
mode, chunks, raw = parse('t1')
ok('A1 PAUSED 无玩家 -> 暂停·冻结', '冻结' in mode, mode)
ok('A2 冻结时区块标签都是冻结', all(v == '冻结' for v in chunks.values()) and len(chunks) == 2, str(chunks))

cmd('cg testnear 100 100')
okflag, dt = wait_mode('t1', '运行')
mode, chunks, raw = parse('t1')
ok('A3 玩家在组内 -> 运行', '运行' in mode, '%s (%.2fs)' % (mode, dt))
ok('A4 运行时区块标签都是运行', all(v == '运行' for v in chunks.values()), str(chunks))

cmd('cg testnearclear')
okflag, dt = wait_mode('t1', '冻结', timeout=8)
ok('A5 玩家离开 -> 自动冻结', '冻结' in parse('t1')[0], '%.1fs' % dt)

cmd('cg always t1')
okflag, dt = wait_mode('t1', '常加载')
ok('A6 ALWAYS -> 常加载', '常加载' in parse('t1')[0], '%.1fs' % dt)
time.sleep(0.5)
p = probe(100, 100)
tries = 0
while p['gate'] and tries < 6:      # 门控集合每 tick 重建，可能读到过渡 tick
    tries += 1
    time.sleep(0.3)
    p = probe(100, 100)
ok('A7 ALWAYS 时区块在 31 且不门控', p['lvl'] == 31 and not p['gate'],
   '%s retries=%d' % (p['raw'][:80], tries))

cmd('cg normal t1')
time.sleep(1.5)
p = probe(100, 100)
ok('A8 NORMAL -> 原版（无组票）', '原版' in parse('t1')[0] or not p['run'], parse('t1')[0] + ' ' + p['raw'][:70])

cmd('cg unload t1')
time.sleep(1.5)
mode, chunks, _ = parse('t1')
ok('A9 UNLOADED -> 未加载', '未加载' in mode or all(v == '未加载' for v in chunks.values()), mode + ' ' + str(chunks))

# ------------------------------------------------------- B. 冻结/恢复正确性
print('\n== B. 冻结与恢复 ==')
cmd('cg pause t1')
time.sleep(1.5)
put_furnace(FX, FY, FZ)
time.sleep(1.0)
a = furnace_state(FX, FY, FZ)
time.sleep(4.0)
b = furnace_state(FX, FY, FZ)
ok('B1 冻结时熔炉不烧（lit/cook 不变）', a[0] == b[0] and a[1] == b[1], '%s -> %s' % (a, b))

cmd('cg always t1')
time.sleep(1.0)
c = furnace_state(FX, FY, FZ)
time.sleep(4.0)
d = furnace_state(FX, FY, FZ)
adv = (d[0] != c[0]) or (d[1] != c[1]) or (d[2] != c[2])
ok('B2 ALWAYS 后熔炉继续烧', adv, '%s -> %s' % (c, d))

cmd('cg pause t1')
cmd('cg testnear 100 100')
time.sleep(1.0)
bad = []
for i in range(6):
    cmd('cg testnearclear') if i % 2 else cmd('cg testnear 100 100')
    time.sleep(0.7)
    for cx, cz in ((100, 100), (101, 100)):
        p = probe(cx, cz)
        if p['lvl'] not in (31, 33):
            bad.append((cx, cz, p['lvl']))
cmd('cg testnearclear')
ok('B3 切换过程中从未出现 32', not bad, '异常: %s' % (bad[:4] if bad else '无'))

# ----------------------------------------------------------- C. 速度倍率
print('\n== C. 速度与实体加速 ==')
cmd('cg always t1')
cmd('cg speed t1 100')
time.sleep(1.0)


def age_rate(speed, sec=3.0):
    cmd('cg speed t1 %d' % speed)
    cmd('kill @e[type=item,tag=bench]')
    time.sleep(0.5)
    cmd('summon minecraft:item 1602.5 90.0 1602.5 {Item:{id:"minecraft:coal",count:1},'
        'Age:0s,PickupDelay:32767s,Tags:["bench"]}')
    time.sleep(0.4)
    a = item_age()
    t0 = time.time()
    time.sleep(sec)
    b = item_age()
    return (b - a) / (time.time() - t0)


a100 = age_rate(100)
a200 = age_rate(200)
a500 = age_rate(500)
ok('C1 200% 实体加速 ≈2x', 1.4 <= (a200 / a100 if a100 else 0) <= 3.0, '%.1f vs %.1f' % (a200, a100))
ok('C2 500% 实体加速 ≈5x', (a500 / a100 if a100 else 0) >= 3.5, '%.1f vs %.1f (%.2fx)' % (a500, a100, a500 / a100 if a100 else 0))

cmd('cg speed t1 0')
time.sleep(1.0)
e = furnace_state(FX, FY, FZ)
time.sleep(3.0)
f = furnace_state(FX, FY, FZ)
ok('C3 speed 0 = 完全停', e[0] == f[0] and e[1] == f[1], '%s -> %s' % (e, f))
cmd('cg speed t1 100')

# --------------------------------------------------------------- D. 半径
print('\n== D. 激活半径 ==')
cmd('cg pause t1')
cmd('cg radius t1 1')
cmd('cg testnear 106 100')      # 6 区块外
time.sleep(2.5)
ok('D1 半径 1 时 40 格外 -> 冻结', '冻结' in parse('t1')[0], parse('t1')[0])
cmd('cg radius t1 6')
cmd('cg testnear 106 100')
time.sleep(1.5)
ok('D2 半径 6 时 40 格内 -> 运行', '运行' in parse('t1')[0], parse('t1')[0])
cmd('cg radius t1 2')
cmd('cg testnearclear')

# ------------------------------------------------------------ E. 跨维度
print('\n== E. 跨维度 ==')
cmd('execute in minecraft:the_nether run cg create n1')
cmd('execute in minecraft:the_nether run cg addat n1 0 0')
cmd('execute in minecraft:the_nether run cg pause n1')
time.sleep(2.0)
mn, cn, _ = parse('n1')
ok('E1 下界组存在且冻结', '冻结' in mn, mn)
cmd('execute in minecraft:the_end run cg create e1')
cmd('execute in minecraft:the_end run cg addat e1 0 0')
cmd('execute in minecraft:the_end run cg pause e1')
time.sleep(2.0)
me, ce, _ = parse('e1')
ok('E2 末地组存在且冻结', '冻结' in me, me)

# ------------------------------------------------- F. 多组 + /reload
print('\n== F. 多组与 /reload ==')
cmd('cg always n1')
cmd('cg always e1')
cmd('cg speed n1 500')
cmd('cg speed e1 500')
time.sleep(2.0)
d0 = re.search(r'turboPasses=(\d+)', cmd('cg diag'))
time.sleep(2.0)
d1 = re.search(r'turboPasses=(\d+)', cmd('cg diag'))
ok('F1 多组同时 500% 都在加速', d0 and d1 and int(d1.group(1)) > int(d0.group(1)),
   '%s -> %s' % (d0.group(1) if d0 else '?', d1.group(1) if d1 else '?'))

cmd('reload')
time.sleep(2.0)
mode, chunks, raw = parse('t1')
ok('F2 /reload 后 cg 命令仍可用', '[' in raw and '区块' in raw, raw[:60])
ok('F3 /reload 后组状态保留', '冻结' in mode or '常加载' in mode, mode)

# --------------------------------------------------------------- 清理
print('\n== 清理 ==')
cmd('kill @e[type=item,tag=bench]')
cmd('setblock %d %d %d minecraft:air' % (FX, FY, FZ))
for g in ('t1', 'n1', 'e1'):
    cmd('cg delete %s' % g)
press_kill()

# --------------------------------------------------------------- 汇总
print('\n============================')
passed = sum(1 for _, c, _ in RESULTS if c)
print('SUMMARY: %d/%d passed' % (passed, len(RESULTS)))
for name, cond, detail in RESULTS:
    if not cond:
        print('  FAIL %s | %s' % (name, detail))
r.close()
raise SystemExit(0 if all(result[1] for result in RESULTS) else 1)
