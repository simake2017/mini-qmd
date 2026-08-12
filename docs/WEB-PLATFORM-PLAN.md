# mini-qmd Web 展示平台规划

## 项目概述

基于 Vue 3 + TypeScript 构建的 Web 平台，用于展示 mini-qmd Agent 的完整能力，包括搜索、集合管理、LLM 工具、实时流式等功能。

---

## 技术栈

| 类别 | 技术 | 版本 |
|------|------|------|
| 框架 | Vue 3 | 3.5+ |
| 语言 | TypeScript | 5.x |
| 构建工具 | Vite | 6.x |
| 状态管理 | Pinia | 2.x |
| 路由 | Vue Router | 4.x |
| UI 组件库 | Element Plus | 2.x |
| HTTP 客户端 | Axios | 1.x |
| 代码高亮 | highlight.js | 11.x |
| Markdown 渲染 | markdown-it | 14.x |
| 图标 | @iconify/vue | 4.x |

---

## 功能模块

### 1. 搜索界面（核心）

#### 1.1 混合搜索
- **输入**：查询文本 + 模式选择（hybrid/bm25）
- **输出**：结果列表（排名、文件、标题、分数、摘要）
- **特性**：
  - 实时搜索（debounce 300ms）
  - 关键词高亮（`<mark>` 标签）
  - 分数可视化（进度条）
  - 结果过滤（按集合、分数阈值）

#### 1.2 流式搜索（WebSocket）
- **端点**：`ws://localhost:8182/ws/search`
- **协议**：JSON-RPC 2.0
- **特性**：
  - 逐个推送结果（无需等待全部）
  - 进度指示器
  - 可中断搜索

#### 1.3 搜索结果详情
- **展示**：
  - 文档标题 + 路径
  - 匹配摘要（高亮）
  - 分数明细（RRF + Rerank）
  - 查看全文按钮
- **交互**：
  - 点击打开文档查看器
  - 复制路径/docid

---

### 2. 集合管理

#### 2.1 集合列表
- **展示**：
  - 集合名称 + 路径
  - 文档数量
  - 嵌入状态（已嵌入/未嵌入）
  - 操作按钮（查看/重新索引/嵌入/删除）

#### 2.2 添加集合
- **表单**：
  - 集合名称
  - 路径（支持浏览）
  - Glob 模式（默认 `**/*.md`）
  - 上下文（可选）
- **操作**：提交后立即索引

#### 2.3 集合详情
- **展示**：
  - 基本信息（名称、路径、模式）
  - 文档列表（分页）
  - 上下文配置
  - 统计信息（文档数、嵌入数、最后更新时间）
- **操作**：
  - 重新索引
  - 生成嵌入
  - 编辑上下文
  - 删除集合
  - **添加文档**（上传/新建）

---

### 3. 文档管理

#### 3.1 文档上传
- **方式**：
  - 拖拽上传（支持多文件）
  - 文件选择器（`.md`, `.txt`, `.pdf`）
  - 批量上传
- **表单**：
  - 目标集合（下拉选择）
  - 文件路径（可自定义，默认使用文件名）
  - 上下文（可选，覆盖集合默认上下文）
- **处理**：
  - 上传后立即索引
  - 自动生成嵌入
  - 显示上传进度

#### 3.2 文档编辑器
- **模式**：
  - Markdown 编辑（CodeMirror / Monaco Editor）
  - 所见即所得（WYSIWYG，可选）
  - 分屏预览（左侧编辑，右侧预览）
- **功能**：
  - 语法高亮
  - 自动保存（debounce 1s）
  - 版本历史（可选，基于 Git）
  - 插入图片（上传到本地/云端）
- **操作**：
  - 新建文档（选择集合 + 路径）
  - 编辑现有文档
  - 保存 → 自动重新索引 + 嵌入
  - 删除文档

#### 3.3 文档 CRUD
- **Create**：
  - 新建空文档（指定集合 + 路径 + 标题）
  - 从模板创建（可选）
  - 从 URL 导入（抓取网页 → Markdown）
- **Read**：
  - 文档查看器（Markdown 渲染）
  - 元数据展示（路径、集合、哈希、嵌入状态）
  - 相似文档推荐（基于向量相似度）
- **Update**：
  - 在线编辑（Markdown 编辑器）
  - 批量更新（正则替换）
  - 移动文档（更改路径/集合）
- **Delete**：
  - 单个删除（确认对话框）
  - 批量删除（勾选 + 确认）
  - 软删除（标记为 inactive）vs 硬删除（从磁盘移除）

#### 3.4 文档导入/导出
- **导入**：
  - 从 URL 抓取（网页 → Markdown）
  - 从 PDF 提取（OCR + 转换）
  - 从 Notion/Obsidian 导入（API 集成）
  - 从 Git 仓库克隆
