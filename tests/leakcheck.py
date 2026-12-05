"""验证 RUN 票泄漏已修复：NORMAL+auto 组在无人时 toggle 远区块，应被释放。"""

import re
import time

src = (__import__('pathlib').Path(__file__).with_name('cgtest.py')).read_text(encoding='utf-8')
head = src.split('# ---------------------------------------------------------------- setup')[0]
ns = {}
exec(compile(head, 'h', 'exec'), ns)
Rcon = ns['Rcon']
r = Rcon()

checks = []


def check(name, ok, detail=''):
    checks.append((name, bool(ok), detail))
    print('  %s %s %s' % ('PASS' if ok else 'FAIL', name, detail))


def probe(x, z):
    s = r.cmd('cg probe %d %d' % (x, z))
    lvl = re.search(r'holderLvl=(\S+)', s)
    run = 'run=true' in s
    return (lvl.group(1) if lvl else '?'), run, s


def cleanup(name):
    r.cmd('cg delete %s' % name)


print('== 场景 1：NORMAL + auto，无玩家，toggle 远区块 ==')
cleanup('leak')
r.cmd('cg create leak')
r.cmd('cg auto leak on')          # NORMAL + activate
time.sleep(0.5)
r.cmd('cg toggle leak 5 5')
time.sleep(2.0)
lvl, run, raw = probe(5, 5)
print('   t+2s:', raw[:110])
check('t+2s 已无 RUN 票（不应常驻加载）', not run, 'holderLvl=%s run=%s' % (lvl, run))
time.sleep(2.0)
lvl2, run2, raw2 = probe(5, 5)
print('   t+4s:', raw2[:110])
check('t+4s 仍然没有 RUN 票', not run2, 'holderLvl=%s run=%s' % (lvl2, run2))
cleanup('leak')

print('\n== 场景 2：PAUSED，无玩家，toggle 远区块（应保持 31 + 冻结）==')
cleanup('leak2')
r.cmd('cg create leak2')
r.cmd('cg pause leak2')
time.sleep(0.5)
r.cmd('cg toggle leak2 7 7')
time.sleep(2.5)
lvl3, run3, raw3 = probe(7, 7)
print('   ', raw3[:110])
s = r.cmd('cg status leak2')
print('   ', s[:110])
check('PAUSED 下 toggle 后组仍冻结', '冻结' in s, s[:80])
cleanup('leak2')

print('\nSUMMARY: %d/%d passed' % (sum(1 for _, c, _ in checks if c), len(checks)))
for n, c, d in checks:
    if not c:
        print('  FAIL', n, '|', d)
r.close()
raise SystemExit(0 if all(result[1] for result in checks) else 1)
