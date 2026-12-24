# Hatch Android 客户端改造计划

> 2026-12-24 · 基线 `incorzz/hatch` 0.4.0 alpha（`b2d2d7c`）· 需求与设计方案，待实施

**目标体验**　首次配置 SSH、核对服务器主机指纹，并将手机生成的业务签名公钥手动登记到业务服务端后，日常打开 App 完成一次系统生物识别，即可进入全屏业务页。Wi-Fi 和移动网络切换时，App 自动恢复隧道。业务会话仍有效且界面未锁定时，用户留在原页面继续操作，无需再次验证。

**已确认边界**
- **目标平台**：仅支持 **Android 16+（`minSdk = 36`，`compileSdk = 37`，`targetSdk = 37`）**，代码不保留历史数据迁移或旧版 Android 兼容分支。
- **构建工具链**：本地与 CI 同步升级到 **OpenJDK 25 LTS** + Android SDK 37 + 仓库 Gradle Wrapper（9.3.1），Java 与 Kotlin 字节码目标保持 17。
- **认证模型**：不提供远程自动注册能力，不做硬件密钥证明（Key Attestation）。客户端在 Android Keystore 生成逐次强生物识别授权的 ECDSA P-256 密钥对并展示公钥；用户像配置 SSH 公钥一样手动将公钥登记到业务服务端。日常登录由原生端完成挑战签名并直接写入服务端签发的会话 Cookie，不做网页 Passkey（`127.0.0.1` 不合法作为 WebAuthn `rpId`，且 Android WebView Passkey 强依赖公网 HTTPS 与 Digital Asset Links）。
- **仓库范围**：当前仓库只负责 Android 客户端；业务后端尚未建设，本文只约定接入接口与安全前提，不限定技术栈。

## 1. 用户流程

| 场景 | 用户看到的行为 |
|---|---|
| 首次使用 | 填写 SSH 和转发配置，核对服务器主机指纹。在设置中生成本机业务签名密钥并复制公钥（含 `keyId`），手动配置到业务服务端。 |
| 日常冷启动 | 若上次未主动断开且配置完整，自动建立隧道并请求登录挑战，弹出系统生物识别框；验签通过后进入全屏业务页。验证通过前不加载或显示上次的业务内容。若上次已主动断开，停留在空闲页，不自动弹窗。 |
| 取消验证或登录失败 | 停留在锁定页，提供重试、设置和断开入口。取消后不循环弹窗。 |
| 切网或短暂断网 | 原页面保持不销毁，顶部显示原生重连提示条；恢复后通知页面重建实时连接并同步数据，保留未提交输入。 |
| 从后台返回 | 短时返回且会话有效时继续使用。超过锁定时限或会话过期时，先遮盖业务内容，再重新走挑战与生物识别验证刷新会话。 |
| 主动断开或退出登录 | 断开会停止自动重连、关闭隧道与业务页，并记录断开状态。退出登录还会注销服务端业务会话（离线时尽力调用）并无条件清除本地 Cookie、存储与登录状态。 |

**两种指纹、三种状态要分开。** SSH 主机指纹用于核对服务器身份，手机生物识别用于逐次授权本机私钥签名。分别跟踪隧道连接、业务会话和界面锁定状态。后台服务可以自动恢复 SSH 连接，只有前台可发起生物识别。隧道连通本身不授予业务访问权。

## 2. Android 改造清单

### 2.1 基线升级、直连 SSH 与主机信任

当前 [TunnelConfig](../engine/src/main/java/pw/barateza/hatch/model/TunnelModels.kt) 已支持本地和远端业务端口，[RealTunnelEngine](../engine/src/main/java/pw/barateza/hatch/engine/RealTunnelEngine.kt) 的直连 SSH 端口固定为 22。

| 配置 | 默认值 | 作用 |
|---|---|---|
| `host`、`sshPort` | 用户填写主机，端口默认 22 | 手机连接的 SSH 服务器 |
| `localPort` | 3080 | 手机上仅供回环访问的监听端口 |
| `remoteHost`、`remotePort` | `127.0.0.1:3080` | SSH 服务器一侧可达的业务服务 |

