# MDT Delta Client 0.3.0

可选的 Mindustry 桌面 Java Mod。兼容服务器可以按连接传输无损公共实体快照。解码后按原有顺序交给游戏读取。未完成协商、地图不适用或版本不匹配时保留原生同步。本项目不修改单位、浮点精度、技能、特效或音效。

## 安装与回退

1. 在游戏 Mod 菜单导入 `mdt-delta-client.jar`，启用并重启。只安装一个版本。
2. 使用匹配的 0.3.0 服务端。旧版 0.1.0、0.2.0 与 0.3.0 不互通，混用时回到原生路径。普通服务器可能收到一次能力探测。
3. 要回退，禁用或移除此 Mod 并重启。Android DEX 未提供。

已做隔离网络测试的桌面客户端包括 [Mindustry v160.8](https://github.com/Anuken/Mindustry/releases/tag/v160.8)、[v160.9](https://github.com/Anuken/Mindustry/releases/tag/v160.9) 和 [TinyLake/MindustryX](https://github.com/TinyLake/MindustryX) 的 B513（源码重建）、B516、B517、B518、X39。具体版本与适用条件见[客户端说明](docs/client.md)。测试覆盖混合连接、原生实体读取与回退。没有做完整图形联机或 Android 验收。

## 构建与测试

使用 Python 3.11+、JDK 17 或 21，另备官方 v160.8 桌面 Mindustry.jar。设置 JAVA_HOME，或者将 JDK 的 bin 放入 PATH。Windows 下可用 `py` 代替 `python`。

```sh
python build.py /path/to/Mindustry.jar out
```

构建仅使用 `client/` 和 `common/`，输出 `out/mdt-delta-client.jar`。独立的 FrameTest、ClientModTest 从 `test/mdt/` 编译，包含位图预测、字节还原、原生派发和有限重试。游戏 JAR 和测试类不随产品分发。

本候选版用 Temurin 21.0.13.1+2 构建，客户端 JAR 的 SHA-256 为 `4e587ad9b12ec04892b5a889bdba7f75b488a1ab1a27baef3deb860a07f3e4b9`。
