# 校园二手交易平台 · 接口文档

| 项 | 值 |
|---|---|
| 对应代码 | `backend/`（Spring Boot 3.5 / Java 17） |
| Base URL | 开发：`http://localhost:8080`（前端经 Vite 代理 `/api`、`/ws`） |
| 文档版本 | v1.1 · 2026-12-14 |
| 认证方案 | HttpOnly Cookie 承载 JWT + Redis 会话校验（**已定稿**，见第 2 节） |
| 响应结构 | `{ code, message, data }`（二进制接口除外） |

---

## 1. 通用约定

### 1.1 响应结构

所有 JSON 接口统一返回：

```json
{
  "code": 200,
  "message": "成功",
  "data": {}
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `code` | int | 与 HTTP 状态码一致。前端按状态码或 `code` 判断均可 |
| `message` | string | 面向用户的中文提示，可直接展示 |
| `data` | any | 业务数据；无返回值时为 `null`（字段保留，不会省略） |

成功示例：

```json
{ "code": 200, "message": "成功", "data": { "status": "UP" } }
```

失败示例：

```json
{ "code": 401, "message": "手机号或密码错误。", "data": null }
```

**例外**：图片下载接口直接返回二进制流（`image/png` 或 `image/jpeg`），不套 `Result`。

### 1.2 状态码

| HTTP | code | 含义 | 典型场景 |
|---|---|---|---|
| 200 | 200 | 成功 | 查询、状态变更 |
| 201 | 201 | 已创建 | 注册、发布商品、预约 |
| 400 | 400 | 参数不合法 | 字段超长、分类非法、分页参数越界、图片格式不支持 |
| 401 | 401 | 未登录 / 凭证失效 | 未带 Cookie、JWT 过期、会话已被顶掉 |
| 403 | 403 | 无权限 / CSRF 校验失败 | 学生访问 `/api/admin/**`、写请求缺 CSRF 头 |
| 404 | 404 | 资源不存在或不可见 | 商品未公开、会话不属于当前用户 |
| 409 | 409 | 状态冲突 | 商品已售出、拍卖已结束、出价低于最低有效价、版本号过期 |
| 413 | 413 | 上传文件过大 | 图片超过 5MB |
| 503 | 503 | 依赖不可用 | 数据库 / Redis 连不上、未配置 JWT 密钥 |
| 500 | 500 | 未预期异常 | 兜底 |

### 1.3 数据类型约定

- **金额**：`decimal`，单位为元，最多 2 位小数，上限 `99999999.99`。用字符串或数字传都可以，后端按 `BigDecimal` 解析。
- **时间**：ISO-8601 本地时间，无时区后缀，形如 `2026-12-04T02:00:00`。**数据库统一存 UTC**，前端展示时自行加 8 小时。
- **ID**：正整数（`long`）。拍卖/预约的幂等键 `requestId` 为 UUID 字符串。
- **枚举**：

| 枚举 | 取值 |
|---|---|
| `category` | `BOOKS` `DORM` `ELECTRONICS` `SPORTS` `OTHER` |
| `conditionCode` | `NEW` `LIKE_NEW` `GOOD` `FAIR` |
| `saleType` | `FIXED_PRICE`（一口价）`AUCTION`（拍卖） |
| `item.status` | `DRAFT` `PENDING_REVIEW` `REJECTED` `ON_SALE` `AUCTIONING` `RESERVED` `SOLD` `OFF_SHELF` `UNSOLD` `DELETED` |
| `auction.status` | `DRAFT` `OPEN` `SETTLED` `UNSOLD` `CANCELLED` |
| `reservation.status` | `ACTIVE` `COMPLETED` `CANCELLED` `CLOSED` |
| `roles` | `STUDENT` `ADMIN` |

### 1.4 认证方式

**登录态靠一个 HttpOnly Cookie 传递，值是一枚 JWT。** 该方案已定稿，不采用 `Authorization: Bearer`，原因见第 2 节。

- Cookie 名：`MARKET_SESSION`
- 属性：`HttpOnly`、`Path=/`、`SameSite=Lax`、`Max-Age=86400`（24 小时）、HTTPS 下自动带 `Secure`
- 浏览器端**不需要也不应该**手动读取它，`fetch` 同源请求会自动携带
- 非浏览器客户端（curl / Postman）需要自己保存并回传这个 Cookie

### 1.5 CSRF 要求

所有**写操作**（`POST` / `PUT` / `DELETE`）都必须带 CSRF 令牌，否则返回 403。

两步流程：

```http
# 1) 取令牌（同时会 Set-Cookie: XSRF-TOKEN=...）
GET /api/auth/csrf HTTP/1.1

{ "code": 200, "message": "成功", "data": { "headerName": "X-XSRF-TOKEN", "token": "abc123..." } }
```

```http
# 2) 写请求带上同名请求头
POST /api/seller/items HTTP/1.1
Content-Type: application/json
X-XSRF-TOKEN: abc123...
```

> GET 请求不需要 CSRF。
> 前端 `api/request.js` 现在是**每次写请求都先拉一次** `/api/auth/csrf`，多一次往返。令牌在会话内是稳定的，可以缓存到内存里、401/403 时再刷新 —— 这是一处可以自己优化的点（不影响正确性）。

---

## 2. 认证方案（已定稿）

> **决策**：登录态 = JWT（HS256，有效期 24h），载体 = **HttpOnly Cookie**，服务端用 **Redis** 校验会话是否仍然有效。
> **状态**：已定稿，**不改为 `Authorization: Bearer`**。评估过程与被否理由见 2.5。
> **影响面**：`security/SecurityConfig.java`、`security/SessionFilter.java`、`security/LoginSessions.java`、`account/LoginController.java`、`fronted/src/api/request.js`。

本节说明这套方案每个部件各自解决什么问题，以及"能不能换成 Token"这个问题的答案。

### 2.1 名词澄清：这里用的**就是** Token

JWT 就是 Token。Cookie 不是 Token 的对立面，它只是**存放和传输 Token 的容器**。

常见的三种存法：

| 方案 | Token 存在哪 | 谁自动发送 | JS 能否读到 |
|---|---|---|---|
| A. HttpOnly Cookie（本项目） | 浏览器 Cookie 罐 | 浏览器自动带 | **不能** |
| B. `Authorization: Bearer` + localStorage | localStorage | 前端代码手动加头 | 能 |
| C. `Authorization: Bearer` + 内存变量 | JS 变量 | 前端代码手动加头 | 能（但仅当前页） |

JWT 的签发、校验、过期、签名逻辑在 A 和 B 里**完全一样**，差别只有"这串字符串放在哪、谁负责发出去"。

### 2.2 选择 Cookie 载体的理由（按决定性排序）

1. **WebSocket 握手带不了自定义请求头**。浏览器原生 `WebSocket` API 不支持设置 header，`/ws` 若用 Bearer Token 只能塞进 URL 查询串（`/ws?token=xxx`），而 URL 会进 access log、浏览器历史、Referer。用 Cookie 时握手自动携带，`MarketSocket.identity()` 直接靠 `socket.getPrincipal()` 就能拿到身份。**这是最硬的一条，也是"同源浏览器应用"这个前提下的最优解。**
2. **防 XSS 窃取**。`HttpOnly` 意味着 `document.cookie` 读不到它。`localStorage` 方案对任何一段被注入的脚本都是敞开的 —— 而二手平台恰好有大量用户生成的文本（标题、描述、聊天消息），XSS 面不小。
3. **不用自己管存储与过期**。Cookie 由浏览器按 `Max-Age` 自动管理，关标签页、换页面都还在；`localStorage` 方案要自己处理"什么时候清、什么时候续"。

三条里有两条是硬约束（1、2），第 3 条是顺带收益 —— 所以这不是"图省事"，是权衡后的选择。

### 2.3 已知代价与对应的处理方式

Cookie 是**浏览器自动发送**的，这带来几个必须正面处理的代价。逐个列清楚，说明它们都被覆盖了：

| 代价 | 说明 | 本项目的处理 |
|---|---|---|
| **CSRF** | 别的站点诱导用户发请求，Cookie 会被自动带上 | `SameSite=Lax`（跨站 POST 不带 Cookie）+ `CookieCsrfTokenRepository` 双提交校验（`XSRF-TOKEN` Cookie 与 `X-XSRF-TOKEN` 请求头必须一致），见 1.5 |
| **JS 读不到凭证** | 前端无法自己判断"是否已登录" | 统一调 `GET /api/auth/me`，401 即视为未登录；前端不维护登录态副本，避免两处状态不一致 |
| **跨域部署麻烦** | 前后端不同域时，Cookie 默认不发送 | 当前是同源部署（Vite 代理 `/api`、`/ws`）。若将来前后端分域，需 `SameSite=None; Secure` + CORS `allowCredentials(true)` + 前端 `credentials: 'include'` |
| **非浏览器客户端要手动带** | curl / Postman 不自动存 Cookie | 用 `-c` / `-b` 保存与回传（见第 14 节脚本） |

> CSRF 防护不是"多余的代码"，而是选了 Cookie 就必须付的成本。它已经用两行配置 + 一个前端请求头解决，成本极低。

### 2.4 Redis 校验的作用：让会话可以被"主动作废"

这是本方案最容易被质疑的一点：既然 JWT 是无状态的，为什么每个请求还要查一次 Redis？

答案一句话：**为了能作废。**

`LoginSessions` 实际做了两件事：

```
issue()        → 签发 JWT（jti = 随机 sessionId），并把 sessionId 写进 Redis：campus-market:session:{userId}
authenticate() → 验签 JWT + 检查 Redis 里的 sessionId 是否等于 JWT 里的 jti
```

纯 JWT 签出去就收不回来，只有两个办法让它失效：

- 等它自己过期（本项目 24 小时 —— 用户点了"退出登录"，那枚 token 在别人手里还能用 24 小时）；
- 轮换密钥（会把所有用户一起踢下线）。

加上 Redis 之后：

- `logout()` 删掉 Redis 里的 key → 这枚 token 立刻失效（`revoke()` 还用了一段 Lua 做"比对后再删"，避免并发登录时误删新会话）；
- 再登录会覆盖同一个 key → 老的 sessionId 对不上 → **后登录踢掉先登录**（单会话策略）；
- 管理员禁用账号 → `activeNickname()` 返回 null → 立即失效。

**所以这套实现本质上是"JWT 编码的会话"，而不是"无状态 JWT"。** 这是设计上的主动选择：

- 代价：每个请求多一次 Redis 往返；Redis 成为关键依赖（它挂了全员 503）。
- 收益：能踢人、能立刻退出、能单会话控制 —— 对"有登录 / 退出 / 封号"的普通业务，这些是刚需，不是加分项。

**适用边界**：当前假设"单集群、共享一个 Redis"。如果将来要求"多机房、Redis 不可用时仍可读"，才需要重新评估这层校验 —— 届时方案是砍掉 Redis、把有效期缩到 15 分钟并加 refresh token。**现在不满足这个前提，所以不做。**

### 2.5 为什么不用 `Authorization: Bearer`（决策依据）

两个方案的能力对比：

| 维度 | A. HttpOnly Cookie（**采用**） | B. Bearer Token + localStorage |
|---|---|---|
| 防 XSS 窃取 | ✅ JS 读不到 | ❌ 任何注入脚本都能读 |
| WebSocket 握手 | ✅ 自动携带，零额外代码 | ❌ 只能塞 URL 或子协议，token 会进日志 |
| CSRF 防护 | ❌ 必须做（已用 SameSite + 双提交令牌解决） | ✅ 天然免疫 |
| 前端复杂度 | ✅ 什么都不用管 | ❌ 要自己存、自己加头、自己处理过期 |
| 跨域部署 | ⚠️ 需要 SameSite=None + CORS credentials | ✅ 天然友好 |
| 移动端 / 第三方调用 | ⚠️ 需手动管理 Cookie | ✅ 更符合主流 SDK 习惯 |

**结论**：本项目是**同源浏览器应用 + 自带 WebSocket + 有大量用户生成文本**。在这个组合下，方案 B 会同时丢掉"防 XSS"和"WebSocket 免改造"两项，换来的唯一好处是省掉 CSRF —— 而 CSRF 已经用两行配置解决了。**收益小于代价，因此不采用。**

如果将来要做原生 App 或对外开放 API，那时再为那条链路单独加一套 Bearer 认证（Spring Security 支持多套 filter chain 并存），而不是把 Web 端也改掉。

---

## 3. 接口总览

| # | 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|---|
| 1 | GET | `/api/health` | 公开 | 健康检查 |
| 2 | GET | `/api/auth/csrf` | 公开 | 获取 CSRF 令牌 |
| 3 | POST | `/api/auth/register` | 公开 | 注册 |
| 4 | POST | `/api/auth/login` | 公开 | 登录（下发 Cookie） |
| 5 | GET | `/api/auth/me` | 登录 | 当前账号 |
| 6 | POST | `/api/auth/logout` | 登录 | 退出 |
| 7 | GET | `/api/items` | 公开 | 首页商品（固定 24 条） |
| 8 | GET | `/api/items/search` | 公开 | 商品检索 + 分页 |
| 9 | GET | `/api/items/{id}` | 公开 | 商品详情 |
| 10 | GET | `/api/items/{id}/image` | 公开 | 商品图片（二进制） |
| 11 | GET | `/api/items/{id}/quote` | 公开 | 拍卖实时行情 |
| 12 | GET | `/api/seller/items` | STUDENT | 我的商品 |
| 13 | POST | `/api/seller/items` | STUDENT | 发布（存为草稿） |
| 14 | PUT | `/api/seller/items/{id}` | STUDENT | 修改（回到草稿） |
| 15 | POST | `/api/seller/items/{id}/submit` | STUDENT | 提交审核 |
| 16 | POST | `/api/seller/items/{id}/withdraw` | STUDENT | 下架 |
| 17 | DELETE | `/api/seller/items/{id}` | STUDENT | 删除草稿 |
| 18 | POST | `/api/seller/items/{id}/image` | STUDENT | 上传图片 |
| 19 | GET | `/api/admin/reviews` | ADMIN | 待审列表 |
| 20 | GET | `/api/admin/reviews/{id}/image` | ADMIN | 待审商品图片 |
| 21 | POST | `/api/admin/reviews/{id}` | ADMIN | 审核 |
| 22 | POST | `/api/auctions/{itemId}/bids` | STUDENT | 出价 |
| 23 | GET | `/api/reservations` | STUDENT | 我的预约（买卖双方） |
| 24 | POST | `/api/reservations` | STUDENT | 预约（锁定商品） |
| 25 | POST | `/api/reservations/{id}/confirm` | STUDENT | 确认面交 |
| 26 | POST | `/api/reservations/{id}/cancel` | STUDENT | 取消预约 |
| 27 | GET | `/api/conversations` | STUDENT | 会话列表 |
| 28 | POST | `/api/conversations` | STUDENT | 打开/创建会话 |
| 29 | GET | `/api/conversations/{id}/messages` | STUDENT | 消息列表 |
| 30 | POST | `/api/conversations/{id}/messages` | STUDENT | 发送消息 |
| 31 | POST | `/api/conversations/{id}/read` | STUDENT | 上报已读 |
| 32 | WS | `/ws` | STUDENT | 实时通知 + 拍卖行情订阅 |

---

## 4. 健康检查

### GET `/api/health`

无需参数。

```json
{ "code": 200, "message": "成功", "data": { "status": "UP" } }
```

> 注意：这个接口不探数据库和 Redis，只表示 Web 进程活着。

---

## 5. 账号

### 5.1 POST `/api/auth/register`

| 项 | 值 |
|---|---|
| 权限 | 公开（需 CSRF） |
| 成功 | `201` |

请求体：

```json
{
  "phone": "13800000000",
  "nickname": "小明",
  "password": "Test12345"
}
```

| 字段 | 类型 | 必填 | 规则 |
|---|---|---|---|
| `phone` | string | 是 | 11 位中国大陆手机号（自动补 `+86`），或带 `+` 的 E.164 国际号 |
| `nickname` | string | 是 | 1–40 字符，首尾空格会被去除 |
| `password` | string | 是 | ≥8 字符；UTF-8 ≤72 字节（BCrypt 硬上限）；不得与手机号相同；不得是常见弱口令；字母/数字/符号三类中**至少两类** |

成功：`{ "code": 201, "message": "创建成功", "data": null }`

错误：

| code | message | 触发条件 |
|---|---|---|
| 400 | 请输入有效的手机号。 | 号码格式不合法 |
| 400 | 昵称须为 1 至 40 个字符。 | 昵称为空或超长 |
| 400 | 请输入密码。 | 密码为空 |
| 400 | 密码至少 8 个字符。 | 长度不足 |
| 400 | 密码过长，UTF-8 编码最多 72 字节。 | 超出 BCrypt 上限 |
| 400 | 密码不能与手机号相同。 | 如手机号 `13800000000` 配同值密码 |
| 400 | 该密码过于常见，请换一个。 | 命中弱口令黑名单（`11111111` / `12345678` / `password` 等） |
| 400 | 密码需同时包含字母和数字（或符号）。 | 纯数字或纯字母 |
| 409 | 该手机号已注册。 | — |
| 503 | 学生角色尚未初始化。 | 角色表缺 `STUDENT` |

> 复杂度要求只有"三类中至少两类"，**没有**强制大写+小写+符号：NIST SP 800-63B 已经明确
> 反对强制复杂度与定期更换（实际效果是把用户逼成 `Password1!`）。长度优先于复杂度。
> 72 字节是算法限制而不是业务参数，所以它不在 `app.*` 配置里。

> 注册成功后不会自动登录，需要再调一次 `/api/auth/login`。

### 5.2 POST `/api/auth/login`

| 项 | 值 |
|---|---|
| 权限 | 公开（需 CSRF） |
| 成功 | `200` + `Set-Cookie: MARKET_SESSION=...` |

请求体：

```json
{ "phone": "13800000000", "password": "Test12345" }
```

成功响应：

```json
{
  "code": 200,
  "message": "成功",
  "data": {
    "id": 12,
    "nickname": "小明",
    "roles": ["STUDENT"]
  }
}
```

响应头：

```http
Set-Cookie: MARKET_SESSION=eyJhbGciOiJIUzI1NiJ9...; Path=/; Max-Age=86400; HttpOnly; SameSite=Lax
```

错误：

| code | message | 说明 |
|---|---|---|
| 400 | 请输入有效的手机号。 | 手机号格式不对 |
| 401 | 手机号或密码错误。 | 密码错、账号不存在、账号被禁用，**统一同一句**（防账号枚举） |
| 503 | 登录服务尚未配置签名密钥。 | 未设置 `APP_JWT_SECRET` |
| 503 | 服务暂时不可用，请稍后重试。 | Redis 不可用 |

> 同一账号再次登录会覆盖 Redis 里的会话，**之前的 Cookie 立即失效**（单会话策略）。
> 密码校验用了固定 dummy hash，账号不存在时也走一次 BCrypt，避免通过响应时间判断手机号是否注册。

### 5.3 GET `/api/auth/me`

| 项 | 值 |
|---|---|
| 权限 | 登录 |

成功：

```json
{ "code": 200, "message": "成功", "data": { "id": 12, "nickname": "小明", "roles": ["STUDENT"] } }
```

未登录：`401 请先登录后再操作。`

### 5.4 POST `/api/auth/logout`

| 项 | 值 |
|---|---|
| 权限 | 登录（需 CSRF） |
| 成功 | `200` + `Set-Cookie: MARKET_SESSION=; Max-Age=0` |

```json
{ "code": 200, "message": "成功", "data": null }
```

同时删除 Redis 里的会话，服务端立即生效（不只是清浏览器 Cookie）。

---

## 6. 商品浏览

### 6.1 GET `/api/items`

首页列表，固定返回最多 24 条，按发布时间倒序。

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `keyword` | string | 否 | 匹配标题或校区（`LOCATE` 模糊匹配，非全文索引） |
| `category` | string | 否 | 分类枚举，**非法值返回 400**（与 6.2 共用同一套校验） |

```json
{
  "code": 200,
  "message": "成功",
  "data": [
    {
      "id": 31,
      "title": "高等数学 第七版",
      "category": "BOOKS",
      "campus": "东校区",
      "conditionCode": "GOOD",
      "saleType": "FIXED_PRICE",
      "displayPrice": 25.00,
      "hasBids": false,
      "hasImage": true,
      "publishedAt": "2026-12-04T09:12:33.123"
    }
  ]
}
```

> `displayPrice` 的计算规则：一口价取 `price`；拍卖取 `当前最高价`，无人出价时取 `起拍价`。

### 6.2 GET `/api/items/search`

| 参数 | 类型 | 默认 | 规则 |
|---|---|---|---|
| `keyword` | string | `""` | ≤100 字符 |
| `category` | string | `""` | 必须是合法分类，否则 400 |
| `saleType` | string | `""` | `FIXED_PRICE` / `AUCTION` / 空 |
| `minPrice` | decimal | — | ≥0，≤2 位小数 |
| `maxPrice` | decimal | — | 同上；`minPrice > maxPrice` 报 400 |
| `sort` | string | `recent` | `recent` / `price-asc` / `price-desc` |
| `page` | int | `1` | ≥1；传了 `cursor` 时忽略 |
| `pageSize` | int | `12` | 1–48 |
| `cursor` | string | — | 游标（上一页响应里的 `nextCursor`），**只支持 `sort=recent`** |

成功：

```json
{
  "code": 200,
  "message": "成功",
  "data": {
    "items": [ { "id": 31, "title": "高等数学 第七版", "displayPrice": 25.00, "publishedAt": "..." } ],
    "page": 1,
    "hasNext": true,
    "nextCursor": "MTc2NDgzMzQ1MzEyMzo4MQ"
  }
}
```

错误：`400 请检查商品筛选或分页参数。` / `400 请填写有效的价格区间，最低价不能高于最高价。` /
`400 分页游标无效，请重新筛选。` / `400 游标翻页只支持按最新发布排序。`

> 实现是 `LIMIT pageSize+1` 多取一条来判断 `hasNext`，不需要额外的 `COUNT(*)`。
>
> **两种翻页方式并存**：不传 `cursor` 走 `LIMIT/OFFSET`（兼容老客户端）；传 `cursor` 走
> keyset 分页 —— `WHERE (published_at,id) < (游标)`，翻到第 500 页和第 1 页一样快，
> 也不会因为别人新发商品而"跳条"。游标是 `base64url(publishedAt毫秒:itemId)`，
> 客户端不要解析它，原样回传即可。价格排序的基准会变（有人出价就变），所以游标只支持 `recent`。

### 6.3 GET `/api/items/{id}`

返回商品全量信息。仅当"已通过审核且未删除"时可见。

```json
{
  "code": 200,
  "message": "成功",
  "data": {
    "id": 31,
    "sellerId": 8,
    "title": "高等数学 第七版",
    "description": "九成新，无笔记。",
    "category": "BOOKS",
    "campus": "东校区",
    "conditionCode": "GOOD",
    "saleType": "AUCTION",
    "price": null,
    "status": "AUCTIONING",
    "version": 2,
    "reviewReason": null,
    "auctionId": 7,
    "startPrice": 10.00,
    "bidIncrement": 2.00,
    "highestPrice": 16.00,
    "durationMinutes": 1440,
    "endsAt": "2026-12-05T02:00:00",
    "hasImage": true
  }
}
```

错误：`404 商品不存在或尚未公开。`

### 6.4 GET `/api/items/{id}/image`

返回 `image/png` 或 `image/jpeg` 二进制流，**不是 JSON**。
未公开商品返回 404，避免通过图片探测未过审内容。

### 6.5 GET `/api/items/{id}/quote`

拍卖行情，用于详情页轮询（后端带 3 秒 Redis 缓存）。

```json
{
  "code": 200,
  "message": "成功",
  "data": {
    "auctionId": 7,
    "highestPrice": 16.00,
    "nextMinimum": 18.00,
    "endsAt": "2026-12-05T02:00:00"
  }
}
```

| 字段 | 说明 |
|---|---|
| `highestPrice` | 当前最高价，无人出价时为 `null` |
| `nextMinimum` | 下一笔出价的最低有效金额 = `max(起拍价, 最高价 + 加价幅度)` |

错误：`404 当前拍卖已结束。`（拍卖已截止或未开始）

---

## 7. 卖家：发布与维护

> 以下接口均要求 `ROLE_STUDENT`，并且只能操作**自己**的商品。

### 7.1 GET `/api/seller/items`

返回当前卖家的非删除商品，按最近更新倒序，**分页**。

| 参数 | 类型 | 默认 | 规则 |
|---|---|---|---|
| `page` | int | `1` | <1 时按 1 处理 |
| `pageSize` | int | `20` | 收敛到 1–100 |

```json
{
  "code": 200,
  "message": "成功",
  "data": [ { "id": 31, "title": "...", "status": "DRAFT", "version": 0, "reviewReason": null } ]
}
```

> 返回数组形状不变，前端用"返回条数 == pageSize 就认为可能还有下一页"来判断（不做 COUNT）。
> `reviewReason` 仅当 `status=REJECTED` 时有值，前端用它展示驳回原因。

### 7.2 POST `/api/seller/items`

| 项 | 值 |
|---|---|
| 权限 | STUDENT（需 CSRF） |
| 成功 | `201` |

请求体（一口价）：

```json
{
  "title": "高等数学 第七版",
  "description": "九成新，无笔记。",
  "category": "BOOKS",
  "campus": "东校区",
  "conditionCode": "GOOD",
  "saleType": "FIXED_PRICE",
  "price": 25.00
}
```

请求体（拍卖）：

```json
{
  "title": "机械键盘",
  "description": "87 键，青轴。",
  "category": "ELECTRONICS",
  "campus": "西校区",
  "conditionCode": "LIKE_NEW",
  "saleType": "AUCTION",
  "startPrice": 50.00,
  "bidIncrement": 5.00,
  "durationMinutes": 1440
}
```

| 字段 | 类型 | 必填 | 规则 |
|---|---|---|---|
| `title` | string | 是 | 1–100 字符 |
| `description` | string | 是 | 1–4000 字符 |
| `campus` | string | 是 | 1–64 字符（当前是自由文本） |
| `category` | string | 是 | 分类枚举 |
| `conditionCode` | string | 是 | 成色枚举 |
| `saleType` | string | 是 | `FIXED_PRICE` / `AUCTION` |
| `price` | decimal | 一口价必填 | >0，≤2 位小数，≤99999999.99；拍卖时必须为 `null` |
| `startPrice` | decimal | 拍卖必填 | 同上 |
| `bidIncrement` | decimal | 拍卖必填 | 同上 |
| `durationMinutes` | int | 拍卖必填 | 1–10080（7 天） |

成功：`{ "code": 201, "message": "创建成功", "data": { "id": 31 } }`

> 创建出来是 **`DRAFT`（草稿）**，不会直接出现在集市。必须再调 `/submit` 走审核。
> 拍卖商品在这一步会同时创建一条 `DRAFT` 状态的拍卖记录，开拍时间在审核通过时才确定。

### 7.3 PUT `/api/seller/items/{id}`

请求体同 7.2。

允许修改的状态：`DRAFT` `REJECTED` `OFF_SHELF` `UNSOLD` `ON_SALE`。

**副作用（重要）**：修改后状态一律回到 `DRAFT`，`published_at` 清空，**需要重新提交审核**。若原来是拍卖商品，旧拍卖会被置为 `CANCELLED`，并按新参数重建一条 `DRAFT` 拍卖。

错误：

| code | message |
|---|---|
| 404 | 商品不存在。 |
| 409 | 当前状态不支持修改。 |

> `AUCTIONING`、`RESERVED`、`SOLD` 状态下不能修改。

### 7.4 POST `/api/seller/items/{id}/submit`

无请求体。把 `DRAFT` 提交为 `PENDING_REVIEW`，同时 `version + 1`。

```json
{ "code": 200, "message": "成功", "data": null }
```

错误：`409 请先保存为草稿再提交。`

### 7.5 POST `/api/seller/items/{id}/withdraw`

无请求体。下架 `PENDING_REVIEW` / `ON_SALE` / `AUCTIONING` 的商品，状态改为 `OFF_SHELF`。

错误：`409 已有有效出价，不能下架。`（拍卖已有出价时禁止撤拍）

### 7.6 DELETE `/api/seller/items/{id}`

无请求体。软删除：状态改为 `DELETED`（数据保留，列表不再返回）。

错误：`409 只有草稿可以删除。`

### 7.7 POST `/api/seller/items/{id}/image`

| 项 | 值 |
|---|---|
| 权限 | STUDENT（需 CSRF） |
| Content-Type | `multipart/form-data` |

| 表单字段 | 类型 | 说明 |
|---|---|---|
| `file` | file | JPG / PNG，≤5MB，宽高均 ≤4000px；只保留一张，重复上传会覆盖 |

成功：`{ "code": 200, "message": "成功", "data": null }`

错误：

| code | message |
|---|---|
| 400 | 请上传尺寸不超过 4000 像素的 JPG 或 PNG 图片。 |
| 409 | 请在草稿状态上传图片。 |
| 413 | 上传的文件过大。 |

> 服务端不看文件后缀，而是用 `ImageIO` 真读图片头判断格式，防伪装文件。

---

## 8. 管理员：审核

### 8.1 GET `/api/admin/reviews`

返回 `PENDING_REVIEW` 商品，按提交时间正序（先进先审），**分页**（`page` 默认 1、`pageSize` 默认 20，上限 100）。

```json
{
  "code": 200,
  "message": "成功",
  "data": [ { "id": 31, "title": "...", "version": 3, "sellerId": 8, "hasImage": true } ]
}
```

### 8.2 GET `/api/admin/reviews/{id}/image`

返回待审商品的图片二进制流（学生自己上传时、公开图片接口还看不到）。

### 8.3 POST `/api/admin/reviews/{id}`

| 项 | 值 |
|---|---|
| 权限 | ADMIN（需 CSRF） |

请求体：

```json
{ "version": 3, "approved": true, "reason": null }
```

驳回时：

```json
{ "version": 3, "approved": false, "reason": "描述与图片不符，请补充实拍图。" }
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `version` | long | 是 | 审核列表里拿到的版本号，用于乐观锁 |
| `approved` | boolean | 是 | `true` 通过 / `false` 驳回 |
| `reason` | string | 驳回必填 | 1–500 字符 |

成功：`{ "code": 200, "message": "成功", "data": null }`

审核结果：

- 通过 → 一口价商品 `ON_SALE`；拍卖商品 `AUCTIONING`，同时把拍卖置为 `OPEN` 并计算 `ends_at = now + durationMinutes`。
- 驳回 → `REJECTED`，`reviewReason` 写入驳回原因，卖家可修改后重新提交。

错误：

| code | message |
|---|---|
| 409 | 该商品版本已变更，请刷新审核列表。 |
| 400 | 请填写驳回原因，最多 500 字。 |

> 同一 `(item_id, item_version)` 只能审一次，由数据库唯一索引兜底。

---

## 9. 拍卖出价

### POST `/api/auctions/{itemId}/bids`

| 项 | 值 |
|---|---|
| 权限 | STUDENT（需 CSRF，且不能是卖家本人） |

请求体：

```json
{
  "auctionId": 7,
  "requestId": "9f1c2b7e-3a4d-4c8e-9f01-1a2b3c4d5e6f",
  "amount": 18.00
}
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `auctionId` | long | 是 | 拍卖 ID，防止出价打到已换场次的拍卖上 |
| `requestId` | UUID | 是 | 幂等键。网络重试时带同一个值，不会重复出价 |
| `amount` | decimal | 是 | 必须 ≥ `nextMinimum` |

成功：

```json
{ "code": 200, "message": "成功", "data": { "highestPrice": 18.00 } }
```

错误：

| code | message | 场景 |
|---|---|---|
| 400 | 请填写有效的出价金额。 | 金额格式非法或缺 `requestId` |
| 409 | 当前商品无法竞拍。 | 商品不在 `AUCTIONING`、或卖家给自己出价 |
| 409 | 本场拍卖已结束，请刷新。 | `auctionId` 与当前 OPEN 场次不符 |
| 409 | 本场拍卖已结束。 | 已过 `endsAt` |
| 409 | 当前最低有效出价为 18.00 元。 | 出价低于门槛 |
| 409 | 该请求编号已用于其他出价金额。 | 同一 `requestId` 传了不同金额 |

> **幂等语义**：同一 `requestId` + 同一金额重复提交，返回 200 且不新增记录（返回当前最高价）。
> **并发安全**：先锁商品行、再锁拍卖行（`SELECT ... FOR UPDATE`），全项目统一这个加锁顺序以防死锁。

---

## 10. 预约与面交

### 10.1 GET `/api/reservations`

返回当前用户作为**买家或卖家**的全部预约，按 id 倒序。

```json
{
  "code": 200,
  "message": "成功",
  "data": [
    {
      "id": 5,
      "itemId": 31,
      "title": "高等数学 第七版",
      "sellerId": 8,
      "buyerId": 12,
      "auctionId": null,
      "agreedPrice": 25.00,
      "status": "ACTIVE",
      "buyerConfirmedAt": null,
      "sellerConfirmedAt": null
    }
  ]
}
```

### 10.2 POST `/api/reservations`

| 项 | 值 |
|---|---|
| 权限 | STUDENT（需 CSRF） |
| 成功 | `201` |

请求体：

```json
{ "itemId": 31, "requestId": "3f2a1b0c-..." }
```

成功：`{ "code": 201, "message": "创建成功", "data": { "id": 5 } }`

副作用：商品状态 `ON_SALE` → `RESERVED`，其他人无法再预约（数据库生成列 + 唯一索引保证一件商品只有一笔有效预约）。

错误：

| code | message |
|---|---|
| 400 | 缺少预约请求编号。 |
| 409 | 该商品当前无法预约。 |
| 409 | 该请求编号已用于其他商品。 |

> 拍卖成交后，系统会自动为最高出价者生成一笔 `auctionId` 非空的预约，不需要调这个接口。

### 10.3 POST `/api/reservations/{id}/confirm`

无请求体。买卖双方各自确认一次；**双方都确认后**预约变 `COMPLETED`，商品变 `SOLD`。

```json
{ "code": 200, "message": "成功", "data": null }
```

错误：`409 预约已结束。`

> 重复确认是幂等的：已 `COMPLETED` 时再调直接返回 200。

### 10.4 POST `/api/reservations/{id}/cancel`

无请求体。取消预约，商品回到 `ON_SALE`（拍卖成交的预约则回到 `OFF_SHELF`）。

错误：`409 预约已结束。` / `404`（预约不属于当前用户）

---

## 11. 私聊

### 11.1 GET `/api/conversations`

```json
{
  "code": 200,
  "message": "成功",
  "data": [
    {
      "id": 3,
      "itemId": 31,
      "title": "高等数学 第七版",
      "buyerId": 12,
      "sellerId": 8,
      "peer": "卖家昵称",
      "unread": true
    }
  ]
}
```

| 字段 | 说明 |
|---|---|
| `peer` | 对方昵称（我是买家就显示卖家，反之显示买家） |
| `unread` | 是否有对方发来的、我还没上报已读的消息 |

按 `last_message_at` 倒序。

### 11.2 POST `/api/conversations`

请求体：`{ "itemId": 31 }`

成功：`{ "code": 200, "message": "成功", "data": { "id": 3 } }`

同一买家对同一商品只会有一个会话，重复调用返回同一个 id（`ON DUPLICATE KEY`）。

错误：

| code | message |
|---|---|
| 404 | 商品不存在或尚未公开。 |
| 409 | 不能联系自己。 |

### 11.3 GET `/api/conversations/{id}/messages`

| 参数 | 类型 | 说明 |
|---|---|---|
| `before` | long | 拉历史：返回 id 小于它（不含）的最近 50 条，按 id 升序返回 |
| `after` | long | 拉增量：返回 id 大于它的 50 条。**同时传时 `after` 优先** |

```json
{
  "code": 200,
  "message": "成功",
  "data": [ { "id": 108, "senderId": 12, "body": "你好，还在吗？", "createdAt": "2026-12-04T02:15:30" } ]
}
```

错误：`404 会话不存在。`（不是会话成员时也返回 404，不泄露会话是否存在）

### 11.4 POST `/api/conversations/{id}/messages`

请求体：

```json
{
  "requestId": "c1d2e3f4-...",
  "body": "你好，还在吗？"
}
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `requestId` | UUID | 是 | 幂等键，重发同一个值不会产生重复消息 |
| `body` | string | 是 | 1–2000 字符，首尾空格会被去除 |

成功返回落库后的消息（含服务端 `id` 与 `createdAt`）：

```json
{ "code": 200, "message": "成功", "data": { "id": 108, "senderId": 12, "body": "你好，还在吗？", "createdAt": "2026-12-04T02:15:30" } }
```

错误：

| code | message |
|---|---|
| 400 | 请输入 1 至 2000 字的消息。 |
| 400 | 缺少消息编号。 |
| 409 | 该消息编号已被使用。 | 同一 `requestId` 传了不同内容 |

### 11.5 POST `/api/conversations/{id}/read`

请求体：`{ "messageId": 108 }`

把该会话中对方**至此为止**的消息标记为已读（只会前进，不会回退）。

`messageId` 必须属于路径上的这个会话；**不属于会明确报 400，不会静默成功**。同一条消息重复上报是幂等的，始终返回 200。

```json
{ "code": 200, "message": "成功", "data": null }
```

| 状态码 | message | 触发条件 |
|---|---|---|
| 400 | 该消息不属于当前会话。 | `messageId` 存在于别的会话，或压根不存在（含漏传时的 0） |
| 404 | 会话不存在。 | 会话 id 不存在，或当前用户不是该会话的买家/卖家 |
| 401 | — | 未登录 / 会话失效 |

---

## 12. WebSocket 实时推送

### 12.1 连接

```
ws://localhost:8080/ws
```

- 握手时浏览器会带上 `MARKET_SESSION` Cookie，服务端据此鉴权。
- 必须是 `STUDENT` 角色且会话有效；否则连接立即被以 `1008 POLICY_VIOLATION` 关闭。
- **除订阅指令外，客户端不发消息**（订阅见 12.2）。收到其他类型的文本帧、非法 JSON、或 `itemId <= 0`，连接都会被直接关闭（`1008` / `1003`）。

### 12.2 消息格式

均为 JSON 文本帧。

**新消息提醒**

```json
{ "type": "chat", "conversationId": 3 }
```

> 收到后应调 `GET /api/conversations/{id}/messages?after={最后一条id}` 拉增量，前端不要指望推送里带消息正文。

**拍卖结算**

```json
{
  "type": "auction-settled",
  "auctionId": 7,
  "reservationId": 5,
  "outcome": "SETTLED"
}
```

| 字段 | 说明 |
|---|---|
| `reservationId` | 流拍时为 `null` |
| `outcome` | `SETTLED`（成交）/ `UNSOLD`（流拍） |

卖家会收到全部结算通知；买家只在成交时收到。

**预约被取消（拍卖成交的订单）**

```json
{ "type": "reservation-closed", "itemId": 31, "reservationId": 5 }
```

> 只推给**卖家**：买家自己点的取消他知道，卖家不知道 —— 而这单取消后商品会变成 `OFF_SHELF`，
> 卖家必须 `PUT /api/seller/items/{id}` 改一遍（回 `DRAFT`）再提交审核才能重新上架。
> 前端收到后应提示卖家，并刷新"我的发布"。

**拍卖价格变化（需先订阅）**

进入商品详情页后发一条订阅指令，离开时退订：

```json
{ "type": "watch",   "itemId": 31 }
{ "type": "unwatch", "itemId": 31 }
```

之后任何人对这件商品出价成功，所有订阅者都会收到：

```json
{
  "type": "auction-price",
  "itemId": 31,
  "auctionId": 7,
  "highestPrice": 130.00,
  "nextMinimum": 140.00
}
```

| 字段 | 说明 |
|---|---|
| `highestPrice` | 本次出价后的最高价 |
| `nextMinimum` | 下一次最低有效出价（`highestPrice + bidIncrement`） |

订阅规则：

- 单连接最多同时订阅 **10** 件商品，超出后该条订阅被忽略（不报错）。
- 重复订阅同一 `itemId` 是幂等的，重连后重放订阅不会出错。
- 断线重连后**必须重放订阅**：新连接上没有任何订阅关系（前端 `live.js` 用一个 `Set` 记住了这件事）。
- 消息**不含出价人身份**，只有价格。要显示"谁出价了"应另查公开信息。

> 推送发生在事务提交之后（`@TransactionalEventListener` 的 `AFTER_COMMIT`），所以不会推出一个之后被回滚的价格。
> 这条通道只对**当前实例**的连接有效；多副本部署需要额外的 Redis Pub/Sub 扇出，见 §15。
> 前端仍保留 15 秒轮询 `GET /api/items/{id}/quote` 作为兜底 —— WebSocket 断线期间不至于一直显示旧价格。

---

## 13. 完整业务状态机

### 13.1 商品

```
                  ┌────────────── submit ──────────────┐
   create          │                                    ▼
   ──────► DRAFT ──┘                          PENDING_REVIEW
             ▲                                     │      │
             │ revise                       通过  │      │ 驳回
             │                                     ▼      ▼
        ON_SALE ◄── publish ──────────────────┐  REJECTED
             │  AUCTIONING                    │      │
             │                                │      │ revise
      reserve│ / 拍卖成交                      └──────┘
             ▼
         RESERVED ── 双方确认 ──► SOLD
             │
             │ 取消
             ▼
          ON_SALE（拍卖成交的 → OFF_SHELF）

   任意可下架状态 ──withdraw──► OFF_SHELF
   仅 DRAFT ──delete──► DELETED（软删除，终态）
   拍卖无人出价 ──结算──► UNSOLD ──revise──► DRAFT
```

### 13.2 拍卖

```
DRAFT ──审核通过 openAuction──► OPEN ──到期结算──► SETTLED（有出价）
                                 │
                                 ├──到期结算──► UNSOLD（无出价）
                                 └──下架/修改──► CANCELLED
```

### 13.3 预约

```
ACTIVE ──双方确认──► COMPLETED（商品 → SOLD）
   │
   └──任一方取消──► CANCELLED（商品 → ON_SALE / OFF_SHELF）
```

---

## 14. curl 快速验证

```bash
# 0) 环境变量
BASE=http://localhost:8080
JAR=/tmp/campus-cookies.txt

# 1) 取 CSRF（拿令牌 + 种 Cookie）
TOKEN=$(curl -s -c $JAR "$BASE/api/auth/csrf" | sed 's/.*"token":"\([^"]*\)".*/\1/')

