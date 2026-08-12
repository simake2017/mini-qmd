# mini-qmd 快速启动指南

## 一键启动

```bash
cd /home/magene/runtime/ai/mini-qmd
./start.sh
```

启动完成后访问：
- **前端界面**: http://localhost:5173
- **后端 API**: http://localhost:8182

## 服务管理

### 查看状态
```bash
./status.sh
```

### 停止服务
```bash
./stop.sh
```

### 重启服务
```bash
./restart.sh
```

## 项目概览

### 已完成功能

#### C++ 推理引擎 ✅
- 嵌入（embed）- embeddinggemma-300M
- 重排（rerank）- Qwen3-Reranker-0.6B
- 生成（generate）- Qwen2.5-1.7B
- 多 context 并行嵌入
- 真实 GPU 探测（CUDA/Metal/Vulkan）
- Token 计数

#### Java Spring Boot 后端 ✅
- RESTful API（端口 8182）
- 混合搜索（BM25 + 向量 + RRF + 重排）
- 嵌入缓存（SQLite）
- 搜索摘要 + 关键词高亮
- WebSocket 流式搜索
- AST 分块（代码文件）
- 集合管理 API
- 文档管理 API
- MCP 协议支持

#### Vue 3 前端 ✅
- 首页仪表板（统计 + 状态）
- 搜索界面（混合搜索 + 高亮）
- 集合管理（列表 + 删除）
- LLM 工具台（嵌入测试）
- 状态监控（系统/GPU/模型）
- 侧边栏导航 + 面包屑

### 开发中功能

- 🚧 文档查看器（Markdown 渲染）
- 🚧 文档编辑器（在线编辑）
- 🚧 文档上传/导入/导出
- 🚧 LLM 工具台（重排/生成/Token 计数）
- 🚧 Benchmark 展示（图表）

## 技术架构

```
┌─────────────────────────────────────────────────────────┐
│                    Vue 3 前端                            │
│              http://localhost:5173                       │
└────────────────────┬────────────────────────────────────┘
                     │ HTTP/WebSocket
                     ▼
┌─────────────────────────────────────────────────────────┐
│              Java Spring Boot 后端                       │
│              http://localhost:8182                       │
│  ┌──────────────┬──────────────┬──────────────┐        │
│  │  Search API  │ Collection   │  LLM Proxy   │        │
│  │              │    API       │              │        │
│  └──────────────┴──────────────┴──────────────┘        │
└────────────────────┬────────────────────────────────────┘
                     │ JSON-RPC (stdio)
                     ▼
┌─────────────────────────────────────────────────────────┐
│              C++ 推理引擎 Daemon                         │
│              qmd-engine-server                           │
│  ┌──────────────┬──────────────┬──────────────┐        │
│  │   Embed      │   Rerank     │   Generate   │        │
│  │  (768-dim)   │  (Qwen3)     │  (Qwen2.5)   │        │
│  └──────────────┴──────────────┴──────────────┘        │
│                    ↓ llama.cpp                           │
│              GPU (CUDA/Metal/Vulkan)                     │
└─────────────────────────────────────────────────────────┘
```

## 目录结构

```
mini-qmd/
├── cpp/                    # C++ 推理引擎
│   ├── engine/            # 核心库
│   ├── server/            # JSON-RPC daemon
│   └── build/             # 编译输出
├── java/                   # Java 后端
│   ├── qmd-server/        # Web 服务器
│   ├── qmd-search/        # 搜索引擎
│   ├── qmd-store/         # 存储层
│   └── qmd-llm/           # LLM 接口
├── web/                    # Vue 3 前端
│   ├── src/
│   │   ├── views/         # 页面
│   │   ├── components/    # 组件
│   │   ├── api/           # API 封装
│   │   └── router/        # 路由
│   └── package.json
├── start.sh               # 启动脚本
├── stop.sh                # 停止脚本
├── restart.sh             # 重启脚本
└── status.sh              # 状态检查
```

## 使用示例

### 1. 搜索文档

访问 http://localhost:5173/search

```javascript
// API 调用
POST http://localhost:8182/api/search
{
  "query": "React hooks 使用",
  "limit": 10,
  "mode": "hybrid"
}
```

### 2. 管理集合

访问 http://localhost:5173/collections

```javascript
// 列出集合
GET http://localhost:8182/api/collections

// 添加集合
POST http://localhost:8182/api/collections
{
  "name": "my-docs",
  "path": "/path/to/docs",
  "pattern": "**/*.md"
}

// 索引集合
POST http://localhost:8182/api/collections/my-docs/reindex

// 生成嵌入
POST http://localhost:8182/api/collections/my-docs/embed
```

### 3. 测试 LLM

访问 http://localhost:5173/tools

```javascript
// 嵌入测试
POST http://localhost:8182/api/embed
{
  "text": "Hello world",
  "is_query": false
}

// 返回 768 维向量
{
  "embedding": [0.0123, -0.0456, ...],
  "dimensions": 768
}
```

### 4. 查看状态

访问 http://localhost:5173/status

```javascript
// 系统状态
GET http://localhost:8182/api/status

// GPU 信息
GET http://localhost:8182/api/gpu-info

// 模型状态
GET http://localhost:8182/api/model-status
```

## 日志查看

```bash
# 查看所有日志
ls -lh logs/

# 实时查看 C++ daemon 日志
tail -f logs/cpp-daemon.log

# 实时查看 Java 后端日志
tail -f logs/java-backend.log

# 实时查看前端日志
tail -f logs/frontend.log
```

## 常见问题

### Q: 前端显示"后端未连接"

**A**: 检查 Java 后端是否启动
```bash
./status.sh
# 如果未运行，执行
./start.sh
```

### Q: 搜索返回空结果

**A**: 需要先添加集合并生成嵌入
```bash
# 1. 添加集合
curl -X POST http://localhost:8182/api/collections \
  -H "Content-Type: application/json" \
  -d '{"name":"test","path":"/path/to/docs","pattern":"**/*.md"}'

# 2. 索引集合
curl -X POST http://localhost:8182/api/collections/test/reindex

# 3. 生成嵌入
curl -X POST http://localhost:8182/api/collections/test/embed
```

### Q: GPU 未检测到

**A**: 检查 GPU 驱动和 llama.cpp 编译选项
```bash
# 查看 GPU 状态
curl http://localhost:8182/api/gpu-info

# 如果没有 GPU，系统会自动使用 CPU
```

### Q: 端口被占用

**A**: 修改端口配置
```bash
# 修改 Java 后端端口
./start.sh --java-port=8183

# 修改前端端口
cd web
npm run dev -- --port 5174
```

## 性能参考

### 搜索性能
- BM25 搜索：< 10ms
- 向量搜索：< 50ms
- 混合搜索（含重排）：< 200ms

### 嵌入性能
- 单文本嵌入：~30ms（GPU）/ ~100ms（CPU）
- 批量嵌入（32 文本）：~200ms（GPU）/ ~800ms（CPU）

### 索引性能
- 文档索引：~100 文档/秒
- 嵌入生成：~30 文档/秒（GPU）/ ~10 文档/秒（CPU）

## 下一步

1. **添加文档集合** - 访问集合管理页面
2. **测试搜索功能** - 访问搜索页面
3. **查看 LLM 工具** - 访问工具台页面
4. **监控系统状态** - 访问状态监控页面

## 开发指南

详见 [docs/ROADMAP.md](docs/ROADMAP.md) 和 [web/README.md](web/README.md)

## 许可证

MIT