- **导出**：
  - 导出为 Markdown（单个/批量）
  - 导出为 PDF（Pandoc）
  - 导出为 JSON（含嵌入向量）
  - 导出到 Git（自动 commit + push）

---

### 4. 文档查看器

---

### 3. 文档查看器

#### 3.1 Markdown 渲染
- **特性**：
  - Markdown → HTML（markdown-it）
  - 代码高亮（highlight.js）
  - 数学公式（KaTeX）
  - 目录导航（TOC）

#### 3.2 元数据展示
- **信息**：
  - 文件路径
  - 所属集合
  - 最后修改时间
  - 内容哈希
  - DocID

#### 3.3 嵌入向量可视化
- **展示**：
  - 向量维度
  - 前 10 个分量（柱状图）
  - L2 范数
- **工具**：t-SNE/PCA 降维可视化（可选）

---

### 4. LLM 工具台

#### 4.1 嵌入测试
- **输入**：文本 + is_query 开关
- **输出**：
  - 向量维度
  - 前 10 个分量
  - L2 范数
  - 耗时
- **特性**：
  - 批量嵌入（多行文本）
  - 相似度计算（余弦距离）

#### 4.2 重排测试
- **输入**：查询 + 多个文档
- **输出**：
  - 每个文档的分数
  - 排序结果
  - 耗时

#### 4.3 生成测试
- **输入**：
  - Prompt
  - Grammar（可选）
  - Max tokens
- **输出**：
  - 生成的文本
  - 耗时
  - Token 数

#### 4.4 Token 计数
- **输入**：文本
- **输出**：Token 数量

---

### 5. 状态监控

#### 5.1 系统状态
- **展示**：
  - 服务器版本
  - LLM 可用性
  - 搜索可用性
  - 存储可用性

#### 5.2 GPU 状态
- **展示**：
  - GPU 类型（CUDA/Metal/Vulkan）
  - GPU 名称
  - VRAM 总量 / 可用
  - 推荐 GPU 层数
  - CPU 线程数

#### 5.3 模型状态
- **展示**：
  - 嵌入模型（加载状态、路径）
  - 重排模型（加载状态、路径）
  - 生成模型（加载状态、路径）

---

### 6. Benchmark 展示

#### 6.1 评测指标
- **展示**：
  - P@10（Precision）
  - R@10（Recall）
  - MRR（Mean Reciprocal Rank）
  - NDCG@10
  - 平均延迟

#### 6.2 评测历史
- **图表**：
  - 折线图（指标随时间变化）
  - 柱状图（不同模型对比）

#### 6.3 评测详情
- **展示**：
  - 查询列表
  - 每个查询的结果
  - 正确/错误标记

---

## 页面结构

```
/
├── /search          # 搜索界面（首页）
├── /collections     # 集合管理
│   └── /collections/:id  # 集合详情
├── /documents/:id   # 文档查看器
├── /tools           # LLM 工具台
│   ├── /tools/embed
│   ├── /tools/rerank
│   └── /tools/generate
├── /status          # 状态监控
└── /benchmark       # Benchmark 展示
```

---

## 组件设计

### 布局组件
- `AppLayout.vue` — 主布局（侧边栏 + 顶栏 + 内容区）
- `Sidebar.vue` — 导航菜单
- `TopBar.vue` — 顶栏（搜索框 + 用户信息）

### 搜索组件
- `SearchInput.vue` — 搜索输入框（带 debounce）
- `SearchResults.vue` — 结果列表
- `SearchResultItem.vue` — 单个结果
- `SnippetHighlight.vue` — 摘要高亮

### 集合组件
- `CollectionList.vue` — 集合列表
- `CollectionCard.vue` — 集合卡片
- `CollectionForm.vue` — 添加/编辑表单
- `DocumentTable.vue` — 文档表格

### 文档组件
- `MarkdownViewer.vue` — Markdown 渲染
- `CodeBlock.vue` — 代码块（高亮）
- `DocumentMeta.vue` — 元数据

### LLM 组件
- `EmbedPlayground.vue` — 嵌入测试
- `RerankPlayground.vue` — 重排测试
- `GeneratePlayground.vue` — 生成测试
- `VectorChart.vue` — 向量可视化

### 通用组件
- `StatusBadge.vue` — 状态徽章
- `ProgressBar.vue` — 进度条
- `LoadingSpinner.vue` — 加载动画
- `EmptyState.vue` — 空状态

---

## API 服务层

