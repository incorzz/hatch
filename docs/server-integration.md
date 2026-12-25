# Hatch 服务端接入指南

> 对应客户端基线：`dev` 分支（`io.github.h46incon.hatch` · Android 16+）  
> 本文面向业务后端与运维，完整说明服务端需要实现的 SSH 转发条件、设备公钥验签接口、会话管理及前端页面适配规范。不限定后端技术栈。

---

## 1. 整体架构与安全前提

```text
Hatch Android 客户端 (127.0.0.1:<localPort>)
        │
        ├── 1) SSH 隧道（直连 TCP <host>:<sshPort>，或可选 Cloudflare Access wss://）
        │         └── 转发至服务端 <remoteHost>:<remotePort>（默认 127.0.0.1:3080）
        │
        ├── 2) 原生认证请求（OkHttp -> http://127.0.0.1:<localPort>/auth/*）
        │         └── 挑战 -> 系统 BiometricPrompt + Android Keystore ECDSA P-256 签名 -> 验签换取 Set-Cookie
        │
        └── 3) 全屏内置 WebView（独立 Profile，仅允许同源 http://127.0.0.1:<localPort>）
                  └── 携带 HttpOnly 会话 Cookie 访问业务页面、API 与 WebSocket
```

**核心安全边界（服务端必须遵守）**：
1. **不要因来源是 `127.0.0.1` 就免鉴权**：手机上其他应用也能访问 `127.0.0.1:<localPort>`，因此**所有受保护的网页、API 和 WebSocket 握手都必须独立校验会话 Cookie**。
2. **业务服务无需暴露公网端口**：只需监听在 SSH 服务器本机的 `127.0.0.1:3080`（或 SSH 服务器可达的内网地址）。
3. **无远程自动注册、无硬件证明校验**：服务端不暴露设备注册接口，也不校验 Google Key Attestation 证书链；信任根由管理员**离线手动登记**手机生成的 `keyId` 与公钥建立。
4. **会话不绑定客户端 IP 或单次 SSH 连接**：手机在 Wi-Fi 与蜂窝之间切换时，SSH 隧道会重建，业务会话应继续有效。

---

## 2. SSH 服务器配置要求

1. **监听与转发**：
   - 支持直连 TCP（端口 22 或自定义 `1..65535`，支持 IPv4 / IPv6）。
   - `sshd_config` 允许本地端口转发：`AllowTcpForwarding yes`（或 `AllowTcpForwarding local`）。
   - 认证方式支持客户端私钥（RSA / ECDSA / Ed25519）或密码。
2. **主机指纹核对**：
   - 客户端首次连接会展示 OpenSSH 兼容格式指纹（`SHA256:` + 标准 Base64 无填充），与服务端以下命令输出一致：
     ```bash
     ssh-keygen -lf /etc/ssh/ssh_host_*_key.pub
     ```
   - 服务端重新生成主机密钥后，客户端会拒绝连接，需用户在设置中手动忘记旧指纹再重新确认。
3. **保活建议**：
   - 客户端默认 `ServerAliveInterval = 15s`、`ServerAliveCountMax = 2`。服务端无需过短的 `ClientAliveInterval`，避免弱网下误踢连接。

---

## 3. 设备公钥配置（离线手动登记）

用户在 Hatch 客户端 **Settings → BUSINESS LOGIN KEY** 生成本机密钥后，复制出的内容格式如下：

```text
keyId: hatch-0123456789abcdef
-----BEGIN PUBLIC KEY-----
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE...
-----END PUBLIC KEY-----
```

服务端需要维护一份设备白名单（配置文件、环境变量或数据库表均可），每条记录包含：

| 字段 | 说明 |
|---|---|
| `keyId` | 客户端生成的设备密钥标识（如 `hatch-0123456789abcdef`） |
| `publicKey` | X.509 SPKI 格式的 **ECDSA P-256（`secp256r1` / `prime256v1`）** 公钥 |
| `account` / `userId` | 该密钥对应的业务账号（单人自用可为固定账号） |
| `enabled` | 启用/撤销状态 |

**换机、丢失手机或密钥失效处理**：
- 从服务端白名单中删除或禁用对应 `keyId`，并**立即吊销该 `keyId` 签发的所有在线会话**。
- 新手机或重新生成密钥后，把新的 `keyId` 与公钥重新写入服务端配置即可。

---

## 4. 认证 HTTP 接口契约

