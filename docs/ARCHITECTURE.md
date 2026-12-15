# 火花管家（Spark Keeper Android）技术架构与设计思路文档

> 适用范围：`douyin-spark-keeper` 纯原生 Android 个人开源版（Kotlin + Jetpack Compose，MIT License）。

---

## 1. 背景与设计目标

传统的抖音续火花自动化方案通常存在三类痛点：

1. **部署门槛高**：需要云服务器、数据库、Node.js 或 Termux 代理出口，普通用户难以搭建。
2. **隐私风险大**：把账号 Cookie 或登录凭据托管到陌生服务器，存在泄露风险。
3. **无障碍模拟点击体验差**：需要亮屏解锁、占用屏幕、易受 UI 改版影响，且耗电明显。

**火花管家 Android 个人版**的目标是将整套核心能力无损下沉为**单机本地 APK**：

- **零服务器、零 Termux**：直接运行在用户自己的手机上，天然使用手机移动网络或家庭宽带出口。
- **零无障碍模拟、零 Root**：全程基于抖音网页版原生 HTTPS/Protobuf 接口通信，不模拟点屏、不劫持操作。
- **零常驻后台、极致省电**：平时完全休眠，仅在每日设定时段通过系统闹钟唤醒几十秒，发完即退。
- **硬件级隐私加密 + 克制安全底线**：凭据仅经 Android Keystore 加密存于本机，代码层硬性限定仅向已有火花/恢复期会话发送且每日每人最多 1 条。

---

## 2. 整体系统架构

```mermaid
flowchart TD
    UI["Jetpack Compose UI (首页/好友/计划/保活/记录)"] --> VM["SparkViewModel (MVVM + StateFlow)"]
    VM --> Repo["SparkRepository (业务编排与互斥锁)"]
    UI -.-> LoginWV["LoginWebViewScreen (交互式桌面版登录)"]
    LoginWV -->|"Cookie + localStorage 密钥"| Repo

    Repo --> KeyStore["LocalSecretStore (Android Keystore AES-256-GCM)"]
    Repo --> Room["SparkDatabase (Room: 好友/每日防重/日志)"]
    Repo --> DS["SettingsStore (DataStore: 定时与自定义文案)"]
    Repo --> IM["DouyinImClient (OkHttp + WireProtobuf + TicketSigner)"]
    Repo --> Signer["IdentityTokenRefresher (离屏离线沙箱 WebView)"]

    Alarm["Android AlarmManager"] --> Receiver["SparkAlarmReceiver (定时/开机/时区变更)"]
    Receiver --> Service["SparkSendService (dataSync 短时前台服务)"]
    Service --> Repo
    Service --> Notif["NotificationHelper (静默进度与摘要 / 异常提醒)"]
```

### 技术栈总览

| 层次 | 选型 | 选用理由 |
| --- | --- | --- |
| 语言与 UI | Kotlin 2.0 + Jetpack Compose + Material 3 | 纯原生体验、包体轻量、声明式状态驱动、无跨平台桥接开销 |
| 异步与状态 | Kotlin Coroutines + StateFlow + Mutex | 结构化并发，天然防手动/定时并发重入 |
| 网络层 | OkHttp 4 | 稳定轻量、精细控制 Header/Cookie/超时，避免隐式重定向 |
| 协议编解码 | 自研 `WireProtobuf`（~150 行） | 替代体积庞大的 `protobuf-java`，支持未知字段与 8MB 安全上限 |
| 密码学 | Android/Java 原生 JCA + 自研 HKDF | 零第三方加密库依赖，支持 P-256 ECDH / ECDSA / HKDF / HMAC-SHA256 |
| 凭据存储 | Android Keystore (`AES/GCM/NoPadding`) | 硬件级 TEE/StrongBox 密钥保护，凭据不明文落盘、禁云备份 |
| 结构化存储 | Room (SQLite) + DataStore Preferences | 原子唯一键保障每日防重额度，轻量偏好配置持久化 |
| 后台调度 | `AlarmManager` + 短时 `ForegroundService` | 平时零常驻进程，定时点准时唤醒，发完立刻 `stopSelf()` |
| 持续集成 | Gradle 8.7 + KSP + GitHub Actions | 每次提交自动运行 JVM 单元测试并构建 APK |

---

## 3. 核心业务流程与关键技术拆解

### 3.1 交互式 WebView 登录与凭据提取

对应源码：`ui/LoginWebViewScreen.kt`、`douyin/WebViewCredentialExtractor.kt`

单手机扫码存在“扫自己屏幕不便”以及触发 2046 滑块二次验证无法处理的痛点。App 采用内嵌桌面版 `WebView` 彻底解决：