- [x] 将 `app` 与 `engine` 的 `minSdk` 升级至 36（Android 16），移除低版本兼容分支与旧版明文迁移代码；在 [libs.versions.toml](../gradle/libs.versions.toml) 中补充 `androidx.biometric`、`androidx.fragment`、`androidx.webkit` 与 `kotlinx-serialization-json`。
- [x] 将 [.github/workflows/android.yml](../.github/workflows/android.yml) 与 [README.md](../README.md) 的构建 JDK 同步升级至 OpenJDK 25 LTS（字节码目标保持 17）。
- [x] 新增 `sshPort`，贯穿设置页、配置保存与读取、参数校验、TCP 连接和 JSch 握手。三个端口均校验为 1–65535，正确处理 IPv6 字面量的括号去除（连接）与展示（`[ipv6]:port`）。Cloudflare 的 WebSocket 入口保持独立。
- [x] [HostKeyFingerprint](../engine/src/main/java/pw/barateza/hatch/engine/HostKeyFingerprint.kt) 直接改用 OpenSSH 兼容的 `SHA256:` 加标准 Base64（无末尾填充），不保留旧版 Base64URL 兼容。
- [x] [HostKeyStore](../engine/src/main/java/pw/barateza/hatch/engine/HostKeyStore.kt) 按传输模式（直连 / Cloudflare）、规范化主机和端口区分端点记录，兼容 IPv6。[HostKeyChallenge](../engine/src/main/java/pw/barateza/hatch/model/TunnelModels.kt) 携带完整端点信息，核对、保存、查询和忘记指纹统一使用同一端点，避免审批期间配置变更导致错绑。密钥变化时拒绝连接，禁止自动替换。
- [x] 默认采用直连 SSH（`useCloudflareAccess = false`），将 Cloudflare Access 收入高级设置，保留私钥、密码认证与 Tailscale 预检；实测 Android 16 下 `ssh-ed25519` 主机密钥与客户端私钥支持（如 JSch 需要额外加密提供方则按需引入）。

### 2.2 切网、重连与后台运行

