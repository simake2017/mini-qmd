# mini-qmd Web 平台

基于 Vue 3 + TypeScript + Element Plus 构建的混合搜索展示平台。

## 技术栈

- **框架**: Vue 3.5+
- **语言**: TypeScript 5.x
- **构建工具**: Vite 6.x
- **UI 组件库**: Element Plus 2.x
- **状态管理**: Pinia 2.x
- **路由**: Vue Router 4.x
- **HTTP 客户端**: Axios 1.x
- **图标**: @element-plus/icons-vue

## 功能模块

### 1. 搜索界面
- 混合搜索（BM25 + 向量 + 重排）
- 实时搜索（debounce 300ms）
- 关键词高亮
- 分数可视化

### 2. 集合管理
- 集合列表展示
- 添加/删除集合
- 集合详情查看

### 3. LLM 工具台
- 嵌入测试
- 重排测试（开发中）
- 生成测试（开发中）
- Token 计数（开发中）

### 4. 状态监控
- 系统状态（版本、运行时间、集合/文档数量）
- GPU 状态（设备、VRAM、推荐层数）
- 模型状态（嵌入/重排/生成模型加载状态）

### 5. Benchmark 展示（开发中）

## 项目结构

```
web/
├── src/
│   ├── api/              # API 服务层
│   │   └── index.ts      # REST API 封装
│   ├── components/       # 组件
│   │   └── layout/       # 布局组件
│   │       ├── AppLayout.vue
│   │       ├── Sidebar.vue
│   │       └── TopBar.vue
│   ├── router/           # 路由配置
│   │   └── index.ts
│   ├── stores/           # Pinia 状态管理（待实现）
│   ├── types/            # TypeScript 类型定义
│   │   └── index.ts
│   ├── views/            # 页面视图
│   │   ├── HomeView.vue
│   │   ├── SearchView.vue
│   │   ├── CollectionsView.vue
│   │   ├── CollectionDetailView.vue
│   │   ├── DocumentView.vue
│   │   ├── ToolsView.vue
│   │   ├── StatusView.vue
│   │   └── BenchmarkView.vue
│   ├── App.vue
│   ├── main.ts
│   └── style.css
├── .env                  # 环境变量
├── index.html
├── package.json
├── tsconfig.json
└── vite.config.ts
```

## 开发

### 安装依赖

```bash
npm install
```

### 启动开发服务器

```bash
npm run dev
```

访问 http://localhost:5173

### 构建生产版本

```bash
npm run build
```

### 预览生产版本

```bash
npm run preview
```

## API 配置

在 `.env` 文件中配置后端 API 地址：

```env
VITE_API_BASE=http://localhost:8182/api
```

## 后端要求

需要运行 mini-qmd Java Spring Boot 服务器（端口 8182）。

启动后端：

```bash
cd /home/magene/runtime/ai/mini-qmd/java
./gradlew :qmd-server:bootRun
```

## 开发计划

### Phase 1：基础框架 ✅
- [x] 项目初始化（Vite + Vue 3 + TS）
- [x] 安装依赖（Element Plus, Pinia, Router, Axios）
- [x] 搭建布局（AppLayout + Sidebar + TopBar）
- [x] 配置路由
- [x] 配置 API 服务层
- [x] 基础页面（Home, Search, Collections, Tools, Status, Benchmark）

### Phase 2：搜索功能（计划中）
- [ ] 搜索输入框优化（autocomplete）
- [ ] 搜索结果列表完善
- [ ] WebSocket 流式搜索
- [ ] 结果过滤

### Phase 3：集合管理（计划中）
- [ ] 添加集合表单
- [ ] 集合详情页面
- [ ] 文档列表
- [ ] 重新索引/嵌入操作

### Phase 4：文档管理（计划中）
- [ ] 文档查看器（Markdown 渲染）
- [ ] 文档编辑器
- [ ] 文档上传
- [ ] 文档导入/导出

### Phase 5：LLM 工具台（计划中）
- [ ] 重排测试
- [ ] 生成测试
- [ ] Token 计数
- [ ] 向量可视化

### Phase 6：状态监控 + Benchmark（计划中）
- [ ] 实时状态更新
- [ ] Benchmark 图表
- [ ] 评测历史

### Phase 7：优化 + 文档（计划中）
- [ ] 响应式设计
- [ ] 暗色模式
- [ ] 性能优化
- [ ] 用户文档

## 技术亮点

1. **Vue 3 Composition API** — 使用 `<script setup>` 语法
2. **TypeScript 类型安全** — 完整的类型定义
3. **Element Plus** — 企业级 UI 组件库
4. **Axios 封装** — 统一的 API 服务层
5. **Vue Router** — 路由守卫 + 面包屑导航
6. **响应式设计** — 适配不同屏幕尺寸（计划中）

## 浏览器支持

- Chrome 90+
- Firefox 88+
- Safari 14+
- Edge 90+

## 许可证

MIT