1. **桌面 UA 与背景视频拦截**：设置桌面 Chrome User-Agent 打开 `https://www.douyin.com/user/self`；在 `shouldInterceptRequest` 中拦截 `.mp4` / `.m3u8` / `.flv` / `douyinvod.com` 等推荐视频流，避免背景自动播放视频造成卡顿和出声。
2. **自然过风控**：用户可使用手机号验证码、密码或扫码登录；触发滑块或短信安全验证时直接在屏幕中完成。
3. **自动提取与校验**：
   - 轮询 `CookieManager` 获取 `sessionid` / `sessionid_ss` / `sid_tt`。
   - 检测到登录 Cookie 但缺少签名凭据时，自动跳转至 `https://www.douyin.com/chat`，促使抖音前端在 `localStorage` 中生成并写入：
     - `user_info`（UID、昵称）
     - `security-sdk/s_sdk_sign_data_key/web_protect`（`ticket`、`ts_sign`、`client_cert`）
     - `security-sdk/s_sdk_crypt_sdk`（P-256 `ec_privateKey`）
     - `security-sdk/s_sdk_server_cert_key`（`cert`）
   - 通过 `evaluateJavascript` 提取并多层解包 JSON 后，立即调用 `DouyinImClient.health()` 验证账号可读，并初始化一次 `identity_security_token`，校验全部通过后才加密保存并销毁 WebView。

---

### 3.2 离线沙箱 WebView 静默刷新身份令牌（替代 Node.js）

对应源码：`douyin/IdentityTokenRefresher.kt`

抖音 IM 发信需要一个 15 分钟有效期的 `identity_security_token`，而获取该令牌的 `/passport/safe/get_identity_security_token/` 接口要求 URL 携带由官方前端安全脚本计算出的 `a_bogus` 参数。

为了在手机上不引入 Node.js 运行时，同时又不加载沉重的网页，本项目设计了**离线沙箱离屏 WebView 签名机制**：

```mermaid
sequenceDiagram
    participant Repo as SparkRepository
    participant Ref as IdentityTokenRefresher
    participant WV as 离屏离线 WebView
    participant DY as 抖音服务端

    Repo->>Ref: 令牌缺失或超过 14 分钟，触发刷新
    Ref->>DY: POST /passport/ticket_guard/get_client_cert/
    DY-->>Ref: 返回最新 server_cert 与 ticket 数据
    Ref->>Ref: 校验本地缓存的两个官方 JS 文件 SHA-256 哈希
    Ref->>WV: 加载离线 HTML + 两个 JS，封死全部外网请求
    WV->>WV: 初始化 bdms，Hook window.fetch 计算 a_bogus
    WV-->>Ref: JavascriptInterface 回传带 a_bogus 的签名 URL
    Ref->>WV: 立即 destroy() 销毁释放内存
    Ref->>DY: OkHttp GET get_identity_security_token (Cookie + ticket_headers)
    DY-->>Ref: 返回最新 identity_security_token 与 device_id
    Ref-->>Repo: 加密持久化新会话
```

关键安全设计：
- **资产完整性钉死（Pinning）**：仅执行两个经过 SHA-256 哈希核验的官方公开脚本（`webmssdk.es5.js` 和 `bdms.1.0.1.19-fix.01.js`），哈希不匹配立即中止。
- **网络完全隔离**：离屏 WebView 的 `shouldInterceptRequest` 拦截一切对外网络请求，仅作纯本地 JS 计算，且不向其中传入敏感登录 Cookie（仅传少量匿名 Cookie）。
- **严格校验与即用即毁**：校验回传 URL 的 scheme/host/path/`a_bogus` 合法性后，立即销毁 WebView 实例，单次耗时约 1–2 秒。

---

### 3.3 纯原生密码学与极简 Protobuf IM 协议

对应源码：`douyin/WireProtobuf.kt`、`douyin/TicketSigner.kt`、`douyin/DouyinImClient.kt`

#### 极简 Protobuf 编解码（`WireProtobuf`）
- 直接按 Protobuf 二进制线格式（Wire Type 0/1/2/5）实现编解码，无符号 64 位 varint 移位避免符号扩展错误。
- 内置 8 MB 报文上限与 100,000 字段上限保护，防止异常报文导致 OOM。

#### 核心 IM 指令集
| Cmd | 路径 | 用途 |
| --- | --- | --- |
| `203` | `/v2/message/get_by_user_init` | 校验登录态有效性与服务端确认 UID |
| `2043` | `/v1/message/get_message_by_init` | 分页枚举全部已有私聊（`kind=1`）和群聊（`kind=2`），带防循环分页游标检测 |
| `610` | `/v2/conversation/get_info_list` | 发送前实时核验成员身份、火花/恢复期窗口，并拉取最新会话 `ticket` |
| `100` | `/v1/message/send` | 发送文本消息并解析服务端回执（`server_id`、`status`、`check_code`、`echoed`） |
| `301` | `/v1/message/get_by_conversation` | 网络超时导致回执不确定时，按 `client_message_id` 核对历史记录，绝不盲目重发 |

