# -*- coding: utf-8 -*-
"""长稳测试：常量、场景编组与默认顺序。

场景分两类：
- 复用验收用例（acceptance_chat.CASES 里的自动化项）；
- soak 专属补充场景（soak.extras 里的 X 组），覆盖验收批次没循环到的原语面，
  如 config reload、任务风暴、无盾失败→恢复、bridge/服务状态。
"""
import os

# 项目根目录：scripts/soak/config.py -> 上三级
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SOAK_DIR = os.path.join(ROOT, "run", "soak")

# 轮换顺序：全量原语（44 个动作原语 + 失败路径）与验收回归、soak 专属场景交错
# 排布，避免同类原语连续轰炸同一代码路径。
# 共 85 个 key = soak 注册 84 个 + 验收原版 B4（y=319 顶层场景，自带场地）。
# 一轮约 25~35 分钟（含场景间隔与场地复位）。
DEFAULT_KEYS = [
    # 战斗（kill_aura / attack / kite / frenzy）
    "A1", "K1", "ATTK", "K2", "KITE", "N2", "FRENZY", "N1",
    # 防御（shield_block / shield_creeper / 苦力怕贴脸反射）
    "S1", "SHLDC", "S2", "X3", "X5",
    # 移动（move 变体 + 精准落脚）
    "B1", "N3", "B2", "N4", "B3", "N5", "B5", "N6", "B4", "N7", "N9",
    # 移动原语（posture / wander / flee / sneak / jump）
    "POSE", "WANDER", "SNKMOVE", "JUMPV", "FLEE", "JUMPD", "JUMPP",
    # 跟随失败路径
    "C1", "C2", "C3",
    # 交互（HAND 通道）
    "ITRB", "USEIT", "ITRE", "ITREX",
    # 头部
    "LOOKAT", "LOOKT", "LOOKD", "LOOKDX",
    # 核心
    "WAIT", "RUNCMD", "STOPALL", "RUNCMDX", "DANCE",
    # 社交
    "SAY", "FIDLK", "SAYX", "FIDBG", "EMOTE", "FIDPK", "COOP", "FIDPX",
    "COOPF", "COOPX",
    # 背包
    "SELSLT", "DROP", "EQPA", "PKUP", "EQPO", "DROPX", "EATSLT", "PKUPX",
    "EAT",
    # 世界
    "MINE", "STORE", "PLACE", "FURN", "PLACEX", "CRAFT", "FISH", "CRAFTX",
    "STOREX",
    # 生存（地形自保）
    "BURY", "SEAL", "BURYX", "PILLAR", "SEALX",
    # 兼容（依赖第三方模组，缺失时 MANUAL）
    "TPAREQ", "TPARES", "WARP",
    # soak 专属（服务健康 + 压力）
    "X1", "X2", "X4", "X6",
]

# 依赖真实插件（AstrBot WS 在线）才有意义的用例，默认不进长稳轮换。
PLUGIN_KEYS = ["C4", "N8"]

# 拟真大类（R 组）：场景由脚本搭，假人的动作靠聊天消息诱导（AI 自己决策）。
# 判的是行为是否发生，单条 2~4 分钟窗口，必须桥接在线才有意义，故独立成
# 一个 phase，不混进原语轮换——原语要的是"我下命令它照做"的干净环境。
REALISTIC_KEYS = ["R1", "R2", "R3", "R4", "R5", "R6", "R7",
                  "R8", "R9", "R10", "R11", "R12", "R13", "R14"]

# 明确排除：手动目视项。
MANUAL_KEYS = ["K3"]

DEFAULT_DURATION_HOURS = 2.0
DEFAULT_REALISTIC_HOURS = 1.5     # 14 个场景一轮约 35 分钟，给 1.5h ≈ 2.5 轮
DEFAULT_INTERVAL_S = 3.0          # 两个场景之间的冷却间隔
QUARANTINE_AFTER = 3              # 同一场景连续失败 N 次后本轮隔离，不再轮换
PROBE_RETRIES = 5                 # RCON 探活失败重试次数
PROBE_RETRY_WAIT_S = 30.0


def resolve_keys(keys_arg: str, exclude_arg: str, with_plugin: bool) -> list[str]:
    """根据 CLI 参数解析最终轮换的场景 key 列表。"""
    if keys_arg:
        keys = [k.strip().upper() for k in keys_arg.split(",") if k.strip()]
    else:
        keys = list(DEFAULT_KEYS)
        if with_plugin:
            keys.extend(PLUGIN_KEYS)
    excluded = {k.strip().upper() for k in exclude_arg.split(",") if k.strip()}
    excluded.update(MANUAL_KEYS)
    return [k for k in keys if k not in excluded]
