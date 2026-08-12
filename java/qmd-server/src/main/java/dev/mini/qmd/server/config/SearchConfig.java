package dev.mini.qmd.server.config;

import dev.mini.qmd.llm.DaemonIpcLlmSession;
import dev.mini.qmd.llm.LlmSessionManager;
import dev.mini.qmd.search.HybridSearch;
import dev.mini.qmd.store.DocumentStore;
import dev.mini.qmd.store.VectorStore;
import dev.mini.qmd.store.config.CollectionConfig;
import dev.mini.qmd.store.config.YamlConfigLoader;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 搜索引擎配置 — 管理 DocumentStore、VectorStore、HybridSearch。
 * <p>
 * 依赖 LlmConfig 提供的 DaemonIpcLlmSession。
 * <p>
 * 启动时自动加载 YAML 配置（~/.config/qmd/index.yml）并同步到数据库。
 */
@Configuration
public class SearchConfig {

    private static final Logger log = LoggerFactory.getLogger(SearchConfig.class);

    @Value("${qmd.database.path:mini-qmd.sqlite}")
    private String dbPath;

    @Autowired(required = false)
    private DaemonIpcLlmSession llmSession;

    private DocumentStore documentStore;
    private VectorStore vectorStore;
    private LlmSessionManager llmSessionManager;
    private HybridSearch hybridSearch;
    private CollectionConfig yamlConfig;

    @Bean
    public DocumentStore documentStore() {
        return documentStore;
    }

    @Bean
    public VectorStore vectorStore() {
        return vectorStore;
    }

    @Bean
    public HybridSearch hybridSearch() {
        return hybridSearch;
    }

    @Bean
    public CollectionConfig collectionConfig() {
        return yamlConfig;
    }

    @PostConstruct
    public void init() {
        log.info("Initializing search engine...");

        // 1. 加载 YAML 配置
        yamlConfig = YamlConfigLoader.load();
        int collectionCount = yamlConfig.collections() != null ? yamlConfig.collections().size() : 0;
        log.info("YAML config loaded: {} collections", collectionCount);

        // 2. 初始化数据库
        Path dbFilePath = Path.of(dbPath).toAbsolutePath().normalize();
        try {
            documentStore = new DocumentStore(dbFilePath.toString());
            log.info("DocumentStore initialized: {}", dbFilePath);
        } catch (Exception e) {
            log.error("DocumentStore init failed: {}", e.getMessage());
            return;
        }

        // 3. 同步 YAML 配置到数据库
        syncYamlToDatabase();

        // 4. 初始化向量存储
        vectorStore = new VectorStore(documentStore.getConnection());
        log.info("VectorStore initialized");

        // 5. 初始化全局上下文
        if (yamlConfig.globalContext() != null) {
            documentStore.setGlobalContext(yamlConfig.globalContext());
            log.info("Global context set from YAML config");
        }

        // 6. 初始化集合上下文
        syncContextsFromYaml();

        // 7. 初始化 LLM 会话管理器（包装 DaemonIpcLlmSession）
        if (llmSession != null) {
            llmSessionManager = new LlmSessionManager(() -> llmSession);
            hybridSearch = new HybridSearch(documentStore, vectorStore, llmSessionManager);
            log.info("HybridSearch initialized with LLM");
        } else {
            log.warn("LLM session not available, HybridSearch disabled");
        }

        log.info("Search engine initialization complete");
    }

    /**
     * 将 YAML 配置中的集合同步到数据库。
     */
    private void syncYamlToDatabase() {
        if (yamlConfig.collections() == null || yamlConfig.collections().isEmpty()) {
            return;
        }

        for (var entry : yamlConfig.collections().entrySet()) {
            String name = entry.getKey();
            var coll = entry.getValue();

            try {
                // upsert 集合到数据库
                documentStore.upsertCollection(
                        name,
                        coll.path(),
                        coll.effectivePattern(),
                        coll.ignore() != null ? String.join(",", coll.ignore()) : null,
                        coll.isIncludeByDefault(),
                        coll.update(),
                        null  // context 单独处理
                );
                log.debug("Synced collection '{}' from YAML", name);
            } catch (Exception e) {
                log.warn("Failed to sync collection '{}': {}", name, e.getMessage());
            }
        }
    }

    /**
     * 将 YAML 配置中的上下文同步到数据库。
     */
    private void syncContextsFromYaml() {
        if (yamlConfig.collections() == null) return;

        for (var entry : yamlConfig.collections().entrySet()) {
            String collName = entry.getKey();
            var coll = entry.getValue();

            if (coll.context() != null) {
                for (var ctxEntry : coll.context().entrySet()) {
                    String path = ctxEntry.getKey();
                    String context = ctxEntry.getValue();
                    try {
                        documentStore.addContext(collName, path, context);
                        log.debug("Synced context for {}/{}", collName, path);
                    } catch (Exception e) {
                        log.warn("Failed to sync context for {}/{}: {}", collName, path, e.getMessage());
                    }
                }
            }
        }
    }

    @PreDestroy
    public void destroy() {
        if (documentStore != null) {
            log.info("Closing DocumentStore...");
            documentStore.close();
        }
        if (llmSessionManager != null) {
            llmSessionManager.shutdown();
        }
    }
}
