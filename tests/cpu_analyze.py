"""分析 CPU 采样：运行窗口 vs 冻结窗口的 CPU 占用。"""

import io
import os
from pathlib import Path

RUN = (1795544252.400, 1795544272.404)
FROZEN = (1795544274.428, 1795544454.432)
RUN2 = (1795544454.536, 1795544474.546)

rows = []
csv_path = Path(os.environ.get('CG_CPU_CSV', Path(__file__).with_name('cpu-samples.csv')))
for line in io.open(csv_path, encoding='utf-8'):
    line = line.strip()
    if not line or ',' not in line:
        continue
    t, c = line.split(',')
    rows.append((float(t), float(c)))
rows.sort()
print('samples:', len(rows), 'span: %.0fs' % (rows[-1][0] - rows[0][0]) if rows else '')


def cpu_in(window, label):
    pts = [(t, c) for t, c in rows if window[0] <= t <= window[1]]
    if len(pts) < 2:
        print('  %s: 采样不足 (%d)' % (label, len(pts)))
        return None
    dt = pts[-1][0] - pts[0][0]
    dc = pts[-1][1] - pts[0][1]
    pct = dc / dt * 100
    print('  %-16s %.1fs  CPU %.2fs -> %.2f%% of one core' % (label, dt, dc, pct))
    return pct


r1 = cpu_in(RUN, 'running 20s')
r2 = cpu_in(FROZEN, 'frozen 180s')
r3 = cpu_in(RUN2, 'running again')

if r1 and r2:
    print('\n  冻结相对运行: %.1f%% 的 CPU（降低 %.1f%%）' % (r2 / r1 * 100, (1 - r2 / r1) * 100))