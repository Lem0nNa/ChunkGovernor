"""重启持久化验证：prep 建组/设状态 -> 重启 -> verify 检查。"""

import re
import sys
import time

src = (__import__('pathlib').Path(__file__).with_name('cgtest.py')).read_text(encoding='utf-8')
head = src.split('# ---------------------------------------------------------------- setup')[0]
ns = {}
exec(compile(head, 'cgtest_head', 'exec'), ns)
Rcon = ns['Rcon']
r = Rcon()

mode = sys.argv[1] if len(sys.argv) > 1 else 'prep'
G = 'persist'

if mode == 'prep':
    r.cmd('cg delete %s' % G)
    r.cmd('cg create %s' % G)
    r.cmd('cg addat %s 200 200' % G)
    r.cmd('cg radius %s 3' % G)
    r.cmd('cg speed %s 200' % G)
    r.cmd('cg pause %s' % G)
    time.sleep(2.0)
    print('prep status:', r.cmd('cg status %s' % G))
else:
    time.sleep(2.5)  # 重启后 PAUSED 组要 40 tick 才进入 holding
    s = r.cmd('cg status %s' % G)
    print('verify status:', s)
    ok = all(k in s for k in ('暂停·冻结', '速度=200%', '半径=3'))
    print('PASS 组、速度、半径都保留' if ok else 'FAIL 状态丢失')
    # 再切一次模式，确认重启后仍能操作
    r.cmd('cg always %s' % G)
    time.sleep(1.5)
    s2 = r.cmd('cg status %s' % G)
    print('after always:', s2)
    print('PASS 重启后仍可切换' if '常加载' in s2 else 'FAIL 切换失败')
    r.cmd('cg delete %s' % G)
r.close()