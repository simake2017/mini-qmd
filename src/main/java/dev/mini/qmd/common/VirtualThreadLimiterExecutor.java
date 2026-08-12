package dev.mini.qmd.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 虚拟线程限流执行器
 * <p>
 * 核心设计：Semaphore 控制并发上限 + Platform Thread 调度 + Virtual Thread 执行。
 * 队列满时通过 {@link LinkedBlockingQueue#put} 实现背压（Backpressure），
 * 防止任务无限堆积。
 * <p>
 * 对照 camel 项目 {@code VirtualThreadLimiterExecutor}，mini-qmd 直接沿用。
 *
 * @see VirtualExecutorManager 5 档并发度管理器
 */
public final class VirtualThreadLimiterExecutor extends AbstractExecutorService {

    // ─── 状态 ───────────────────────────────────────────
    private final BlockingQueue<Runnable> workQueue;
    private final ExecutorService vtpExecutor;
    private final Semaphore semaphore;
    private final AtomicBoolean isShutdown = new AtomicBoolean(false);
    private final Thread dispatcher;

    // ─── 构造 ───────────────────────────────────────────

    /**
     * 创建限流执行器。
     *
     * @param maxConcurrent 最大并发虚拟线程数（Semaphore 许可数）
     */
    public VirtualThreadLimiterExecutor(int maxConcurrent) {
        this.workQueue = new LinkedBlockingQueue<>(1024);
        this.semaphore = new Semaphore(maxConcurrent);
        this.vtpExecutor = Executors.newVirtualThreadPerTaskExecutor();

        // 调度线程：平台线程(daemon)，循环 acquire → take → submit
        // 为什么用平台线程调度：避免虚拟线程 pin 在调度层，让 VT 只跑业务逻辑
        this.dispatcher = Thread.ofPlatform().daemon().name("vt-dispatcher").start(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    semaphore.acquire();

                    Runnable task;
                    try {
                        task = workQueue.take();
                    } catch (InterruptedException e) {
                        semaphore.release();
                        break;
                    }

                    vtpExecutor.execute(() -> {
                        try {
                            task.run();
                        } finally {
                            semaphore.release();
                        }
                    });
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /**
     * 工厂方法。
     *
     * @param maxConcurrentTasks 最大并发数，必须 &gt; 0
     * @return 新的限流执行器实例
     */
    public static VirtualThreadLimiterExecutor build(int maxConcurrentTasks) {
        if (maxConcurrentTasks <= 0) {
            throw new IllegalArgumentException("maxConcurrentTasks must be > 0");
        }
        return new VirtualThreadLimiterExecutor(maxConcurrentTasks);
    }

    // ─── 任务提交 ───────────────────────────────────────

    @Override
    public void execute(Runnable command) {
        Objects.requireNonNull(command);
        if (isShutdown.get()) {
            throw new RejectedExecutionException("Executor already shutdown");
        }
        try {
            // put() 阻塞 → 背压：队列满时调用者等待，不会 OOM
            workQueue.put(command);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("Interrupted while waiting to enqueue task", e);
        }
    }

    // ─── 生命周期 ───────────────────────────────────────

    @Override
    public void shutdown() {
        if (isShutdown.compareAndSet(false, true)) {
            if (dispatcher.isAlive()) {
                dispatcher.interrupt();
            }
            vtpExecutor.shutdown();
        }
    }

    @Override
    public List<Runnable> shutdownNow() {
        isShutdown.set(true);
        dispatcher.interrupt();

        List<Runnable> droppedTasks = vtpExecutor.shutdownNow();
        List<Runnable> queuedTasks = new ArrayList<>();
        workQueue.drainTo(queuedTasks);
        queuedTasks.addAll(droppedTasks);
        return queuedTasks;
    }

    @Override
    public boolean isShutdown() {
        return isShutdown.get();
    }

    @Override
    public boolean isTerminated() {
        return isShutdown.get() && vtpExecutor.isTerminated();
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        long nanos = unit.toNanos(timeout);
        long start = System.nanoTime();

        if (dispatcher.isAlive()) {
            dispatcher.join(unit.toMillis(timeout));
        }

        long remaining = nanos - (System.nanoTime() - start);
        if (remaining <= 0) return isTerminated();

        return vtpExecutor.awaitTermination(remaining, TimeUnit.NANOSECONDS);
    }
}
