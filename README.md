# 天使化身（Angel Avatar）

把 AstrBot 里的机器人接入 Minecraft Java 版的模组。读取配置生成假玩家，作为机器人在游戏世界中的替身身体，由 AstrBot 从外部驱动；模型渲染与联机同步由 [Fox Model Loader: Revival](https://github.com/sdf123098/Fox-Model-Loader) 提供。

- 模组 ID：`angelavatar`
- 中文名：天使化身

## 现状

功能代码尚未开始编写。工程目前只有 NeoForge MDK 模板的示例内容（`example_block`、`example_item` 等），可编译可打包，用于验证开发环境。设计文档在 `docs/`。

## 运行环境

- Minecraft `26.1.2`
- NeoForge `26.1.2.130`（NeoForge 版本号必须与 MC 版本匹配）
- Java 25

## 依赖

| 依赖 | 类型 | 说明 |
|---|---|---|
| NeoForge | 必需 | `neoforge.mods.toml` 中声明 |
| Fox Model Loader: Revival `2.1.1` | **强制前置** | 缺失时阻止游戏启动；假人的模型渲染依赖它 |

Fox 为 MIT 许可（版权 Marciken, 2026），以外部依赖方式使用，不随本模组分发。安装时需自行放置对应版本的 `fox-model-loader-revival-2.1.1-neo26.1.x.jar`。

## 构建

```sh
./gradlew build
```

产物在 `build/libs/angelavatar-<version>.jar`。

JDK 与仓库配置说明：

- `gradle.properties` 通过 `org.gradle.java.installations.paths` 指向仓库内的 `.jdk/jdk-25`（portable OpenJDK 25，已被 `.gitignore` 排除，需自行放置或改用本机 JDK 25）。
- `maven.neoforged.net` 在当前网络不可达，`settings.gradle` 把 ModDevGradle 注入的 NeoForged 仓库重写到 `https://neoforged.forgecdn.net`。
- Gradle 发行包缓存在 `~/.gradle/wrapper/dists`，首次构建需要能访问 `services.gradle.org`。

## 文档

- `docs/mc天使化身计划书.md`：需求对齐与开发计划大纲
- `docs/0.1-alpha-开发目标.md`：0.1 alpha 范围（仅配置、生成、皮肤渲染）
- `docs/fox-能力集.md`：Fox 可调用能力的中文调研清单

## 许可

本模组代码以 MIT 许可证发布（见 `LICENSE`）。运行时依赖的 Fox Model Loader: Revival 同样为 MIT。`TEMPLATE_LICENSE.txt` 覆盖 NeoForge MDK 模板自带的示例文件。
