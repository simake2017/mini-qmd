package dev.mini.qmd.cli;

import dev.mini.qmd.mcp.McpServer;
import dev.mini.qmd.sdk.QmdStore;
import dev.mini.qmd.store.Document;
import picocli.CommandLine;
import picocli.CommandLine.*;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Path;
import java.util.concurrent.Callable;

/**
 * QMD 命令行入口 — 对标 QMD TypeScript CLI（24 个子命令）。
 */
@Command(name = "qmd", mixinStandardHelpOptions = true, version = "mini-qmd 0.2.0",
        description = "mini-qmd: RAG 搜索引擎最小还原",
        subcommands = {
                QmdCli.CollectionCmd.class,
                QmdCli.ContextCmd.class,
                QmdCli.SearchCmd.class,
                QmdCli.QueryCmd.class,
                QmdCli.VsearchCmd.class,
                QmdCli.GetCmd.class,
                QmdCli.MultiGetCmd.class,
                QmdCli.StatusCmd.class,
                QmdCli.UpdateCmd.class,
                QmdCli.EmbedCmd.class,
                QmdCli.McpCmd.class,
                QmdCli.DoctorCmd.class,
                QmdCli.LsCmd.class,
        })
public final class QmdCli implements Callable<Integer> {

    @Option(names = {"--db"}, description = "数据库路径", defaultValue = "mini-qmd.sqlite")
    String dbPath;

    @Override
    public Integer call() { CommandLine.usage(this, System.out); return 0; }

    // ═══════════════════════════════════════════════════
    // collection 子命令组
    // ═══════════════════════════════════════════════════

    @Command(name = "collection", aliases = "coll", description = "集合管理",
            subcommands = {CollAddCmd.class, CollListCmd.class, CollRemoveCmd.class,
                    CollRenameCmd.class, CollShowCmd.class, CollIncludeCmd.class,
                    CollExcludeCmd.class, CollUpdateCmdCmd.class})
    static class CollectionCmd implements Callable<Integer> {
        @Override public Integer call() { CommandLine.usage(this, System.out); return 0; }
    }

