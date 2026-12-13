# Responses 原生透传与 Messages 双向转换

2026-12-14 对照本地 sub2api `4016ace08`。原生转发重点核对 `backend/internal/service/openai_gateway_passthrough.go` 的 API Key 路径。双向转换重点核对 `backend/internal/pkg/apicompat/` 下的 `anthropic_to_responses*.go`、`responses_to_anthropic*.go`、`responses_namespace.go`、`responses_web_search_sources.go` 和对应测试。Java 实现在现有 Jackson 转换器和网关流式状态机中完成，不依赖 Go 服务。

## Responses → Responses

| 环节 | 发现的问题或差异 | 当前行为 |
| --- | --- | --- |
| 请求体 | 即使不换模型，专用转换器也会把 assistant 的 `input_text` 改成 `output_text` 并移除 `prompt_cache_breakpoint` | `OpenAIResponsesRequestConverter` 原样返回入口保存的请求体。仅对跨协议生成的历史做格式修正 |
| 路由别名 | 整棵 JSON 树重新序列化会改变数字精度、转义和空白 | `JsonGatewayPayloadModelMappingAdapter` 按 JSON 字符位置只替换顶层 `model`，缺失时补入，嵌套字段不变 |
| 图片工具 | 本地图片桥接会截获原生工具，还可能给 Codex 请求注入工具 | `ResponsesImageBridge` 默认关闭。依赖本地 Images 渠道时设置 `API2API_RESPONSES_IMAGE_BRIDGE_ENABLED=true` 并重启 |
| 普通响应 | `GatewayInvocationResponseMapper` 已支持直接返回同协议上游成功响应 | 继续保留上游响应体和状态码。无效的负数或溢出用量标为未知，不中断响应 |
| SSE | 按行重建输出会改写 CRLF 和末尾换行，按单行解析可能漏算多行用量 | `StreamingPassthroughUsageExtractor` 在读取时直接转发原始字节，旁路读取 SSE 终帧。保留注释、扩展行、非 JSON 事件和末尾无换行的内容 |

透传范围是通过入口校验的请求体和成功响应体。网关继续执行鉴权、模型路由、请求头及响应头过滤、错误映射和计量。sub2api 的 OAuth 账号适配和 Codex 内部端点要求只适用于特定上游，本项目未全局套用这些策略。不要对所有渠道强制设置 `stream`、`store` 或清理工具历史。

## Messages ↔ Responses 对照

| 转换路径 | 改动及兼容边界 |
| --- | --- |
| Messages → Responses 请求 | 保留 developer 系统消息、工具调用和配对结果。仅按请求的上下文编辑策略处理历史，取消默认长历史清理和重复调用干预。正数 `max_tokens` 对应的输出下限由 16 调至 128。推理模型默认 `effort=medium`、`summary=auto`、`verbosity=medium`，显式关闭推理优先，`display=omitted` 不请求摘要 |
| Responses → Messages 请求 | 识别路由实际模型及供应商前缀。手动思考模式下 low 不启用，medium/high/max 的预算分别为 4096、10240、32768，xhigh 映射为 max。上限小于或等于预算时调为预算加 1000，可能增加实际费用。保留已有的 4.7/4.8 等自适应支持。5.5 和 Fable/Mythos 5.2 按模型限制采样与强制工具，Sonnet 5.5 的 none 映射 `between_tools`，Haiku 5.5 映射 `disabled` |
| 工具声明及历史 | `ResponsesToolInventory` 将命名空间展开为 `namespace__name`，超 64 字节缩短并加哈希，冲突明确报错。只按本次请求的声明还原名称及 custom 类型。`ClaudeToolSchema` 展开根级联合，oneOf/anyOf 必填项取交集，allOf 取并集，保留属性内部约束。根级互斥关系无法完全表达 |
| 工具响应与 SSE | 保留普通工具名中的双下划线。兼容历史 `fc_toolu_`、`fc_call_` 前缀。普通响应中截断的函数参数回退为空对象并保留停止原因。流式工具以实际增量为准，仅在没有增量时使用 start 内联参数。自定义工具输出 free-form input 事件 |
| 网页搜索 | 请求来源链接。已完成的搜索映射到配对的 `server_tool_use` 和 `web_search_tool_result`，反向通过调用 ID 恢复查询及来源 URL。仅传递可表达的字段，不复制私有搜索状态 |
| 推理和计量 | 读写 `anthropic-thinking-v1:`，兼容旧 `api2api-claude-thinking:v1:`。支持没有签名的摘要、`reasoning_text` 回退以及原生 redacted 块。读缓存和创建缓存计入总输入，兼容 5m/1h 明细。推理 token 不超过总输出 token |
| SSE 文本 | `UnifiedStreamingConversionAdapter` 和 `ClaudeMessagesToResponsesStreamingConverter` 读取完整 SSE 帧。按输出和内容索引补齐同前缀的缺失尾部，冲突或重新编号时不重复发送。未收到文本时可从终帧恢复多段内容 |

