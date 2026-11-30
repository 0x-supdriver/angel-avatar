# 天使化身（Angel Avatar）

把 AstrBot 里的机器人接入 Minecraft Java 版的模组。读取配置生成假玩家，作为机器人在游戏世界中的替身身体，由 AstrBot 从外部驱动；模型渲染与联机同步由 [Fox Model Loader: Revival](https://github.com/sdf123098/Fox-Model-Loader) 提供。

- 模组 ID：`angelavatar`
- 中文名：天使化身

## AI声明！

目前使用AI辅助加速开发，我人工做决策和验收，遇到任何可能的代码问题，欢迎在ISSUE通知我如下内容

```md
1. 游戏版本
2. 模组列表
3. 复现情景描述
4. bug情况
5. 游戏日志
```

## 现状

0.1 alpha 功能已实现：读取 YAML 配置生成假玩家、按账号拉取 2D 皮肤（失败降级内置占位）、管理员指令经 Fox 应用模型、被击杀自动复活。服务端冒烟通过，假人可被 Fox 识别渲染。设计文档在 `docs/`，配置示例在 `template/`。

## 运行环境

- Minecraft `26.1.2`
- NeoForge `26.1.2.130`（NeoForge 版本号必须与 MC 版本匹配）
- Java 25

## 依赖

| 依赖 | 类型 | 说明 |
|---|---|---|
| NeoForge | 必需 | `neoforge.mods.toml` 中声明 |
| Fox Model Loader: Revival `2.0` | **强制前置** | 缺失时阻止游戏启动；假人的模型渲染依赖它 |

Fox 为 MIT 许可（作者 Micaftic），以外部依赖方式使用，不随本模组分发。安装时需自行放置对应版本的 `fox-model-loader-revival-2.0-neo26.1.x.jar`。Fox 自带内置模型 `default`（默认贴图 `xiduo`），无需额外下载模型即可验证渲染。

## 构建

```sh
./gradlew build
```

产物在 `build/libs/angelavatar-<version>.jar`。

JDK 与仓库配置说明：

- `gradle.properties` 通过 `org.gradle.java.installations.paths` 指向仓库内的 `.jdk/jdk-25` 与 `.jdk/jdk-21`（portable OpenJDK，已被 `.gitignore` 排除，需自行放置或改用本机同版本 JDK）。编译用 25，NeoForm 资源下载等服务端运行任务用 21。
- `maven.neoforged.net` 在当前网络不可达，`settings.gradle` 把 ModDevGradle 注入的 NeoForged 仓库重写到 `https://neoforged.forgecdn.net`。
- Gradle 发行包缓存在 `~/.gradle/wrapper/dists`，首次构建需要能访问 `services.gradle.org`。

## 文档

- `docs/mc天使化身计划书.md`：需求对齐与开发计划大纲
- `docs/版本手册.md`：版本索引与通用约定；各子版本目标书为 `v0.1-alpha.md`、`v0.2-alpha.md`
- `docs/fox-能力集.md`：Fox 可调用能力的中文调研清单

## 许可

本模组代码以 MIT 许可证发布（见 `LICENSE`）。运行时依赖的 Fox Model Loader: Revival 同样为 MIT。`TEMPLATE_LICENSE.txt` 覆盖 NeoForge MDK 模板自带的示例文件。
