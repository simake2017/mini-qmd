# 单元 5-7：查询扩展/重排 + MCP + SDK/CLI

## 1. 实现了什么

### 单元 5：查询扩展 + 重排序

已在 `LlmSession` 接口和 `MockLlmSession` 中实现：

- **查询扩展**（`expandQuery`）：生成 lex/vec/hyde 三种变体
  - lex → FTS5 BM25 搜索
  - vec → 嵌入后向量搜索
  - hyde → LLM 生成假设答案 → 嵌入搜索
- **重排序**（`rerank`）：对候选文档精排
  - Mock 实现：按查询词在文档中出现频率打分
  - 生产实现：Qwen3-Reranker 通过 llama.cpp

### 单元 6：MCP 服务器

| 类 | 职责 |
|---|---|
| `McpServer` | JSON-RPC 2.0 over stdio，四个工具 |

**协议流程**：
```
Client → initialize → Server 返回 capabilities + instructions
Client → tools/list → Server 返回工具列表 + JSON Schema
Client → tools/call(query) → Server 执行混合搜索 → 返回结果
```

**暴露的工具**：
- `query` — 混合搜索
- `get` — 单文档检索
- `multi_get` — 批量检索
- `status` — 索引状态

### 单元 7：SDK + CLI

| 类 | 职责 |
|---|---|
| `QmdStore` | 公共 API facade（search/index/collection/status） |
| `QmdCli` | picocli 命令行（collection/search/query/status） |

**CLI 用法**：
```bash
qmd collection add ~/notes --name mynotes --mask "*.md"
qmd search "React hooks"          # BM25
qmd query "React hooks 配置"      # 混合搜索（推荐）
qmd status
```

## 2. 对照 QMD

| mini-qmd | QMD 位置 | 简化 |
|----------|---------|------|
| `McpServer` | `mcp/server.ts` | 仅 stdio 传输，无 HTTP |
| `QmdStore` | `index.ts` | 简化配置管理 |
| `QmdCli` | `cli/qmd.ts` | 4 个子命令 vs 20+ |

### 真实版多做了什么
1. **HTTP 传输**：`POST /mcp` JSON-RPC + `POST /query` REST + `GET /health`
2. **Session 管理**：每个客户端独立 MCP server + transport
3. **YAML 配置**：`~/.config/qmd/index.yml` 集合配置
4. **MCP Resource**：`qmd://{+path}` 只读文档访问
5. **完整 CLI**：embed/update/doctor/bench/vsearch 等

## 3. AI 原理笔记

### MCP 协议是什么？
MCP（Model Context Protocol）是 Anthropic 提出的标准协议，让 AI Agent 能：
1. **发现工具**：`tools/list` 返回工具名称 + 描述 + JSON Schema
2. **调用工具**：`tools/call` 传参执行，返回结构化结果
3. **获取上下文**：`resources/read` 读取数据源

类比：MCP 之于 AI Agent = USB 之于外设。标准化接口，一次集成处处可用。

### 为什么查询扩展要分 lex/vec/hyde？

- **lex**（关键词）：精确匹配术语，如 API 名、错误码
- **vec**（语义）：理解意思，如 "如何管理状态" 匹配 "Redux store"
- **hyde**（假设文档）：先让 LLM 想象答案长什么样，用假设答案的语义去搜索

三种策略互补：lex 精、vec 广、hyde 深。RRF 融合三者结果，覆盖最全。

### Grammar 约束生成
QMD 用 BNF grammar 强制 LLM 输出 `lex: ...\nvec: ...\nhyde: ...` 格式。
没有 grammar 时，LLM 可能输出 "Let me help you..." 等无用内容。
Grammar 确保每次输出都能可靠解析。

## 4. 踩坑记录

1. **picocli @ParentCommand**：子命令引用父命令的字段需要 `@ParentCommand` 注解
2. **JSON-RPC 2.0 规范**：notification（无 id）不需要响应
3. **MCP 动态指令**：`buildInstructions` 在 initialize 时生成，包含实时集合信息

## 验收清单

- [x] 编译通过
- [x] 73 测试全绿
- [x] LlmSession 接口 + MockLlmSession + LlmSessionManager
- [x] McpServer: JSON-RPC stdio 模式
- [x] QmdStore SDK facade
- [x] QmdCli: collection/search/query/status