# 2) 注册
curl -s -b $JAR -c $JAR -X POST "$BASE/api/auth/register" \
  -H "Content-Type: application/json" -H "X-XSRF-TOKEN: $TOKEN" \
  -d '{"phone":"13800000000","nickname":"测试","password":"Test12345"}'

# 3) 登录（Cookie 会写进 $JAR）
TOKEN=$(curl -s -b $JAR -c $JAR "$BASE/api/auth/csrf" | sed 's/.*"token":"\([^"]*\)".*/\1/')
curl -s -b $JAR -c $JAR -X POST "$BASE/api/auth/login" \
  -H "Content-Type: application/json" -H "X-XSRF-TOKEN: $TOKEN" \
  -d '{"phone":"13800000000","password":"Test12345"}'

# 4) 查当前账号
curl -s -b $JAR "$BASE/api/auth/me"

# 5) 发布商品
TOKEN=$(curl -s -b $JAR -c $JAR "$BASE/api/auth/csrf" | sed 's/.*"token":"\([^"]*\)".*/\1/')
curl -s -b $JAR -X POST "$BASE/api/seller/items" \
  -H "Content-Type: application/json" -H "X-XSRF-TOKEN: $TOKEN" \
  -d '{"title":"高数教材","description":"九成新","category":"BOOKS","campus":"东校区","conditionCode":"GOOD","saleType":"FIXED_PRICE","price":25}'
