<p align="center">
  <img src="docs/icon.png" width="110" alt="安卓vivo手表非Apple Watch全天候低功耗录音与 AI 总结" />
</p>

<h1 align="center">声记 · 非 Apple Watch 全天候低功耗录音 & AI 自动总结</h1>

<p align="center">
  <b>专为 Android / Wear OS / ColorOS Watch 智能手表打造的无感全天候录音 + 自动同步 Mac + AI Agent 转文字总结入库 Obsidian 完整开源方案</b>
</p>

<p align="center">
  无需手动点录音键 · 仅 <b>65 KB</b> 纯原生手表 APK · 四级梯度退避省电算法 · 仅 Wi-Fi 双重备份 · 多模态 AI 自动起名总结写入 Obsidian
</p>

---

## 🎯 适用设备（非 Apple Watch 智能手表全覆盖）

只要你的智能手表底层运行 **Android 10+ (API 29+)**、**Wear OS** 或支持 **ADB 侧载安装 APK**，理论上均可直接安装使用：

| 品牌 | 适配 / 理论兼容机型 | 系统 | 状态 |
| :--- | :--- | :--- | :--- |
| **OPPO** | **OPPO Watch X**（一代/二代）、OPPO Watch 4 Pro、OPPO Watch 3 / 3 Pro | ColorOS Watch / Wear OS | ✅ **实机深度验证** (`OWW231`, Android 11, `armeabi-v7a`) |
| **一加 (OnePlus)** | **OnePlus Watch 2**、OnePlus Watch 2R、OnePlus Watch 3 | Wear OS / 双芯架构 | 🟢 同平台架构高度兼容 |
| **三星 (Samsung)** | **Samsung Galaxy Watch 4 / 5 / 6 / 7 / Ultra** | Wear OS | 🟢 标准 Wear OS 兼容 |
| **小米 (Xiaomi)** | **Xiaomi Watch 2**、Xiaomi Watch 2 Pro、小米手表（Wear OS 版） | Wear OS | 🟢 标准 Wear OS 兼容 |
| **Google** | **Google Pixel Watch 1 / 2 / 3** | Wear OS | 🟢 标准 Wear OS 兼容 |
| **出门问问 (Mobvoi)** | **TicWatch Pro 5**、TicWatch Atlas、TicWatch E3 | Wear OS | 🟢 标准 Wear OS 兼容 |
| **华为 (Huawei)** | Huawei Watch 3 / 3 Pro、Huawei Watch 4 / 4 Pro（支持侧载 Android APK 的机型） | HarmonyOS | 🟡 兼容 Android APK 机型可用 |
| **其他安卓表** | 华强北全安卓手表、华米/小天才/各类 AOSP Android 10+ 手表 | Android / AOSP | 🟢 标准 Android 兼容 |

> **为什么专门针对非 Apple Watch？**  
> 相比动辄数百元的独立 AI 录音硬件（Plaud / Limitless / 录音胸针），许多 Android/Wear OS 全智能手表本身就拥有 **32GB 大存储 + 硬件 AAC 编码 + Wi-Fi + 传感器**，只是缺少一套真正考虑 **500mAh 小电池功耗** 的无感全天候录音与 AI 笔记闭环。

---

## 🧠 端到端全自动工作流

```text
[非 Apple Watch 智能手表 · 声记 v0.2]
  ├── 1. 四级梯度退避监听 (10s → 30s → 1m → 5m) + 仅人声频段 (300-3400Hz FFT) 唤醒
  ├── 2. 检测到人声 → 16kHz 硬件 AAC 录制 .mp4（最低录10s，连续10s无人声回监听）
  ├── 3. 充电/离腕照常运行；仅夜间睡眠态（时段+无体动+环境全黑）自动暂停
  ├── 4. 本地仓库：点击试听 + 清晰显示「● 已同步Mac / ○ 待同步」+ 双重备份不删原件
  ├── 5. 超过 10 天存在未同步录音 → 手表本地震动通知提醒
  └── 6. 仅连接 Wi-Fi 时（绝不走 eSIM）：mDNS 自动发现 Mac → 自动批量上传 .mp4
                │
                ▼ (局域网 Wi-Fi 校验上传，落盘后回传确认)
[Mac 后台常驻接收中枢 (macOS launchd 开机自启)]
  ├── 1. 永久备份原始 .mp4 至 ~/WatchVoiceMemo/audio/（与手表双重备份）
  ├── 2. 自动转轻量 .mp3 放入待处理队列 ~/WatchVoiceMemo/queue/
  ├── 3. 若 Antigravity 未运行，后台静默自启动（open -ga Antigravity）
  └── 4. Antigravity 事件门控即时触发（queue_gate.sh，有新录音约 1 分钟内自动触发，无录音零空转）：
          ├── 先通听全部新同步片段，综合时间间隔与语义判断是否为同一场连续对话
          ├── 同一场对话被停顿切分为多段时，自动用 ffmpeg 无损合并为 1 份完整 .mp4（原始分片仍保留）
          ├── 按“一场对话 = 一篇笔记”自动起中文标题，写入 Obsidian（含摘要、要点、待办、脉络/转写）
          └── iCloud 自动同步到 iPhone / iPad Obsidian + 可选 Bark 通知手机
```