以上按转换路径对照，未穷举所有供应商私有字段。跨协议保留本项目已有的多模态、MCP、引用、结构化输出、缓存与签名回放能力。非推理模型不强加推理默认值。跨协议无法等价表达的服务端状态仍有明确限制。验证覆盖网关 HTTP 模拟、请求转换、普通响应、SSE 及历史回放，未调用真实供应商。

## 既有协议能力（2026-11-17）

| 范围 | 原行为 | 当前行为 |
| --- | --- | --- |
| Messages 定义 | 缺少线程和引用字段；拒绝分类不全；fallbacks 只接受数组 | 注册 `thread`、引用事件，补充 `stop_details` 分类；接受 `fallbacks: "default"`，保留回退计费凭据的原生联合类型 |
| Responses 定义 | 缺少图像压缩、审核策略明细、缓存诊断和引用事件；TTL 说明只有 30m | 注册 `image.context_compression`、`moderation.policy.*.mode`、`prompt_cache_diagnostics`、`response.output_text.annotation.added`；记录 `30m/12h` |
| 结构化输出 | 没有明确设置 strict；直接转发可能不满足 Responses 的对象约束 | 全部属性已 required 的兼容对象默认开启 strict，递归补 `additionalProperties: false`；含可选字段或开放对象时默认显式关闭 strict，不改变参数含义 |
| 显式 strict 工具/输出 | 不兼容 schema 发送上游才报错 | 在网关检查必填属性与对象封闭性；无法满足的显式 strict 返回明确错误，不擅自把可选字段变为必填或 nullable |
| 流式文本/拒绝 | 收到任何 delta 后就忽略完成事件中的文本 | 对照已发送前缀补发缺失尾部；兼容 text/part/item/response 各级完成快照，避免重复；冲突快照保留已发送的文本 |
| 流式工具参数 | 发过增量就跳过最终参数；可能将 item_id 当作 call_id | 校验最终 JSON 后补齐未发送尾部；缺失 added 事件时等待真实调用身份，避免空名称和错误调用关联 |
| URL 引用 | annotations 被丢弃 | 映射到 Messages citations / citations_delta，按内容块去重；引用摘录按 Unicode 码点定位；历史回放恢复原始 annotation |
| 停止原因 | tool_use 覆盖 max_tokens；普通响应中 refusal 可能变 end_turn | 普通与流式响应共享优先级：输出上限 → 拒绝 → 工具调用 → 暂停/完成；普通响应补 `stop_sequence: null` |

这里的 strict 检查覆盖对象形状和可选字段差异，不替代上游完整 JSON Schema 子集验证。默认非严格输出保留原 schema，但不提供 strict 模式的强制匹配保证。

## 现有能力与边界

- 保留已有的 `store: false`、`reasoning.encrypted_content`、推理签名桥接、工具结果、多模态内容、工具命名空间和 assistant `phase` 处理。
- 默认继续使用隐式缓存与稳定 cache key。本次更新 `12h` 的原生协议定义，没有把 Claude 的 `1h` TTL 擅自换成 Responses 的 `12h`。
- Messages 的 `thread`、`fallbacks`、`fallback_credit_token` 依赖 Anthropic 服务端状态或计费语义，跨到 Responses 时明确拒绝；注册原生字段不代表支持无损跨协议转换。
- URL 引用的 `encrypted_index` 使用 `api2api_url_v1_` 前缀封装原始 Responses annotation。这是可解码的网关往返状态，不是加密内容，也不是 Anthropic 原生来源凭据；应通过本桥接回放。原生 Anthropic 索引不会被解密。文件引用没有等价的文档定位，暂不转换。
- 流式缺失尾部只能从上游实际提供的完整快照恢复。Responses 转 Messages 时缺少终止事件或流式工具参数无法协调仍报错。文本快照冲突时保留已发增量。
- 本次验证是本地协议与后端回归测试，没有使用真实模型密钥进行线上质量或延迟对比，不能据此宣称模型准确率提升。

