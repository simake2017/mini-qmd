package dev.mini.qmd.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * LLM 会话生命周期管理器 — 引用计数 + 惰性加载 + 空闲驱逐。
 * <p>
 * 核心设计：
 * <ul>
 *   <li><b>引用计数</b>：{@code activeSessions} 追踪当前使用中的会话数</li>
 *   <li><b>在途操作</b>：{@code inFlightOps} 追踪正在执行的 LLM 调用数</li>
 *   <li><b>惰性加载</b>：首次调用时才创建会话</li>
 *   <li><b>空闲驱逐</b>：{@code inactivityTimeoutMs} 内无活跃会话 → 自动释放上下文（保留模型）</li>
 *   <li><b>安全卸载</b>：{@link #canUnload()} 检查 sessions==0 && ops==0</li>
 * </ul>
 *
 * @see <a href="qmd:src/llm.ts:LLMSessionManager">QMD LLMSessionManager</a>
 */
public final class LlmSessionManager {

    private static final Logger log = LoggerFactory.getLogger(LlmSessionManager.class);

    /** 默认空闲超时：5 分钟 */
    private static final long DEFAULT_INACTIVITY_TIMEOUT_MS = 5 * 60 * 1000;

    private final AtomicInteger activeSessions = new AtomicInteger(0);
    private final AtomicInteger inFlightOps = new AtomicInteger(0);
    private final LlmSessionFactory factory;
    private final long inactivityTimeoutMs;
    private volatile LlmSession currentSession;

    /** 空闲定时器 — 无活跃会话后延迟释放 */
    private final ScheduledExecutorService scheduler;
    private volatile ScheduledFuture<?> inactivityTimer;

    @FunctionalInterface
    public interface LlmSessionFactory {
        LlmSession create();
    }

    public LlmSessionManager(LlmSessionFactory factory) {
        this(factory, DEFAULT_INACTIVITY_TIMEOUT_MS);
    }

    public LlmSessionManager(LlmSessionFactory factory, long inactivityTimeoutMs) {
        this.factory = factory;
        this.inactivityTimeoutMs = inactivityTimeoutMs;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            var t = Thread.ofPlatform().daemon().name("llm-inactivity-timer").unstarted(r);
            return t;
        });
    }

    /**
     * 在会话上下文中执行操作 — acquire → run → release。
     */
    public <T> T withSession(Function<LlmSession, T> fn) {
        acquire();
        try {
            LlmSession session = getOrCreateSession();
            inFlightOps.incrementAndGet();
            try {
                return fn.apply(session);
            } finally {
                inFlightOps.decrementAndGet();
            }
        } finally {
            release();
        }
    }

    public boolean canUnload() {
        return activeSessions.get() == 0 && inFlightOps.get() == 0;
    }

    public int activeSessionCount() { return activeSessions.get(); }
    public int inFlightOperations() { return inFlightOps.get(); }

    private void acquire() {
        activeSessions.incrementAndGet();
        cancelInactivityTimer();
        log.debug("LLM session acquired, active={}", activeSessions.get());
    }

    private void release() {
        int remaining = activeSessions.decrementAndGet();
        log.debug("LLM session released, active={}", remaining);
        if (remaining == 0 && currentSession != null) {
            scheduleInactivityTimer();
        }
    }

    /**
     * 启动空闲定时器 — 超时后自动释放上下文。
     */
    private void scheduleInactivityTimer() {
        cancelInactivityTimer();
        inactivityTimer = scheduler.schedule(() -> {
            if (canUnload()) {
                log.info("空闲超时 ({}s)，释放 LLM 上下文", inactivityTimeoutMs / 1000);
                dispose();
            }
        }, inactivityTimeoutMs, TimeUnit.MILLISECONDS);
        log.debug("空闲定时器已设置: {}ms", inactivityTimeoutMs);
    }

    private void cancelInactivityTimer() {
        if (inactivityTimer != null) {
            inactivityTimer.cancel(false);
            inactivityTimer = null;
        }
    }

    private synchronized LlmSession getOrCreateSession() {
        if (currentSession == null || !currentSession.isValid()) {
            log.info("创建新 LLM 会话（惰性加载）");
            currentSession = factory.create();
        }
        return currentSession;
    }

    /**
     * 关闭并释放当前会话。
     */
    public synchronized void dispose() {
        cancelInactivityTimer();
        if (currentSession != null) {
            try {
                currentSession.close();
            } catch (Exception e) {
                log.warn("关闭 LLM 会话时出错: {}", e.getMessage());
            }
            currentSession = null;
            log.info("LLM 会话已销毁");
        }
    }

    /**
     * 关闭调度器（JVM shutdown 时调用）。
     */
    public void shutdown() {
        scheduler.shutdown();
        dispose();
    }
}
