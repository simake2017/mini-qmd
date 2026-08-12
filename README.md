# mini-qmd

基于混合搜索（BM25 + 向量 + 重排）的文档搜索平台，包含 C++ 推理引擎、Java Spring Boot 后端和 Vue 3 前端。

## 项目结构

```
mini-qmd/
├── cpp/                    # C++ 推理引擎
│   ├── engine/            # 核心引擎库
│   ├── server/            # JSON-RPC daemon
│   └── build/             # 编译输出
├── java/                   # Java Spring Boot 后端
│   ├── qmd-common/        # 公共模块
│   ├── qmd-llm/           # LLM 接口
│   ├── qmd-store/         # 存储层
│   ├── qmd-search/        # 搜索引擎
│   ├── qmd-mcp/           # MCP 协议
│   ├── qmd-server/        # Web 服务器
│   └── qmd-bench/         # 评测模块
├── web/                    # Vue 3 前端
│   ├── src/
│   │   ├── api/           # API 服务层
│   │   ├── components/    # 组件
│   │   ├── router/        # 路由
│   │   ├── stores/        # 状态管理
│   │   ├── types/         # 类型定义
│   │   └── views/         # 页面
│   └── package.json
├── docs/                   # 文档
├── logs/                   # 运行日志（自动生成）
├── start.sh               # 整体启动脚本
├── stop.sh                # 停止脚本
├── restart.sh             # 重启脚本
└── status.sh              # 状态检查脚本
```

## 快速开始

### 1. 编译 C++ 引擎

```bash
cd cpp
mkdir -p build && cd build
cmake ..
cmake --build . -j$(nproc)
```

### 2. 构建 Java 后端

```bash
cd java
./gradlew :qmd-server:bootJar
```

### 3. 安装前端依赖

```bash
cd web
npm install
```

### 4. 启动所有服务

```bash
./start.sh
```

访问：
- 前端：http://localhost:5173
- 后端：http://localhost:8182

## 启动脚本

### start.sh - 整体启动

启动 C++ daemon、Java 后端和前端开发服务器。

```bash
# 启动所有服务
./start.sh

# 跳过 C++ daemon
./start.sh --skip-cpp

# 跳过 Java 后端
./start.sh --skip-java

# 只启动前端
./start.sh --skip-cpp --skip-java
```

### stop.sh - 停止服务

```bash
# 停止所有服务
./stop.sh

# 只停止前端
./stop.sh --frontend

# 只停止 Java 后端
./stop.sh --java

# 只停止 C++ daemon
./stop.sh --cpp
```

### restart.sh - 重启服务

```bash
# 重启所有服务
./restart.sh

# 重启时传递参数给 start.sh
./restart.sh --skip-cpp
```

### status.sh - 查看状态

```bash
./status.sh
```

显示：
- 各服务运行状态（PID、端口）
- 后端 API 状态
- 日志文件信息

## 手动启动

如果不想使用脚本，可以手动启动各个服务：

### C++ Daemon

```bash
cd cpp/build/server
./qmd-engine-server
```

### Java 后端

```bash
cd java
java -jar qmd-server/build/libs/qmd-server-0.1.0.jar \
    --server.port=8182
```

### 前端

```bash
cd web
npm run dev
```

## 配置

### 环境变量

创建 `web/.env` 文件：

```env
VITE_API_BASE=http://localhost:8182/api
```

### 后端配置

编辑 `java/qmd-server/src/main/resources/application.yml`：

```yaml
server:
  port: 8182

qmd:
  daemon:
    path: ../cpp/build/server/qmd-engine-server
  models:
    embed: ~/.cache/qmd/models/embeddinggemma-300M-Q8_0.gguf
    rerank: ~/.cache/qmd/models/qwen3-reranker-0.6b-q8_0.gguf
    generate: ~/.cache/qmd/models/qmd-query-expansion-1.7b-q4_k_m.gguf
  database:
    path: ./data/qmd.db
```

## 功能特性

### 已完成

- ✅ C++ 推理引擎（embed/rerank/generate）
- ✅ 多 context 并行嵌入
- ✅ 真实 GPU 探测（CUDA/Metal/Vulkan）
- ✅ Java Spring Boot 后端
- ✅ 混合搜索（BM25 + 向量 + RRF + 重排）
- ✅ 嵌入缓存
- ✅ 搜索摘要 + 高亮
- ✅ WebSocket 流式搜索
- ✅ AST 分块（代码文件）
- ✅ 集合管理 API
- ✅ 文档管理 API
- ✅ MCP 协议支持
- ✅ Vue 3 前端
- ✅ 状态监控面板

### 开发中

- 🚧 文档查看器（Markdown 渲染）
- 🚧 文档编辑器
- 🚧 文档上传/导入/导出
- 🚧 LLM 工具台（重排/生成/Token 计数）
- 🚧 Benchmark 展示

## 技术栈

### C++ 引擎
- C++20
- llama.cpp（推理）
- ggml（张量计算）
- nlohmann/json（JSON-RPC）

### Java 后端
- Java 25
- Spring Boot 3.5.3
- Spring WebFlux
- SQLite + FTS5（全文搜索）
- sqlite-vec（向量搜索）

### 前端
- Vue 3.5
- TypeScript 5
- Vite 6
- Element Plus 2
- Pinia 2
- Vue Router 4
- Axios

## 开发计划

详见 [docs/ROADMAP.md](docs/ROADMAP.md)

### Phase 1-6 ✅ 已完成
- C++ 引擎基础
- 混合搜索实现
- GPU 支持
- Java 后端
- 前端基础框架

### Phase 7 - 文档管理（进行中）
- [ ] 文档查看器
- [ ] 文档编辑器
- [ ] 文档上传
- [ ] 文档导入/导出

### Phase 8 - 高级功能（计划中）
- [ ] 用户系统
- [ ] 权限管理
- [ ] 协作功能
- [ ] 知识图谱

## 日志

所有服务的日志保存在 `logs/` 目录：

- `cpp-daemon.log` - C++ daemon 日志
- `java-backend.log` - Java 后端日志
- `frontend.log` - 前端开发服务器日志

查看日志：

```bash
# 查看 C++ daemon 日志
tail -f logs/cpp-daemon.log

# 查看 Java 后端日志
tail -f logs/java-backend.log

# 查看前端日志
tail -f logs/frontend.log
```

## 故障排查

### 前端无法连接后端

1. 检查后端是否启动：`./status.sh`
2. 检查端口 8182 是否被占用：`lsof -i :8182`
3. 检查 `.env` 文件中的 `VITE_API_BASE` 配置

### C++ daemon 启动失败

1. 检查是否已编译：`ls cpp/build/server/qmd-engine-server`
2. 查看日志：`cat logs/cpp-daemon.log`
3. 检查模型文件是否存在

### Java 后端启动失败

1. 检查是否已构建：`ls java/qmd-server/build/libs/qmd-server-0.1.0.jar`
2. 查看日志：`cat logs/java-backend.log`
3. 检查端口 8182 是否被占用

## 许可证

MIT

## 贡献

欢迎提交 Issue 和 Pull Request！