#### 纯 JCA 密码学签名（`TicketSigner`）
- **票据签名（`bd-ticket-guard-*`）**：
  - `sign_type = "1"`（`client_cert` 为 `pub.` 公钥格式）：对客户端 P-256 私钥与服务端公钥执行 `ECDH` 密钥协商 → 自研 RFC 5869 `HKDF-SHA256` 派生 32 字节密钥 → `HMAC-SHA256("ticket=...&path=...&timestamp=...")`。
  - `sign_type = "0"`（证书模式）：使用 `SHA256withECDSA` 直接签名。
- **Passport 日签（`requestSignature`）**：按 UTC 当日正午时间戳派生 `HKDF-SHA256` 密钥生成 `x-tt-passport-aid-sign`，计算前 10 个有序参数与 body 的 SHA-256 `sign`，并用字节 XOR 5 十六进制编码生成 `qs`。

---

### 3.4 硬件级本地加密与防滥用安全底线

对应源码：`data/LocalSecretStore.kt`、`data/SparkDatabase.kt`、`data/SparkRepository.kt`

#### 1. 隐私与凭据保护
- **Android Keystore AES-256-GCM**：在硬件隔离密钥库中生成 `spark_keeper_session_aes256_gcm` 密钥，每次写入生成随机 12 字节 IV，采用 `tmp -> rename` 原子写方式保存至应用私有目录 `douyin_session.enc`。
- **禁止备份导出**：`AndroidManifest.xml` 明确配置 `android:allowBackup="false"`，配合 `backup_rules.xml` 和 `data_extraction_rules.xml` 彻底禁止云备份和换机迁移导出凭据。
- **解绑彻底清理**：解绑时同时删除加密文件、清空当前账号的好友缓存、清空 `CookieManager` 与 `WebStorage`，并自动取消后续定时任务。

#### 2. 两条不可绕过的开源防滥用底线
为防止开源工具被滥用于陌生人骚扰或垃圾群发，代码层强制固化两条底线：

1. **仅限已有火花或平台恢复期会话**：
   - 解析会话扩展字段 `a:consecutive_chat_data` 中的 `flame_infos`，仅允许当前时间落于有效期窗口内且状态为活跃（`state=1/2`）或平台恢复期（`state=3`）、且未关闭火花开关或封禁的会话。
   - UI 禁止勾选无火花会话；每次实际发信前 1 秒还会实时调用 `cmd 610` 二次核验，一旦发现火花已熄灭或已退群立即跳过并取消本地勾选。
2. **同一会话每日最多发送 1 条**：
   - Room 建立独立的 `daily_quotas` 表，以 `(accountUid, friendUid, runDate)`（`Asia/Shanghai` 自然日）作为复合主键。
   - 发送前调用 `@Insert(onConflict = IGNORE)` 原子抢占当日唯一额度，若返回 `-1L` 则直接跳过。
   - 手动发送与定时发送共用同一额度；清空发送日志、修改发送计划或解绑重绑均**不会**重置 `daily_quotas`。

#### 3. 稳健的发送容错与防风控节奏
- 多人发送之间随机穿插 **12–22 秒** 礼貌间隔。
- 遇到 401/403 鉴权失效、429 限流、2046 二次验证时，立即中止本轮并推送异常提醒。
- 遇到写后超时等不确定网络错误（`uncertain=true`）时，延迟 1.5 秒调用 `cmd 301` 核对会话历史确认真实送达状态，避免重复发消息。

---

### 3.5 零常驻省电定时、国产 ROM 保活与静默通知

对应源码：`scheduler/SparkScheduler.kt`、`scheduler/SparkAlarmReceiver.kt`、`scheduler/SparkSendService.kt`、`scheduler/AutoStartHelper.kt`、`scheduler/NotificationHelper.kt`、`ui/KeepAliveScreen.kt`

- **平时零常驻、极低耗电**：
  - 不创建任何常驻后台 Service、不做轮询、不维持长连接。
  - 通过 `AlarmManager.setExactAndAllowWhileIdle`（无精确闹钟权限时降级 `setAndAllowWhileIdle`）预约下一次唤醒；时间点在用户选定的北京时间整点 1 小时内按日期哈希确定性偏移到 **第 5–45 分钟**，避免大量用户整点同时触发。
  - `SparkAlarmReceiver` 监听 `BOOT_COMPLETED`、`MY_PACKAGE_REPLACED`、`TIME_SET`、`TIMEZONE_CHANGED`，手机重启或改时区后自动恢复闹钟。
  - 到点唤醒后短暂启动 `foregroundServiceType="dataSync"` 的 `SparkSendService`，发完立即调用 `stopForeground` 与 `stopSelf()` 销毁退出。
