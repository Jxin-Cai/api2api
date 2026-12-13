package com.api2api.infr.protocol;

import com.api2api.domain.channel.model.ProtocolType;
import com.api2api.domain.protocol.model.FieldMapping;
import com.api2api.domain.protocol.model.MappingLossiness;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Converter 字段映射描述注册表。
 * 与 ProtocolConverterConfiguration 中的执行逻辑共存于同一包，
 * 确保映射描述与实际转换逻辑的同源性。
 */
final class ConverterFieldMappingDescriptions {

    private static final Map<String, List<FieldMapping>> REGISTRY;

    static {
        Map<String, List<FieldMapping>> map = new HashMap<>();

        // ===== Claude Messages → OpenAI Responses =====
        map.put(key(ProtocolType.CLAUDE_MESSAGES, ProtocolType.OPENAI_RESPONSES, ProtocolConversionDirection.REQUEST), List.of(
                mapping("messages", "input", "消息按角色映射文本类型；工具/推理转独立输入项，保留回放条目上的 author 字段", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("messages[].role", "input[].role", "Direct passthrough", MappingLossiness.NONE, "MESSAGE", "DIRECT"),
                mapping("messages[].content", "input[].content", "内容块转为 Responses 内容格式", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("system", "input[developer message]", "系统提示词映射为 developer 角色消息", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("content[].type=text", "input[].content[].type=input_text|output_text", "assistant 历史使用 output_text，其余角色使用 input_text", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].type=image", "input[].content[].type=input_image", "图片块格式转换 (base64→data URI)", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].source.media_type", "input[].content[].image_url", "作为 data URI 的 MIME 类型部分", MappingLossiness.NONE, "CONTENT_BLOCK", "TRANSFORM"),
                mapping("content[].source.data", "input[].content[].image_url", "base64 数据组装为 data URI", MappingLossiness.NONE, "CONTENT_BLOCK", "TRANSFORM"),
                mapping("content[].source.url", "input[].content[].image_url", "URL 原样写入 image_url", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].type=document", "input[].content[].type=input_file", "文档块转为文件输入；title/media_type 用于 filename 与 data URI，无法挂到 file 部分的 title/context 改为相邻 input_text", MappingLossiness.PARTIAL, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].source.data", "input[].content[].file_data", "base64 文档包装为 data:{media_type};base64 写入 file_data", MappingLossiness.NONE, "CONTENT_BLOCK", "TRANSFORM"),
                mapping("content[].source.media_type", "input[].content[].filename / file_data", "MIME 类型写入 data URI 并推导文件扩展名", MappingLossiness.NONE, "CONTENT_BLOCK", "TRANSFORM"),
                mapping("content[].title", "input[].content[].filename", "文档标题映射为 filename；file_id/file_url 场景改为相邻 input_text", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].context", "input[].content[].type=input_text", "文档上下文作为相邻文本块保留", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].source.url", "input[].content[].file_url", "文档 URL 写入 file_url（不附带 filename，避免与 Responses 互斥字段冲突）", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].source.file_id", "input[].content[].file_id", "文件 ID 直接映射", MappingLossiness.NONE, "CONTENT_BLOCK", "DIRECT"),
                mapping("content[].source.type=content", "input[].content[]", "内联 content 文档展开为 input_text/input_image", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].type=image source.type=file", "input[].content[].file_id", "图片 Files API 引用映射为 input_image.file_id", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].cache_control", "prompt_cache_key", "校验 Claude 缓存配置；显式断点当前关闭，依赖稳定 key 与上游隐式缓存", MappingLossiness.PARTIAL, "METADATA", "RESHAPE"),
                mapping("content[].type=tool_use", "function_call output item", "工具调用转为 function_call 引用", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("content[].id", "function_call.call_id", "工具调用 ID 映射为 call_id", MappingLossiness.NONE, "TOOL", "RENAME"),
                mapping("content[].name", "function_call.name", "工具名称直接映射", MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("content[].input", "function_call.arguments", "input JSON 对象序列化为 arguments 字符串", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("content[].caller", "function_call.caller", "code_execution_* 调用者映射为 programmatic caller 并保留 caller_id", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("content[].type=tool_result", "function_call_output item", "工具结果转为 function_call_output", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("content[].tool_use_id", "function_call_output.call_id", "关联工具调用 ID", MappingLossiness.NONE, "TOOL", "RENAME"),
                mapping("content[].content", "function_call_output.output", "工具结果文本写入 output", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("content[].is_error", "function_call_output.output", "失败结果添加明确的文本标记；保留多模态正文，不设置未完成 status", MappingLossiness.PARTIAL, "TOOL", "TRANSFORM"),
                mapping("tool_result.content[].type=search_result", "function_call_output.output[].input_text", "保留检索正文、标题和来源；不伪造结构化引用", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tool_result.content[].type=browser_state", "function_call_output.output[].input_text", "浏览器 tabs 与 state_changes 序列化为模型可见文本", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("content[].type=server_tool_use/*_tool_result", "input[].content[].text", "跨供应商回放已执行的托管工具，保留可读结果、来源与错误，加密数据只留在原供应商", MappingLossiness.PARTIAL, "TOOL", "TRANSFORM"),
                mapping("content[].type=tool_addition/tool_removal", "input[].additional_tools / tools", "按顺序解析引用与内联定义，撤销的函数不再提供，旧模型使用当前有效工具集", MappingLossiness.PARTIAL, "TOOL", "TRANSFORM"),
                mapping("tool_result.content[].type=tool_reference", "tool_search_output.tools / tools[].defer_loading", "客户端 ToolSearch 按调用 ID 回放实际函数定义，兼容路径在顶层加载已发现函数", MappingLossiness.PARTIAL, "TOOL", "TRANSFORM"),
                mapping("content[].type=thinking", "reasoning item (encrypted)", "推理块转为加密 reasoning 项", MappingLossiness.NONE, "REASONING", "RESHAPE"),
                mapping("content[].thinking", "reasoning.summary", "可读推理文本映射为摘要", MappingLossiness.NONE, "REASONING", "RESHAPE"),
                mapping("content[].signature", "reasoning.encrypted_content", "不透明签名映射为加密内容以便跨轮回放", MappingLossiness.NONE, "REASONING", "RESHAPE"),
                mapping("content[].type=compaction", "context_management[type=compaction]", "Claude 可读压缩块映射为 Responses 服务端压缩状态", MappingLossiness.PARTIAL, "REASONING", "RESHAPE"),
                mapping("content[].type=mid_conv_system", "input[].role=developer", "按原消息位置转换为 developer 输入项", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("model", "model", "模型标识符透传", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("max_tokens", "max_output_tokens", "小于 128 的正数提升到 128，其他正数保留", MappingLossiness.PARTIAL, "MODEL", "TRANSFORM"),
                mapping("temperature", "temperature", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("top_p", "top_p", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                unsupported("top_k", "Responses 无等价采样参数，请求明确失败", "MODEL"),
                unsupported("stop_sequences", "Responses 无等价停止序列参数，非空请求明确失败", "MODEL"),
                mapping("tools", "tools", "工具定义转为 function 类型工具", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tools[].name", "tools[].name", "工具名称直接映射", MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("tools[].description", "tools[].description", "工具描述直接映射", MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("tools[].input_schema", "tools[].parameters", "输入 Schema 重命名为 parameters", MappingLossiness.NONE, "TOOL", "RENAME"),
                mapping("tools[].strict", "tools[].strict", "custom 工具直接映射；内置客户端工具保留可选参数契约并显式记录 strict=false 的近似", MappingLossiness.PARTIAL, "TOOL", "TRANSFORM"),
                mapping("tools[].defer_loading", "tools[].defer_loading + tool_search", "GPT-5.4+ 原生搜索；旧模型全量加载；已发现、已调用或强制选择的函数立即加载", MappingLossiness.PARTIAL, "TOOL", "TRANSFORM"),
                mapping("tools[].type=computer_toolset_20260801/browser_toolset_20260801", "tools[].type=namespace", "补齐固定成员 schema；保留默认启用项、configs 与 direct caller，工具仍由原客户端执行", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tool_use/tool_result.toolset_name", "function_call/function_call_output.namespace", "保留工具集身份，区分同名普通工具；缺失结果归属时按 call_id 从历史恢复", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tools[].type=bash/text_editor/memory", "tools[].type=function", "为已知版本补齐客户端执行 schema，保留名称、调用 ID、参数与工具结果", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tools[].allowed_callers", "tools[].allowed_callers", "GPT-5.6+ 将 code_execution_* 转为 programmatic 调用者", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("tools[].input_examples", "tools[].description", "输入示例追加到工具描述以保留提示信息", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tools[].type=web_search_*", "tools[].type=web_search", "映射可表达的域名过滤与用户位置，返回 web_search_call.action.sources，拒绝 blocked_domains", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tools[].type=code_execution_*", "tools[].type=code_interpreter", "Anthropic 代码执行映射到 Responses 容器工具", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("mcp_servers", "tools[].type=mcp", "远程 MCP URL、授权、allowlist 与延迟加载转换为 MCP 工具", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tool_choice", "tool_choice", "函数按名称选择；托管工具按真实类型使用 allowed_tools + required", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tool_choice.disable_parallel_tool_use", "parallel_tool_calls", "布尔语义取反", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("thinking", "reasoning", "thinking 配置转为 Responses reasoning 格式", MappingLossiness.PARTIAL, "REASONING", "RESHAPE"),
                mapping("reasoning", "reasoning", "reasoning 配置归一化后映射", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                mapping("thinking.type", "reasoning.effort", "adaptive/enabled/between_tools 转为推理强度，between_tools 的执行时机由上游决定，disabled 关闭推理", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                mapping("thinking.display", "reasoning.summary", "summarized/omitted 映射为摘要策略", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                mapping("output_config.effort", "reasoning.effort", "low/medium/high/xhigh/max 按目标模型能力转换", MappingLossiness.NONE, "REASONING", "RENAME"),
                mapping("stream", "stream", "Direct passthrough", MappingLossiness.NONE, "STREAMING", "DIRECT"),
                mapping("metadata", "metadata", "元数据透传", MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("service_tier", "service_tier", "服务层级映射", MappingLossiness.NONE, "METADATA", "TRANSFORM"),
                mapping("speed=fast", "service_tier=priority", "fast 模式映射为 priority。仅有 fast-mode beta 标头时也启用", MappingLossiness.PARTIAL, "METADATA", "TRANSFORM"),
                mapping("container", "tools[].container", "容器标识绑定到 code_interpreter 工具", MappingLossiness.PARTIAL, "METADATA", "RESHAPE"),
                mapping("cache_control", "prompt_cache_key", "默认使用稳定 key 与隐式缓存；配置启用后 GPT-5.6+ 映射 explicit breakpoint 和 30m TTL", MappingLossiness.PARTIAL, "METADATA", "RESHAPE"),
                mapping("context_management.edits", "context_management", "clear 策略由网关执行；compact 映射为 Responses compaction", MappingLossiness.PARTIAL, "METADATA", "TRANSFORM"),
                mapping("output_config.format", "text.format", "兼容 schema 默认 strict 并递归关闭对象；可选属性默认使用非严格模式保留语义；显式 strict 不兼容时拒绝", MappingLossiness.PARTIAL, "MODEL", "RESHAPE"),
                mapping("messages[].content[].citations", "input[].content[].annotations", "恢复本桥接产生的 URL 引用状态；原生 Anthropic 引用索引不解密", MappingLossiness.PARTIAL, "CONTENT_BLOCK", "RESHAPE"),
                unsupported("thread", "Anthropic 服务端线程无法在无历史的情况下映射到 Responses conversation", "MESSAGE"),
                unsupported("fallback_credit_token", "供应商专属回退计费凭据无等价字段", "METADATA"),
                unsupported("output_config.task_budget", "Responses 无跨上下文总任务预算字段", "REASONING"),
                unsupported("inference_geo", "Responses 无请求级推理地域字段", "METADATA"),
                unsupported("diagnostics", "Claude message ID 不能直接用于 Responses comparison_response_id", "METADATA"),
                unsupported("compaction", "显式 summarize 请求不能等价转换为普通 Responses 创建请求", "METADATA"),
                unsupported("messages[].clear_at", "不支持 next_user_message 的逐轮生命周期；never 保持历史", "MESSAGE"),
                mapping("messages[].output_config.effort", "reasoning.effort", "按新用户输入边界解析当前强度；工具结果续传不激活待定更新；折叠到顶层可能影响缓存", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                unsupported("fallbacks", "Responses 无等价的按拒绝原因服务端模型链", "MODEL")
        ));

        map.put(key(ProtocolType.OPENAI_RESPONSES, ProtocolType.CLAUDE_MESSAGES, ProtocolConversionDirection.RESPONSE), List.of(
                mapping("output[].content (text)", "content[].type=text", "输出文本转为 Claude text 内容块", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("output[].content[].annotations", "content[].citations", "URL 引用及 Unicode 位置映射；流式 citations_delta 去重；文件引用暂无等价位置", MappingLossiness.PARTIAL, "CONTENT_BLOCK", "RESHAPE"),
                mapping("output[].type=function_call", "content[].type=tool_use", "function_call 转为 tool_use 块", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("output[].type=web_search_call", "server_tool_use + web_search_tool_result", "已完成搜索返回查询和来源链接", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("output[].type=reasoning", "content[].type=thinking", "外部推理状态经签名桥接为 thinking 块；桥接的 Claude 原生状态直接还原为签名 thinking/redacted_thinking", MappingLossiness.PARTIAL, "REASONING", "RESHAPE"),
                mapping("output[].type=compaction", "content[].type=thinking (opaque) + text", "压缩状态经签名桥接保留并输出可见摘要文本", MappingLossiness.PARTIAL, "REASONING", "RESHAPE"),
                mapping("output[].type=program(_output)", "content[].type=server_tool_use/code_execution_tool_result", "programmatic 执行项映射为 Claude 服务端工具块", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("status", "stop_reason", "输出上限、拒绝优先于 tool_use；流式与普通响应一致；无终结消息映射 pause_turn", MappingLossiness.NONE, "MESSAGE", "TRANSFORM"),
                mapping("usage.input_tokens", "usage.input_tokens", "Direct passthrough", MappingLossiness.NONE, "USAGE", "DIRECT"),
                mapping("usage.output_tokens", "usage.output_tokens", "Direct passthrough", MappingLossiness.NONE, "USAGE", "DIRECT"),
                mapping("usage.input_tokens_details.cached_tokens", "usage.cache_read_input_tokens", "缓存 token 字段路径转换", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("usage.input_tokens_details.cache_write_tokens", "usage.cache_creation_input_tokens", "缓存写入 token 字段路径转换", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("id", "id", "响应 ID 生成", MappingLossiness.NONE, "METADATA", "TRANSFORM"),
                mapping("model", "model", "模型标识符透传", MappingLossiness.NONE, "MODEL", "DIRECT")
        ));

        // ===== OpenAI Responses → Claude Messages =====
        map.put(key(ProtocolType.OPENAI_RESPONSES, ProtocolType.CLAUDE_MESSAGES, ProtocolConversionDirection.REQUEST), List.of(
                mapping("input", "messages", "输入项转为 Claude 消息结构；工具配对与同角色合并按 Anthropic 约束规整", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("input[].role", "messages[].role", "角色映射 (system/developer→system 提示)", MappingLossiness.NONE, "MESSAGE", "TRANSFORM"),
                mapping("input[].content", "messages[].content", "内容格式转换", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("instructions", "system", "指令拼接进 system 提示词", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("input[].content[].type=input_image", "content[].type=image", "data URI 拆解为 base64 source，URL 原样映射", MappingLossiness.NONE, "CONTENT_BLOCK", "TRANSFORM"),
                mapping("input[].content[].type=input_file", "content[].type=document", "file_id/file_url/file_data 映射为文档来源；data URI 拆出 media_type，filename 还原 title", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("input[].content[].file_id", "content[].source.file_id", "图片或文件 ID 映射为 source.type=file", MappingLossiness.NONE, "CONTENT_BLOCK", "DIRECT"),
                mapping("input[].type=function_call", "content[].type=tool_use", "function_call 历史项转为 tool_use 块", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("input[].type=function_call_output", "content[].type=tool_result", "工具输出转为 tool_result 并与调用配对", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("input[].type=custom_tool_call(_output)", "content[].type=tool_use/tool_result", "自由文本自定义工具经 {input} 包装往返", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("input[].type=reasoning (bridged)", "content[].type=thinking/redacted_thinking", "encrypted_content 中桥接的 Claude 原生签名状态还原为签名 thinking 块；外部 OpenAI 状态无法伪造签名而被丢弃", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                mapping("input[].type=compaction", "content[].type=compaction", "压缩摘要转为 Claude compaction 块", MappingLossiness.PARTIAL, "REASONING", "RESHAPE"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("max_output_tokens", "max_tokens", "缺省 8192，手动思考预算不足时提升至预算加 1000", MappingLossiness.PARTIAL, "MODEL", "RENAME"),
                mapping("temperature", "temperature", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("top_p", "top_p", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("tools", "tools", "展开 namespace 并归一化根级联合 schema，转换 function/custom/web_search/code_interpreter/mcp", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tools[].type=mcp", "mcp_servers + mcp_toolset", "MCP 服务器定义与 allowlist/延迟加载映射", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tools[].allowed_callers", "tools[].allowed_callers", "programmatic 调用者映射为 code_execution caller", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("tool_choice", "tool_choice", "auto/none/required/function 策略映射", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("parallel_tool_calls", "tool_choice.disable_parallel_tool_use", "布尔语义取反", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("reasoning.effort", "thinking + output_config.effort", "现代 Claude 使用 adaptive，旧模型使用 budget_tokens；none/minimal 关闭 thinking", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                mapping("input[].reasoning.effort (configuration_update)", "output_config.effort", "按顺序解析最后一次更新并折叠为当前请求强度；历史缓存前缀不保证等价", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                mapping("text.format (json_schema)", "output_config.format", "结构化输出 schema 映射", MappingLossiness.NONE, "MODEL", "RESHAPE"),
                mapping("metadata.user_id / safety_identifier / user", "metadata.user_id", "用户标识按优先级归一", MappingLossiness.PARTIAL, "METADATA", "TRANSFORM"),
                mapping("service_tier", "service_tier", "auto/default 映射；flex/priority/scale 无等价语义丢弃", MappingLossiness.PARTIAL, "METADATA", "TRANSFORM"),
                mapping("stream", "stream", "Direct passthrough", MappingLossiness.NONE, "STREAMING", "DIRECT"),
                mapping("provider-hosted history items", "(dropped)", "web_search_call/code_interpreter_call 等托管历史项无法由 Claude 重放，予以丢弃", MappingLossiness.LOSSY, "TOOL", "DROP"),
                unsupported("previous_response_id", "网关无服务端会话存储，无法解析引用", "METADATA"),
                unsupported("conversation", "网关无服务端会话存储，无法解析引用", "METADATA"),
                unsupported("prompt", "网关无服务端存储的 prompt 模板", "METADATA"),
                unsupported("background", "Claude Messages 无后台任务模式", "METADATA"),
                unsupported("input[].type=item_reference", "网关无服务端存储，无法解析 item 引用", "MESSAGE")
        ));

        map.put(key(ProtocolType.CLAUDE_MESSAGES, ProtocolType.OPENAI_RESPONSES, ProtocolConversionDirection.RESPONSE), List.of(
                mapping("content[].type=text", "output[].content (output_text)", "文本块转为 output_text", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("content[].type=tool_use", "output[].type=function_call", "tool_use 转为 function_call", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("content[].type=thinking", "output[].type=reasoning", "thinking 块转为 reasoning 项；原生签名经 encrypted_content 隧道往返", MappingLossiness.NONE, "REASONING", "RESHAPE"),
                mapping("content[].type=redacted_thinking", "output[].type=reasoning (encrypted)", "加密推理数据经 encrypted_content 隧道往返", MappingLossiness.NONE, "REASONING", "RESHAPE"),
                mapping("content[].type=compaction", "output[].type=compaction", "压缩摘要转为 Responses compaction 项", MappingLossiness.PARTIAL, "REASONING", "RESHAPE"),
                mapping("stop_reason", "status", "停止原因映射为状态；max_tokens/context 溢出产生 incomplete 终止事件", MappingLossiness.NONE, "MESSAGE", "TRANSFORM"),
                mapping("usage.input_tokens", "usage.input_tokens", "Direct passthrough", MappingLossiness.NONE, "USAGE", "DIRECT"),
                mapping("usage.output_tokens", "usage.output_tokens", "Direct passthrough", MappingLossiness.NONE, "USAGE", "DIRECT"),
                mapping("usage.cache_read_input_tokens", "usage.input_tokens_details.cached_tokens", "缓存 token 路径转换", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("usage.cache_creation_input_tokens", "usage.input_tokens_details.cache_write_tokens", "缓存写入 token 路径转换", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("id", "id", "Direct passthrough", MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT")
        ));

        // ===== Claude Messages → OpenAI Chat Completions =====
        map.put(key(ProtocolType.CLAUDE_MESSAGES, ProtocolType.OPENAI_CHAT_COMPLETIONS, ProtocolConversionDirection.REQUEST), List.of(
                mapping("messages", "messages", "Claude 消息转为 Chat 消息格式，并规整工具调用与结果顺序", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("system", "messages[0] (system/developer)", "系统提示词变为消息列表首项，过滤内部 billing header", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("content[].type=text", "content (string)", "文本内容块转为字符串内容", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].type=image", "content[].type=image_url", "图片块转为 image_url 格式", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].source.media_type", "content[].image_url.url", "作为 data URI 的 MIME 类型部分", MappingLossiness.NONE, "CONTENT_BLOCK", "TRANSFORM"),
                mapping("content[].source.data", "content[].image_url.url", "base64 数据组装为 data URI", MappingLossiness.NONE, "CONTENT_BLOCK", "TRANSFORM"),
                mapping("content[].source.url", "content[].image_url.url", "URL 原样写入 image_url.url", MappingLossiness.NONE, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].type=document", "messages[].content[].type=file", "文档块转为 Chat file 内容部件；media_type 写入 data URI 与 filename", MappingLossiness.PARTIAL, "CONTENT_BLOCK", "RESHAPE"),
                mapping("content[].type=tool_use", "tool_calls[]", "工具调用转为 tool_calls", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("content[].id", "tool_calls[].id", "工具调用 ID 直接映射", MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("content[].name", "tool_calls[].function.name", "工具名称映射为 function.name", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("content[].input", "tool_calls[].function.arguments", "input JSON 对象序列化为 arguments 字符串", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("content[].type=tool_result", "role=tool message", "工具结果转为 tool 角色消息", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("content[].tool_use_id", "tool_call_id", "关联工具调用 ID", MappingLossiness.NONE, "TOOL", "RENAME"),
                mapping("content[].content", "content", "工具结果文本写入 content", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("content[].type=thinking", "reasoning_content", "仅在同一 assistant 消息包含 tool_use 时回放明文 thinking，维持推理模型工具循环", MappingLossiness.PARTIAL, "REASONING", "RESHAPE"),
                unmapped("content[].is_error", "Chat Completions 没有独立错误标记", "TOOL"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("max_tokens", "max_completion_tokens", "字段重命名，正数下限归一为 128", MappingLossiness.PARTIAL, "MODEL", "TRANSFORM"),
                mapping("temperature", "temperature", "Direct passthrough (reasoning model 时丢弃)", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("top_p", "top_p", "Direct passthrough (reasoning model 时丢弃)", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("top_k", "(dropped)", "Chat Completions 不支持 top_k", MappingLossiness.LOSSY, "MODEL", "DROP"),
                mapping("stop_sequences", "stop", "停止序列字段重命名", MappingLossiness.NONE, "MODEL", "RENAME"),
                mapping("tools", "tools", "工具定义转为 Chat function 格式", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tools[].name", "tools[].function.name", "工具名称映射为 function.name", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tools[].description", "tools[].function.description", "工具描述映射为 function.description", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tools[].input_schema", "tools[].function.parameters", "输入 Schema 映射为 function.parameters", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tools[].strict", "tools[].function.strict", "严格模式映射为 function.strict", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tool_choice", "tool_choice", "工具选择策略映射；指向未声明工具或未知类型时省略，避免上游拒绝请求", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tool_choice.disable_parallel_tool_use", "parallel_tool_calls", "布尔语义取反", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("thinking", "reasoning_effort", "thinking 配置转为 effort 级别", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                mapping("reasoning", "reasoning_effort", "reasoning 配置转为 effort 级别", MappingLossiness.PARTIAL, "REASONING", "TRANSFORM"),
                mapping("output_config.format", "response_format", "输出格式转为 response_format", MappingLossiness.NONE, "MODEL", "RESHAPE"),
                mapping("stream", "stream + stream_options", "流式开关加配套 options", MappingLossiness.NONE, "STREAMING", "RESHAPE"),
                mapping("service_tier", "service_tier", "Direct passthrough", MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("metadata.user_id", "user", "用户标识字段提升", MappingLossiness.PARTIAL, "METADATA", "RESHAPE"),
                unsupported("content[].type=redacted_thinking", "Chat Completions 没有加密推理 item", "REASONING"),
                unsupported("content[].type=compaction", "Chat Completions 没有压缩 item", "REASONING"),
                unsupported("tools[].defer_loading", "Chat Completions 不支持 tool search", "TOOL"),
                unsupported("tools[].allowed_callers", "Chat Completions 不支持 programmatic caller", "TOOL"),
                unsupported("mcp_servers", "Chat Completions 没有远程 MCP 等价定义", "TOOL"),
                unsupported("server tools", "Chat Completions 没有 Claude 托管工具", "TOOL"),
                unsupported("cache_control", "Chat Completions 没有显式缓存断点", "METADATA"),
                unsupported("context_management", "Chat Completions 没有上下文编辑语义", "METADATA"),
                unsupported("container", "Chat Completions 没有等价容器字段", "METADATA"),
                unsupported("inference_geo", "Chat Completions 没有请求级推理地域字段", "METADATA"),
                unsupported("diagnostics", "Chat Completions 没有 Claude 诊断字段", "METADATA"),
                unsupported("fallbacks", "Chat Completions 没有服务端模型回退链", "METADATA")
        ));

        map.put(key(ProtocolType.OPENAI_CHAT_COMPLETIONS, ProtocolType.CLAUDE_MESSAGES, ProtocolConversionDirection.RESPONSE), List.of(
                mapping("choices[].message.content", "content[].type=text", "文本内容转为 Claude text 块", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("choices[].message.reasoning_content", "content[].type=thinking", "推理内容转为 thinking 块；纯推理响应同时提供可见文本", MappingLossiness.PARTIAL, "REASONING", "RESHAPE"),
                mapping("choices[].message.refusal", "content[].type=text", "拒绝说明转为可见文本", MappingLossiness.PARTIAL, "MESSAGE", "RESHAPE"),
                mapping("choices[].message.tool_calls", "content[].type=tool_use", "tool_calls 转为 tool_use 块", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("choices[].finish_reason", "stop_reason", "完成原因映射为 Claude 停止原因", MappingLossiness.NONE, "MESSAGE", "TRANSFORM"),
                mapping("usage.prompt_tokens", "usage.input_tokens", "字段重命名", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("usage.completion_tokens", "usage.output_tokens", "字段重命名", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("usage.prompt_tokens_details.cached_tokens", "usage.cache_read_input_tokens", "缓存 token 路径映射", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("usage.prompt_tokens_details.cache_creation_tokens/cache_write_tokens", "usage.cache_creation_input_tokens", "同义缓存写入字段取其一（优先 cache_write_tokens），不相加", MappingLossiness.NONE, "USAGE", "TRANSFORM"),
                mapping("id", "id", "响应 ID 透传；缺失或为空时生成有效 message ID", MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT")
        ));

        // ===== OpenAI Chat Completions → Claude Messages =====
        map.put(key(ProtocolType.OPENAI_CHAT_COMPLETIONS, ProtocolType.CLAUDE_MESSAGES, ProtocolConversionDirection.REQUEST), List.of(
                mapping("messages", "messages", "Chat 消息转为 Claude 消息格式，并修复 tool_use/tool_result 相邻关系及角色交替", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("messages[role=system]", "system", "系统消息提取为顶级 system 字段", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("max_completion_tokens", "max_tokens", "字段重命名；缺失或非正数时补 Anthropic 必需的 8192 默认值", MappingLossiness.PARTIAL, "MODEL", "TRANSFORM"),
                mapping("temperature", "temperature", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("top_p", "top_p", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("stop", "stop_sequences", "停止序列字段重命名", MappingLossiness.NONE, "MODEL", "RENAME"),
                mapping("tools", "tools", "Chat function 工具转为 Claude 格式，并把 input_schema 归一为 object schema", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tool_choice", "tool_choice", "工具选择策略映射；无工具或指向未声明工具时省略", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("stream", "stream", "Direct passthrough", MappingLossiness.NONE, "STREAMING", "DIRECT")
        ));

        map.put(key(ProtocolType.CLAUDE_MESSAGES, ProtocolType.OPENAI_CHAT_COMPLETIONS, ProtocolConversionDirection.RESPONSE), List.of(
                mapping("content[].type=text", "choices[].message.content", "文本块拼接为 content 字符串", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("content[].type=tool_use", "choices[].message.tool_calls", "tool_use 块转为 tool_calls", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("stop_reason", "choices[].finish_reason", "停止原因转为 Chat finish_reason", MappingLossiness.NONE, "MESSAGE", "TRANSFORM"),
                mapping("usage.input_tokens", "usage.prompt_tokens", "字段重命名", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("usage.output_tokens", "usage.completion_tokens", "字段重命名", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("id", "id", "响应 ID 透传", MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT")
        ));

        // ===== OpenAI Responses → OpenAI Chat Completions =====
        map.put(key(ProtocolType.OPENAI_RESPONSES, ProtocolType.OPENAI_CHAT_COMPLETIONS, ProtocolConversionDirection.REQUEST), List.of(
                mapping("input", "messages", "Responses input 项（message/reasoning/function_call/function_call_output）转为 Chat 消息并按工具调用不变式归一化", MappingLossiness.PARTIAL, "MESSAGE", "RESHAPE"),
                mapping("instructions", "messages[0] (system)", "instructions 转为首条 system 消息", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("max_output_tokens", "max_completion_tokens", "字段重命名并钳制最小补全 Token 数", MappingLossiness.NONE, "MODEL", "TRANSFORM"),
                mapping("temperature", "temperature", "透传；推理模型丢弃", MappingLossiness.PARTIAL, "MODEL", "DIRECT"),
                mapping("top_p", "top_p", "透传；推理模型丢弃", MappingLossiness.PARTIAL, "MODEL", "DIRECT"),
                mapping("tools", "tools", "函数工具重新嵌套为 Chat 结构；服务端托管工具丢弃", MappingLossiness.PARTIAL, "TOOL", "RESHAPE"),
                mapping("tool_choice", "tool_choice", "指定函数重新嵌套；目标工具被丢弃时不转发", MappingLossiness.PARTIAL, "TOOL", "TRANSFORM"),
                mapping("parallel_tool_calls", "parallel_tool_calls", "Direct passthrough", MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("reasoning.effort", "reasoning_effort", "字段重命名", MappingLossiness.NONE, "MODEL", "RENAME"),
                mapping("text.format", "response_format", "json_schema 重新嵌套为 Chat response_format", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("stream", "stream", "透传并在流式时补充 stream_options.include_usage", MappingLossiness.NONE, "STREAMING", "TRANSFORM")
        ));

        map.put(key(ProtocolType.OPENAI_CHAT_COMPLETIONS, ProtocolType.OPENAI_RESPONSES, ProtocolConversionDirection.RESPONSE), List.of(
                mapping("choices[].message.content", "output[].content (output_text)", "文本内容转为 output_text", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("choices[].message.tool_calls", "output[].type=function_call", "tool_calls 转为 function_call 项", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("choices[].finish_reason", "status", "finish_reason 转为 Responses status", MappingLossiness.NONE, "MESSAGE", "TRANSFORM"),
                mapping("usage.prompt_tokens", "usage.input_tokens", "字段重命名", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("usage.completion_tokens", "usage.output_tokens", "字段重命名", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("id", "id", "Direct passthrough", MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT")
        ));

        // ===== OpenAI Chat Completions → OpenAI Responses =====
        map.put(key(ProtocolType.OPENAI_CHAT_COMPLETIONS, ProtocolType.OPENAI_RESPONSES, ProtocolConversionDirection.REQUEST), List.of(
                mapping("messages", "input", "Chat 消息（system/user/assistant/tool/function）转为对应 Responses input 项", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("messages[].reasoning_content", "input[].content (output_text)", "assistant 推理文本以 thinking 标签并入 output_text", MappingLossiness.PARTIAL, "MESSAGE", "TRANSFORM"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("max_completion_tokens", "max_output_tokens", "字段重命名；缺省时回退 max_tokens", MappingLossiness.NONE, "MODEL", "RENAME"),
                mapping("temperature", "temperature", "透传；推理模型丢弃", MappingLossiness.PARTIAL, "MODEL", "DIRECT"),
                mapping("top_p", "top_p", "透传；推理模型丢弃", MappingLossiness.PARTIAL, "MODEL", "DIRECT"),
                mapping("tools", "tools", "函数工具摊平为 Responses 结构；legacy functions 一并转换", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("tool_choice", "tool_choice", "指定函数摊平；legacy function_call 一并转换", MappingLossiness.NONE, "TOOL", "TRANSFORM"),
                mapping("parallel_tool_calls", "parallel_tool_calls", "Direct passthrough", MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("reasoning_effort", "reasoning.effort", "转为 reasoning 配置并默认开启摘要", MappingLossiness.NONE, "MODEL", "RESHAPE"),
                mapping("response_format", "text.format", "json_schema 摊平为 Responses text.format", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("stream", "stream", "Direct passthrough", MappingLossiness.NONE, "STREAMING", "DIRECT")
        ));

        map.put(key(ProtocolType.OPENAI_RESPONSES, ProtocolType.OPENAI_CHAT_COMPLETIONS, ProtocolConversionDirection.RESPONSE), List.of(
                mapping("output[].content (output_text)", "choices[].message.content", "output_text 转为 content 字符串", MappingLossiness.NONE, "MESSAGE", "RESHAPE"),
                mapping("output[].type=function_call", "choices[].message.tool_calls", "function_call 项转为 tool_calls", MappingLossiness.NONE, "TOOL", "RESHAPE"),
                mapping("status", "choices[].finish_reason", "status 转为 finish_reason", MappingLossiness.NONE, "MESSAGE", "TRANSFORM"),
                mapping("usage.input_tokens", "usage.prompt_tokens", "字段重命名", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("usage.output_tokens", "usage.completion_tokens", "字段重命名", MappingLossiness.NONE, "USAGE", "RENAME"),
                mapping("id", "id", "Direct passthrough", MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("model", "model", "Direct passthrough", MappingLossiness.NONE, "MODEL", "DIRECT")
        ));

        // ===== Claude Messages → AWS Bedrock Claude Messages =====
        map.put(key(ProtocolType.CLAUDE_MESSAGES, ProtocolType.AWS_BEDROCK_CLAUDE_MESSAGES,
                ProtocolConversionDirection.REQUEST), List.of(
                detailedMapping("model", "URI path {modelId}",
                        "模型由已选路由的 upstreamModel 写入 InvokeModel URI，JSON body 中删除 model",
                        MappingLossiness.NONE, "MODEL", "TRANSFORM", "string", "path parameter",
                        null, "路由选定后", "Bedrock InvokeModel 不从请求体读取模型"),
                detailedMapping("stream", "InvokeModel endpoint",
                        "stream=true 选择 invoke-with-response-stream；否则选择 invoke；JSON body 中删除 stream",
                        MappingLossiness.NONE, "STREAMING", "TRANSFORM", "boolean", "endpoint",
                        null, null, "流式响应随后由 AWS event stream 解码为 Claude SSE"),
                detailedMapping("(injected)", "anthropic_version",
                        "固定注入 Bedrock Claude Messages 协议版本",
                        MappingLossiness.NONE, "METADATA", "DEFAULT", null, "string",
                        "bedrock-2023-05-31", null, null),
                detailedMapping("anthropic-beta header / anthropic_beta", "anthropic_beta",
                        "合并请求体、入口 header 和字段能力自动要求的 beta；去重并仅保留 Bedrock allowlist",
                        MappingLossiness.PARTIAL, "METADATA", "FILTER", "string[]", "string[]",
                        null, null, "Claude Platform 专用或未知 beta 不会发送给 Bedrock"),
                mapping("messages", "messages",
                        "Claude Messages 内容块保持原结构；图片和文档来源在发送前按 Bedrock 约束校验",
                        MappingLossiness.NONE, "MESSAGE", "DIRECT"),
                mapping("messages[].role", "messages[].role", "角色原样保留",
                        MappingLossiness.NONE, "MESSAGE", "DIRECT"),
                mapping("messages[].content[].type=text", "messages[].content[].type=text",
                        "文本内容块原样保留", MappingLossiness.NONE, "CONTENT_BLOCK", "DIRECT"),
                mapping("messages[].content[].type=image", "messages[].content[].type=image",
                        "仅 base64 jpeg/png/webp/gif 图片原样保留", MappingLossiness.NONE,
                        "CONTENT_BLOCK", "DIRECT"),
                unsupported("messages[].content[].source.type=url|file",
                        "Bedrock InvokeModel 图片和文档来源只接受内联 base64", "CONTENT_BLOCK"),
                mapping("messages[].content[].type=document", "messages[].content[].type=document",
                        "带非空 media_type 的 base64 文档原样保留", MappingLossiness.NONE,
                        "CONTENT_BLOCK", "DIRECT"),
                mapping("messages[].content[].type=tool_use", "messages[].content[].type=tool_use",
                        "工具调用 ID、名称和输入对象原样保留", MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("messages[].content[].type=tool_result", "messages[].content[].type=tool_result",
                        "工具结果及其嵌套内容块原样保留", MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("system", "system", "系统提示内容原样保留",
                        MappingLossiness.NONE, "MESSAGE", "DIRECT"),
                mapping("max_tokens", "max_tokens", "最大输出 token 数原样保留",
                        MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("temperature", "temperature", "采样温度原样保留",
                        MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("top_p", "top_p", "核采样参数原样保留",
                        MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("top_k", "top_k", "候选 token 数原样保留",
                        MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("stop_sequences", "stop_sequences", "停止序列原样保留",
                        MappingLossiness.NONE, "MODEL", "DIRECT"),
                detailedMapping("tools", "tools",
                        "支持的自定义工具、memory 和 tool search 定义保留；Anthropic 托管 web_search_20250305 转为客户端执行的同名自定义工具并保留查询、次数、域名和定位约束；StructuredOutput 的非 object 根 schema 在 Bedrock 侧包装并在响应侧解包；Claude Code 收口重试会指定 StructuredOutput、关闭 thinking，并移除随之失效的 clear_thinking 编辑",
                        MappingLossiness.PARTIAL, "TOOL", "TRANSFORM", "array", "array",
                        null, null, "Bedrock 不托管执行 Anthropic Web Search；要求调用方执行返回的 web_search tool_use，且自定义工具 input_schema.type=object"),
                mapping("tools[].input_examples", "tools[].input_examples",
                        "自定义工具输入示例原样保留，并自动要求 tool-examples beta",
                        MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("tools[].defer_loading", "tools[].defer_loading",
                        "延迟工具原样保留；至少保留一个立即加载工具，并自动要求 tool-search beta",
                        MappingLossiness.NONE, "TOOL", "DIRECT"),
                mapping("tools[].eager_input_streaming", "tools[].eager_input_streaming",
                        "细粒度工具输入流配置原样保留，并自动要求对应 beta",
                        MappingLossiness.NONE, "TOOL", "DIRECT"),
                unsupported("tools[].allowed_callers",
                        "Bedrock InvokeModel 不支持 Claude Platform allowed_callers", "TOOL"),
                mapping("tool_choice", "tool_choice", "工具选择策略原样保留",
                        MappingLossiness.NONE, "TOOL", "DIRECT"),
                detailedMapping("thinking", "thinking",
                        "扩展思考配置保留；删除 Bedrock InvokeModel 不接受的 Claude API 展示偏好 display",
                        MappingLossiness.NONE, "REASONING", "FILTER", "object", "object",
                        null, null, "display 只控制客户端展示，不改变模型推理语义"),
                mapping("output_config", "output_config",
                        "输出配置原样保留；存在 effort 时自动要求 effort beta",
                        MappingLossiness.NONE, "REASONING", "DIRECT"),
                mapping("context_management", "context_management",
                        "上下文编辑配置原样保留，并按 edit 类型自动补齐 context-management 或 compaction beta",
                        MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("cache_control", "cache_control", "顶层缓存控制原样保留",
                        MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("fallback_credit_token", "fallback_credit_token",
                        "回退信用 token 原样保留；仅在对应 beta 获准时发送",
                        MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("metadata", "metadata", "请求元数据原样保留",
                        MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("service_tier", "service_tier", "服务层级原样保留",
                        MappingLossiness.NONE, "METADATA", "DIRECT"),
                unsupported("container", "Claude Platform 容器没有 Bedrock InvokeModel 等价能力", "METADATA"),
                unsupported("diagnostics", "Claude Platform 诊断能力没有 Bedrock InvokeModel 等价能力", "METADATA"),
                unsupported("fallbacks", "Claude Platform 服务端回退链没有 Bedrock InvokeModel 等价能力", "MODEL"),
                unsupported("inference_geo", "Claude Platform 推理地域字段没有 Bedrock InvokeModel 等价能力", "METADATA"),
                unsupported("mcp_servers", "Claude Platform 托管 MCP 没有 Bedrock InvokeModel 等价能力", "TOOL")
        ));

        // ===== AWS Bedrock Claude Messages → Claude Messages =====
        map.put(key(ProtocolType.AWS_BEDROCK_CLAUDE_MESSAGES, ProtocolType.CLAUDE_MESSAGES,
                ProtocolConversionDirection.RESPONSE), List.of(
                mapping("type", "type", "原生 Claude 响应类型原样保留",
                        MappingLossiness.NONE, "MESSAGE", "DIRECT"),
                mapping("id", "id", "消息 ID 原样保留",
                        MappingLossiness.NONE, "METADATA", "DIRECT"),
                mapping("role", "role", "响应角色原样保留",
                        MappingLossiness.NONE, "MESSAGE", "DIRECT"),
                mapping("model", "model", "响应模型标识原样保留",
                        MappingLossiness.NONE, "MODEL", "DIRECT"),
                mapping("content", "content", "原生 Claude 文本、工具和思考内容块原样保留",
                        MappingLossiness.NONE, "CONTENT_BLOCK", "DIRECT"),
                mapping("stop_reason", "stop_reason", "停止原因原样保留",
                        MappingLossiness.NONE, "MESSAGE", "DIRECT"),
                mapping("stop_sequence", "stop_sequence", "命中的停止序列原样保留",
                        MappingLossiness.NONE, "MESSAGE", "DIRECT"),
                mapping("usage.input_tokens", "usage.input_tokens", "输入 token 数原样保留",
                        MappingLossiness.NONE, "USAGE", "DIRECT"),
                mapping("usage.output_tokens", "usage.output_tokens", "输出 token 数原样保留",
                        MappingLossiness.NONE, "USAGE", "DIRECT"),
                mapping("usage.cache_creation_input_tokens", "usage.cache_creation_input_tokens",
                        "缓存写入 token 数原样保留", MappingLossiness.NONE, "USAGE", "DIRECT"),
                mapping("usage.cache_read_input_tokens", "usage.cache_read_input_tokens",
                        "缓存读取 token 数原样保留", MappingLossiness.NONE, "USAGE", "DIRECT"),
                detailedMapping("amazon-bedrock-* (top-level)", "(removed)",
                        "删除 Bedrock 响应信封顶层扩展；内容块及工具输入中的同名前缀字段不受影响",
                        MappingLossiness.NONE, "METADATA", "DROP", null, null,
                        null, "仅响应根对象", "提供商信封字段不属于 Claude Messages 响应"),
                detailedMapping("AWS application/vnd.amazon.eventstream", "Claude SSE events",
                        "解码 Bedrock 二进制事件帧并输出 message_start、content_block_*、message_delta 和 message_stop",
                        MappingLossiness.NONE, "STREAMING", "TRANSFORM", "AWS event stream", "text/event-stream",
                        null, "stream=true", "事件内的原生 Claude JSON 继续应用上述响应清理")
        ));

        REGISTRY = Collections.unmodifiableMap(map);
    }

    private ConverterFieldMappingDescriptions() {}

    static Optional<List<FieldMapping>> lookup(ProtocolType source, ProtocolType target, ProtocolConversionDirection direction) {
        return Optional.ofNullable(REGISTRY.get(key(source, target, direction)));
    }

    private static String key(ProtocolType source, ProtocolType target, ProtocolConversionDirection direction) {
        return source.name() + "_" + target.name() + "_" + direction.name();
    }

    private static FieldMapping mapping(String sourceField, String targetField, String rule, MappingLossiness lossiness, String category, String mappingType) {
        boolean supported = !"DROP".equals(mappingType) && !"UNSUPPORTED".equals(mappingType);
        return FieldMapping.detailed(sourceField, targetField, rule, lossiness, category, mappingType,
                sourceField, targetField, null, null, null, supported, null, null, null);
    }

    private static FieldMapping detailedMapping(
            String sourceField,
            String targetField,
            String rule,
            MappingLossiness lossiness,
            String category,
            String mappingType,
            String sourceType,
            String targetType,
            String defaultValue,
            String condition,
            String notes
    ) {
        boolean supported = !"DROP".equals(mappingType) && !"UNSUPPORTED".equals(mappingType);
        return FieldMapping.detailed(sourceField, targetField, rule, lossiness, category, mappingType,
                sourceField, targetField, sourceType, targetType, null, supported,
                defaultValue, condition, notes);
    }

    private static FieldMapping unmapped(String sourceField, String reason, String category) {
        return FieldMapping.detailed(sourceField, "(unmapped)", reason, MappingLossiness.PARTIAL,
                category, "UNMAPPED", sourceField, "(unmapped)", null, null,
                null, false, null, null, "该字段没有独立目标字段；转换会保留可表达的相邻语义。");
    }

    private static FieldMapping unsupported(String sourceField, String reason, String category) {
        return FieldMapping.detailed(sourceField, "(unsupported)", reason, MappingLossiness.LOSSY,
                category, "UNSUPPORTED", sourceField, "(unsupported)", null, null,
                null, false, null, null, "转换器采用 fail-closed：请求包含该字段时明确报错，不会静默丢弃。");
    }
}
