package dev.mini.qmd.sdk;

import dev.mini.qmd.llm.LlmSessionManager;
import dev.mini.qmd.llm.MockLlmSession;
import dev.mini.qmd.search.HybridSearch;
import dev.mini.qmd.store.Document;
import dev.mini.qmd.store.DocumentStore;
import dev.mini.qmd.store.SearchResult;
import dev.mini.qmd.store.VectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * QMD 公共 API — 所有操作的统一入口。
 * <p>
 * 对标 QMD {@code src/index.ts} 的 {@code QMDStore} 接口。
 * 覆盖：搜索 / 检索 / 索引 / 集合管理 / 上下文管理。
 */
public final class QmdStore implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(QmdStore.class);

    private final DocumentStore docStore;
    private final VectorStore vecStore;
    private final LlmSessionManager llmManager;
    private final HybridSearch hybridSearch;

    private QmdStore(DocumentStore docStore, VectorStore vecStore,
                     LlmSessionManager llmManager) {
        this.docStore = docStore;
        this.vecStore = vecStore;
        this.llmManager = llmManager;
        this.hybridSearch = new HybridSearch(docStore, vecStore, llmManager);
    }

    public static QmdStore create(String dbPath) {
        var docStore = new DocumentStore(dbPath);
        var vecStore = new VectorStore(docStore.getConnection());
        var llmManager = new LlmSessionManager(MockLlmSession::new);
        return new QmdStore(docStore, vecStore, llmManager);
    }

    // ─── 搜索 ──────────────────────────────────────────

    /** 混合搜索（推荐）— BM25 + 向量 + RRF + 重排 */
    public List<HybridSearch.HybridResult> search(String query, int limit) {
        return hybridSearch.search(query, limit, null);
    }

    /** 混合搜索（指定集合） */
    public List<HybridSearch.HybridResult> search(String query, int limit, String collection) {
        return hybridSearch.search(query, limit, collection);
    }

    /** BM25 关键词搜索 */
    public List<SearchResult> searchLex(String query, int limit) {
        return docStore.searchFTS(query, limit, null);
    }

    /** BM25 搜索（指定集合） */
    public List<SearchResult> searchLex(String query, int limit, String collection) {
        return docStore.searchFTS(query, limit, collection);
    }

    // ─── 文档检索 ──────────────────────────────────────

    /** 按路径获取文档 */
    public Document get(String collection, String path) {
        return docStore.getDocument(collection, path);
    }

    /** 按 docid 获取文档（#abc123） */
    public Document getByDocid(String docid) {
        return docStore.getDocumentByDocid(docid);
    }

    /** 按虚拟路径获取文档（qmd://collection/path） */
    public Document getByVirtualPath(String virtualPath) {
        return docStore.getDocumentByVirtualPath(virtualPath);
    }

    /** 获取文档体内容（支持行号范围） */
    public String getBody(String collection, String path, int fromLine, int maxLines) {
        return docStore.getDocumentBody(collection, path, fromLine, maxLines);
    }

    /** 批量获取（glob 或逗号分隔） */
    public List<Document> multiGet(String pattern, int maxBytes) {
        return docStore.multiGet(pattern, maxBytes);
    }

    // ─── 索引 ──────────────────────────────────────────

    /** 添加集合并立即索引 */
    public DocumentStore.ReindexResult addCollection(String name, Path path, String pattern) {
        return docStore.reindexCollection(name, path, pattern);
    }

    /** 重新索引所有已注册集合 */
    public void update() {
        for (var info : getCollectionInfos()) {
            if (info.path() == null || info.path().isBlank()) continue;
            log.info("更新集合: {} ({})", info.name(), info.path());
            docStore.reindexCollection(info.name(), Path.of(info.path()), info.pattern());
        }
    }

    /** 为指定集合生成嵌入 */
    public int embed(String collectionName) {
        return llmManager.withSession(session ->
                vecStore.generateEmbeddings(collectionName, session, "mock-v1"));
    }

    // ─── 集合管理 ──────────────────────────────────────

    public List<String> listCollections() { return docStore.listCollections(); }

    public DocumentStore.CollectionInfo getCollectionInfo(String name) {
        return docStore.getCollectionInfo(name);
    }

    public List<DocumentStore.CollectionInfo> getCollectionInfos() {
        return listCollections().stream()
                .map(docStore::getCollectionInfo)
                .toList();
    }

    public boolean removeCollection(String name) { return docStore.removeCollection(name); }

    public boolean renameCollection(String old, String newer) {
        return docStore.renameCollection(old, newer);
    }

    public void setCollectionInclude(String name, boolean include) {
        docStore.setCollectionInclude(name, include);
    }

    public void setCollectionUpdateCmd(String name, String cmd) {
        docStore.setCollectionUpdateCmd(name, cmd);
    }

    // ─── 上下文管理 ────────────────────────────────────

    public void addContext(String collection, String path, String context) {
        docStore.addContext(collection, path, context);
    }

    public void setGlobalContext(String context) { docStore.setGlobalContext(context); }

    public String getGlobalContext() { return docStore.getGlobalContext(); }

    public List<DocumentStore.ContextEntry> listContexts() { return docStore.listContexts(); }

    public boolean removeContext(String collection, String path) {
        return docStore.removeContext(collection, path);
    }

    public String findContextForPath(String collection, String path) {
        return docStore.findContextForPath(collection, path);
    }

    // ─── 状态 ──────────────────────────────────────────

    public Map<String, Integer> getStatus() { return docStore.getStatus(); }

    // ─── 生命周期 ──────────────────────────────────────

    @Override
    public void close() {
        llmManager.dispose();
        docStore.close();
        log.info("QmdStore 已关闭");
    }
}
