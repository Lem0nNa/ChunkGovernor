# 随机刻测试计划

> 目标：验证"每组的随机刻倍率"确实生效、且不误伤方块实体/实体；同时锁住与 speed/冻结的叠加关系。

## 0. 准备

```
cg quota mode soft           # 避免配额把测试组拦掉
cg create rt
cg fill rt 3200 3200 3200 3200     # 1 个区块，便于观察
cg always rt
```

在 `(3200*16+8, 100, 3200*16+8)` 放：
- 一格**海带**（水中的 `minecraft:kelp` + `minecraft:kelp_plant`），
- 一个**漏斗+箱子**（验证方块实体不受影响），
- 一格**小麦**（验证作物年龄）。

## 1. 解析值

| 命令 | 期望 `/cg randomtick rt` 输出 |
|---|---|
| `randomtick rt auto` + `speed 100` | `1×（auto→speed 100%）` |
| `speed 200` | `2×` |
| `speed 500` | `4×`（max=4 截断；若要 5× 调 max） |
| `randomtick rt 1` | `1×（手动）` |
| `randomtick mode vanilla-parity` | 一律 `1×（原版模式）` |
| `randomtick mode off` | `1×（功能关闭）` |

## 2. 行为

| 场景 | 期望 |
|---|---|
| `randomtick rt 0`，等 60s | 海带高度**不变**；小麦年龄不变；漏斗仍搬运（箱子物品增加） |
| `randomtick rt 1` + `speed 500`，等 60s | 海带/小麦增长 ≈ 原版速率（与 `mode vanilla-parity` 对照） |
| `randomtick rt 4` + `speed 100` | 海带/小麦明显更快；`/cg cost rt` 随机刻一栏变高 |
| `pause rt`（冻结） | 随机刻不因 `randomtick` 覆盖而恢复（海带停、漏斗停） |
| `randomtick rt 0` + `speed 0` | 两者都为 0，不应出现负值或异常 |

## 3. 边界

- `randomtick rt 9` → 拒绝（超过 max）。
- `randomtick rt auto` → 回到跟随 speed。
- 非队员改别人的组 → 拒绝并提示。
- `mode off` 时 `randomtick` 设置仍保存，但解析值恒 1（切回 follow-speed 后恢复）。

## 4. 回归

- `speed 100/200/500` 的**实体**速度不受 `randomtick` 影响（用掉落物 Age 或实体计数验证）。
- 500% 组在 `randomtick 1` 下，方块实体吞吐仍是 5×（漏斗搬运速度对照）。
- 冻结组的票仍是 31（`/cg probe` 的 `holderLvl=31`）。