客户端代码位于 [HttpBusinessAuthClient.kt](file:///Users/admin/code/hatch/engine/src/main/java/pw/barateza/hatch/auth/HttpBusinessAuthClient.kt) 与 [BusinessAuthProtocol.kt](file:///Users/admin/code/hatch/engine/src/main/java/pw/barateza/hatch/auth/BusinessAuthProtocol.kt)，调试期参考服务端实现见 [DebugAuthTestDouble.kt](file:///Users/admin/code/hatch/app/src/debug/java/pw/barateza/hatch/auth/DebugAuthTestDouble.kt)。

**通用约定**：
- 请求/响应体均为 `application/json; charset=utf-8`。
- 客户端**不跟随 HTTP 重定向**；`/auth/challenge` 与 `/auth/verify` 超时为 10 秒，`/auth/logout` 超时为 3 秒。
- 错误响应（`4xx` / `5xx`）建议返回 `{"message": "可读错误说明"}`（客户端依次尝试读取 `message`、`error`、`detail` 字段展示在锁定页；切勿在错误信息中回显签名、挑战或 Cookie）。

---

### 4.1 `POST /auth/challenge`（下发登录挑战）

**请求**：
```json
{
  "keyId": "hatch-0123456789abcdef"
}
```

**服务端处理**：
1. 检查 `keyId` 是否存在于已登记白名单且处于启用状态；否则返回 `401`（或 `403`）。
2. 生成唯一 `challengeId` 与 **32 字节安全随机数** `challenge`（无填充 Base64URL 编码）。
3. 将 `(challengeId, keyId, challenge, purpose="login", expiresAt)` 写入内存/缓存（建议有效期 **60 秒**），可按 `keyId` 做简单限流。

**成功响应（`200 OK`）**：
```json
{
  "challengeId": "Ch_9xK2mP7qR4sT",
  "challenge": "47DEQpj8HBSa-_TImW-5JCeuQeRkm5NMpJWZG3hSuFU",
  "expiresAtMillis": 1766560060000
}
```
> 兼容说明：`challengeId` 与 `challenge` 为必填非空字符串；有效期字段支持 `expiresAtMillis`（毫秒）、`expiresAt`（秒或毫秒）、`expiresInSeconds` 或 `expiresIn`（相对秒数）。

---

### 4.2 签名算法与待签数据格式（关键）

客户端不会盲签裸 `challenge`，而是按固定**域分隔**规则拼装 UTF-8 字节串后，通过系统 `BiometricPrompt` + `CryptoObject(Signature)` 逐次授权硬件私钥签名：

```text
hatch-login-v1\n<keyId>\n<challengeId>\n<challenge>
```

**精确规范**：
- **域前缀**：登录固定为 `hatch-login-v1`（服务端必须校验此固定前缀，切勿接受其他前缀；`hatch-action-v1` 预留给未来敏感操作二次签名）。
- **分隔符**：单个 LF 换行符 `\n`（`0x0A`），**末尾无多余换行符**。
- **曲线与摘要**：ECDSA **P-256**（`secp256r1`）+ **SHA-256**（`SHA256withECDSA`）。
- **签名编码**：**ASN.1 DER** 原始签名转 **无填充 Base64URL**（RFC 4648 §5，使用 `-` 和 `_`，无末尾 `=`）。

**各语言验签要点（避免 ASN.1 DER 与 P1363 踩坑）**：

- **Go**：
  ```go
  // 1. 解析 SPKI PEM -> *ecdsa.PublicKey
  // 2. 解码 signature（base64.RawURLEncoding.DecodeString）
  payload := fmt.Sprintf("hatch-login-v1\n%s\n%s\n%s", keyId, challengeId, challenge)
  digest := sha256.Sum256([]byte(payload))
  ok := ecdsa.VerifyASN1(pubKey, digest[:], sigDer)
  ```
- **Node.js**：
  ```js
  const payload = Buffer.from(`hatch-login-v1\n${keyId}\n${challengeId}\n${challenge}`, 'utf8');
  const sigDer = Buffer.from(signatureBase64Url, 'base64url');
  const ok = crypto.verify('sha256', payload, { key: spkiPem, dsaEncoding: 'der' }, sigDer);
  ```
- **Python（`cryptography`）**：
  ```python
  payload = f"hatch-login-v1\n{key_id}\n{challenge_id}\n{challenge}".encode("utf-8")
  # 补齐 base64url 填充后解码；cryptography 的 ECDSA 默认即为 ASN.1 DER
  sig_der = base64.urlsafe_b64decode(signature_b64url + "=" * (-len(signature_b64url) % 4))
  pub_key.verify(sig_der, payload, ec.ECDSA(hashes.SHA256()))
  ```

---

### 4.3 `POST /auth/verify`（验签并下发会话 Cookie）

**请求**：
```json
{
  "keyId": "hatch-0123456789abcdef",
  "challengeId": "Ch_9xK2mP7qR4sT",
  "signature": "MEUCIQ..."
}
```

**服务端处理**：
1. **原子消费挑战**：从存储中原子取出并删除 `challengeId`（并发提交同一 `challengeId` 最多只能有 1 次取出成功）。
2. 检查挑战存在、未过期且记录中的 `keyId` 与请求一致。
3. 查出 `keyId` 对应的已启用 SPKI 公钥，按第 4.2 节格式重建待签字节并验签。
4. 验签成功后创建服务端会话，并在 `200 OK` 响应头中**直接通过 `Set-Cookie` 下发会话 Cookie**。

**成功响应（`200 OK`）**：
```http
HTTP/1.1 200 OK
Content-Type: application/json
Set-Cookie: hatch_session=<高熵随机Token>; Path=/; HttpOnly; SameSite=Lax; Max-Age=86400

{"ok":true}
```

**必须注意**：
- **必须返回至少一个非空 `Set-Cookie` 响应头**，否则客户端会判定登录失败并保持锁定。
- **回环 HTTP 模式下禁止设置 `Secure` 属性**：客户端通过 `http://127.0.0.1:<localPort>` 访问，Android `CookieManager` 不会向非 HTTPS 地址写入或携带 `Secure` Cookie（除非未来双方升级为可信 HTTPS 域名）。
- 客户端收到后会自动写入业务 WebView 专属 Profile（`hatch-business`）的 `CookieManager` 并 `flush`，随后加载首页 `GET /`。

---

### 4.4 `POST /auth/logout`（注销会话）

**请求**：携带当前会话的 `Cookie` 请求头，请求体 `{}`。

**服务端处理**：
- 作废该 Cookie 对应的服务端会话，返回 `200 OK`（或 `204 No Content`），并建议附带 `Set-Cookie: hatch_session=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax`。
- 注：客户端在断网时也会执行本地清理，因此服务端也应对会话设置合理的过期时间（TTL）。

---

### 4.5 `GET /health`（可选）

- 仅返回服务是否就绪（如 `200 OK` `{"ok":true}`），不返回账号、密钥或部署细节。

---

## 5. 业务网页与实时连接（WebView）适配要求

客户端内置全屏业务页由 [BusinessOriginPolicy.kt](file:///Users/admin/code/hatch/app/src/main/java/pw/barateza/hatch/ui/web/BusinessOriginPolicy.kt) 和 [BusinessWebViewScreen.kt](file:///Users/admin/code/hatch/app/src/main/java/pw/barateza/hatch/ui/web/BusinessWebViewScreen.kt) 控制，业务前端需满足以下约束：

### 5.1 静态资源必须全部同源（禁止依赖外部 CDN）
- 客户端 WebView 严格把顶级导航与 HTTP 子资源限制在 `http://127.0.0.1:<boundPort>`（仅额外放行 `data:` 和 `blob:`）。
- 指向外域的 `<script>`、`<link>`、字体、图片、API 请求以及外部链接跳转都会被直接拦截（子资源返回 `403`，外部跳转弹出阻止提示）。
- 多窗口能力（`window.open` / `target="_blank"`）、第三方 Cookie、`file://` 与 `content://` 均已关闭，业务页不要依赖新开窗口。

### 5.2 下发严格的 CSP 响应头
- Android WebView 的 `shouldInterceptRequest` 无法拦截 `ws://` / `wss://` WebSocket 连接，因此需要服务端在 HTML 响应中下发 CSP 作为防线，例如：
  ```http
  Content-Security-Policy: default-src 'self'; connect-src 'self' ws://127.0.0.1:*; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'
  ```
  （根据前端框架实际需求收紧，禁止放开任意外部域名。）

### 5.3 会话过期与退出登录的导航约定（无需 JS 原生桥）
客户端不注入 `@JavascriptInterface`，网页与原生通过标准 URL 导航约定通知认证失效：

| 场景 | 服务端 / 前端行为 | 客户端原生响应 |
|---|---|---|
| 未登录直接访问受保护页面（如 `GET /`） | 返回 `302 Found`、`Location: /auth/login` | 拦截 `/auth/login`，清理本地会话并切回生物识别锁定页 |
| SPA 的 `fetch` / XHR 收到 `401` 或 WebSocket 因未鉴权关闭 | 前端执行 `window.location.href = '/auth/login'` | 同上，切回锁定页重新刷生物识别 |
| 用户点击网页内的“退出登录”按钮 | 调用 `POST /auth/logout` 后跳转 `window.location.href = '/auth/logged-out'` | 拦截 `/auth/logged-out`，清理本地会话并锁定 |

> 服务端无需为 `/auth/login` 或 `/auth/logged-out` 提供完整登录表单页，只要触发了到这两个同源路径的顶级导航，原生端就会接管。
>
> **冷启动探活说明**：App 冷启动或后台进程被系统回收重建时，若该配置启用了冷启动会话复用、本地存在对应配置的有效 Cookie、硬件密钥未失效且满足该配置自身的后台锁定策略（各配置独立设置，支持「从不 / 立即 / 2 分钟~4 小时」，默认「从不」），客户端会在挂载 WebView 之前先通过原生 OkHttp 携带该 Cookie 向该配置的起始路径（默认 `GET /`，或用户指定的同源相对路径 `startPath`）发起一次不自动外跳的探活请求（最多跟随 3 次同源非认证路径重定向）：
> - 返回 `2xx`：直接复用现有会话进入业务页，无需重复按指纹；
> - 返回 `401` / `403` 或重定向至 `/auth/login`、`/auth/logged-out`：立即清理本地过期 Cookie，直接停留在锁定页并触发系统生物识别重登，不会闪现业务页面。

### 5.4 切网恢复事件（`hatch-reconnected`）与防重复提交
- 手机切网或短时断网时，客户端**保留 WebView 页面不刷新**，并在顶部叠加原生重连提示条。
- 隧道恢复后，客户端向页面单向派发 DOM 事件（不暴露任何原生桥对象）：
  ```javascript
  window.addEventListener('hatch-reconnected', (event) => {
    // event.detail.ts 为恢复时间戳（毫秒）
    // 1. 立即重建 WebSocket / SSE 等实时连接
    // 2. 拉取最新只读状态重新同步界面
    // 3. 切勿自动重放表单提交、下单、删除等写请求
  });
  ```
- 建议业务前端与后端配合：
  - 断网/WebSocket 断开期间保留用户未提交输入，暂停新的写请求；
  - 关键写接口支持**客户端幂等键（Idempotency-Key）**或结果查询接口，请求结果不明时先查状态再决定是否重试。

### 5.5 移动端界面适配
- 使用标准响应式视口（`<meta name="viewport" content="width=device-width,initial-scale=1">`），适配竖屏与横屏。
- 客户端已在顶部保留约 48dp 的极简控制栏（返回、隧道状态、菜单：刷新/隧道状态/设置/断开/退出）并处理了软键盘 `imePadding()`，页面自身无需重复做原生壳层导航。

---

## 6. 联调验收清单（阶段 6）

服务端实现完成后，可按以下清单与 Hatch Android 16 客户端逐项联调：

- [ ] **SSH 连通与主机指纹**：通过直连 SSH（默认 22 与自定义端口如 2222）建链，App 显示指纹与 `ssh-keygen -lf` 一致，本地转发到 `127.0.0.1:<localPort>` 正常。
- [ ] **公钥登记与正常登录**：将 App 生成的 `keyId` 与 SPKI PEM 写入服务端后，冷启动自动建隧道 → 弹系统生物识别 → `/auth/challenge` → `/auth/verify` 返回 `Set-Cookie` → 进入全屏业务页。
- [ ] **异常拒绝**：未登记 `keyId` 返回 `401`；挑战过期（>60s）被拒绝；同一 `challengeId` 并发/二次提交被原子拒绝；篡改签名被拒绝。
- [ ] **会话失效回锁**：服务端手动删除会话或返回 `401` → 前端跳 `/auth/login` → App 清理业务 Cookie 并回到锁定页，重新生物识别后可再次进入。
- [ ] **退出与撤销**：App 菜单点 **Log out** 触发 `POST /auth/logout` 并清本地状态（断网时本地也能立即退出）；服务端删除 `keyId` 后，旧会话立即失效且无法再通过 `/auth/challenge`。
- [ ] **切网与后台恢复**：Wi-Fi ↔ 蜂窝切换后隧道自动恢复，页面输入不丢失、`hatch-reconnected` 触发实时连接重建且无重复写请求；切后台超过锁定时限返回时先遮盖页面再要求生物识别刷新会话。

---

## 7. 从飞书等外部应用通过 HTTPS App Links 拉起 Hatch

Hatch 支持通过已验证的 Android App Links（域名 `https://incorzz.github.io`，校验文件托管在 `https://incorzz.github.io/.well-known/assetlinks.json`）从飞书消息、机器人卡片或其他支持 HTTPS 跳转的应用中直接拉起目标服务对应的单配置独立锁定窗口（复用 `ShortcutWorkspaceActivity`），并完整保留业务站内相对路径（含查询参数与内层锚点）。

跳链**不感知客户端的 `profileId` 或配置名**，只需传入业务的完整 URL；目标地址放在 `#url=...` 片段中，即使落入 GitHub Pages 兜底网页，目标域名与路径也不会通过 HTTP 请求发送给 GitHub 服务器。

### 7.1 链接格式

```text
https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true#url=<URL编码后的完整业务URL>
```

示例（目标业务地址为 `https://harness.example.com/tasks/123?tab=logs#bottom`）：

```text
https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true#url=https%3A%2F%2Fharness.example.com%2Ftasks%2F123%3Ftab%3Dlogs%23bottom
```

| 组成部分 | 必填 | 说明 |
|---|---|---|
| `#url=<完整URL>` | 是 | 目标服务的完整 `http://` 或 `https://` 地址（如 `https://harness.example.com/tasks/123` 或 `http://vps.example.com:3080/runs/42`），建议做 `encodeURIComponent` 编码（若包含内层 `#anchor` 必须编码为 `%23`）。仅作为本地路由匹配键，Hatch 绝不会直连此外部地址 |
| `lk_mobile_jump_to_browser=true` | 推荐（飞书场景） | 飞书移动端（V7.11+）强制跳出内置浏览器参数，便于直接命中系统 Android App Links；若仍落入飞书内置 WebView 或系统浏览器，兜底页会在本地读取 `#url=...` 并通过本机 `intent://` / `hatch://open` 拉起 Hatch |

### 7.2 本地 Profile 自动匹配规则

1. **优先匹配显式配置「外部链接匹配地址」**：每个配置可在 **配置设置 → 外部链接匹配地址（可选）** 填写域名、域名:端口或带路径前缀的地址（如 `harness.example.com`、`harness.example.com:3080`、`https://corp.internal/app-a`）。命中时按「显式端口匹配 > 路径最长前缀匹配（边界对齐，如 `/app-a` 不匹配 `/app-ab`）」消歧。
2. **未填写时自动兜底匹配**：自动匹配 `SSH 主机`（`config.host`）；若目标 URL 含显式端口则要求匹配 `远程端口`（`config.remotePort`）；同主机多配置时按 `startPath` 最长前缀消歧。
3. **保留完整相对路径 & 冲突 Fail-Closed**：匹配成功后，丢弃外部域名/端口，将目标 URL 的完整相对路径（含 query 与内层 fragment，经 `BusinessStartPath` 严格校验，禁止 `/auth/login` 等保留路径）直接加载到该配置绑定的 `http://127.0.0.1:<localPort>` SSH 隧道中。若无匹配或同时命中多个同优先级配置，拒绝盲选并展示明确提示。

### 7.3 飞书消息卡片按钮示例（JSON 2.0）

```json
{
  "tag": "button",
  "text": {
    "tag": "plain_text",
    "content": "在 Hatch 中打开"
  },
  "type": "primary",
  "behaviors": [
    {
      "type": "open_url",
      "default_url": "https://harness.example.com/tasks/123",
      "android_url": "https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true#url=https%3A%2F%2Fharness.example.com%2Ftasks%2F123"
    }
  ]
}
```

### 7.4 安全与窗口行为

- **复用单配置独立窗口**：同一本地配置的桌面快捷方式与任意多条不同路径的外部跳链都会复用同一个 Android Recents 文档任务，不会堆积重复卡片，且严格锁定在该配置内（无工作区切换器和设置入口）。
- **零信任外部目标**：外部链接永远不能让 Hatch 直连外域或篡改 SSH 配置，且依然完整受生物识别 ECDSA 登录、冷启动会话探活、`FLAG_SECURE` 和同源 WebView 隔离保护。
