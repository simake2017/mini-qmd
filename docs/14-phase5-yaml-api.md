# 阶段 5 完成：YAML 配置 + 集合/上下文 API

## YAML 配置加载

### CollectionConfig（record）
```java
public record CollectionConfig(
    String globalContext,
    String editorUri,
    Map<String, Collection> collections,
    ModelsConfig models
) {
    public record Collection(
        String path,
        String pattern,
        List<String> ignore,
        Map<String, String> context,
        String update,
        Boolean includeByDefault
    ) {}
    
    public record ModelsConfig(String embed, String rerank, String generate) {}
}
```

### YamlConfigLoader
搜索顺序：
1. `QMD_CONFIG_PATH` 环境变量
2. 当前目录 `.qmd/index.yaml`（项目级）
3. `~/.config/qmd/index.yml`（全局）

使用 Jackson YAML 反序列化，`FAIL_ON_UNKNOWN_PROPERTIES = false` 容错。

### SearchConfig 集成
`@PostConstruct` 时：
1. `YamlConfigLoader.load()` 加载配置
2. `syncYamlToDatabase()` 同步集合到 DB
3. `syncContextsFromYaml()` 同步上下文到 DB
4. `setGlobalContext()` 设置全局上下文

## 集合管理 REST API

### CollectionController（7 端点）

| Method | Path | 功能 |
|--------|------|------|
| POST | `/api/collections` | 添加集合（含索引） |
| GET | `/api/collections` | 列出集合（含文档数） |
| GET | `/api/collections/{name}` | 集合详情 |
| DELETE | `/api/collections/{name}` | 删除集合 |
| PUT | `/api/collections/{name}/rename` | 重命名 |
| POST | `/api/collections/{name}/reindex` | 重新索引 |
| POST | `/api/collections/{name}/embed` | 生成嵌入 |

### 示例请求
```bash
# 添加集合
curl -X POST http://localhost:8182/api/collections \
  -H "Content-Type: application/json" \
  -d '{"name":"notes","path":"/home/user/notes","pattern":"**/*.md"}'

# 列出集合
curl http://localhost:8182/api/collections
→ [{"name":"notes","path":"/home/user/notes","documentCount":42,...}]

# 重新索引
curl -X POST http://localhost:8182/api/collections/notes/reindex
→ {"name":"notes","indexed":5,"updated":2,"unchanged":35,"removed":0,"took_ms":1200}

# 生成嵌入
curl -X POST http://localhost:8182/api/collections/notes/embed
→ {"name":"notes","chunksEmbedded":156,"took_ms":4500}
```

## 上下文管理 REST API

### ContextController（3 端点）

| Method | Path | 功能 |
|--------|------|------|
| POST | `/api/context` | 添加路径级上下文 |
| GET | `/api/context` | 列出上下文（含全局） |
| DELETE | `/api/context` | 删除上下文 |

### 示例请求
```bash
# 添加上下文
curl -X POST http://localhost:8182/api/context \
  -H "Content-Type: application/json" \
  -d '{"collection":"notes","path":"/work","context":"Work-related notes"}'

# 列出上下文
curl http://localhost:8182/api/context
→ [
    {"collection":"*","path":"/","context":"Global context","type":"global"},
    {"collection":"notes","path":"/","context":"All notes"},
    {"collection":"notes","path":"/work","context":"Work-related notes"}
  ]
```

## Glob 模式修复

### 问题
`DocumentStore.scanFiles()` 之前忽略 `globPattern` 参数，返回所有文件。

### 修复
```java
private List<Path> scanFiles(Path root, String globPattern) throws IOException {
    var matcher = FileSystems.getDefault().getPathMatcher("glob:" + globPattern);
    try (Stream<Path> walk = Files.walk(root)) {
        return walk
            .filter(Files::isRegularFile)
            .filter(p -> {
                String rel = root.relativize(p).toString();
                boolean excluded = Arrays.stream(rel.split("[/\\\\]"))
                    .anyMatch(part -> part.startsWith(".") || EXCLUDE_DIRS.contains(part));
                if (excluded) return false;
                return matcher.matches(root.relativize(p));
            })
            .toList();
    }
}
```

### 验证
- `**/*.md` — 匹配所有子目录下的 .md 文件
- `*.md` — 只匹配根目录下的 .md 文件
- 隐藏文件（`.` 开头）和排除目录（node_modules, .git 等）被过滤

## 端到端验证

```bash
# 1. 创建 YAML 配置
cat > /tmp/config.yml << 'EOF'
global_context: "Test knowledge base"
collections:
  test-notes:
    path: /tmp/test-notes
    pattern: "**/*.md"
    context:
      /: "Test notes"
      /work: "Work notes"
EOF

# 2. 启动服务器
QMD_CONFIG_PATH=/tmp/config.yml java -jar qmd-server-0.1.0.jar ...

# 3. 验证集合已加载
curl http://localhost:8182/api/collections
→ [{"name":"test-notes","documentCount":0,...}]

# 4. 验证上下文已加载
curl http://localhost:8182/api/context
→ [{"collection":"test-notes","path":"/","context":"Test notes"},...]

# 5. 索引集合
curl -X POST http://localhost:8182/api/collections/test-notes/reindex
→ {"indexed":2,"updated":0,...}

# 6. 搜索
curl "http://localhost:8182/api/search?q=Test&mode=bm25"
→ {"results":[{"file":"test-notes/readme.md","score":0.85,...}],...}
```

## 项目统计

| 指标 | 数值 |
|------|------|
| Java 源文件 | 35+ 个（跨 6 模块） |
| REST 端点 | 20+ 个 |
| YAML 配置支持 | ✅ 集合 + 上下文 + 模型 |
| 搜索管线 | 8 步完整实现 |
| 集合管理 | 7 个端点 |
| 上下文管理 | 3 个端点 |

## 阶段 6 计划

1. **Token 级分块** — 嵌入前 tokenize + 截断（避免超出上下文窗口）
2. **AST 分块** — tree-sitter 集成，按函数/类边界切代码
3. **GPU 探测** — 自动检测可用 GPU 层数
4. **多 context 并行** — 嵌入时使用多个 context 并行推理
5. **Bench 评测** — precision@k, recall, MRR 评测框架
6. **MCP tools/call search** — 将 HybridSearch 接入 MCP search 工具
