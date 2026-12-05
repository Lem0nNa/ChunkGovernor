"""冻结 180 秒（用 testnear 伪造远处，不 tp）：产出、tick 耗时、CPU 对比。

gate-hold 模式下冻结=31+门控，等级不变，所以 testnear 有效。
"""

import re
import time

src = (__import__('pathlib').Path(__file__).with_name('cgtest.py')).read_text(encoding='utf-8')
head = src.split('# ---------------------------------------------------------------- setup')[0]
ns = {}
exec(compile(head, 'cgtest_head', 'exec'), ns)
Rcon = ns['Rcon']
r = Rcon()

FURN = [(-7, -30, -9), (-7, -30, -5), (-7, -30, 2), (-7, -30, 9), (-7, -30, 16), (-7, -30, 23),
        (0, -30, -9), (8, -30, -9), (16, -30, -9), (24, -30, -9), (16, -22, 16), (24, -14, -9)]


def recipes():
    return sum(int(m) for m in re.findall(r': (\d+)', ''.join(
        r.cmd('data get block %d %d %d RecipesUsed' % p) for p in FURN)))


def tick_ms():
    txt = r.cmd('tick query')
    m = re.search(r'Average time per tick: ([\d.]+)ms', txt)
    return float(m.group(1)) if m else -1


def status():
    return r.cmd('cg status g1')


def wait_state(word, timeout=20):
    t0 = time.time()
    while time.time() - t0 < timeout:
        if word in status():
            return time.time() - t0
        time.sleep(0.1)
    return -1


def phase(label, sec, every=20):
    a = recipes()
    ms = []
    t0 = time.time()
    print('%s %.3f' % (label.upper() + '_START', t0))
    end = t0 + sec
    while time.time() < end:
        time.sleep(min(every, max(0.1, end - time.time())))
        m = tick_ms()
        ms.append(m)
        print('    t+%3ds recipes=%d tick=%.1fms' % (time.time() - t0, recipes(), m))
    b = recipes()
    dt = time.time() - t0
    print('%s %.3f' % (label.upper() + '_END', time.time()))
    print('  %s: %4.0fs recipes %d->%d (%+.3f/s)  tick avg=%.1fms'
          % (label, dt, a, b, (b - a) / dt, sum(ms) / len(ms) if ms else -1))
    return (b - a) / dt, (sum(ms) / len(ms) if ms else -1)


print('== 0) 状态 ==')
r.cmd('cg testnearclear')
r.cmd('cg always g1')
time.sleep(2)
a = recipes()
time.sleep(5)
b = recipes()
print('  5s 增量 %d（>0 表示机器在烧）' % (b - a))
print('  g1:', status())

print('\n== 1) 运行基线 20s ==')
run_rate, run_ms = phase('running', 20, 10)

print('\n== 2) 冻结 180s（testnear 伪造远处）==')
r.cmd('cg pause g1')
r.cmd('cg testnear 500 500')
t = wait_state('FROZEN@31')
print('  进入 FROZEN@31 用时 %.1fs' % t)
print('  ', status())
frozen_rate, frozen_ms = phase('frozen', 180, 20)

print('\n== 3) 恢复 20s ==')
r.cmd('cg testnearclear')
t = wait_state('RUN@31')
print('  恢复用时 %.2fs' % t)
print('  ', status())
back_rate, back_ms = phase('running_again', 20, 10)

print('\n== 结论 ==')
print('  运行 %.3f/s (tick %.1fms) | 冻结 %.3f/s (tick %.1fms) | 恢复 %.3f/s (tick %.1fms)'
      % (run_rate, run_ms, frozen_rate, frozen_ms, back_rate, back_ms))
print('  冻结产出为 0: %s' % ('是' if abs(frozen_rate) < 0.05 else '否 %.3f' % frozen_rate))
print('  冻结 tick 降幅: %.1f%%' % ((1 - frozen_ms / run_ms) * 100 if run_ms > 0 else 0))
r.close()