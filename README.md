# LspLedger

一款面向 Root + LSPosed 用户的**本地优先、100% 离线 AI 识别**的 Android 无感记账应用。  
采用 `yukonga/miuix`（1:1 类 HyperOS / AsteriskNG 丝滑风格）设计，在微信、支付宝完成付款、转账或收红包后自动捕获账单并优雅弹出底部确认窗，**平时不驻留后台、0 内存占用、几乎 0 耗电**。

---

## 核心特性

- **LSPosed 无感捕获（libxposed API 102）**
  - 支持微信（WCDB 数据库 + NetScene 网络收款/转账回调）、支付宝（Sync 同步消息）、云闪付，过滤「待你收款」等未完成状态，避免提前打扰。
  - 平时完全不挂常驻进程与前台通知，通过 Android `ContentProvider` 跨进程按需唤醒。
- **三档端侧离线 AI（100% 本地推理，零隐私上传）**
  - **方案 A · BGE 中文语义模型**（`bge-base-zh-v1.5-int8.onnx`，~98 MB）：冷启动 ~0.16 秒，支持基于你的历史账单和每次确认进行本地增量自学习。
  - **方案 B · Qwen2.5-1.5B-Instruct Q4_0**（~935 MB，**推荐**）：基于 `llama.cpp` + 零拷贝 `mmap` + 磁盘持久化 KV Cache 快照，冷启动 ~1.59 秒，精准识别收支方向、金额、分类与 2~6 字干净商户备注。
  - **方案 C · Qwen2.5-3B-Instruct Q4_0**（~1.85 GB）：准度天花板，陌生商户泛化最强。
  - **1.2 秒抢跑优雅弹窗**：付款完成第 0 秒后台立刻启动本地 AI，第 1.2 秒底部记账窗自然滑出，不抢支付动画、无需干等；用完空闲 2 分钟自动卸载模型释放内存。
- **HyperOS / Miuix 原生质感 UI**
  - 120fps `HorizontalPager` 流畅切换、悬浮胶囊导航栏、适配 HyperOS 底部手势条的贴底弹窗、无底色扁平矢量分类图标、自定义分类与图标管理。
  - 统计页提供月度/年度收支切换、7 日支出趋势柱状图（柱顶标注金额）、带外部指引线的分类占比环形图、全年 12 个月支出分布图。
- **端到端加密 WebDAV 云同步 & 多格式导入导出**
  - 支持坚果云等标准 WebDAV，所有敏感凭据使用 **Android Keystore TEE** 硬件加密存储，备份数据使用 **PBKDF2 (100,000 次) + AES-256-GCM** 端到端加密，强制 HTTPS 与严格主机名校验。
  - 支持「记账即同步」（基于系统 `JobScheduler`，杀后台也不丢同步）、每天/每周定时同步。
  - 原生支持导入 **一木记账 `.xls`**、`.xlsx`、`.csv`（UTF-8 / GBK 自动识别）以及导出通用 CSV。

---

## 端侧 AI 真机实测（Redmi K70 / 骁龙 8 Gen 2）

| 方案 | 模型体积 | 真实冷启动平均 | 热推理平均 | 特点 |
| :--- | :---: | :---: | :---: | :--- |
| **方案 A · BGE** | ~98 MB | **0.16 秒** | 0.008 秒 | 极速冷启动，支持历史账单本地自训练 |
| **方案 B · Qwen2.5-1.5B Q4_0** | ~935 MB | **1.59 秒** | 1.37 秒 | 速度与准度最佳平衡，支持提取干净商户备注 |
| **方案 C · Qwen2.5-3B Q4_0** | ~1.85 GB | **3.26 秒** | 2.93 秒 | 陌生商户泛化最强，支持提取干净商户备注 |

> *所有 `.so` 原生库均已完成 **16 KB ELF 页对齐**，原生兼容 Android 15 / 16 / 17+ 设备。*

---

## 快速上手（首次使用）

安装后首次打开应用会自动进入 **4 步新手引导向导**（随时可在「设置 → 重新打开新手引导向导」重进）：

1. **激活 LSPosed 模块**：在 LSPosed 管理器中启用 `LspLedger`，勾选作用域（微信、支付宝、云闪付），重启对应应用。
2. **授予弹窗与防杀权限**：开启悬浮窗权限，并点击「一键 Root 授权」自动配置省电白名单与 HyperOS 后台弹出界面权限。
3. **一键下载本地 AI 模型**：在引导页或「AI 识别」页选择方案 A / B / C，通过 ModelScope 国内镜像一键下载模型即可开始无感记账。

---

## 从源码构建

### 环境要求
- JDK 17+、Android SDK (API 36+)、Android NDK（CMake 3.22.1+）
- 将 [`llama.cpp`](https://github.com/ggml-org/llama.cpp) 克隆至仓库根目录 `third_party/llama.cpp`（`.gitignore` 已排除该目录）

### 编译 Release APK
```powershell
git clone https://github.com/ggml-org/llama.cpp third_party/llama.cpp
.\gradlew.bat :app:assembleRelease
```
产物位于：`app/build/outputs/apk/release/app-release.apk`。

---

## 隐私与安全说明

- **100% 本地离线**：所有账单数据仅存于本机 SQLite，本地 AI 推理完全不联网。
- **加密同步**：WebDAV 备份在上传前于本地完成 AES-256-GCM 加密，服务端无法读取任何明文账单。
- **最小权限调用**：跨进程入账接口（`BillIngestProvider`）严格校验调用方 UID 白名单（仅允许微信、支付宝、云闪付及本应用自身）。
