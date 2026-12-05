"""验证安全阈值与权限（只用短输出命令，避免 RCON 多包响应错位）。"""

import io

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


def cmd(c):
    out = r.cmd(c)
    return out


print('== 安全阈值（扫描体积上限 100 万方块）==')
for label, c in (('blocks', 'cg blocks 0 0 0 500 100 500'),
                 ('find', 'cg find minecraft:stone 0 0 0 400 200 400'),
                 ('count', 'cg count 0 0 0 400 200 400 minecraft:stone')):
    out = cmd(c)
    check('%s 超大区域被拒' % label, '太大' in out, out.strip()[:80])

out = cmd('cg count 0 0 0 8 16 8 minecraft:stone')
check('count 小区域放行', '太大' not in out, out.strip()[:60])

print('\n== 建组面积上限（4096 区块）==')
cmd('cg delete big')
cmd('cg create big')
out = cmd('cg fillat big 0 0 200 200')
check('fillat 超大区域被拒', '太大' in out, out.strip()[:80])
out = cmd('cg fillat big 0 0 16 16')
check('fillat 小区域放行', '太大' not in out, out.strip()[:60])
out = cmd('cg status big')
check('小区域确实加进去了', '区块=' in out, out.strip()[:70])
cmd('cg delete big')

print('\n== 权限（RCON 是 console，拥有全部权限；requires 只拦普通玩家）==')
out = cmd('cg list')
check('console/RCON 仍可用', '===' in out, out.strip()[:60])
out = cmd('cg diag')
check('cg diag 正常', 'mspt=' in out and 'scheduleRejects=' in out, out.strip()[:70])

print('\nSUMMARY: %d/%d passed' % (sum(1 for _, c, _ in checks if c), len(checks)))
for n, c, d in checks:
    if not c:
        print('  FAIL', n, '|', d)
r.close()
raise SystemExit(0 if all(result[1] for result in checks) else 1)
