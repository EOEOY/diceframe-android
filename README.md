# DiceFrame Android (Experimental Full-Stack Port)

实验性探索项目：将完整 **DiceFrame**（Python `aiohttp` 权威后端 + `frontend-v3` 静态前端）直接嵌入到 Android 单机 APK 中运行，并兼容“连接远端 DiceFrame 服务器”模式，探索彻底消除“独立原生安卓客户端反复对齐主仓”维护成本的可行性。

> 当前为 `EOEOY` 名下实验仓库，**零侵入 `diceframe` 主仓**。

## 架构概览

```text
Android App (Kotlin 薄壳，不含任何游戏业务)
├─ MainActivity        WebView 承载 static-v3 + 返回键 / 文件选择 / 下载 / 麦克风权限 / 本机与远端切换
├─ DiceFrameService    Foreground Service 前台保活 + 资产解压 + 启动/停止嵌入式 Python 后端
└─ Chaquopy 17+ (Python 3.13 / arm64-v8a)
    └─ android_server.py  复用主仓 src/webui/* 在后台线程跑 aiohttp (127.0.0.1:随机端口)
```

## 单向同步原则

本仓库**绝不保存** `diceframe` 主仓源码副本（全部在 `.gitignore` 中忽略）：
- 本地开发运行 `python scripts/sync_core.py --source ../diceframe` 同步 `src/` 并打包 `diceframe_assets.zip`（含 `prompts/`、`templates/`、`legal/`、`static-v3/`、`static-shared/`）。
- GitHub Actions 自动拉取 `diceframe/diceframe` 指定分支/标签，构建 `frontend-v3`、交叉编译 `pydantic-core` Android wheel，并打出可安装 Debug APK 上传到 Workflow Artifacts。

## 本地快速验证（无需 Android SDK）

在 PC 上即可验证嵌入式后端启动适配器与相邻 `../diceframe` 的兼容性：

```bash
python scripts/test_embedded_local.py --source ../diceframe
```

## 移动端运行限制说明

- **完整保留**：内置规则（D&D 2024 / CoC / Freeform 等）、世界书、长期记忆（词法检索 + 远端 Embedding）、存档迁移、AI GM / AI 托管 / AI 助手、像素小镇、3D 骰子、声明型插件（内容包/模组/主题）、`edge-tts` 与远端 TTS/ASR/生图、WebRTC P2P 联机。
- **沙箱受限关闭**：依赖子进程的外部插件 / stdio 规则进程、本地 TTS 下载器、cloudflared 隧道、桌面自更新器、本地 `onnxruntime` 推理。
