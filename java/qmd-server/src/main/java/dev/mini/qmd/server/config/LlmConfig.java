package dev.mini.qmd.server.config;

import dev.mini.qmd.llm.DaemonIpcLlmSession;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * LLM 配置 — 管理 C++ daemon 连接和模型加载。
 * <p>
 * Spring 容器启动时：
 * 1. 启动 qmd-engine-server daemon 进程
 * 2. 连接 DaemonIpcLlmSession
 * 3. 加载 embed/reranker/generator 模型
 * <p>
 * Spring 容器关闭时：
 * 1. 关闭 DaemonIpcLlmSession（终止 daemon 进程）
 */
@Configuration
public class LlmConfig {

    private static final Logger log = LoggerFactory.getLogger(LlmConfig.class);

    @Value("${qmd.daemon.path}")
    private String daemonPath;

    @Value("${qmd.models.embed}")
    private String embedModelPath;

    @Value("${qmd.models.reranker}")
    private String rerankerModelPath;

    @Value("${qmd.models.generator}")
    private String generatorModelPath;

    private DaemonIpcLlmSession session;

    @Bean
    public DaemonIpcLlmSession llmSession() {
        return session;
    }

    @PostConstruct
    public void init() throws Exception {
        log.info("Starting LLM daemon and loading models...");

        Path serverPath = Path.of(daemonPath).toAbsolutePath().normalize();
        if (!Files.exists(serverPath)) {
            log.warn("Daemon not found at {}, LLM features will be unavailable. " +
                    "Build with: cd cpp/build && cmake --build . --target qmd-engine-server",
                    serverPath);
            return;
        }

        // 启动 daemon 进程
        session = DaemonIpcLlmSession.startAndConnect(serverPath);
        log.info("Daemon connected: {}", serverPath);

        // 探测 GPU
        try {
            var gpuInfo = session.detectGpu();
            String gpuType = gpuInfo.get("gpu_type").asText();
            String gpuName = gpuInfo.get("gpu_name").asText();
            int vramTotal = gpuInfo.get("vram_total_mb").asInt();
            int vramFree = gpuInfo.get("vram_free_mb").asInt();
            int recommendedLayers = gpuInfo.get("gpu_layers_recommended").asInt();

            log.info("GPU detected: type={}, name={}, VRAM={}MB (free={}MB), recommended_layers={}",
                    gpuType, gpuName, vramTotal, vramFree, recommendedLayers);

            // 如果有 GPU，可以在 loadModel 时传入 n_gpu_layers 参数
            // 当前 loadModel API 不支持，后续可扩展
        } catch (Exception e) {
            log.warn("GPU detection failed (non-fatal): {}", e.getMessage());
        }

        // 加载嵌入模型（容错）
        Path embedPath = Path.of(embedModelPath);
        if (Files.exists(embedPath)) {
            try {
                session.loadModel("embed", embedPath);
                log.info("Embed model loaded: {}", embedPath);
            } catch (Exception e) {
                log.warn("Embed model load failed (non-fatal): {}", e.getMessage());
            }
        } else {
            log.warn("Embed model not found: {}", embedPath);
        }

        // 加载 reranker 模型（容错）
        Path rerankerPath = Path.of(rerankerModelPath);
        if (Files.exists(rerankerPath)) {
            try {
                session.loadModel("reranker", rerankerPath);
                log.info("Reranker model loaded: {}", rerankerPath);
            } catch (Exception e) {
                log.warn("Reranker model load failed (non-fatal): {}", e.getMessage());
            }
        } else {
            log.warn("Reranker model not found: {}", rerankerPath);
        }

        // 检查是否跳过 generator 模型
        boolean skipGenerator = Boolean.parseBoolean(System.getenv("QMD_SKIP_GENERATOR"));
        boolean asyncModels = Boolean.parseBoolean(System.getenv("QMD_ASYNC_MODELS"));

        if (skipGenerator) {
            log.info("快速启动模式：跳过 generator 模型加载");
        } else if (asyncModels) {
            log.info("异步模式：generator 模型后台加载");
            loadGeneratorAsync(generatorModelPath);
        } else {
            // 同步加载 generator 模型（容错：失败不阻塞启动）
            Path generatorPathObj = Path.of(generatorModelPath);
            if (Files.exists(generatorPathObj)) {
                try {
                    session.loadModel("generator", generatorPathObj);
                    log.info("Generator model loaded: {}", generatorPathObj);
                } catch (Exception e) {
                    log.warn("Generator model load failed (non-fatal): {}", e.getMessage());
                }
            } else {
                log.warn("Generator model not found: {}", generatorPathObj);
            }
        }

        log.info("LLM initialization complete");
    }

    /**
     * 异步加载 generator 模型（不阻塞 Spring Boot 启动）
     */
    private void loadGeneratorAsync(String generatorPathStr) {
        Path generatorPath = Path.of(generatorPathStr);
        if (!Files.exists(generatorPath)) {
            log.warn("Generator model not found: {}", generatorPath);
            return;
        }

        Thread.ofVirtual().name("generator-loader").start(() -> {
            try {
                log.info("后台加载 generator 模型中...");
                session.loadModel("generator", generatorPath);
                log.info("Generator model loaded (async): {}", generatorPath);
            } catch (Exception e) {
                log.warn("Generator model load failed (async, non-fatal): {}", e.getMessage());
            }
        });
    }

    @PreDestroy
    public void destroy() throws Exception {
        if (session != null) {
            log.info("Shutting down LLM daemon...");
            session.close();
            log.info("LLM daemon shutdown complete");
        }
    }
}
