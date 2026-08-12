package dev.mini.qmd.common;

import reactor.core.publisher.Flux;
import reactor.core.publisher.ParallelFlux;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.util.Collection;

/**
 * 响应式虚拟线程调度工具
 * <p>
 * 将 {@link VirtualExecutorManager} 的执行器桥接为 Reactor {@link Scheduler}，
 * 支持 Mono/Flux 的 {@code subscribeOn()} 和 {@link ParallelFlux} 并行流。
 * <p>
 * 用法示例：
 * <pre>{@code
 * // 并行嵌入 25 个 chunk
 * Flux.fromIterable(chunks)
 *     .parallel(25)
 *     .runOn(VirtualFluxUtil.S_C25)
 *     .concatMap(chunk -> embedChunk(chunk))
 *     .sequential()
 *     .collectList();
 *
 * // 并行搜索 FTS + Vector
 * Mono.zip(
 *     searchFts(query).subscribeOn(VirtualFluxUtil.S_C15),
 *     searchVec(query).subscribeOn(VirtualFluxUtil.S_C15)
 * );
 * }</pre>
 *
 * @see VirtualExecutorManager 5 档并发度管理器
 */
public final class VirtualFluxUtil {

    // ─── Reactor Scheduler (5 档) ──────────────────────

    /** DB 写入调度器（C10，保护 SQLite WAL） */
    public static final Scheduler S_C10  = Schedulers.fromExecutorService(VirtualExecutorManager.EXECUTOR_C10);

    /** 默认调度器（C15，通用业务） */
    public static final Scheduler S_DEFAULT = Schedulers.fromExecutorService(VirtualExecutorManager.EXECUTOR_C15);

    /** LLM / RPC 调度器（C25，嵌入批量） */
    public static final Scheduler S_C25  = Schedulers.fromExecutorService(VirtualExecutorManager.EXECUTOR_C25);

    /** 文件扫描调度器（C50，批量分块/索引） */
    public static final Scheduler S_C50  = Schedulers.fromExecutorService(VirtualExecutorManager.EXECUTOR_C50);

    /** 通知/日志调度器（C100） */
    public static final Scheduler S_C100 = Schedulers.fromExecutorService(VirtualExecutorManager.EXECUTOR_C100);

    // ─── ParallelFlux 工厂方法 ─────────────────────────

    /** 转换为 15 并行轨道的 ParallelFlux（默认） */
    public static <T> ParallelFlux<T> toParallelFlux(Collection<T> source) {
        return Flux.fromIterable(source)
                .parallel(15)
                .runOn(S_DEFAULT);
    }

    /** 转换为 10 并行轨道（保护 DB 连接） */
    public static <T> ParallelFlux<T> toParallelFluxC10(Collection<T> source) {
        return Flux.fromIterable(source)
                .parallel(10)
                .runOn(S_C10);
    }

    /** 转换为 25 并行轨道（LLM 批量嵌入） */
    public static <T> ParallelFlux<T> toParallelFluxC25(Collection<T> source) {
        return Flux.fromIterable(source)
                .parallel(25)
                .runOn(S_C25);
    }

    /** 转换为 50 并行轨道（文件扫描/分块） */
    public static <T> ParallelFlux<T> toParallelFluxC50(Collection<T> source) {
        return Flux.fromIterable(source)
                .parallel(50)
                .runOn(S_C50);
    }

    private VirtualFluxUtil() {}
}
