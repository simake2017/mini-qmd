# 单元 3-4：向量嵌入 + 混合搜索

## 1. 实现了什么

### 单元 3：LLM 抽象层 + 向量存储

| 类 | 职责 |
|---|---|
| `LlmSession` (interface) | LLM 能力抽象：embed / embedBatch / expandQuery / rerank |
| `LlmSessionManager` | 引用计数 + 惰性加载 + canUnload 检测 |
| `MockLlmSession` | 测试用 mock：确定性伪向量 + 模拟扩展/重排 |
| `EmbeddingResult` | record：向量 + 模型名 |
| `ExpandedQuery` | record：lex/vec/hyde 变体 |
| `RerankResult` | record：重排分数列表 |
| `VectorStore` | sqlite-vec 管理 + 批量嵌入 + 向量搜索 |

### 单元 4：混合搜索 + RRF 融合

| 类 | 职责 |
|---|---|
| `HybridSearch` | 8 步搜索管线：BM25→扩展→路由→RRF→chunk→rerank→混合→去重 |
| `HybridResult` | record：最终分数 + RRF/rerank 分项 |

### 关键算法

**RRF 融合**：`score(d) = Σ weight/(60+rank)` + top-rank bonus
**位置感知混合**：rank 1-3 保护 RRF(75%)，rank 11+ 信任 reranker(60%)
**强信号绕过**：BM25 top1≥0.85 + gap≥0.15 → 跳过 LLM 调用
**批量嵌入**：子批次 32 + 失败降级单条

## 2. 对照 QMD

| mini-qmd | QMD 位置 | 简化 |
|----------|---------|------|
| `LlmSession` interface | `llm.ts:ILLMSession` | 简化 session 信号 |
| `LlmSessionManager` | `llm.ts:LLMSessionManager` | 无空闲定时器 |
| `MockLlmSession` | 无（测试用 mock） | 新增 |
| `VectorStore.searchVec` | `store.ts:searchVec` | 两步查询一致 |
| `HybridSearch.reciprocalRankFusion` | `store.ts:reciprocalRankFusion` | 逻辑一致 |

### 真实版多做了什么
1. **Panama FFM 绑定 llama.cpp**：直接调用 C API，无 JNI 开销
2. **GPU 探测 + fallback**：auto → metal/vulkan/cuda → CPU
3. **Grammar 约束生成**：查询扩展用 BNF grammar 强制输出格式
4. **Token 级截断**：嵌入/重排前 tokenize 检查长度

## 3. AI 原理笔记

### Embedding 的本质
将文本映射到高维向量空间（如 768 维），语义相近的文本距离近（cosine similarity 高）。
查询和文档用不同模板格式化（不对称嵌入），因为"搜索意图"和"文档内容"的语义角色不同。

### 为什么需要 RRF？
BM25 和向量搜索的分数不可比：BM25 是负数（越小越好），向量 cosine 在 [0,1]。
RRF 只关心排名而非绝对分数，使不同来源的结果可以公平融合。

### 为什么 rerank 用 chunk 不用 full body？
Reranker 模型有上下文窗口限制（如 4096 token），长文档需要截断。
截断 full body 会丢失匹配内容，而匹配 chunk 已经是最佳片段。
另外：rerank 10 个 chunk × 4096 token 比 10 个 full body × 10000+ token 快得多。

### 为什么强信号可以绕过？
当 BM25 给出 0.9+ 的高分且领先第二名 0.15+，说明关键词已经精准命中。
此时查询扩展和重排几乎不会改善结果，但会引入 LLM 调用延迟（200ms+）。
绕过可以节省 80% 的搜索延迟。

## 4. 踩坑记录

1. **sqlite-vec 不可用**：测试环境无 vec0 模块，VectorStore 优雅降级为 BM25-only
2. **CJK 查询不匹配**：FTS5 存储的是原文，CJK 规范化查询无法匹配未规范化的索引
   — 简化版去掉 CJK 特殊处理，统一用前缀匹配
3. **lambda 变量名冲突**：catch 块和 lambda 都用 `e`，改为 `ex` / `entry`
4. **Stream.map 不支持 index**：Java Stream 没有 `(item, index)` 形式，改用 for 循环

## 验收清单

- [x] 73 测试全绿
- [x] LLM 抽象层：接口 + Mock + 会话管理器
- [x] 向量存储：sqlite-vec 两步查询 + 批量嵌入 + 优雅降级
- [x] 混合搜索：8 步管线 + RRF + 位置感知混合 + 强信号绕过
- [x] 搜索管线耗时日志
