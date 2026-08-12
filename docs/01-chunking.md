# 单元 1：分块引擎

## 1. 实现了什么

文档智能分块引擎，将 markdown 文档切分为适合嵌入和搜索的 chunk。

### 核心类

| 类 | 职责 | Java 特性 |
|---|---|---|
| `Chunker` | 分块主逻辑：扫描断点、检测围栏、选择切分点、贪心切块 | SLF4J 日志、unmodifiableList |
| `BreakPoint` | 断点数据（位置+评分+类型） | **record** + Comparable |
| `CodeFenceRegion` | 代码围栏区域（start-end） | **record** + contains() 方法 |
| `Chunk` | 分块结果（文本+位置） | **record** + length()/isEmpty() |
| `ChunkParams` | 分块参数常量 | static final |
| `CjkNormalizer` | CJK 字符逐字拆分（为 FTS5 准备） | 正则 + StringBuilder |

### 核心算法

**断点扫描** → **围栏检测** → **最佳切分选择（平方衰减）** → **贪心切块（含 15% overlap）**

关键设计决策：
- **评分间距 10 分**：H1(100) > H2(90) > H3(80) > codeblock(80) > hr(60) > blank(20) > list(5) > newline(1)
- **平方衰减**而非线性：远处的 H1 仍能击败近处的空行
- **15% overlap**：防止语义在 chunk 边界处断裂
- **防死循环**：如果 nextPos ≤ 上一块的起始位置，强制 nextPos = endPos

### 日志输出示例

```
分块完成: 5200 字符 → 3 块, 断点 42 个, 围栏 2 个, 耗时 3ms
```

## 2. 对照 QMD 源码

| mini-qmd | QMD 源码位置 | 简化了什么 |
|----------|-------------|-----------|
| `Chunker.scanBreakPoints()` | `store.ts:136-157` | 逻辑完全一致 |
| `Chunker.findCodeFences()` | `store.ts:163-185` | 逻辑完全一致 |
| `Chunker.findBestCutoff()` | `store.ts:207-243` | 逻辑完全一致 |
| `Chunker.chunkWithBreakPoints()` | `store.ts:276-326` | 逻辑完全一致 |
| `CjkNormalizer.normalize()` | `store.ts:768-770` | 逻辑完全一致 |
| ❌ 未实现 | `store.ts:2763+` chunkDocumentByTokens | **token 精确分块**：QMD 用两遍策略（字符估算→tokenize 校准），mini-qmd 仅用字符级 |

### 真实版比我多做了什么

1. **token 精确分块**（`chunkDocumentByTokens`）：
   - 第一遍用 `avgCharsPerToken=3` 估算切分位置
   - tokenize 后按实际比例校准，超长时重切
   - 病理性文本（无进展）时强制半切
   - **为什么可以简化**：Java 端不易获取嵌入模型的 tokenizer，字符级对大多数文档足够

2. **AST 分块**（`ast.ts`）：
   - 用 tree-sitter 按函数/类/导入边界切代码文件
   - 断点与 regex 断点合并（`mergeBreakPoints` 已实现，为 AST 扩展留好了接口）
   - **留到单元 7 可选扩展**

## 3. AI 原理笔记

### 为什么分块质量决定搜索质量？

RAG 的本质是 **query → chunk → answer**。如果 chunk 切分不好：
- **切太大**：嵌入向量被稀释，"React hooks 配置" 的语义被 3000 token 的其他内容冲淡
- **切太小**：丢失上下文，"它依赖前文的 config 对象" 找不到 config 定义
- **切在错误位置**：代码块被截断、列表项被拆开 → 嵌入模型无法理解

### 为什么 overlap 是 15%？

经验值。0% overlap 会导致边界处的语义完全丢失（chunk A 末尾的 "因为" 和 chunk B 开头的 "所以" 被拆开）。
15% 意味着相邻 chunk 共享约 135 token，足够覆盖一个完整段落或一个代码函数签名。
更高（如 30%）会显著增加存储和嵌入计算成本，收益递减。

### 为什么用平方衰减？

线性衰减：`multiplier = 1 - distance/window × 0.7`
- 窗口边缘：multiplier = 0.3，H1(100×0.3=30) vs blank(20×1.0=20) → H1 勉强赢

平方衰减：`multiplier = 1 - (distance/window)² × 0.7`
- 窗口 50% 处：multiplier = 0.825，H1(100×0.825=82.5) vs blank(20×1.0=20) → H1 轻松赢
- 窗口边缘：multiplier = 0.3，但中间区域衰减很平缓

效果：**heading 在更大范围内都能胜出**，避免在 heading 几行前产生不自然的切分。

### 为什么 codeblock 评分 = H3（80 分）？

代码块边界和三级标题一样重要：
- 在代码块开头切 → 整个函数/类在一个 chunk 里（好）
- 在代码块中间切 → 语法不完整，嵌入无意义（坏）

80 分确保代码块边界优先于段落空行（20 分），但不优先于 H2（90 分）——
如果一个 section 同时有 H2 和代码块，H2 是更好的切分点。

## 4. 踩坑记录

1. **Java record 的 `@CsvSource` 传参**：record 不能直接做 JUnit 参数化测试的参数源，
   需要用 `@CsvSource` 的基础类型 + 在测试方法内构造 record

2. **正则转义**：Java 的 `Pattern.compile` 需要双重转义，`\n` 在字符串中已经是换行符，
   不需要额外转义。但 `\*` 需要写成 `\\*`

3. **`Matcher.appendReplacement` 的 `$` 问题**：替换文本中的 `$` 会被当正则引用，
   需要用 `Matcher.quoteReplacement()`。当前 CJK 文本不含 `$`，暂未处理

4. **`List.of()` 不可变列表**：Java 9+ 的 `List.of()` 返回不可变列表，
   不能 `.sort()`。需要先 `new ArrayList<>(list)` 再排序

## 验收清单

- [x] 编译通过（`./gradlew compileJava`）
- [x] 42 个测试全部通过（`./gradlew test`）
- [x] 代码注释：Javadoc + 行内注释 + `@see qmd:` 对照
- [x] 日志打印：INFO（分块完成）+ DEBUG（断点/围栏数）+ TRACE（断点评估细节）
- [x] 测试覆盖：断点扫描 / 围栏检测 / 最佳切分 / 完整分块 / CJK / 合并
- [x] 技术文档：本文件
