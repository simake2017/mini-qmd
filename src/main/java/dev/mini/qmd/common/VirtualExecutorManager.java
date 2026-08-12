package dev.mini.qmd.common;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 虚拟线程并发管理器（单例）
 * <p>
 * 预置 5 档并发度，通过语义化命名防止资源过度占用：
 * <ul>
 *   <li>C10  — 核心 DB 写入（SQLite WAL 并发有限）</li>
 *   <li>C15  — 默认 / 通用业务</li>
 *   <li>C25  — LLM 批量嵌入 / 标准 RPC</li>
 *   <li>C50  — 文件扫描 / 批量分块</li>
 *   <li>C100 — 高并发通知 / 日志</li>
 * </ul>
 * <p>
 * 沿用 camel 项目 {@code VirtualExecutorManager} 设计，
 * mini-qmd 中 C25 主要用于嵌入批量，C50 用于文件索引。
 *
 * @see VirtualThreadLimiterExecutor 底层限流执行器
 * @see VirtualFluxUtil Reactor Scheduler 桥接
 */
public final class VirtualExecutorManager {

    // ─── 5 档并发执行器 ─────────────────────────────────

    public static final ExecutorService EXECUTOR_C10  = VirtualThreadLimiterExecutor.build(10);
    public static final ExecutorService EXECUTOR_C15  = VirtualThreadLimiterExecutor.build(15);
    public static final ExecutorService EXECUTOR_C25  = VirtualThreadLimiterExecutor.build(25);
    public static final ExecutorService EXECUTOR_C50  = VirtualThreadLimiterExecutor.build(50);
    public static final ExecutorService EXECUTOR_C100 = VirtualThreadLimiterExecutor.build(100);

    /** 默认执行器 (C15) */
    public static ExecutorService defaultExecutor() { return EXECUTOR_C15; }

    public static ExecutorService getC10()  { return EXECUTOR_C10;  }
    public static ExecutorService getC25()  { return EXECUTOR_C25;  }
    public static ExecutorService getC50()  { return EXECUTOR_C50;  }
    public static ExecutorService getC100() { return EXECUTOR_C100; }

    // ─── forEachConcurrent ──────────────────────────────

    /**
     * 并发执行集合中每个元素，阻塞等待全部完成。
     *
     * @param source   数据集合
     * @param executor 限流执行器（选档位）
     * @param action   每个元素的操作
     */
    public static <T> void forEachConcurrent(Collection<T> source, ExecutorService executor, Consumer<T> action) {
        List<CompletableFuture<Void>> tasks = source.stream()
                .map(item -> CompletableFuture.runAsync(() -> action.accept(item), executor))
                .toList();
        CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).join();
    }

    /** 使用默认执行器 (C15) 并发执行 */
    public static <T> void forEachConcurrent(Collection<T> source, Consumer<T> action) {
        forEachConcurrent(source, defaultExecutor(), action);
    }

    // ─── parallelMap ────────────────────────────────────

    /**
     * 并行映射列表，保持提交顺序。
     * <p>
     * 用法：将一批 chunk 并行嵌入，结果顺序与输入一致。
     */
    public static <T, R> List<R> parallelMap(List<T> list, Function<T, R> task) {
        return parallelMap(list, defaultExecutor(), task);
    }

    /**
     * 并行映射列表（指定执行器），保持提交顺序。
     */
    public static <T, R> List<R> parallelMap(List<T> list, ExecutorService executor, Function<T, R> task) {
        List<CompletableFuture<R>> futures = list.stream()
                .map(item -> CompletableFuture.supplyAsync(() -> task.apply(item), executor))
                .toList();
        return futures.stream()
                .map(CompletableFuture::join)
                .toList();
    }

    private VirtualExecutorManager() {}
}
