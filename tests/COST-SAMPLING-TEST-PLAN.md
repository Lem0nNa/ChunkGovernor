# 成本采样测试计划（真实成本）

> 目标：证明"组成本 = 组内区块的实际耗时"，组外活动不再抬高组成本；并验证开关/降级。

## 0. 准备

```
cg quota mode soft
cg cost real on
cg delete A
cg create A
cg addat A 3300 3300
cg always A
```

对照组 `B`：不建组，在同一维度远处放一台"吃 CPU"的机器（例如 100 个漏斗时钟或大量实体）。

## 1. 归属正确性（核心）

| 步骤 | 期望 |
|---|---|
| 只有 A（1 区块，一个熔炉在烧） | `/cg cost A` 的 `be` ≈ 单熔炉耗时；`entity/random` 接近 0 |
| 在 B 处堆 200 个掉落物（组外） | A 的 `be/entity` **基本不变**（±5%），总成本不变 |
| 把 B 也建成组并 `always` | B 出现在 `/cg cost`；A 不受影响 |
| 关掉 `cost real off` | 退回比例分摊：A 的成本会随全维度活动升高（与升级前一致） |

## 2. 四类来源

| 构造 | 应体现在 |
|---|---|
| 作物/海带（随机刻） | `sources.random` |
| 掉落物/生物（实体） | `sources.entity` |
| 熔炉/漏斗（方块实体） | `sources.be` |
| 红石时钟（计划刻） | `sources.scheduled` |

`/cg cost A` 每行应显示四栏；`/cg cost json` 的 `sources` 字段可被 `json.loads` 解析。

## 3. 倍率

- `speed 500`：`entity/be/scheduled` ×5，`random` × `randomTicks`；
- `randomTicks 1 + speed 500`：`random` 保持 1×（与 randomtick 模块联动）；
- 守卫降级后，成本按新速度重算（不是历史值）。

## 4. 开销与降级

| 场景 | 期望 |
|---|---|
| `cost real off` | 无 nanoTime 开销（`/cg diag` 显示 `costReal=off`） |
| `cost real on`（2880 个方块实体） | MSPT 增加 ≤ 0.2ms（对比开关前后 30s 的 `/cg diag`） |
| `cost real on` + turbo 500% | 不出现计时失控（`timingErrors=0`） |
| 区块卸载/移出组 | 旧样本在 12000 tick 内被淘汰（`/cg cost top` 不再列出） |

## 5. 失败可观测

- mixin 目标变化（版本升级）时：`/cg diag` 的 `timingErrors>0` 或 `beTicks=0`（有方块实体却不计时）。
- 任何计时异常都不应导致 tick 崩溃（所有注入点 try/catch）。

## 6. 回归

- 关闭 `cost real` 跑完整回归套件（22/9/3/7/6），数值与 1.3.1 一致。
- 打开 `cost real` 再跑一遍，配额/守卫判定仍稳定（允许 ±10% 波动）。