---

## ⚡ 核心低功耗算法设计（为 500mAh 手表电池量身定制）

普通录音 App 在智能手表上开后台，因为死抓着 `WakeLock` 和麦克风，往往 5~7 小时就掉完电。本项目采用了 **5 重嵌入式级省电策略**：

1. **四级梯度退避状态机（双引擎防 ColorOS `BmPowerManager` 拦截 + 进程重启自恢复）**
   * 每次唤醒只开麦听 **1.5 秒**（参考语言学论文 *Stivers et al., 2009 PNAS* & *Heldner & Edlund, 2010*：人类正常对话换人停顿仅 0.2~0.5 秒，1.5 秒窗口既极省电又不会在对话间隙扑空）；
   * 休眠间隙**彻底关闭麦克风并释放 `WakeLock`**，采用 **主线程精准定时器 + 非唤醒 `AlarmManager.ELAPSED_REALTIME` 兜底**，避开 ColorOS Watch 息屏拦截第三方唤醒闹钟导致的断链问题：
     * `L1 · 10 秒档` → 连续 **12 次**（2 分钟）无人声 → 降级 `L2`
     * `L2 · 30 秒档` → 连续 **4 次**（2 分钟）无人声 → 降级 `L3`
     * `L3 · 1 分钟档` → 连续 **5 次**（5 分钟）无人声 → 降级 `L4`
     * `L4 · 5 分钟谷底` → 保持 5 分钟一次超低频嗅探
   * **精准提档**：只有真正保存有效录音才重置回 `L1 (10s)`；偶发咳嗽/翻书等极短误触被丢弃时**不打断退避**，继续顺利降至 5 分钟谷底。
2. **双采样率 + 人声频段 FFT 过滤白噪音**
   * 嗅探期只用 **`8 kHz`** 采样（算力与数据量减半），通过纯 Java Radix-2 FFT 计算 **300Hz–3400Hz 人声核心频段能量比 + 频谱平坦度 + 过零率 + 动态底噪**，有效屏蔽空调、风扇、车流白噪音；
   * 触发录音后自动切换 **`16 kHz` 硬件 AAC 编码**（24kbps，1 小时仅约 10 MB）。
3. **硬件计步器精准提档 & 充电锁高敏**
   * 处于 `L2~L4` 深度退避时，使用硬件批处理计步器 `Step_Sensor`（`TYPE_STEP_COUNTER`）：只有检测到你**实际走动 ≥ 15 步**（起身离开座位）才瞬间提回 `10 秒档`；在图书馆/工位坐着敲键盘、写字、翻书、抬腕均不打断退避；
   * 充电时自动锁定 `10 秒档` 不降频；
   * 极短误触自动过滤：录音结束时若有效人声累计不足 2.5 秒自动丢弃，不污染仓库。
4. **仅睡眠态暂停**
   * 充电、摘表放桌上照常监听；仅在夜间时段（`23:30–07:30`，主屏可一键开关）且连续 30 分钟无体动 + 环境全黑时自动暂停，早上体动或亮屏瞬间恢复。
5. **息屏零 IPC + 实测电量百分比统计**
   * 黑屏时后台全天候照常运行，仅停止向前台发送 UI 动画刷新广播；
   * 主屏底部直接对照手表系统电量显示真实耗电（如 `运行4.2h · 耗电11% (2.6%/h)`），方便实测调优。

---

## 🚀 快速部署教程

### 第一步：手表端安装「声记」APK