    @Command(name = "add", description = "添加集合")
    static class CollAddCmd implements Callable<Integer> {
        @Parameters(index = "0", description = "集合目录") Path path;
        @Option(names = "--name", required = true) String name;
        @Option(names = {"--mask", "-m"}, defaultValue = "**/*.md") String pattern;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                var r = store.addCollection(name, path, pattern);
                System.out.printf("集合 '%s': indexed=%d updated=%d unchanged=%d removed=%d%n",
                        name, r.indexed(), r.updated(), r.unchanged(), r.removed());
                return 0;
            }
        }
    }

    @Command(name = "list", aliases = "ls", description = "列出集合")
    static class CollListCmd implements Callable<Integer> {
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                for (var info : store.getCollectionInfos()) {
                    System.out.printf("  %-20s %4d docs  %s  [%s]%s%n",
                            info.name(), info.documentCount(), info.path(), info.pattern(),
                            info.includeByDefault() ? "" : " (excluded)");
                }
                return 0;
            }
        }
    }

    @Command(name = "remove", aliases = "rm", description = "删除集合")
    static class CollRemoveCmd implements Callable<Integer> {
        @Parameters(index = "0") String name;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                store.removeCollection(name);
                System.out.println("集合 '" + name + "' 已删除");
                return 0;
            }
        }
    }

    @Command(name = "rename", description = "重命名集合")
    static class CollRenameCmd implements Callable<Integer> {
        @Parameters(index = "0") String oldName;
        @Parameters(index = "1") String newName;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                store.renameCollection(oldName, newName);
                System.out.printf("'%s' → '%s'%n", oldName, newName);
                return 0;
            }
        }
    }

    @Command(name = "show", description = "集合详情")
    static class CollShowCmd implements Callable<Integer> {
        @Parameters(index = "0") String name;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                var info = store.getCollectionInfo(name);
                if (info == null) { System.out.println("未找到: " + name); return 1; }
                System.out.printf("名称:     %s%n路径:     %s%n模式:     %s%n文档数:   %d%n可见:     %s%n更新命令: %s%n上下文:   %s%n",
                        info.name(), info.path(), info.pattern(), info.documentCount(),
                        info.includeByDefault() ? "是" : "否",
                        info.updateCommand() != null ? info.updateCommand() : "(无)",
                        info.context() != null ? info.context().substring(0, Math.min(80, info.context().length())) : "(无)");
                return 0;
            }
        }
    }

    @Command(name = "include", description = "包含集合到默认查询")
    static class CollIncludeCmd implements Callable<Integer> {
        @Parameters(index = "0") String name;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                store.setCollectionInclude(name, true);
                System.out.println("集合 '" + name + "' 已包含");
                return 0;
            }
        }
    }

    @Command(name = "exclude", description = "排除集合")
    static class CollExcludeCmd implements Callable<Integer> {
        @Parameters(index = "0") String name;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                store.setCollectionInclude(name, false);
                System.out.println("集合 '" + name + "' 已排除");
                return 0;
            }
        }
    }

    @Command(name = "update-cmd", description = "设置集合更新命令")
    static class CollUpdateCmdCmd implements Callable<Integer> {
        @Parameters(index = "0") String name;
        @Parameters(index = "1", arity = "0..1", description = "命令（空=清除）") String cmd;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                store.setCollectionUpdateCmd(name, cmd);
                System.out.println(cmd != null ? "更新命令已设置: " + cmd : "更新命令已清除");
                return 0;
            }
        }
    }

    // ═══════════════════════════════════════════════════
    // context 子命令组
    // ═══════════════════════════════════════════════════

    @Command(name = "context", aliases = "ctx", description = "上下文管理",
            subcommands = {CtxAddCmd.class, CtxListCmd.class, CtxRmCmd.class})
    static class ContextCmd implements Callable<Integer> {
        @Override public Integer call() { CommandLine.usage(this, System.out); return 0; }
    }

    @Command(name = "add", description = "添加上下文")
    static class CtxAddCmd implements Callable<Integer> {
        @Parameters(index = "0", description = "路径（/ = 全局）") String path;
        @Parameters(index = "1", description = "上下文文本") String text;
        @Option(names = {"-c", "--collection"}, description = "集合名") String collection;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                if ("/".equals(path)) {
                    store.setGlobalContext(text);
                    System.out.println("全局上下文已设置");
                } else {
                    store.addContext(collection != null ? collection : "*", path, text);
                    System.out.printf("上下文已添加: %s%n", path);
                }
                return 0;
            }
        }
    }

    @Command(name = "list", aliases = "ls", description = "列出上下文")
    static class CtxListCmd implements Callable<Integer> {
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                var ctxs = store.listContexts();
                if (ctxs.isEmpty()) { System.out.println("无上下文"); return 0; }
                for (var ctx : ctxs) {
                    String preview = ctx.context().length() > 60
                            ? ctx.context().substring(0, 60) + "..." : ctx.context();
                    System.out.printf("  %-15s %-30s %s%n", ctx.collection(), ctx.path(), preview);
                }
                return 0;
            }
        }
    }

    @Command(name = "rm", description = "删除上下文")
    static class CtxRmCmd implements Callable<Integer> {
        @Parameters(index = "0") String path;
        @Option(names = {"-c", "--collection"}) String collection;
        @Override public Integer call() {
            try (var store = QmdStore.create("mini-qmd.sqlite")) {
                if ("/".equals(path)) {
                    store.setGlobalContext(null);
                    System.out.println("全局上下文已清除");
                } else {
                    store.removeContext(collection != null ? collection : "*", path);
                    System.out.println("上下文已删除: " + path);
                }
                return 0;
            }
        }
    }

    // ═══════════════════════════════════════════════════
    // 搜索命令
    // ═══════════════════════════════════════════════════

    @Command(name = "search", description = "BM25 关键词搜索")
    static class SearchCmd implements Callable<Integer> {
        @Parameters(description = "查询") String query;
        @Option(names = "-n", defaultValue = "10") int limit;
        @Option(names = {"-c", "--collection"}) String collection;
        @Option(names = "--format", defaultValue = "cli", description = "cli|json|md") String format;
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                var results = store.searchLex(query, limit, collection);
                OutputFormatter.printSearchResults(results, format);
                return 0;
            }
        }
    }

    @Command(name = "query", description = "混合搜索（推荐）")
    static class QueryCmd implements Callable<Integer> {
        @Parameters(description = "查询") String query;
        @Option(names = "-n", defaultValue = "10") int limit;
        @Option(names = {"-c", "--collection"}) String collection;
        @Option(names = "--format", defaultValue = "cli") String format;
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                var results = store.search(query, limit, collection);
                OutputFormatter.printHybridResults(results, format);
                return 0;
            }
        }
    }

    @Command(name = "vsearch", description = "向量语义搜索")
    static class VsearchCmd implements Callable<Integer> {
        @Parameters(description = "查询") String query;
        @Option(names = "-n", defaultValue = "10") int limit;
        @Option(names = {"-c", "--collection"}) String collection;
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                // 向量搜索通过混合搜索降级（无 BM25 信号时主要靠向量）
                var results = store.search(query, limit, collection);
                OutputFormatter.printHybridResults(results, "cli");
                return 0;
            }
        }
    }

    // ═══════════════════════════════════════════════════
    // 文档检索
    // ═══════════════════════════════════════════════════

    @Command(name = "get", description = "获取文档内容")
    static class GetCmd implements Callable<Integer> {
        @Parameters(index = "0", description = "路径、docid(#abc123)或虚拟路径") String file;
        @Option(names = "--from", defaultValue = "0", description = "起始行号") int fromLine;
        @Option(names = {"--lines", "-l"}, defaultValue = "0", description = "最大行数") int maxLines;
        @Option(names = "--no-line-numbers", negatable = true) boolean lineNumbers = true;
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                Document doc = null;
                if (file.startsWith("#") || file.matches("[a-f0-9]{6,}")) {
                    doc = store.getByDocid(file);
                } else if (file.startsWith("qmd://") || file.startsWith("//")) {
                    doc = store.getByVirtualPath(file);
                } else {
                    // 尝试在所有集合中查找
                    var matches = store.multiGet(file, 0);
                    if (!matches.isEmpty()) doc = matches.getFirst();
                }

                if (doc == null) {
                    System.err.println("未找到: " + file);
                    return 1;
                }

                String body = store.getBody(doc.collection(), doc.path(), fromLine, maxLines);
                if (body == null) body = doc.body();

                if (lineNumbers) {
                    String[] lines = body.split("\n", -1);
                    int startLine = fromLine > 0 ? fromLine : 1;
                    int width = String.valueOf(startLine + lines.length).length();
                    for (int i = 0; i < lines.length; i++) {
                        System.out.printf("%" + width + "d  %s%n", startLine + i, lines[i]);
                    }
                } else {
                    System.out.println(body);
                }
                return 0;
            }
        }
    }

    @Command(name = "multi-get", aliases = "mg", description = "批量获取文档")
    static class MultiGetCmd implements Callable<Integer> {
        @Parameters(description = "glob 模式或逗号分隔列表") String pattern;
        @Option(names = "--max-bytes", defaultValue = "65536") int maxBytes;
        @Option(names = "-l", defaultValue = "0") int maxLines;
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                var docs = store.multiGet(pattern, maxBytes);
                System.out.printf("找到 %d 个文档:%n%n", docs.size());
                for (var doc : docs) {
                    System.out.printf("── %s ──%n", doc.displayPath());
                    String body = doc.body();
                    if (maxLines > 0) {
                        String[] lines = body.split("\n", -1);
                        body = String.join("\n",
                                java.util.Arrays.copyOfRange(lines, 0, Math.min(lines.length, maxLines)));
                    }
                    System.out.println(body);
                    System.out.println();
                }
                return 0;
            }
        }
    }

    // ═══════════════════════════════════════════════════
    // 状态/更新/嵌入/MCP/诊断/列表
    // ═══════════════════════════════════════════════════

    @Command(name = "status", description = "索引状态")
    static class StatusCmd implements Callable<Integer> {
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                var status = store.getStatus();
                System.out.println("索引状态:");
                status.forEach((k, v) -> System.out.printf("  %-20s %d%n", k, v));
                System.out.printf("  %-20s %s%n", "database", parent.dbPath);
                return 0;
            }
        }
    }

    @Command(name = "update", description = "重新索引所有集合")
    static class UpdateCmd implements Callable<Integer> {
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                store.update();
                System.out.println("所有集合已重新索引");
                return 0;
            }
        }
    }

    @Command(name = "embed", description = "生成嵌入向量")
    static class EmbedCmd implements Callable<Integer> {
        @Option(names = {"-c", "--collection"}, description = "集合名（空=全部）") String collection;
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                if (collection != null) {
                    int count = store.embed(collection);
                    System.out.printf("集合 '%s': %d chunks 已嵌入%n", collection, count);
                } else {
                    for (var name : store.listCollections()) {
                        int count = store.embed(name);
                        System.out.printf("集合 '%s': %d chunks 已嵌入%n", name, count);
                    }
                }
                return 0;
            }
        }
    }

    @Command(name = "mcp", description = "启动 MCP 服务器")
    static class McpCmd implements Callable<Integer> {
        @Option(names = "--stdio", defaultValue = "true", description = "stdio 传输") boolean stdio;
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                var server = new McpServer(store, System.in, System.out);
                server.serve();
                return 0;
            }
        }
    }

    @Command(name = "doctor", description = "诊断配置和索引问题")
    static class DoctorCmd implements Callable<Integer> {
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                System.out.println("=== mini-qmd 诊断 ===");
                System.out.printf("数据库: %s%n", parent.dbPath);
                var status = store.getStatus();
                status.forEach((k, v) -> System.out.printf("  %s: %d%n", k, v));

                System.out.println("\n集合:");
                for (var info : store.getCollectionInfos()) {
                    boolean pathExists = java.nio.file.Files.exists(Path.of(info.path()));
                    System.out.printf("  %-20s %s %s%n", info.name(), info.path(),
                            pathExists ? "✓" : "✗ 路径不存在");
                }

                System.out.println("\nLLM: MockLlmSession（未接入真实模型）");
                System.out.println("sqlite-vec: " + (vecAvailable() ? "可用" : "不可用（BM25 仍可用）"));
                return 0;
            }
        }
        private boolean vecAvailable() {
            try {
                var conn = java.sql.DriverManager.getConnection("jdbc:sqlite::memory:");
                conn.createStatement().execute("SELECT vec_version()");
                conn.close();
                return true;
            } catch (Exception e) { return false; }
        }
    }

    @Command(name = "ls", description = "列出集合内文件")
    static class LsCmd implements Callable<Integer> {
        @Parameters(arity = "0..1", description = "集合名[/路径前缀]") String target;
        @ParentCommand QmdCli parent;
        @Override public Integer call() {
            try (var store = QmdStore.create(parent.dbPath)) {
                if (target == null) {
                    store.listCollections().forEach(System.out::println);
                } else {
                    String coll = target.contains("/") ? target.substring(0, target.indexOf('/')) : target;
                    String prefix = target.contains("/") ? target.substring(target.indexOf('/') + 1) : "";
                    var docs = store.multiGet(coll + "/" + prefix + "%", 0);
                    for (var doc : docs) {
                        System.out.printf("  #%s  %s%n", doc.docid(), doc.path());
                    }
                }
                return 0;
            }
        }
    }

    // ═══════════════════════════════════════════════════
    // 输出格式化器（内联）
    // ═══════════════════════════════════════════════════

    static final class OutputFormatter {
        static void printSearchResults(java.util.List<dev.mini.qmd.store.SearchResult> results, String format) {
            System.out.printf("找到 %d 条结果:%n", results.size());
            for (var r : results) {
                switch (format) {
                    case "json" -> System.out.printf("  {\"score\":%.3f,\"file\":\"%s\",\"title\":\"%s\"}%n",
                            r.score(), r.document().displayPath(), r.document().title());
                    case "md" -> System.out.printf("- **%.3f** `%s` — %s%n",
                            r.score(), r.document().displayPath(), r.document().title());
                    default -> System.out.printf("  [%.3f] %s — %s%n",
                            r.score(), r.document().displayPath(), r.document().title());
                }
            }
        }
        static void printHybridResults(java.util.List<dev.mini.qmd.search.HybridSearch.HybridResult> results, String format) {
            System.out.printf("找到 %d 条结果:%n", results.size());
            for (var r : results) {
                switch (format) {
                    case "json" -> System.out.printf("  {\"score\":%.3f,\"rank\":%d,\"file\":\"%s\",\"title\":\"%s\"}%n",
                            r.score(), r.rank(), r.document().displayPath(), r.document().title());
                    case "md" -> System.out.printf("- **#%d** [%.3f] `%s` — %s%n",
                            r.rank(), r.score(), r.document().displayPath(), r.document().title());
                    default -> System.out.printf("  #%d [%.3f] %s — %s (rrf=%.3f rerank=%.3f)%n",
                            r.rank(), r.score(), r.document().displayPath(), r.document().title(),
                            r.rrfScore(), r.rerankScore());
                }
            }
        }
    }

    // ─── main ──────────────────────────────────────────

    public static void main(String[] args) {
        int exitCode = new CommandLine(new QmdCli()).execute(args);
        System.exit(exitCode);
    }
}