## 官方依据

- [Anthropic Messages API](https://platform.claude.com/docs/en/api/messages/create)；[核对时的 SDK 请求定义](https://github.com/anthropics/anthropic-sdk-python/blob/3fa305d99c4a1b8017bce15b1f1378a5871ca057/src/anthropic/types/beta/message_create_params.py)。线程和 fallback 是 Beta 能力，实际启用取决于模型与请求头。
- [Anthropic URL 引用结构](https://github.com/anthropics/anthropic-sdk-python/blob/3fa305d99c4a1b8017bce15b1f1378a5871ca057/src/anthropic/types/citations_web_search_result_location.py)；[拒绝详情结构](https://github.com/anthropics/anthropic-sdk-python/blob/3fa305d99c4a1b8017bce15b1f1378a5871ca057/src/anthropic/types/refusal_stop_details.py)。
- [Responses API](https://developers.openai.com/api/reference/resources/responses/methods/create)；[核对时的 SDK 请求定义](https://github.com/openai/openai-python/blob/311924f055110122991cc23b988a1836793551a1/src/openai/types/responses/response_create_params.py)；[响应定义](https://github.com/openai/openai-python/blob/311924f055110122991cc23b988a1836793551a1/src/openai/types/responses/response.py)。
- [Responses 引用事件](https://github.com/openai/openai-python/blob/311924f055110122991cc23b988a1836793551a1/src/openai/types/responses/response_output_text_annotation_added_event.py)；[结构化输出约束](https://developers.openai.com/api/docs/guides/structured-outputs)。

## GitHub 对照

星数为核对当天 GitHub API 返回的快照；代码链接固定到实际阅读的提交。仅借鉴行为和设计，Java 实现独立编写，没有引入这些项目的代码或依赖。

| 项目 | 星数 | 参考实现与采用方式 |
| --- | ---: | --- |
| LiteLLM | 63,406 | [Messages → Responses adapter](https://github.com/BerriAI/litellm/blob/0cc072c999514faefd891efcd1a8b406e5350f04/litellm/llms/anthropic/messages/responses_adapters/transformation.py)：核对工具 strict、结构化输出和推理配置。保留现有普通工具 `strict: false`；没有采用把可选字段全部改为必填的策略。 |
| CLIProxyAPI | 58,805 | [请求转换](https://github.com/router-for-me/CLIProxyAPI/blob/7df56074b252384d878ec4fca840552c6fb5236e/internal/translator/codex/claude/codex_claude_request.go)、[响应转换](https://github.com/router-for-me/CLIProxyAPI/blob/7df56074b252384d878ec4fca840552c6fb5236e/internal/translator/codex/claude/codex_claude_response.go)：借鉴可选字段兼容策略、累积参数与完成快照协调；保留本项目已有 phase/推理状态桥接。 |
| new-api | 52,077 | [Responses → Messages 响应](https://github.com/QuantumNous/new-api/blob/669d774976369e986f03b6e24fff1042f6f94832/relaykit/relayconvert/internal/oai_responses/to_claude_messages_resp.go)、[流式响应](https://github.com/QuantumNous/new-api/blob/669d774976369e986f03b6e24fff1042f6f94832/relaykit/relayconvert/internal/oai_responses/to_claude_messages_stream_resp.go)：借鉴 URL 引用与 Unicode 摘录、终态优先于工具调用的处理。 |

## 验证

在 Java 17 下进入 `backend` 运行 `mvn clean test`。`ResponsesMessagesFidelityTest` 覆盖双向工具身份、搜索、预算、推理签名与计量。`StreamingPassthroughUsageExtractorTest`、`ResponsesImageBridgeTest` 和 `JsonGatewayPayloadModelMappingAdapterTest` 覆盖原文保真。新增回归场景覆盖完成快照补尾、不重复输出、缺失工具 added 事件、停止原因优先级、引用的流式顺序/去重/多内容块/Unicode/历史回放、strict schema 以及新增原生协议字段。`ClaudeResponsesCurrentSchemaTest` 的 schema 预期和协议版本断言同步更新。