- [x] [NetworkMonitor](../engine/src/main/java/pw/barateza/hatch/engine/NetworkMonitor.kt) 改用 [Android 默认网络回调](https://developer.android.com/develop/connectivity/network-ops/reading-network-state)（`registerDefaultNetworkCallback`），记录 `Network` 身份或 `networkHandle`。忽略备用网络上线、重复通知和旧网络迟到事件；以 `NET_CAPABILITY_INTERNET` 判定在线，不将 `NET_CAPABILITY_VALIDATED` 作为前提（避免内网/国内 Wi-Fi 误判离线），并兼顾 Tailscale VPN 下的行为。
- [x] 引擎在握手、已连接、退避等待三个阶段都通过**事件驱动**响应默认网络更换（不再依赖 `monitorConnection` 的 1 秒轮询），立即打断旧连接、清空 OkHttp 连接池、取消过时任务，在新网络可用后立刻尝试一次且不消耗普通失败重试次数。
- [x] 确保旧 JSch 会话及 `127.0.0.1:<localPort>` 本地监听完全关闭后再执行新会话的 `setPortForwardingL`，避免短暂端口释放竞态触发 `BindException` 并被 [ErrorClassifier](../engine/src/main/java/pw/barateza/hatch/engine/ErrorClassifier.kt) 误判为致命错误 `PORT_IN_USE`。
- [x] 补齐直连 SSH 模式下的连接活性监控与基础状态观测（当前 RTT/流量/自适应仅绑定在 Cloudflare WebSocket 的 `DuctSocket` 上），并合理收敛直连保活探测超时。
- [x] 保留 SSH 保活、前台服务、唤醒锁和可选的电池优化设置。更新 [TunnelService](../app/src/main/java/pw/barateza/hatch/service/TunnelService.kt) 的通知正文显示实际绑定端口；修复系统粘性重启（`intent == null`）但用户上次已主动断开（`KEY_DESIRED == false`）时仍启动前台服务和持锁的问题。
- [ ] **性能目标**：系统报告新默认网络可用后 1 秒内发起重连。分别记录发起重连、SSH 转发就绪、网页数据恢复三个耗时，以真机实测为准。

### 2.3 内置全屏业务页与客户端界面

- [x] 将 [MainActivity](../app/src/main/java/pw/barateza/hatch/MainActivity.kt) 基类由 `ComponentActivity` 改为 `FragmentActivity`（以支持 `BiometricPrompt`，保持现有 Material 无 ActionBar 主题不变）。
- [x] 补齐改造后的核心界面与状态机：
  - **空闲 / 锁定页**：冷启动自动建隧道并触发认证；取消验证、认证失败或主动断开后停留在本页，提供重试、设置和断开入口，不循环弹窗。
  - **设置页密钥区**：支持一键生成本机业务签名密钥、展示并复制公钥与 `keyId`、以及手动重建密钥（替换前提示需同步更新服务端公钥）。
  - **全屏业务页**：替代 [TunnelController](../app/src/main/java/pw/barateza/hatch/runtime/TunnelController.kt) 的外部浏览器入口，提供不与系统边缘返回手势冲突的返回、设置、断开与退出登录入口，并在切网时于顶部叠加原生重连提示条。
- [x] 统一管理 `MainActivity` 的 `FLAG_SECURE`（覆盖设置页与业务页，修复 [HatchRoot](../app/src/main/java/pw/barateza/hatch/ui/HatchRoot.kt) 在关闭设置页时无条件清除 `FLAG_SECURE` 的问题）。
- [x] 只使用当前真实隧道已绑定的地址，避免 [TunnelController](../app/src/main/java/pw/barateza/hatch/runtime/TunnelController.kt) 用最新配置覆盖运行中连接的地址，不再直接加载任意 `harnessUrl`。更改目标配置（主机、端口、转发目标或接入模式）并保存时，立即停用旧业务页、断开旧隧道，并清理业务 Profile 的 Cookie、`WebStorage`、HTTP 缓存与历史栈后再建立新连接（同步调整设置页文案）。
- [x] 采用回环 HTTP 时，在 [AndroidManifest.xml](../app/src/main/AndroidManifest.xml) 挂载[网络安全配置](https://developer.android.com/privacy-and-security/security-config)，默认禁止明文，仅为 `127.0.0.1` 配置例外。WebView 严格限制协议、主机与实际绑定端口，阻止外部跳转和第三方资源来源；关闭第三方 Cookie、文件/内容提供方访问、文件跨域访问和多窗口能力，不忽略 TLS 错误。
- [x] **极简原生 ↔ 网页联动（不添加通用 JavaScript 原生桥）**：
  - 网页 → 原生：业务会话过期（401）或用户在网页内退出登录时，网页顶级跳转至约定路径（如 `/auth/login`），由 `shouldOverrideUrlLoading` 拦截并切回原生锁定页。
  - 原生 → 网页：切网期间保留 WebView 实例（妥善处理屏幕旋转、分屏、字体缩放等配置变更，防止 Activity 重建销毁页面丢失输入）；隧道恢复后原生单向派发 `window.dispatchEvent(new Event('hatch-reconnected'))`，由网页重建 WebSocket 并同步数据，禁止自动重放写请求。

### 2.4 原生生物识别与设备签名

- [x] 保留现有 [SecretStore](../engine/src/main/java/pw/barateza/hatch/engine/SecretStore.kt) 加密存储 SSH 凭据。为业务登录单独在 `AndroidKeyStore` 中创建不可导出的 ECDSA P-256 签名密钥（`PURPOSE_SIGN`、`DIGEST_SHA256`、`setUserAuthenticationRequired(true)`、`setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)`），不采集或上传生物特征数据。
- [x] 使用 [BiometricPrompt](https://developer.android.com/identity/sign-in/biometric-auth) 搭配 `CryptoObject(Signature)` 逐次授权签名。每次登录使用服务端新下发的挑战；签名失败、取消或超时均保持锁定。
- [x] 客户端不盲签服务端返回的任意裸字节：按固定域分隔格式拼接待签数据（例如 `hatch-login-v1\n<keyId>\n<challengeId>\n<challenge>`）后再签名，且仅在当前隧道处于 `isLive` 并由本 session 绑定端口时发起认证请求。
- [x] 手动重新生成密钥或发生 `KeyPermanentlyInvalidatedException` 时，清理本地业务会话并引导用户复制新公钥更新服务端配置。保留未来敏感操作二次签名的域分隔扩展点（与登录域严格隔离）。

**平台说明**　`AUTH_BIOMETRIC_STRONG` 覆盖设备上的强指纹与达标强面容/虹膜，本方案不强求区分生物识别形态，也不引入硬件密钥证明（Key Attestation），信任根来自用户本人向服务端手工配置公钥以及本机硬件 Keystore 的逐次生物识别约束。

### 2.5 兼容、隐私与清理

- [x] 保留 Cloudflare Access 时，解析登录入口 URL，要求 HTTPS 并严格核对 Cloudflare Access 域名边界或目标主机上的 `/cdn-cgi/access/` 路径。统一复用引擎的 `Jwt.isUsable` 判断有效期，移除 [AuthActivity](../app/src/main/java/pw/barateza/hatch/ui/auth/AuthActivity.kt) 中重复的正则解码；修复用户在 `AuthActivity` 取消登录（`RESULT_CANCELED`）后引擎长期卡在 `NEEDS_AUTH` 与前台服务不退出的问题。
- [x] 使用 `androidx.webkit` 的 [WebView 多配置文件](https://developer.android.com/reference/androidx/webkit/Profile) 将 `AuthActivity` 与业务页的 Cookie、WebStorage 彻底隔离；`AuthActivity` 清理状态时仅清理其专属 Profile，并在调用 `deleteProfile` 前先销毁对应 WebView。
- [x] 为 `TunnelConfig` 覆盖脱敏 `toString()`，遮蔽私钥、口令、密码和带凭证 URL。传给 JSch 的临时凭据字节数组在使用完毕后清零。诊断信息与日志不记录挑战签名、Cookie 或令牌。
- [x] 保留 `allowBackup=false`，在 [data_extraction_rules.xml](../app/src/main/res/xml/data_extraction_rules.xml) 的 `<cloud-backup>` 与 `<device-transfer>` 中对 `root`、`file`、`database`、`sharedpref`、`external` 全部排除 `.` 并在 Manifest 挂载，完整覆盖所有配置、主机指纹、凭据与 WebView `app_webview/` 会话数据。实现时同步更新 [威胁模型](threat-model.md) 和 [隐私说明](privacy.md)。

## 3. 后端接入条件

业务服务可仅监听 SSH 服务器上的 `127.0.0.1:3080`，无需暴露公网业务端口。手机上的其他应用也可能访问本地回环端口，因此受保护的网页、接口和 WebSocket 都须独立鉴权；同时建议后端下发严格的 CSP（如 `default-src 'self'; connect-src 'self' ws://127.0.0.1:<port>`）补齐 WebView `shouldInterceptRequest` 无法拦截 WebSocket 的缺口。业务页面需适配手机屏幕，会话不绑定手机 IP 或单次 SSH 连接。

### 公钥登记与日常登录

- **公钥登记（离线手动）**：后端不暴露自动注册接口。用户从 App 复制本机生成的 `keyId` 与公钥（X.509 SPKI），手动配置到服务端白名单/账号配置中；换机或撤销时直接从服务端配置中删除对应条目并使其关联会话失效。
- **日常登录**：原生客户端与业务 WebView 通过同一条已就绪的 SSH 隧道访问后端，验签后由服务端直接签发会话 Cookie，原生端写入业务 WebView 的专属 `CookieManager` 并进入首页。

```mermaid
sequenceDiagram
    participant A as 原生客户端
    participant K as 系统生物识别与 Keystore
    participant S as 业务后端
    participant W as 业务 WebView
    A->>S: POST /auth/challenge（提交 keyId）
    S-->>A: challengeId、32 字节随机 challenge、有效期
    A->>K: BiometricPrompt + CryptoObject 授权本次签名
    K-->>A: 对固定域前缀 + challenge 的 ECDSA 签名
    A->>S: POST /auth/verify（keyId、challengeId、signature）
    S->>S: 核对已配置公钥、原子消费挑战并验签
    S-->>A: 200 OK + Set-Cookie（HttpOnly 会话 Cookie）
    A->>W: 写入业务 Profile 的 CookieManager 并 flush
    A->>W: loadUrl 首页
    W->>S: 携带会话 Cookie 加载业务页
```

- **挑战与签名**：挑战绑定 `keyId`、用途与过期时间（建议 32 字节安全随机数、有效期 60 秒），同一挑战并发提交最多成功一次。公钥建议采用 X.509 SPKI，签名采用 `SHA256withECDSA`（ASN.1 DER），二进制字段使用无填充 Base64URL。待签内容由双方按固定域分隔字符串拼接（如 `hatch-login-v1\n<keyId>\n<challengeId>\n<challenge>`）。
- **会话与过期**：后端设置 `HttpOnly` 与 `SameSite=Lax` 的会话 Cookie（回环 HTTP 下不设 `Secure`）。业务会话过期（401）或退出登录时，网页跳转到约定路径 `/auth/login` 交由原生客户端切回锁定页；网络中断时只触发隧道恢复，不清除业务会话。
- **HTTPS 可选说明**：若未来业务需要 `Secure` Cookie，需先确定可信 HTTPS 域名、证书与隧道路由（[Android CookieManager](https://developer.android.com/reference/android/webkit/CookieManager) 要求写入 `Secure` Cookie 时使用 HTTPS）。[Cookie 不按端口隔离](https://www.rfc-editor.org/rfc/rfc6265.html#section-8.5)，切换业务目标时由客户端强制清空业务 Profile 的 Cookie 与存储。

### 建议接口

| 方法与路径 | 职责 |
|---|---|
| `POST /auth/challenge` | 校验 `keyId` 已在服务端配置后，返回 `challengeId`、32 字节随机 `challenge` 和有效期。 |
| `POST /auth/verify` | 接收 `keyId`、`challengeId` 和签名，原子消费挑战并用已配置公钥验签；成功后直接通过 `Set-Cookie` 下发业务会话 Cookie。 |
| `POST /auth/logout` | 注销当前业务会话并清除对应 Cookie。 |
| `GET /health` | 可选，仅返回业务服务是否就绪，不返回账号或部署细节。 |

## 4. 实施顺序与验收

| 阶段 | 可验证的完成条件 |
|---|---|
| 1 · 构建基线 | 将 `minSdk` 升级为 36，本地与 CI 统一使用 OpenJDK 25 LTS、Android SDK 37 和仓库自带 Gradle Wrapper（字节码目标保持 17）。按 [项目构建说明](../README.md#build-and-test) 跑通单测、Lint 和调试 APK 构建。 |
| 2 · 直连与主机信任 | 默认直连 SSH，用同一主机的 22 和 2222 分别连接（含 IPv6 验证）。指纹与 `ssh-keygen -lf` 完全一致，不同端口与 Cloudflare 入口独立确认，任一已信任端点换钥都拒绝连接，并验证 `ssh-ed25519` 支持。 |
| 3 · 网络恢复 | 真机覆盖 Wi-Fi ↔ 蜂窝、Wi-Fi A → B、完全离线、快速往返切换和手动停止。核对三个耗时指标：1 秒内发起重连、旧端口无竞态 `FATAL`、重复回调不多连、离线不耗重试次数、停止后服务不自启。 |
| 4 · 全屏业务页 | 用测试页面验证非默认端口、通知正文、导航限制、Multi-Profile 隔离、`FLAG_SECURE` 与配置变更保活。验证切网重连提示条、输入保留、`hatch-reconnected` 事件、`/auth/login` 拦截以及切换目标后旧会话和存储彻底清空。 |
| 5 · 客户端认证 | 后端就绪前用测试替身验证完整流程：生成并复制公钥、冷启动自动建隧道并触发 `BiometricPrompt` 逐次签名、Cookie 写入与首页加载、主动取消、密钥失效重生成、主动断开后不自动弹窗。测试替身仅用于测试构建。 |
| 6 · 后端联调 | 手动配置公钥后验证日常验签登录、过期与重复挑战拒绝、401 回到锁定页、退出登录（含离线退出）、服务端删公钥失效与换机流程，并在真机记录息屏及后台超时锁定恢复情况。 |

**联调前待定**　业务页面是否需要文件上传（`onShowFileChooser`）、下载或 JS 弹窗；业务使用回环 HTTP 还是可信 HTTPS；后台锁定时限、服务端会话有效期以及是否开启新增生物特征自动使旧密钥失效（`setInvalidatedByBiometricEnrollment`）。以上决策不阻塞阶段 1–5 的开发。
