# 长途寻路｜空岛测试场
独立场景，和原语、拟真、长稳 PvP/PvE 共用同一世界。无需数据包、命令方块、真人或 AstrBot；禁用会主动给这个假人下指令的插件实例。专服必须允许测试假人上线。可以旁观或录制，但不要操作假人或帮它开门。

## 场地
- 128 格：128-01～128-10，每条 8 段。192 格：192-01～192-06，每条 12 段。
- 每段 16×32，由水沟、绕墙、整/半格台阶、梯子、木门、栅栏门、跳水、深坑坡道、窄桥和深渊绕路组合。192 格沿用之前的布局；128 格中的铁门段换成可走的木门或其他障碍，不把按钮铁门混入长途回归。
- 金块 x=112，钻石 x=239（128 格）或 x=303（192 格），地板 y=200。两端 z=112+48n，n=0～9 对应 128 组，n=10～15 对应 192 组。传送看图请站 y=201，末尾坐标加 0.5 可站居中。
- 边墙高 13 格，照明嵌入墙内。具体段序见场地生成器 venue.py 的 ROUTES；交互菜单也会显示每条路线的段序。

## 运行 / 判定
先按总 README 构建并启动隔离服，用随包空岛存档，或运行主入口的建场命令重新生成。以下在仓库根执行，QA 专服目录按实际替换：

    # Linux/macOS（Windows PowerShell 在下一行设 PYTHONPATH 后也用同样的 python 命令）
    export PYTHONPATH=scripts
    # PowerShell: $env:PYTHONPATH = "scripts"
    python -m qa_lab list --suite navigation
    python -m qa_lab --server-dir run/qa-lab run --suite navigation --quick
    python -m qa_lab --server-dir run/qa-lab run --suite navigation --case 192-02
    python -m qa_lab --server-dir run/qa-lab run --suite navigation
    python -m qa_lab --server-dir run/qa-lab play --suite navigation --operator 真实游戏名

交互模式聊天发 1 下一项、2 重测、#编号跳到该项，例如 #501 为 128-01。不会自动把真人传到赛道。快速组只跑 128-01、192-02；正式全量 16 条串行，单条 128 格/192 格上限分别 200/260 秒。

每条停止旧任务、清空指定假人的背包和药水，然后传到金块。只发一次 move，此后不传送、不补中间目标、不铺路。脚下是钻石、状态为 IDLE、穿过全部段口才通过。报告包括最后坐标、最远列及障碍、段口、失败原因与轨迹。脱离边界、深渊坠落、异常跳变或长时间原地都有独立判定。自然落水和下深坑不是失败。

全地图建场会复位跑道。只复位单条可从 QA Python 导入 venue.ROUTES 和 venue.build_routes(ctx, [route])；禁止对生存服执行。

## 也可以只跑短途
- **#501–#516**：原 16 条长途赛道，编号不变。
- **#517–#536**：从原语组复用的 20 条短途，包括台阶、落脚、短跳、石盒、密闭高腔与跟随。不复制测试实现。原语入口原编号保留。
- 不带参数会先跑短途，再跑长途。示例：run --suite navigation --case N7,N7BLOCKS 只跑密闭高腔两组；run --suite navigation --case 128-01 只跑一条长途；run --suite navigation --quick 跑一条干地跳沟加两条长途。
- run --suite all 或同时选择 primitives,navigation 时，短途已在原语组执行，寻路组只执行长途；不重复。