- **国产 ROM 防杀后台适配**：
  - Android 系统安全机制禁止普通 App 静默修改系统权限，因此设计了独立底部 **「保活」** 菜单页 + **首次打开自动弹窗的一键顺序引导向导**（利用 `Lifecycle.Event.ON_RESUME` 自动衔接推进下一项未就绪权限）。
  - `AutoStartHelper` 通过 `<queries>` 声明与厂商 Intent 列表，直达小米/红米（HyperOS / MIUI）、华为/荣耀（HarmonyOS / EMUI / MagicOS）、OPPO/一加/真我（ColorOS）、vivo/iQOO（OriginOS / FuntouchOS）、魅族、三星的系统自启动设置页，并兜底直达系统应用详情页。
  - 在小米/红米机型上，通过 `AppOpsManager` 反射查询 `MIUIOP(10008)` 实现自启动开关的实时状态检测。
- **静默通知分层**：
  - `spark_running_silent`（`IMPORTANCE_LOW`，无声无震无灯）：发送中进度条，发完自动消失。
  - `spark_result_silent`（`IMPORTANCE_LOW`，无声无震无灯）：正常完成摘要，不响铃、不震动、不横幅弹窗。
  - `spark_alert`（`IMPORTANCE_DEFAULT`）：仅当账号掉线或发送失败需要用户介入时才提醒。

---

## 4. 代码目录结构

```text
app/src/main/java/com/sparkkeeper/android/
├── SparkKeeperApp.kt                 # Application 初始化与闹钟恢复
├── MainActivity.kt                   # 5 页签导航、返回键防误退、保活引导向导
├── data/
│   ├── LocalSecretStore.kt           # Android Keystore AES-256-GCM 凭据加密存储
│   ├── SettingsStore.kt              # DataStore 定时计划与自定义文案配置
│   ├── SparkDatabase.kt              # Room 数据库（会话/每日防重额度/日志）
│   └── SparkRepository.kt            # 核心业务编排、同步、发送管线与并发互斥
├── douyin/
│   ├── DouyinModels.kt               # 会话、Cookie、票据、火花状态数据模型
│   ├── WireProtobuf.kt               # 轻量手写 Protobuf 二进制编解码器
│   ├── TicketSigner.kt               # P-256 ECDH/ECDSA/HKDF 票据与日签实现
│   ├── DouyinImClient.kt             # 抖音 Web IM 原生 HTTPS/Protobuf 客户端
│   ├── WebViewCredentialExtractor.kt # WebView Cookie 与 localStorage 凭据提取解包
│   └── IdentityTokenRefresher.kt     # 离屏离线沙箱 WebView 令牌刷新器
├── scheduler/
│   ├── SparkScheduler.kt             # 北京时间错峰窗口计算与 AlarmManager 封装
│   ├── SparkAlarmReceiver.kt         # 闹钟触发与开机/时区变更自恢复广播接收器
│   ├── SparkSendService.kt           # 短时 dataSync 前台发送服务
│   ├── AutoStartHelper.kt            # 主流国产 ROM 自启动检测与直达跳转
│   └── NotificationHelper.kt         # 静默/异常分层通知渠道管理
└── ui/
    ├── SparkViewModel.kt             # 响应式页面状态管理
    ├── HomeScreen.kt                 # 首页工作台（账号态、快捷发送、摘要）
    ├── FriendsScreen.kt              # 好友与群聊筛选、勾选、本地备注
    ├── ScheduleScreen.kt             # 每日时段设置与多条自定义文案管理
    ├── KeepAliveScreen.kt            # 独立后台保活自检与一键引导页
    ├── LogsScreen.kt                 # 逐条发送历史记录页
    ├── LoginWebViewScreen.kt         # 内嵌抖音登录 WebView
    └── theme/Theme.kt                # Material 3 暖橙红主题规范
```

---

## 5. 测试验证与构建

项目为关键协议、密码学、火花解析和调度逻辑配备了脱离 Android 真机的纯 JVM 单元测试：

- `WireProtobufTest`：基本类型、嵌套结构、大整数 varint、截断报文异常处理。
- `TicketSignerTest`：P-256 公钥推导、ECDH+HKDF+HMAC 票据头生成、passport 日签确定性验证。
- `StreakAndConversationTest`：活跃火花/恢复期/熄灭窗口判定、私聊与群聊 Protobuf 解析、火花开关关闭拦截、多层包装 `localStorage` 解包。
- `SparkSchedulerTest`：北京时间窗口前、窗口内、窗口后、当日已执行等调度边界计算。

本地运行全部测试并构建 APK：

```bash
./gradlew testDebugUnitTest assembleDebug
```
