# 测试脚本

## QA Lab v2

在仓库根目录运行以下命令。列出用例和离线单测只需要 Python 3.10+。

```bash
export PYTHONPATH="$PWD/scripts"
python3 -m qa_lab --server-dir run/qa-lab list
python3 -m unittest discover -s scripts/qa_lab/tests -v
```

[先读我](../先读我.md)和[编号表](../编号表.tsv)随附件提供。按[专服准备步骤](qa_lab/README.md)创建全新测试目录，传入 `--world world/AngelAvatar-QA-world.zip`。只在隔离服运行，保留原始 ZIP 和现有存档。附件的历史运行记录位于未提交的 `qa_lab/evidence/`。

## 保留的依赖和独立工具

- `qa_lab/suites/_legacy.py` 动态加载 `acceptance_chat.py`、`soak/config.py`、`extras.py`、`primitives.py`、`realistic.py`，并间接加载 `prim_*.py`。修改后需重新核对编号表。
- `soak/selftest.py` 用于旧场景自检。`soak/monitor.py`、`watch_soak.py` 和 `testenv/snapshot.sh` 提供监控、历史日志查看和快照工具。
- `build_venue.py` 维护旧平台，`repro_path_stuck.py` 复现专项卡点。QA Lab 的建场使用新版 `build`。
- `test_server_v02.py` 保留 Mock WebSocket 分组测试，`soak_real_plugin.py` 用于真实插件延迟压测，`stress_freerange.py` 用于单假人自主放养。
- [1.1.3 专项验收](1.1.3/README.md)保留独立的桥接桩和版本回归项。

## 旧平台维护参考

`build_venue.py` 搭的是**天空厚平台**，参数与 `soak/primitives.py` 的常量一一对应：

| 项 | 值 |
| :--- | :--- |
| 平台范围 | x/z ∈ [-8, 47] |
| 厚度 | y 191..200 共 10 层（逐层 fill，防一次性方块更新卡服） |
| 地面层 / 站立层 | 200 / 201（`FLOOR` / `GROUND`） |
| 边缘 | y=201 一圈橡木围栏 |
| 照明 | 顶面 55 盏南瓜灯，7 格网格点状分布（避让鱼塘与工作点位） |
| 鱼塘 | (8..10, 200, 12..14) 3×3 水源，`FISH` 场景用 |
| 重生点 | 世界 + 三个假人的个体重生点都设为 (44, 201, 44)（东北角，避开全部测试点位） |
| 复活水池 | 重生点脚下方块 (44, 200, 44) 换成水源，被石头包住不扩散；复活落地免摔伤 |
| 模组配置 | `keep_inventory_on_death=true`：假人死亡不掉装备（死亡会走实体重建，掉落物会散一平台、还可能被别的假人捡走） |

为什么不在地表测：开放边缘会刷野怪干扰、地形会被场景挖坏。天空平台四周有围栏、
下面是空的，场景改完地形由复原逻辑还原。

改了平台尺寸或坐标，**三个地方要同步**：`build_venue.py` 顶部常量、
`soak/primitives.py` 的 `FLOOR/GROUND/X/Z`、以及 `soak/prim_*.py` 里的道具点位。

## 旧版独立专项验收

长稳压"长时间轮换不崩"，`acceptance_chat.py` 验玩法；`1.1.3/` 只验 1.1.3-beta
这批修复项（`docs/reports/产品缺陷修复清单-20261209.md` 的 N1–N19 + 伤害 source
语义 + emote 补测），共 22 条，全部 PASS 才算这批修复验收通过。

```bash
python3 scripts/1.1.3/run_113.py --selftest        # 离线自检，不连服
python3 scripts/1.1.3/run_113.py --no-bridge       # 只跑 RCON 能验的
python3 scripts/1.1.3/run_113.py                   # 全部（桥接桩按 README 接好）
```

桥接类验收需要 `bridge_mock.py` 模拟 AstrBot 服务端（模组是 WS 客户端，验收输入
只能从服务端侧构造）：`--prepare-bridge` → 起桩 → 重启服 → 跑套件 →
`--restore-bridge` → 重启服。细节、验收矩阵、判定语义见 `scripts/1.1.3/README.md`。

判定四态与长稳一致，但要注意 **CHECK/MANUAL 不算通过**：前者是"没测出结论"，
后者是"需要真人/插件/目视"。
