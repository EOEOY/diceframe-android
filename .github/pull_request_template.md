## 变更摘要

<!-- 简述本次 PR 解决的问题、改动范围及动机 -->

## 改动类型

- [ ] Bug 修复
- [ ] 新功能 / 体验优化
- [ ] 构建 / CI / 工程规范
- [ ] 临时兼容层（已登记退场条件）

## 工程规范自检 Checklist

- [ ] **双仓边界**：确认未在安卓仓分叉或复制主仓 `diceframe/diceframe` 的核心业务/前端代码
- [ ] **稳定契约（Stable Surface）**：如改动 `window.__DF_ANDROID__`、`android_server.py` 入口、`android-manifest.json` 或升级逻辑，已同步更新 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- [ ] **五语国际化**：新增/修改的宿主文案在 `HostStrings.kt` 或 5 份 `strings.xml` 中全部补齐（`zh-CN`/`en`/`ja`/`de`/`ru`），无硬编码 UI 文案
- [ ] **安全与升级**：未破坏回环鉴权、zip-slip 防护、`FileProvider` 最小范围、`filesDir/diceframe_data` 原地升级保留，未提交 `.apk`/密钥/`diceframe_assets.zip`
- [ ] **本地验证**：已通过 `python scripts/check_all.py`（如涉及 Kotlin/Gradle，也已确认编译与单测通过）

## 验证记录

```text
# 粘贴本地测试或真机验证结果
```
