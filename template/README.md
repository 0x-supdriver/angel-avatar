# AngelAvatar 配置文件模板

将对应子目录下的全部 `.yml` 文件复制到服务端/客户端的 `config/angelavatar/`（开发环境为 `run/config/angelavatar/`）即可使用：

- `common/`：常规/默认运行配置（关闭 debug 日志、常规生存参数与默认数据采集频率）。
- `debug/`：本地联调/测试配置（开启 `telemetry.yml` 中的 `debug: true` 详细日志、预填测试用 `astrbot_token`、延长无人驻留时间、包含模型正常与降级 2D 皮肤双示例）。
