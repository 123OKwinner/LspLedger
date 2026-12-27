# LspLedger

一个自用的 Android Root + LSPosed 自动记账应用，支持本地离线 AI 识别账单。

## 主要功能

- **自动捕获账单**：通过 LSPosed（libxposed API 102）Hook 微信、支付宝、云闪付的交易消息，过滤未完成的“待收款”提示。平时不常驻后台，付款时按需拉起。
- **本地离线 AI 分类**：账单文本在手机本地识别收支方向、金额、分类和简短商户备注，不上传云端。支持 3 档模型切换，空闲 2 分钟自动卸载释放内存：
  - **方案 A · BGE**（`bge-base-zh-v1.5-int8.onnx`，约 98 MB）：冷启动约 0.16 秒，支持根据历史账单和手动修改进行本地自学习。
  - **方案 B · Qwen2.5-1.5B Q4_0**（约 935 MB）：基于 `llama.cpp`，冷启动约 1.6 秒，日常均衡使用。
  - **方案 C · Qwen2.5-3B Q4_0**（约 1.85 GB）：冷启动约 3.3 秒，陌生商户泛化更好。
- **两种入账方式**：可在设置中切换「手动弹窗确认」或「全自动记账（仅弹 Toast 提示）」。
- **账单导入导出与同步**：
  - 支持导入一木记账 `.xls`、`.xlsx`、`.csv`（UTF-8/GBK），支持导出 CSV。
  - 支持 WebDAV 同步（如坚果云），账号密码使用 Android Keystore 加密保存，备份文件本地 AES-256-GCM 加密后上传，支持手动、记账即同步、每天/每周同步。
- **诊断日志脱敏**：设置页可复制脱敏后的运行日志，自动打码微信号、昵称、手机号、金额、单号和密钥，方便排查问题。

## 使用步骤

安装后首次打开会进入 4 步引导（也可随时在「设置 → 重新打开新手引导向导」中查看）：

1. 在 LSPosed 管理器中启用 `LspLedger`，勾选微信 / 支付宝 / 云闪付并重启对应应用。
2. 授予悬浮窗权限，并执行一键 Root 后台防杀与后台弹窗授权。
3. 选择并下载一个本地离线 AI 模型（默认走 ModelScope 镜像）。
4. 选择「手动弹窗确认」或「全自动记账 (Toast)」即可使用。

## 本地编译

环境要求：JDK 17+、Android SDK (API 36+)、Android NDK（CMake 3.22.1+）。

```powershell
git clone https://github.com/ggml-org/llama.cpp third_party/llama.cpp
.\gradlew.bat :app:assembleRelease
```

生成的 APK 位于 `app/build/outputs/apk/release/app-release.apk`。
