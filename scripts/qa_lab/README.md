# AngelAvatar 1.2.0-beta 回归实验场
Minecraft Java 26.1.2，NeoForge 26.1.2.130，Java 25，Python 3.10+。共用一个**带照明的虚空岛存档**，只用专用测试服、RCON、Python；无数据包、命令方块或服务端额外测试模组。拟真阶段的真实模型决策需要额外配置隔离的 AstrBot；没有就明确标 SKIP，不用模拟模型冒充通过。

## 归并 / 起服
[编号表](编号表.tsv)列出各组用例。保留 `scripts/soak/` 等依赖。以下在仓库根执行：

```bash
export PYTHONPATH="$PWD/scripts"
export JAVA_HOME=/path/to/jdk-25
python -m qa_lab.server prepare --repo . --server-dir run/qa-lab \
  --java "$JAVA_HOME/bin/java" --installer /path/to/neoforge-26.1.2.130-installer.jar \
  --world scripts/testenv/fixtures/AngelAvatar-QA-world.zip --accept-eula
python -m qa_lab.server start --server-dir run/qa-lab --java "$JAVA_HOME/bin/java"
```

- `prepare` 默认跑 Gradle build；如已构建，可用 `--mod-jar build/libs/实际文件.jar`。安装器版本跟 `gradle.properties` 匹配；或以干净安装为 `--server-template`。不覆盖现有目录。只在已接受 Mojang EULA 后使用 `--accept-eula`。
- 如果省略 `--world`，第一次开服会生成虚空世界，等出现 `Done` 后立刻执行 `python -m qa_lab --server-dir run/qa-lab build` 建场；不要在玩用存档上执行。开服前已经有存档时不需要重建。
- 游戏端口默认 25567，RCON 25577；都绑定到回环，密码首次随机生成。异机客户端通过已有的 SSH 可信通道转发游戏端口，例如 `ssh -N -L 25567:127.0.0.1:25567 USER@HOST` 后连接 `127.0.0.1:25567`；**不要转发 RCON**。真实客户端需要与测试服相同 MC/模组版本。
- Windows PowerShell 用 `$env:PYTHONPATH = "$PWD/scripts"`，`--java` 指向 JDK 25 的 `bin\java.exe`。
- 三个自动生成的假人：`angel_avatar_001`、`angel_avatar_002`、`angel_avatar_003`；不要拿正式服账号、目录或插件配置来复用。

## 执行

寻路组支持短途单项和 16 条长途组合；与原语组一起自动执行时，短途只跑一次。

```bash
python -m qa_lab --server-dir run/qa-lab list
python -m qa_lab --server-dir run/qa-lab run --suite all
python -m qa_lab --server-dir run/qa-lab run --suite primitives,pvp,pve,navigation --quick
python -m qa_lab --server-dir run/qa-lab play --operator MyGameName
```
`--suite` 接受 `primitives,realistic,pvp,pve,navigation` 的任意组合；`run --suite 单套 --case KEY` 单项重跑。真实拟真套件和原语回归用不同桥接状态，具体见拟真手册；全部连跑时须遵守该手册的隔离模式，未满足前置条件会留下 SKIP，不会擅自起停 AstrBot。

- [全量原语](manuals/primitives.md) / [全量拟真](manuals/realistic.md) / [长稳 PvP](manuals/pvp.md) / [长稳 PvE](manuals/pve.md) / [长途寻路](manuals/navigation.md)
- [聊天控制](manuals/聊天控制.md) / [场地坐标](manuals/场地坐标.md) / [本包验证记录](验证记录.md)
- `qa-reports/*.jsonl` 写入每套结果和证据；退出码 0＝所选全通过，1＝有失败，3＝套件级跳过，130＝中断。请同时查看每项明细，未覆盖项目不因整体 PASS 变成已测。测试锁防止两个入口同时动同一个世界。
- 新增套件在 `suites/` 里实现 `run(ctx) -> {"status":"PASS|FAIL|SKIP", ...}`，可选 `cases(ctx) -> [(key, title), ...]` 供交互按条切换；注册于 `__main__.py` 的 `GROUPS`。套件只处理自己的区域和带标记实体，结束清理；主岛兼容旧用例坐标，竞赛区与长途线路独立。
