# -*- coding: utf-8 -*-
"""AngelAvatar 长稳（soak）测试包。

复用 scripts/acceptance_chat.py 的用例与 RCON 基建，把所有可自动化覆盖的
原语（move / follow / kill_aura / shield_block / stop_all / config reload /
online-offline / bridge status）轮换循环压测，并附带日志错误扫描与 JVM 资源采样。
"""