1. 前往本仓库 **[Releases 页面](https://github.com/zazenyan/wear-all-day-ai-recorder/releases/latest)** 下载通用安装包 `watch-memo-v0.2.3.apk`（也可按下方说明自行编译）。
2. 手表开启开发者选项与 USB / 无线 ADB 调试后，在电脑执行：
   ```bash
   # 安装 APK
   adb install -r watch-memo-v0.2.3.apk

   # 授予麦克风与计步器权限 & 加入电池优化白名单（防止系统杀后台）
   adb shell pm grant com.watchmemo.recorder android.permission.RECORD_AUDIO
   adb shell pm grant com.watchmemo.recorder android.permission.ACTIVITY_RECOGNITION
   adb shell dumpsys deviceidle whitelist +com.watchmemo.recorder

   # 打开手表 App（可选预填 Mac 局域网 IP 作为 mDNS 之外的兜底地址）
   adb shell am start -n com.watchmemo.recorder/.MainActivity --es mac_host 你的Mac局域网IP --ei mac_port 8765
   ```

### 第二步：Mac 端一键部署开机自启接收中枢

确保 Mac 已安装 `ffmpeg`（`brew install ffmpeg`），然后克隆仓库并运行一键安装脚本：

```bash
git clone https://github.com/zazenyan/wear-all-day-ai-recorder.git
cd wear-all-day-ai-recorder

# 一键部署到 ~/WatchVoiceMemo 并注册 macOS launchd 开机自启
bash mac-hub/install.sh
```

执行后你的 Mac 会自动：
* 在 `8765` 端口启动局域网接收服务；
* 通过 macOS `dns-sd` 广播 `_watchmemo._tcp`（路由器换 IP 手表也能自动发现 Mac）；
* 收到新 `.mp4` 后永久归档到 `~/WatchVoiceMemo/audio/` 并生成待转写 `.mp3` 队列到 `~/WatchVoiceMemo/queue/`。

> *(可选)* 如果希望每篇笔记生成后顺手推送一条提醒到 iPhone，可把你的 [Bark](https://github.com/Finb/Bark) 地址写入 `~/WatchVoiceMemo/bark_url.txt`。

### 第三步：配置 AI Agent 即时触发转文字 & 连续对话合并写入 Obsidian

本仓库在 [`mac-hub/antigravity-automation.example.json`](mac-hub/antigravity-automation.example.json) 提供了开箱即用的 **Antigravity 事件门控自动化模板**：
* 通过 `queue_gate.sh` 做本地零消耗门控（队列为空时直接静默退出，绝不创建“暂无新录音”的空对话；收到手表新录音并防抖 15 秒等待多段批量传完后，约 1 分钟内自动拉起 Agent）；
* **连续对话智能合并**：先通听本批次全部音频，若一次通话/聊天因停顿被录成 2~3 个文件，先调用 `merge_audio.py` 无损拼接为 1 份 `.mp4`（存档在 `~/WatchVoiceMemo/merged/`），再按**实际对话内容**合并写成 1 篇连贯的 Obsidian `.md` 笔记，最后调用 `mark_done.py` 标记完成并发送可选 Bark 提醒。

* 你也可以轻松把 `~/WatchVoiceMemo/queue/` 对接到 **Codex CLI**、**Whisper / FunASR** 或你自己的任意 LLM 工作流！

---

## 🛠️ 从源码编译手表 APK（无需 Gradle，2 秒出包）

只要本机有 **JDK 11+** 与 **Android SDK**（Android Studio 自带即可）：

```bash
bash build.sh
# 生成产物：build/apk/watch-memo-v0.2.3.apk
```

---

## 📂 项目结构

```text
.
├── app/src/main/
│   ├── AndroidManifest.xml
│   ├── java/com/watchmemo/recorder/
│   │   ├── MainActivity.java           # 圆屏极简主界面与电量百分比统计
│   │   ├── VaultActivity.java          # 录音仓库（试听 / 同步状态标记 / 手动同步）
│   │   ├── MonitorService.java         # 四级梯度退避状态机、睡眠暂停与 16kHz 录音
│   │   ├── VoiceBandVad.java           # 8kHz/16kHz 人声频段 FFT VAD（过滤白噪音）
│   │   ├── Mp4AudioWriter.java         # 硬件 MediaCodec AAC -> 标准 MP4 封装
│   │   ├── MacAutoSyncManager.java     # 仅 Wi-Fi mDNS 自动同步 & 10天未同步提醒
│   │   ├── AlarmReceiver.java          # AlarmManager 精准唤醒接收器
│   │   └── StorageHelper.java          # 本地存储与同步状态管理
│   └── res/mipmap-xxhdpi/              # 极简绿线耳朵圆形应用图标
├── mac-hub/
│   ├── receiver.py                     # Mac 局域网接收端 + mDNS 广播 + 自动拉起 Agent
│   ├── queue_gate.sh                   # 本地零消耗队列门控脚本（15秒防抖 + 防重入锁，无录音不建空对话）
│   ├── list_queue.py                   # 队列查询脚本（含时间排序与相邻间隔计算）
│   ├── merge_audio.py                  # 连续对话无损拼接为单份 .mp4（ffmpeg concat）
│   ├── mark_done.py                    # 批量标记完成 + 可选 Bark 通知
│   ├── install.sh                      # macOS launchd 一键安装脚本
│   ├── com.watchmemo.machub.plist      # launchd 服务配置模板
│   └── antigravity-automation.example.json  # Antigravity 事件门控转笔记配置模板
├── docs/icon.png                       # 应用图标预览
├── MakeIcon.java                       # 纯 Java 图标生成脚本
├── build.sh                            # 无 Gradle 极速编译脚本
└── LICENSE                             # MIT 协议
```

---

## 📄 开源协议

基于 [MIT License](LICENSE) 开源。如果你也在用非 Apple Watch 智能手表探索 AI 日常记忆与个人第二大脑，欢迎 Star ⭐、Fork 或提交 Issue / PR！
