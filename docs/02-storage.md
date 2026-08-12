# 单元 2：存储层（SQLite + FTS5 + BM25）

## 1. 实现了什么

SQLite 存储层，实现内容寻址存储、增量索引、BM25 全文搜索。

### 核心类

| 类 | 职责 | Java 特性 |
|---|---|---|
| `DocumentStore` | 主类：DB 初始化 + 索引 + 搜索 + 集合管理 | AutoCloseable, text block SQL |
| `Document` | 文档记录 | record |
| `SearchResult` | 搜索结果（归一化分数） | record |
| `FtsQueryBuilder` | 用户查询 → FTS5 MATCH 语法 | 静态工具类 |

### DB Schema（7 张表）

| 表 | 作用 |
|---|---|
| `content(hash PK, doc, created_at)` | 内容寻址，SHA-256 去重 |
| `documents(id, collection, path, title, hash FK, active)` | 文件→内容映射 |
| `documents_fts` | FTS5 虚表（porter + unicode61） |
| `content_vectors` | 嵌入元数据（单元 3 用） |
| `store_collections` | 集合配置 |
| `store_config` | KV 元数据 |
| `llm_cache` | LLM 调用缓存 |

### 关键算法

- **CTE 强制 FTS5 先行**：`WITH fts_matches AS (...) SELECT ... JOIN fts_matches`
  — 防止 SQLite 优化器放弃 FTS 索引（QMD 踩过的坑）
- **BM25 权重**：filepath=1.5, title=4.0, body=1.0
- **分数归一化**：`|bm25| / (1 + |bm25|)` → [0, 1)，单调且查询无关
- **FTS 同步触发器**：INSERT/UPDATE/DELETE documents → 自动同步 documents_fts

## 2. 对照 QMD 源码

| mini-qmd | QMD 位置 | 简化 |
|----------|---------|------|
| `DocumentStore.initializeDatabase()` | `store.ts:957-1061` | 跳过 sqlite-vec 加载（单元 3）|
| `DocumentStore.reindexCollection()` | `store.ts:1366-1469` | 跳过 handelize/legacy 迁移 |
| `DocumentStore.searchFTS()` | `store.ts:3567-3635` | 逻辑一致 |
| `FtsQueryBuilder.build()` | `store.ts:3433-3541` | 跳过 dotted version 处理 |
| `applyFtsSyncTriggers()` | `store.ts:800-852` | 逻辑一致 |

### 真实版多做了什么
1. **CJK FTS 重建**：首次打开时重建 FTS 索引（CJK 字符空格化），用 shadow table + atomic publish
2. **sqlite-vec 加载**：可选扩展加载，向量搜索（单元 3）
3. **Legacy 迁移**：大小写/路径格式兼容
4. **fastGlob**：更快的文件扫描（Java 用 Files.walk 足够）

## 3. AI 原理笔记

### BM25 是什么？
BM25（Best Matching 25）是 TF-IDF 的改进版：
- **TF**（词频）：词在文档中出现越多，分越高（但有饱和效应）
- **IDF**（逆文档频率）：越稀有的词权重越高
- **文档长度归一化**：长文档不会因词多而 unfairly 高分

FTS5 的 `bm25()` 返回**负分**（越小越好），需要归一化：`|x| / (1 + |x|)`

### 为什么 CTE 强制 FTS5 先行？
SQLite 优化器看到 `WHERE documents_fts MATCH ? AND d.collection = ?` 时，
可能选择先按 collection 过滤再扫 FTS — 放弃了 FTS 索引变成全表扫描。
CTE 是 "optimization fence"，强制先执行 FTS MATCH 再 JOIN。

## 4. 踩坑记录

1. **否定查询测试**：单个正词 + NOT 不产生 AND，修复为两个正词 + NOT
2. **SQLite 内存模式**：`:memory:` 每个 Connection 是独立数据库，不能跨连接

## 验收清单

- [x] 63 测试全绿（含单元 1 的 42 + 单元 2 的 21）
- [x] DB schema 7 张表
- [x] 索引：新增/更新/不变/删除 四种 diff
- [x] BM25 搜索：CTE + 归一化 + 集合过滤
- [x] FTS5 查询构建：短语/否定/CJK/前缀匹配
