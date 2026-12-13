<div align="center">

<img src="./frontend/public/logo.png" width="132" alt="API2API Logo" />

# API2API

**一个入口连接多种 AI API：协议转换、智能路由、故障切换与用量治理。**

[![Java](https://img.shields.io/badge/Java-17-ED8B00.svg?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.3-6DB33F.svg?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![React](https://img.shields.io/badge/React-19-61DAFB.svg?logo=react&logoColor=1F2328)](https://react.dev/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1.svg?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Docker](https://img.shields.io/badge/Docker_Compose-ready-2496ED.svg?logo=docker&logoColor=white)](https://docs.docker.com/compose/)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](./LICENSE)

[快速开始](#快速开始)&ensp;|&ensp;[网关调用](#网关调用)&ensp;|&ensp;[协议转换说明](./CLAUDE_MESSAGES_CONVERSION.md)&ensp;|&ensp;[许可证](./LICENSE)&ensp;|&ensp;[参与贡献](#参与贡献)

</div>

<br/>

API2API 是一个面向 AI 应用的多协议网关与管理平台。客户端可以继续使用熟悉的 Claude Messages、OpenAI Responses 或 OpenAI Chat Completions 接口，API2API 会根据配置完成鉴权、模型映射、协议转换和供应商路由，并以客户端所选协议返回结果。

它适合需要统一管理多个模型供应商、平滑迁移 SDK、提供内部 AI API 服务，或希望集中治理密钥、额度与用量的团队。

> [!NOTE]
> 项目当前处于早期开发阶段，配置结构、数据库迁移与接口细节仍可能演进。生产使用前请完成安全加固与兼容性验证。

<br/>

## 目录

- [为什么选择 API2API](#为什么选择-api2api)
- [核心能力](#核心能力)
- [支持的协议](#支持的协议)
- [快速开始](#快速开始)
- [首次配置](#首次配置)
- [网关调用](#网关调用)
- [架构概览](#架构概览)
- [技术栈](#技术栈)
- [本地开发](#本地开发)
- [生产部署](#生产部署)
- [安全建议](#安全建议)
- [参与贡献](#参与贡献)
- [许可证](#许可证)

<br/>

## 为什么选择 API2API

接入多个 AI 供应商后，应用通常需要同时处理协议差异、模型命名、密钥管理、渠道故障和用量统计。把这些逻辑散落在每个业务应用中，会让升级与迁移越来越困难。

API2API 将它们收敛为一个统一网关：

| 层面 | API2API 的作用 |
|---|---|
| **协议** | 对外暴露主流兼容接口，在网关内完成请求、响应与流式事件转换 |
| **模型** | 将客户端模型名映射到不同渠道的真实模型，并维护模型排除列表 |
| **路由** | 按优先级选择可用渠道，在失败时尝试候选渠道 |
| **凭据** | 为调用方签发独立 API Key，通过管理员分组限制可用模型，管理员设置分组共享额度，用户设置自己 Key 的每日上限 |
| **治理** | 记录调用结果、延迟和 Token，提供用户端与管理端仪表盘 |

业务应用只依赖一个 Base URL 和一枚 API Key，供应商调整与协议适配留在网关侧完成。

<br/>

## 核心能力

### 协议与路由

- **三种客户端入口** — 兼容 Claude Messages、OpenAI Responses 和 OpenAI Chat Completions
- **协议双向转换** — 按转换定义处理消息、工具调用、推理内容、用量与流式事件
- **模型映射** — 将统一模型名映射到供应商渠道中的具体模型
- **优先级路由** — 为同一模型配置多个渠道及其优先顺序
- **故障切换** — 根据上游失败类型决定是否继续尝试候选渠道
- **流式响应** — 转发并转换 Server-Sent Events，支持首字节与空闲超时控制

### 访问与用量治理

- **独立 API Key** — 为不同用户或应用签发、禁用、删除和查看密钥
- **模型分组** — 后台统一管理模型和渠道排除列表，前台 API Key 只能选择已有分组
- **限流** — 后台配置模型分组的日、周、月共享额度，用户在前台配置自己 Key 的各模型每日上限，任一规则耗尽返回 429
- **调用记录** — 查询请求协议、模型、渠道、状态、耗时和 Token 明细
- **双层门户** — 普通用户查看自己的密钥与用量，管理员维护全局配置

### 管理与可观测性

- **供应商渠道管理** — 配置上游地址、协议、渠道密钥和渠道状态
- **模型发现** — 从供应商拉取模型列表，筛选并保存渠道模型
- **转换定义浏览** — 查看协议方向、实现状态和字段映射详情
- **仪表盘** — 展示请求量、成功率、Token 趋势、协议分布和用户排行
- **用户管理** — 创建账号、调整角色与账号状态

<br/>

## 支持的协议

### 客户端入口

| 协议 | Endpoint | 鉴权方式 |
|---|---|---|
| Claude Messages | `POST /v1/messages` | `x-api-key` 或 Bearer Token |
| OpenAI Responses | `POST /v1/responses` | Bearer Token 或 `x-api-key` |
| OpenAI Chat Completions | `POST /v1/chat/completions` | Bearer Token 或 `x-api-key` |
| OpenAI Images | `POST /v1/images/generations`、`/v1/images/edits`、`/v1/images/variations` | Bearer Token 或 `x-api-key` |
| 模型列表 | `GET /v1/models` | Bearer Token 或 `x-api-key` |

### 上游渠道

渠道可配置为 Claude Messages、OpenAI Responses、OpenAI Chat Completions 或 AWS Bedrock Claude Messages（InvokeModel）协议。一次调用是否能够转换到目标渠道，取决于已启用的转换定义与对应能力状态。

详细的 Claude Messages 字段与兼容性说明见 [CLAUDE_MESSAGES_CONVERSION.md](./CLAUDE_MESSAGES_CONVERSION.md)。

<br/>

## 快速开始

### 前置要求

- Docker Engine
- Docker Compose v2

### 使用 Docker Compose 启动

```bash
git clone https://github.com/Jxin-Cai/api2api.git
cd api2api
cp .env.example .env
```

打开 `.env`，至少修改以下敏感配置：

```dotenv
POSTGRES_PASSWORD=replace-with-a-strong-password
ADMIN_PASSWORD=replace-with-a-strong-admin-password
API2API_API_KEY_ENCRYPTION_KEY=replace-with-a-long-random-secret
```

然后启动服务：

```bash
docker compose up -d --build
docker compose ps
```

默认访问地址：

| 服务 | 地址 |
|---|---|
| Web 管理台 | `http://localhost:8989` |
| 管理接口 | `http://localhost:8989/api/*` |
| AI 网关 | `http://localhost:8989/v1/*` |

Docker Compose 默认仅向宿主机暴露前端入口；Nginx 会把 `/api/*` 和 `/v1/*` 代理到后端。

> [!IMPORTANT]
> 示例配置仅用于本地体验。生产环境必须替换密码与加密密钥，并妥善备份 `API2API_API_KEY_ENCRYPTION_KEY`；密钥丢失后，已经加密保存的 API Key 材料将无法解密。

<br/>

## 首次配置

1. 使用 `.env` 中的 `ADMIN_USERNAME` 和 `ADMIN_PASSWORD` 登录管理台。
2. 创建供应商渠道，填写上游地址、协议和供应商 API Key。
3. 拉取或手动添加渠道模型，设置优先模型与路由顺序。
4. 在后台“模型分组”创建分组，只选择该分组不能调用的模型和不能使用的渠道。留空表示不排除。
5. 创建用户；用户在前台创建 API Key 并选择已有模型分组。用户在前台 API Key 编辑面板的“Token 额度”中配置各模型每日上限；管理员仅在后台“限流”页配置模型分组共享额度。
6. 保存首次展示的 API Key 明文；之后可在受控流程中按需查看。

模型分组保存不可用模型 `blockedModels` 和不可用渠道 `blockedChannelIds`。新建或更新分组时提交这两个数组，空数组表示不排除，新增的模型和渠道默认可用。首选路由、故障重试、流式调用和图片桥接都遵循分组限制。V32 和 V33 升级分别把原白名单之外的既有渠道和模型转为排除项，包含暂时停用的渠道模型。原模型白名单为空的分组会排除升级时所有已配置的渠道模型，之后新增的模型默认放行。

“当前支持”和 `GET /v1/models`（兼容 `/v1/model`）只列出未被排除且至少有一个可用渠道支持的模型。渠道模型必须启用且其上游协议仍在渠道映射中；临时限流期间不可用，隔离到期后自动恢复。禁用最后一个支持渠道后模型自动从有效列表消失，其他已启用渠道仍支持时保留；重新启用后自动恢复，手工禁用的渠道模型不会被自动打开。排除配置和限流规则始终保留。分组或 Key 的额度耗尽只限制对应请求，不修改供应商渠道或渠道模型状态。

<br/>

## 网关调用

以下示例假设服务运行在 `http://localhost:8989`，并已经创建可访问 `gpt-4.1-mini` 的 API Key。

### OpenAI Chat Completions

```bash
curl http://localhost:8989/v1/chat/completions \
  -H "Authorization: Bearer YOUR_API2API_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "model": "gpt-4.1-mini",
    "messages": [
      {"role": "user", "content": "Hello from API2API"}
    ]
  }'
```

### OpenAI Responses

```bash
curl http://localhost:8989/v1/responses \
  -H "Authorization: Bearer YOUR_API2API_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "model": "gpt-4.1-mini",
    "input": "Hello from API2API"
  }'
```

### Responses 生图桥接

`POST /v1/responses`（也支持 `/responses`）默认原样转发原生工具和历史，不自动为 Codex 注入工具。依赖本地 Images 渠道生图的部署请设置 `API2API_RESPONSES_IMAGE_BRIDGE_ENABLED=true` 并重启后端，恢复下述桥接行为。
主模型与图片模型独立路由，调用 Key 的模型分组需要同时允许两者；图片渠道仍配置为 `OPENAI_IMAGES`。

```bash
curl http://localhost:8989/v1/responses \
  -H "Authorization: Bearer YOUR_API2API_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "model": "gpt-5.6-sol",
    "input": "生成一张蓝色小猫的插画",
    "store": false,
    "tools": [{
      "type": "image_generation",
      "model": "gpt-image-2.5",
      "quality": "high",
      "size": "1024x1024"
    }],
    "tool_choice": {"type": "image_generation"}
  }'
```

- 指定 `tool_choice: {"type":"image_generation"}`，或只有图片工具时指定 `required`：直接调用 Images 渠道。
- 不指定 `tool_choice` 或使用 `auto`：网关把 `image_generation` 转成内部函数交给主模型，只有主模型实际选中时才走 Images 桥接。其他工具调用仍返回给客户端执行。
- 网关通过 `User-Agent` 或 `originator` 识别 Codex，按需为其已有的工具列表补充图片工具。其他客户端显式声明 `image_generation` 时启用桥接，普通工具请求直接转发。
- 主模型若返回 `image_generation_call`，也一律走 Images 桥接补全，不把上游未真正执行的 hosted 结果当成成功。
- 自动选择路径上，主模型若因桥接工具集返回 4xx（非鉴权/限流），JSON 和流式请求都回退到普通 Responses 透传；流式回退发生在写出 SSE 之前，避免 Codex 把 `response.failed` 当成断流。
- 使用 `none` 或指定其他工具：不会执行图片调用。
- 图片模型取 `tools[].model`；未指定时取环境变量 `API2API_RESPONSES_IMAGE_MODEL`，默认 `gpt-image-2.5`。
- 返回的 `output[]` 中包含 `type: "image_generation_call"`、`status: "completed"` 和 base64 格式的 `result`。图片调用不暴露内部函数名称。
- `stream: true` 返回 Responses SSE，包括图片生成状态、`response.image_generation_call.partial_image` 和最终的 `response.completed`。配置工具的 `partial_images`（0–3）可转发上游的中间图片；上游失败或截断时返回 `response.failed`。
- 每次实际模型调用分别执行鉴权、模型权限、额度检查、渠道故障切换与用量落库；外部响应汇总主模型和图片的用量，`tool_usage.image_generation` 保留图片用量。

图像编辑使用 `action: "edit"`，在 `input[].content[]` 中提供 `input_image`，其 `image_url` 为 PNG/JPEG/WebP 的 base64 data URL。
`action: "auto"` 在直接调用时按是否携带图片选择生成或编辑，在自动工具选择时由主模型决定。
可选的 `input_image_mask.image_url` 同样接受 data URL。编辑请求会转换为 multipart 后调用 `/v1/images/edits`。

桥接采用无状态交互：后续编辑需重传会话内容及此前 `image_generation_call.result`，也可将图片作为 `input_image` 传入。
强制生图（`tool_choice: image_generation`）仍不支持 `previous_response_id` 或 `conversation`，因为本地无法恢复上游历史。
自动选择路径会把这些字段转给主模型；`store` / `background` 在桥接响应中仍按无状态处理。
暂不支持远程图片 URL 或 Files API 的 `file_id`；这些请求会明确报错。
单次最多执行 4 个图片调用，并遵守更小的 `max_tool_calls`；编辑最多 16 张输入图，单张上限 50 MiB、合计 100 MiB。
流式自动选择会实时转发主模型的文本、推理与普通工具参数增量，并据此记录首字耗时和 TPOT。网关在主模型完成后执行选中的图片调用，实时转发部分图片事件。

### Claude Messages

```bash
curl http://localhost:8989/v1/messages \
  -H "x-api-key: YOUR_API2API_KEY" \
  -H "anthropic-version: 2023-06-01" \
  -H "Content-Type: application/json" \
  -d '{
    "model": "claude-sonnet-4-5",
    "max_tokens": 256,
    "messages": [
      {"role": "user", "content": "Hello from API2API"}
    ]
  }'
```

将现有 SDK 的 Base URL 指向 API2API，并使用 API2API 签发的 Key，即可沿用对应协议的客户端调用方式。实际可用模型由绑定到 Key 的模型分组决定。

<br/>

## 架构概览

```mermaid
flowchart LR
    Client["AI 应用 / SDK"] --> Gateway["兼容协议入口<br/>/v1/messages · /v1/responses · /v1/chat/completions"]
    Console["React 管理台"] --> Control["管理 API"]
    Gateway --> Auth["API Key 鉴权<br/>模型权限 · Token 限额"]
    Auth --> Convert["协议解析与转换"]
    Convert --> Route["模型映射与渠道路由"]
    Route --> P1["供应商渠道 A"]
    Route --> P2["供应商渠道 B"]
    Route --> P3["AWS Bedrock"]
    Control --> Config["用户 · Key · 模型组<br/>渠道 · 转换定义"]
    Config --> Auth
    Config --> Convert
    Config --> Route
    Gateway --> Usage["用量记录与仪表盘"]
```

项目采用前后端分离结构：

```text
api2api/
├── backend/                  # Spring Boot 后端
│   └── src/main/
│       ├── java/             # 领域、应用、基础设施与 HTTP 接口
│       └── resources/
│           └── db/migration/ # Flyway 数据库迁移
├── frontend/                 # React + Vite 管理台
├── .github/workflows/        # CI/CD 工作流
├── docker-compose.yml        # 一体化部署
└── README.md
```

<br/>

## 技术栈

| 层面 | 技术 |
|---|---|
| Backend | Java 17、Spring Boot 3.3、Spring MVC、JDBC、MapStruct |
| Frontend | React 19、TypeScript、Vite、Ant Design、TanStack Query、Zustand |
| Database | PostgreSQL 16、Flyway |
| Gateway | Nginx、Server-Sent Events |
| Delivery | Docker Compose、GitHub Actions |

<br/>

## 本地开发

### 环境要求

- JDK 17+
- Maven 3.6.3+
- Node.js 20+
- PostgreSQL 16

### 后端

```bash
cp backend/.env.example backend/.env
cd backend
mvn spring-boot:run
```

后端默认监听 `http://localhost:8080`。启动前请将 `backend/.env` 中的密码与 API Key 加密密钥替换为本地安全值，并确保这些变量已经导入当前进程环境。

运行测试：

```bash
cd backend
mvn test
```

### 前端

```bash
cd frontend
cp .env.example .env
npm ci
npm run dev
```

前端开发服务器默认使用 Vite 地址。当前后端分开运行时，将 `VITE_API_BASE_URL` 设置为 `http://localhost:8080`。

检查类型并构建：

```bash
cd frontend
npm run typecheck
npm test
npm run build
```

<br/>

### Token 限流规则

- 用户在前台 `/app/api-keys` 的 Key 编辑面板“Token 额度”中新增、编辑、停用或移除自己的各模型每日上限，并只读查看分组共享额度。后台不提供 Key 额度配置入口，旧 `/admin/api-keys` 地址跳转到前台 API Key 页面。
- 后台 `/admin/model-groups` 管理全局模型分组及可用渠道；`/admin/token-quotas` 仅管理模型分组限流规则；管理员接口也禁止创建、编辑或删除 Key 规则。普通用户只能读取可选分组和管理自己的 Key，不能修改分组权限或分组额度。
- 额度单位为百万加权 Token：`1` 为 1,000,000，`0.5` 为 500,000。沿用平台加权用量口径，进行中的请求计入预留额度，结束后按实际用量结算。
- 支持每天、每周、每月；默认按 `Asia/Shanghai` 的自然周期重置，周从周一开始。时区沿用 `API2API_MODEL_DAILY_LIMIT_ZONE`。累计规则用于兼容旧 Key 额度，不自动重置。
- 用户自设规则（`USER`）用于当前 Key 的指定模型每日上限，管理员规则（`ADMIN`）用于模型分组额度，两者同时生效。用户写入接口固定 Key、模型和每日周期，并校验 Key 归属；提高、停用或移除自设上限不会改变分组额度，也不会清零用量。升级前已有的管理员 Key 规则保留并只读显示为“历史 Key 额度”，避免升级修改已有额度约束；此类规则不再允许通过管理员接口配置。
- 分组下所有 Key 共享分组额度，Key 规则与分组规则同时生效。默认合计所有模型，也可限制指定模型；多个周期规则同时生效。
- 达到限额返回 `429 rate_limit_error`，周期规则带 `Retry-After`，不触发渠道隔离。已明确为上游用户、分组或 Key 范围的 429 同样不隔离渠道模型。
- V29 自动迁移原分组每日额度与 Key 累计额度。用量记录保存调用时的分组，换组或删除 Key 不会释放原分组已使用的额度；历史用量按升级时所属分组回填。

## 生产部署

仓库内置 [Deploy production](./.github/workflows/deploy.yml) 工作流：

- push 到 `master` 时自动部署
- 支持在 GitHub Actions 页面手动触发
- 通过 SSH 在目标服务器拉取代码并运行 Docker Compose
- 普通参数使用 Repository Variables，密码和 SSH 私钥使用 Repository Secrets

部署前需要配置服务器地址、用户、端口、部署目录、分支和 SSH host key，并提供数据库密码、管理员密码与部署私钥。`API2API_API_KEY_ENCRYPTION_KEY` 通过 Repository Secret 注入。供应商渠道密钥在管理台中配置。

当前内置 Nginx 使用 HTTP 监听，因此 `API2API_LOGIN_COOKIE_SECURE` 默认是 `false`。如果外层反向代理通过 HTTPS 对外提供服务，请将同名 Repository Variable 设置为 `true`。

如果不使用 GitHub Actions，也可以在服务器上直接执行：

```bash
git pull --ff-only
docker compose --env-file .env -p api2api up -d --build --remove-orphans
docker compose --env-file .env -p api2api ps
```

<br/>

## 安全建议

- 不要提交 `.env`、供应商 Token、API Key、数据库密码或 SSH 私钥
- 生产环境必须更换默认管理员密码、数据库密码和 API Key 加密密钥
- 使用 HTTPS 反向代理对外提供服务，并限制管理端入口的网络访问
- 为不同应用签发独立 API Key，配置最小模型权限和合理的 Token 上限
- 定期轮换管理员凭据与供应商密钥，并审查异常调用记录
- 报告安全问题时请勿在公开 Issue 中附带可利用细节或任何真实凭据

<br/>

## 参与贡献

欢迎提交 Issue 和 Pull Request。

1. Fork 仓库并从 `master` 创建功能分支
2. 保持改动聚焦，并为新增行为补充测试
3. 后端运行 `mvn test`
4. 前端运行 `npm run typecheck` 和 `npm run build`
5. 在 Pull Request 中说明动机、实现方式、验证结果与兼容性影响

提交代码前，请确保日志不包含 Token、密钥或密码，敏感配置只通过环境变量注入。

<br/>

## 许可证

本项目采用 [Apache License 2.0](./LICENSE)。

Copyright 2026 jxin