```

> 每次写请求前都要重新取一次 CSRF（因为令牌可能被轮换），这是脚本里最容易被忽略的一步。

---

## 15. 已知限制

| 项 | 说明 |
|---|---|
| 单会话 | 同账号后登录会顶掉先登录的会话（设计如此，见 2.4） |
| 无刷新令牌 | 会话固定 24 小时，到期需重新登录 |
| CSRF 每次重取 | 前端每个写请求都会先调一次 `/api/auth/csrf`，多一次往返；令牌在会话内稳定，可缓存后 401/403 再刷新 |
| 检索未用索引 | 关键词用 `LOCATE` 做包含匹配，数据量大后需改全文索引或 `LIKE 'x%'` |
| 会话列表未分页 | `/api/conversations` 仍全量返回（卖家/审核列表已分页） |
| 结算重试无上限 | 竞争失败改为 `return` 后不会再刷 ERROR，但真出现数据不一致仍会每轮重试；彻底解决要给 `auctions` 加 `retry_count` |
| 游标仅支持按时间排序 | 价格排序的基准会随出价变化，用游标会漏数据，因此直接 400 |
| 校区 CHECK 对老库不生效 | `ck_items_campus` 已并入 `sql/01_create_schema.sql` 的 `items` 建表段；`CREATE TABLE IF NOT EXISTS` 不会给已存在的表补约束，老库要手工执行文件末尾注释里的清洗 + `ALTER` |
| 推送只对单实例有效 | `watchers` / `clients` 是 JVM 内存表。多副本部署时，A 实例收到的出价推不到 B 实例上订阅的人，且不会报错。需要改成 Redis Pub/Sub 扇出（`PUBLISH auction-price:{itemId}`，各实例订阅后推本地连接） |
| 广播无合并窗口 | 热门商品被高频连续出价时，每次出价都会向每个订阅者推一条。设为课程规模可接受；真出现突发流量应加 200ms 合并（只推最新价，中间值丢弃） |
| WebSocket 鉴权 10 秒窗口 | 踢人/降权最多延迟 10 秒生效（见 `MarketSocket.RECHECK_MILLIS`），换取每条推送不查库 |

---

## 16. 变更记录

### 2026-12-14 · 改造清单全部落地

| 影响面 | 变化 | 兼容性 |
|---|---|---|
| `GET /api/items` | 分类非法从"返回空列表"改成 `400` | ⚠️ 行为变化（前端未使用该接口） |
| `GET /api/items/search` | 新增 `cursor` 参数与 `nextCursor` 字段；`items[]` 多返回 `publishedAt` | 向后兼容 |
| `GET /api/seller/items` | 新增 `page` / `pageSize`（默认 20，上限 100） | 返回数组形状不变 |
| `GET /api/admin/reviews` | 同上 | 返回数组形状不变 |
| `POST /api/auth/register` | 密码增加复杂度、黑名单、禁止等于手机号；错误提示细分 | ⚠️ 弱口令不再可注册 |
| `POST /api/seller/items`、`PUT /api/seller/items/{id}` | 请求体走 Bean Validation（`title`/`description`/`campus` 非空），校验失败仍是 `Result` 结构 | 兼容 |
| `campus` 字段 | 必须是 `东校区/西校区/南校区/北校区` 之一 | ⚠️ 存量自由文本会被拒，需清洗 |
| `POST /api/auctions/{itemId}/bids` | 出价成功后主动失效行情缓存（最多旧 3 秒 → 立即刷新） | 兼容 |
| `GET /api/items/{id}/image` | 增加 `Cache-Control: max-age=31536000, public, immutable` 与 `ETag` | 兼容，换图仍是新 URL |
| WebSocket | 新增下行消息 `reservation-closed` | 旧客户端忽略未知 type 即可 |
| 定时任务 | 新增预约超时任务（`app.reservation.*`），`@EnableScheduling` 移到启动类 | 需确认 `app.reservation.enabled` |

### 2026-12-14 · 拍卖价格实时推送（需求-29）

| 影响面 | 变化 | 兼容性 |
|---|---|---|
| WebSocket 上行 | 新增订阅指令 `{"type":"watch"\|"unwatch","itemId":N}`；此前任何上行帧都会断开连接 | ⚠️ 旧客户端从不发消息，因此不受影响；但**不要**在连接上发其他内容 |
| WebSocket 下行 | 新增 `auction-price`（`itemId` / `auctionId` / `highestPrice` / `nextMinimum`） | 旧客户端忽略未知 type |
| 出价事务 | `BidService.bid()` 成功提交后发布 `AuctionPriceChanged`，由 `MarketSocket` 广播给订阅者 | 兼容，事务内不产生额外 IO |
| 前端详情页 | 进入订阅、离开退订；轮询间隔 4 秒 → 15 秒（降级为兜底）；新增 `fronted/src/live.js` 管理订阅与重连重放 | 行为更实时，负载更低 |
