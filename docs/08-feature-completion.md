# 功能补全：文档检索 + 上下文 + 集合管理 + CLI/MCP

## 新增功能清单

### 文档检索（对标 QMD get/multi-get）

| 功能 | 实现位置 | QMD 对照 |
|------|---------|---------|
| 按路径获取 | `DocumentStore.getDocument()` | `store.ts:4176` |
| 按 docid 获取（#abc123） | `DocumentStore.getDocumentByDocid()` | `store.ts:2917` |
| 按虚拟路径获取 | `DocumentStore.getDocumentByVirtualPath()` | `store.ts:678` |
| 行号范围 | `DocumentStore.getDocumentBody(coll, path, fromLine, maxLines)` | `store.ts:4288` |
| 批量获取（glob/逗号） | `DocumentStore.multiGet(pattern, maxBytes)` | `store.ts:4338` |

### 上下文管理（对标 QMD context add/list/rm）

| 功能 | 实现位置 |
|------|---------|
| 路径级上下文 | `addContext(collection, path, context)` |
| 全局上下文 | `setGlobalContext(context)` / `getGlobalContext()` |
| 列出所有上下文 | `listContexts()` → `List<ContextEntry>` |
| 删除上下文 | `removeContext(collection, path)` |
| 最长前缀匹配 | `findContextForPath(collection, path)` |

上下文存储在 `store_config` 表：key 格式 `ctx:<collection>:<path>`，全局为 `global_context`。

### 集合管理增强

| 功能 | 实现位置 |
|------|---------|
| 删除集合 | `removeCollection(name)` — 停用文档 + 删除记录 + 清理孤儿 |
| 重命名集合 | `renameCollection(old, new)` — 更新 collections + documents |
| 集合详情 | `getCollectionInfo(name)` → `CollectionInfo` record |
| include/exclude | `setCollectionInclude(name, bool)` |
| 更新命令 | `setCollectionUpdateCmd(name, cmd)` |

### 虚拟路径（VirtualPath record）

```java
VirtualPath.parse("qmd://notes/docs/guide.md")
  → VirtualPath(collection="notes", path="docs/guide.md")

VirtualPath.isVirtual("//collection/path") → true
new VirtualPath("notes", "file.md").toUri() → "qmd://notes/file.md"
```

### CLI 子命令（4 → 13）

| 命令 | 说明 |
|------|------|
| `collection add/list/remove/rename/show/include/exclude/update-cmd` | 集合完整 CRUD |
| `context add/list/rm` | 上下文管理 |
| `search <query>` | BM25 搜索（+ `--format cli\|json\|md`） |
| `query <query>` | 混合搜索 |
| `vsearch <query>` | 向量搜索 |
| `get <file>` | 文档检索（docid/路径/虚拟路径 + 行号范围） |
| `multi-get <pattern>` | 批量检索（glob/逗号 + maxBytes） |
| `status` | 索引状态 |
| `update` | 重新索引所有集合 |
| `embed [-c coll]` | 生成嵌入 |
| `mcp [--stdio]` | 启动 MCP 服务器 |
| `doctor` | 诊断配置 |
| `ls [collection/prefix]` | 列出文件 |

### MCP 工具（2 → 4 全部实现）

| 工具 | 功能 |
|------|------|
| `query` | 混合搜索 |
| `get` | 单文档检索（docid/路径/虚拟路径 + 行号） |
| `multi_get` | 批量检索（glob + maxBytes + maxLines） |
| `status` | 索引状态 |

## 仍缺失的功能

| 功能 | 原因 | 优先级 |
|------|------|--------|
| 真实 llama.cpp 绑定 | 需要 Panama FFM + GGUF 模型环境 | 🔴 最高 |
| Token 级分块 | 需要嵌入模型 tokenizer | 🟡 |
| AST 分块 | 需要 tree-sitter Java binding | 🟡 |
| MCP HTTP 传输 | 需要 WebFlux + session 管理 | 🟡 |
| YAML 配置 | 需要 Jackson YAML + 文件监听 | 🟡 |
| Bench 评测 | 需要 fixture 数据集 | 🟡 |
| LLM 空闲定时器 | 需要 ScheduledExecutorService | 🟢 |
| Grammar 约束生成 | 需要 llama.cpp grammar API | 🟢 |