### services/api.ts
```typescript
// 搜索
export const search = (query: string, mode: string, limit: number) => {}

// 集合
export const listCollections = () => {}
export const addCollection = (data: CollectionForm) => {}
export const reindexCollection = (name: string) => {}
export const embedCollection = (name: string) => {}
export const deleteCollection = (name: string) => {}

// 文档
export const getDocument = (id: string) => {}
export const listDocuments = (collection: string, page: number, size: number) => {}
export const createDocument = (data: DocumentCreateForm) => {}
export const updateDocument = (id: string, content: string) => {}
export const deleteDocument = (id: string, hardDelete: boolean) => {}
export const uploadDocuments = (collection: string, files: File[]) => {}
export const importFromUrl = (collection: string, url: string) => {}
export const exportDocuments = (ids: string[], format: 'md' | 'pdf' | 'json') => {}
export const moveDocument = (id: string, targetCollection: string, targetPath: string) => {}

// LLM
export const embed = (text: string, isQuery: boolean) => {}
export const rerank = (query: string, docs: string[]) => {}
export const generate = (prompt: string, grammar?: string) => {}

// 状态
export const getStatus = () => {}
export const detectGpu = () => {}
```

### services/websocket.ts
```typescript
export class SearchWebSocket {
  connect(): void
  search(query: string, limit: number): void
  onResult(callback: (result: SearchResult) => void): void
  onComplete(callback: (stats: SearchStats) => void): void
  close(): void
}
```

---

## 状态管理（Pinia）

### stores/search.ts
```typescript
export const useSearchStore = defineStore('search', () => {
  const query = ref('')
  const results = ref<SearchResult[]>([])
  const loading = ref(false)
  const stats = ref<SearchStats | null>(null)
  
  const search = async () => {}
  const clearResults = () => {}
  
  return { query, results, loading, stats, search, clearResults }
})
```

### stores/collections.ts
```typescript
export const useCollectionStore = defineStore('collections', () => {
  const collections = ref<Collection[]>([])
  const loading = ref(false)
  
  const fetchCollections = async () => {}
  const addCollection = async (data: CollectionForm) => {}
  
  return { collections, loading, fetchCollections, addCollection }
})
```

### stores/status.ts
```typescript
export const useStatusStore = defineStore('status', () => {
  const systemStatus = ref<SystemStatus | null>(null)
  const gpuInfo = ref<GpuInfo | null>(null)
  
  const fetchStatus = async () => {}
  const detectGpu = async () => {}
  
  return { systemStatus, gpuInfo, fetchStatus, detectGpu }
})
```

---

## 项目结构

```
web/
├── public/
│   └── favicon.ico
├── src/
│   ├── assets/
│   │   ├── styles/
│   │   │   ├── main.css
│   │   │   └── variables.css
│   │   └── images/
│   ├── components/
│   │   ├── layout/
│   │   │   ├── AppLayout.vue
│   │   │   ├── Sidebar.vue
│   │   │   └── TopBar.vue
│   │   ├── search/
│   │   │   ├── SearchInput.vue
│   │   │   ├── SearchResults.vue
│   │   │   └── SnippetHighlight.vue
│   │   ├── collection/
│   │   │   ├── CollectionList.vue
│   │   │   ├── CollectionCard.vue
│   │   │   └── CollectionForm.vue
│   │   ├── document/
│   │   │   ├── MarkdownViewer.vue
│   │   │   └── CodeBlock.vue
│   │   ├── llm/
│   │   │   ├── EmbedPlayground.vue
│   │   │   ├── RerankPlayground.vue
│   │   │   └── GeneratePlayground.vue
│   │   └── common/
│   │       ├── StatusBadge.vue
│   │       └── ProgressBar.vue
│   ├── views/
│   │   ├── SearchView.vue
│   │   ├── CollectionsView.vue
│   │   ├── CollectionDetailView.vue
│   │   ├── DocumentView.vue
│   │   ├── ToolsView.vue
│   │   ├── StatusView.vue
│   │   └── BenchmarkView.vue
│   ├── stores/
│   │   ├── search.ts
│   │   ├── collections.ts
│   │   ├── status.ts
│   │   └── llm.ts
│   ├── services/
│   │   ├── api.ts
│   │   └── websocket.ts
│   ├── router/
│   │   └── index.ts
│   ├── types/
│   │   ├── search.ts
│   │   ├── collection.ts
│   │   ├── document.ts
│   │   └── llm.ts
│   ├── utils/
│   │   ├── format.ts
│   │   └── validators.ts
│   ├── App.vue
│   └── main.ts
├── index.html
├── package.json
├── tsconfig.json
├── vite.config.ts
└── README.md
```

---

## 后端 API 需求

当前 Java Spring Boot 服务器需要新增以下 REST API 以支持文档管理功能：

### DocumentController（新增）

