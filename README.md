# MDT Delta Client v0.3.1

可选的 Mindustry 桌面 Java Mod。兼容服务器可以按连接传输无损公共实体快照。解码后按原有顺序交给游戏读取。未完成协商、地图不适用或版本不匹配时保留原生同步。本项目不修改单位、浮点精度、技能、特效或音效。

## 安装与回退

1. 在游戏 Mod 菜单导入 `mdt-delta-client.jar`，启用并重启。只安装一个版本。
2. 使用匹配的 0.3 协议服务端（与 0.3.0 服务端完全互通）。旧版 0.1.0、0.2.0 与 0.3 不互通，混用时回到原生路径。普通服务器可能收到一次能力探测。
3. 要回退，禁用或移除此 Mod 并重启。Android DEX 未提供。

本版客户端 JAR 支持 Mindustry v150 至 v160.9（桌面 Java 版，以及对应版本的 [TinyLake/MindustryX](https://github.com/TinyLake/MindustryX)），已用 [Mindustry v150](https://github.com/Anuken/Mindustry/releases/tag/v150)、[v156.2](https://github.com/Anuken/Mindustry/releases/tag/v156.2)、[v160.8](https://github.com/Anuken/Mindustry/releases/tag/v160.8)、[v160.9](https://github.com/Anuken/Mindustry/releases/tag/v160.9) 以及 MindustryX B509、B513 依赖完成离线接收与加载元数据测试。注意：早期预发布版 v154.2～v155.4 因游戏本身将 `minJavaModGameVersion` 提高至 154 且尚未支持 `legacyCompatible` 字段，会拒绝加载 `minGameVersion` 为 `150` 的 Java Mod；v150～v154.0 与 v156～v160.9（含全部 v8 正式版）均不受影响。具体版本与适用条件见[客户端说明](docs/client.md)。完整图形联机和 Android 尚未验收。

## v0.3.1 更新

- 核心无损同步协议、帧编解码、会话状态机与校验逻辑保持不变，继续兼容 0.3.0 服务端。
- 向下兼容至 Mindustry v150 并适配 v160.9：`mod.json` 调整为 `minGameVersion: "150"` 与 `legacyCompatible: true`，移除对 `160.8/160.9` 和少数 MindustryX 版本号的硬编码限制。
- 改为启动时校验 `Net`、`NetClient`、`Call` 原生接口与字段签名，并在检测到 MindustryX 时按能力探测回放/录制与跨协议兼容状态（兼容尚未引入 `mockProtocol` 的早期 MindustryX 构建）；任一接口不兼容时自动回退原生同步。

## v0.3.0 更新

- 适配兼容服务器的同步间隔变化。原有实体精度、更新节奏、单位数量和音画逻辑保持不变。
- 遇到短时中断时有限重试。处理当前会话的明确停止通知时，不会因同一时刻的超时再发起重试。
- 仅在协商成功后启用。切图、换队、控制单位变化或迷雾状态会使旧会话失效。

## 构建与测试

使用 Python 3.11+、JDK 17 或 21，另备官方 v150～v160.9 桌面 Mindustry.jar（推荐 v160.9）。设置 JAVA_HOME，或者将 JDK 的 bin 放入 PATH。Windows 下可用 `py` 代替 `python`。

```sh
python build.py /path/to/Mindustry.jar out
```

构建仅使用 `client/` 和 `common/`，输出 `out/mdt-delta-client.jar`。独立的 FrameTest、ClientModTest 从 `test/mdt/` 编译，包含位图预测、字节还原、原生派发、版本门禁与有限重试。游戏 JAR 和测试类不随产品分发。

v0.3.1 使用 Temurin 17.0.7+7 和官方 v160.9 桌面 JAR（SHA-256 为 `6ba1e7d9464d212eba7b1aa1808a1812b9924c0be766faa4a54a2f1511fb31a1`）构建，使用官方 v150 桌面 JAR 构建产物逐字节一致。

客户端 JAR（33,352 字节）的 SHA-256 为 `a0276acd5a339e26ef54177ece67298f958f2169e644435b1a735f9460d3b56b`。
