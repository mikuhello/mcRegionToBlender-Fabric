# MC Region to Blender

<img width="100%" height="100%" alt="awa" src="https://github.com/user-attachments/assets/91f1c842-d35a-4067-8e68-194dbc7a2650" />

Minecraft Java 26.3 的 Fabric 客户端模组，作者 **ra1nyxin**。

## 安装与使用

1. 安装 Minecraft 26.3、Fabric Loader 0.20.1 或更新版，以及适配 26.3 的 Fabric API（本项目使用 0.170.0）。
2. 把模组 JAR 放进客户端的 `mods` 文件夹。单人、多人与原版服务器均可使用，无需 OP 或服务端插件。
3. 执行 `/getregion`（默认 8 区块）或 `/getregion r 4`（半径 4 区块）。支持 0 和小数半径。每区块等于 16 格。
4. 在 Blender 中选择 **文件 → 导入 → glTF 2.0**，打开聊天栏提示的目录里的 `region.glb`。大场景可能生成多个 GLB，将各部分导入同一场景即可。

球心固定为执行命令时玩家脚底的位置。球面以方块中心判定，选中的方块保留完整几何。缺失或无法读取的区块按空气处理。客户端只能采集服务器已发送的数据。多人服务器上运行中的世界可能在逐区段采集期间变化。

GLB 内嵌贴图，场景原点为球心。坐标经 Blender 自动转换后，东为 +X，北为 +Y，上为 +Z。区段中的方块状态同时保存为同目录的 `blocks.jsonl.gz`。首行给出球心、维度和半径，之后每行有区段坐标、状态调色板和扁平的索引对。位置索引为 `(localY << 8) | (localZ << 4) | localX`。缺失坐标默认为空气。

方块使用游戏烘焙模型，流体使用游戏流体几何。箱子等使用图集模型的方块实体会导出当前模型。动画贴图使用一个静态帧。告示牌文字、部分特殊方块实体的渲染效果和动态内容可能无法完整导出，聊天栏会报告遗漏和渲染异常的数量。

## 构建

使用 JDK 25。Windows 下执行 `./gradlew.bat build`，或者在 Linux 上执行 `./gradlew build`。可安装 JAR 位于 `build/libs`。集成测试入口为 `runClientGameTest`。

## GitHub 预发布

推送后，GitHub Actions 会编译所有数字命名的版本分支（例如 262 和 263）。全部 JAR 构建成功后，工作流创建一个带随机标签的预发布，然后清理上一版 Release 和它的自动标签。安装时在 [Releases](https://github.com/mikuhello/mcRegionToBlender-Fabric/releases) 中选择与 Minecraft 版本对应的 JAR。