```java
@RestController
@RequestMapping("/api/documents")
public class DocumentController {
    
    // 列表（分页）
    @GetMapping
    public Page<Document> listDocuments(
        @RequestParam String collection,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size) {}
    
    // 获取单个文档
    @GetMapping("/{id}")
    public Document getDocument(@PathVariable String id) {}
    
    // 创建文档
    @PostMapping
    public Document createDocument(@RequestBody DocumentCreateRequest request) {}
    
    // 更新文档内容
    @PutMapping("/{id}")
    public Document updateDocument(
        @PathVariable String id,
        @RequestBody DocumentUpdateRequest request) {}
    
    // 删除文档
    @DeleteMapping("/{id}")
    public void deleteDocument(
        @PathVariable String id,
        @RequestParam(defaultValue = "false") boolean hardDelete) {}
    
    // 上传文件（multipart）
    @PostMapping("/upload")
    public List<Document> uploadDocuments(
        @RequestParam String collection,
        @RequestParam MultipartFile[] files) {}
    
    // 从 URL 导入
    @PostMapping("/import")
    public Document importFromUrl(@RequestBody ImportRequest request) {}
    
    // 导出
    @GetMapping("/export")
    public ResponseEntity<byte[]> exportDocuments(
        @RequestParam List<String> ids,
        @RequestParam String format) {}
    
    // 移动文档
    @PutMapping("/{id}/move")
    public Document moveDocument(
        @PathVariable String id,
        @RequestBody MoveRequest request) {}
}
```

### 后端实现要点

1. **文件上传**：
   - 保存到集合路径下的指定位置
   - 支持 `.md`, `.txt`, `.pdf` 格式
   - PDF 需要提取文本（Apache PDFBox）

2. **文档创建/更新**：
   - 写入磁盘后立即调用 `DocumentStore.indexDocument()`
   - 自动生成嵌入（`VectorStore.embedDocument()`）
   - 返回更新后的文档元数据

3. **文档删除**：
   - 软删除：`DocumentStore.deactivateDocument(id)`
   - 硬删除：从磁盘删除文件 + 从数据库删除记录

4. **URL 导入**：
   - 使用 Jsoup 抓取网页
   - 转换为 Markdown（Flexmark）
   - 保存到指定集合

5. **导出功能**：
   - Markdown：直接读取文件
   - PDF：使用 Pandoc 或 iText
   - JSON：序列化 Document + embedding

### 后端依赖（新增）

```gradle
dependencies {
    // PDF 处理
    implementation("org.apache.pdfbox:pdfbox:3.0.0")
    
    // 网页抓取
    implementation("org.jsoup:jsoup:1.17.2")
    
    // HTML → Markdown 转换
    implementation("com.vladsch.flexmark:flexmark-all:0.64.8")
    
    // PDF 生成（可选）
    implementation("com.itextpdf:itext7-core:8.0.2")
}
```

---

## 开发计划

### Phase 1：基础框架（1 周）
- [x] 项目初始化（Vite + Vue 3 + TS）
- [ ] 安装依赖（Element Plus, Pinia, Router, Axios）
- [ ] 搭建布局（AppLayout + Sidebar + TopBar）
- [ ] 配置路由
- [ ] 配置 API 服务层

### Phase 2：搜索功能（1 周）
- [ ] 搜索输入框（debounce）
- [ ] 搜索结果列表
- [ ] 摘要高亮
- [ ] WebSocket 流式搜索
- [ ] 结果过滤

### Phase 3：集合管理（1 周）
- [ ] 集合列表
- [ ] 添加集合表单
- [ ] 集合详情
- [ ] 文档表格
- [ ] 重新索引/嵌入操作

### Phase 4：文档查看器（3 天）
- [ ] Markdown 渲染
- [ ] 代码高亮
- [ ] 元数据展示
- [ ] 目录导航

### Phase 5：LLM 工具台（1 周）
- [ ] 嵌入测试
- [ ] 重排测试
- [ ] 生成测试
- [ ] Token 计数
- [ ] 向量可视化

### Phase 6：状态监控 + Benchmark（3 天）
- [ ] 系统状态
- [ ] GPU 状态
- [ ] 模型状态
- [ ] Benchmark 指标展示
- [ ] 评测历史图表

### Phase 7：优化 + 文档（3 天）
- [ ] 响应式设计
- [ ] 暗色模式
- [ ] 性能优化
- [ ] 用户文档
- [ ] 部署配置

---

## 部署方案

### 开发环境
```bash
npm run dev
# http://localhost:5173
```

### 生产构建
```bash
npm run build
# dist/ 目录
```

### 部署选项
1. **静态托管**：Nginx / Vercel / Netlify
2. **Docker**：多阶段构建（Node build + Nginx serve）
3. **集成部署**：与 Spring Boot 打包在一起（jar 内嵌静态资源）

---

## 后续扩展

1. **用户系统**：登录 + 权限管理
2. **协作功能**：共享集合 + 评论
3. **可视化增强**：t-SNE/PCA 降维 + 知识图谱
4. **插件系统**：自定义分块器/嵌入模型
5. **国际化**：多语言支持（i18n）
