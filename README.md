# MDT Delta Client v0.3.0

可选的 Mindustry 桌面 Java Mod。兼容服务器可以按连接传输无损公共实体快照。解码后按原有顺序交给游戏读取。未完成协商、地图不适用或版本不匹配时保留原生同步。本项目不修改单位、浮点精度、技能、特效或音效。

## 安装与回退

1. 在游戏 Mod 菜单导入 `mdt-delta-client.jar`，启用并重启。只安装一个版本。
2. 使用匹配的 0.3.0 服务端。旧版 0.1.0、0.2.0 与 0.3.0 不互通，混用时回到原生路径。普通服务器可能收到一次能力探测。
3. 要回退，禁用或移除此 Mod 并重启。Android DEX 未提供。

本版客户端 JAR 已用 [Mindustry v160.8](https://github.com/Anuken/Mindustry/releases/tag/v160.8)、[v160.9](https://github.com/Anuken/Mindustry/releases/tag/v160.9) 和 [TinyLake/MindustryX](https://github.com/TinyLake/MindustryX) 的 B513（源码重建）、B516、B517、B518、X39 桌面依赖做离线接收测试。具体版本与适用条件见[客户端说明](docs/client.md)。完整图形联机和 Android 尚未验收。

## v0.3.0 更新

- 适配兼容服务器的同步间隔变化。原有实体精度、更新节奏、单位数量和音画逻辑保持不变。
- 遇到短时中断时有限重试。处理当前会话的明确停止通知时，不会因同一时刻的超时再发起重试。
- 仅在协商成功后启用。切图、换队、控制单位变化或迷雾状态会使旧会话失效。

## 构建与测试

使用 Python 3.11+、JDK 17 或 21，另备官方 v160.8 桌面 Mindustry.jar。设置 JAVA_HOME，或者将 JDK 的 bin 放入 PATH。Windows 下可用 `py` 代替 `python`。

```sh
python build.py /path/to/Mindustry.jar out
```

构建仅使用 `client/` 和 `common/`，输出 `out/mdt-delta-client.jar`。独立的 FrameTest、ClientModTest 从 `test/mdt/` 编译，包含位图预测、字节还原、原生派发和有限重试。游戏 JAR 和测试类不随产品分发。

v0.3.0 使用 Temurin 21.0.13.1+2 和官方 v160.8 桌面 JAR（SHA-256 为 `6dd6da921d5021a84823456e05b477ee8de8511990d40de850b37dd0905152f2`）构建。复核字节一致性时请使用相同工具链。

客户端 JAR 的 SHA-256 为 `ad156fb6daa16386e8f3164086d5d2d5edbd3b74b1cff5eaf139147caae4b26a`。
