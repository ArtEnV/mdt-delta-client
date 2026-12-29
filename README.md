# MDT Delta Client 0.2.0

MDT 的可选 Mindustry 客户端 Mod。在兼容服务器上启用公共实体快照的无损差分同步；未协商成功或遇到不兼容情况自动使用原生同步。不会修改游戏玩法、单位、特效或原生同步精度。

## 安装（桌面 Java 客户端）
- 适用客户端：Mindustry v160.8 / 对应 MindustryX 2026.11.28.B513。
- 从 Releases 下载 `mdt-delta-client.jar`，在游戏 Mod 菜单导入并重启客户端。
- 服务器必须安装匹配的 0.2.0 插件并启用受支持地图。没有插件时继续原生同步。
- 本版本不含 Android DEX，手机客户端未验收，不应当作 Android 发行包。
- 0.1.0 和 0.2.0 协议不兼容；不要同时安装多个版本。

本候选版经过隔离协议、序列化回放和混合客户端联机验证，不代表正式 MDT 服带宽或玩法验收已通过。密集交战峰值仍可能超过 20 Mbps。

## 从源码构建
Python 3.11+，JDK 17/21，官方 Mindustry v160.8 Java API JAR：
```
python build.py /path/to/Mindustry.jar
```
输出 `out/mdt-delta-client.jar`。脚本运行原有 FrameTest、ClientModTest。协议源码 `common/` 和服务端版本必须保持一致；服务端负责协商、选择及回退。
官方游戏依赖：[Mindustry v160.8](https://github.com/Anuken/Mindustry/releases/tag/v160.8)，[MindustryX](https://github.com/TinyLake/MindustryX)。依赖 JAR 不随项目分发。

候选 JAR SHA-256: `4874a88300790d0b1b0e1e06ad186bac317219ba185e4e461fd1f8173a151180`。
