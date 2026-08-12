package dev.mini.qmd.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Daemon IPC LLM 会话 — 连接长驻 C++ daemon，模型常驻内存。
 * <p>
 * 协议：JSON-RPC 2.0 over stdio（每行一个 JSON 对象）
 * <p>
 * 架构优势（vs IpcLlmSession）：
 * - 模型加载一次（~1-2s），后续调用 ~10ms
 * - daemon 进程常驻，多客户端可共享
 * - VRAM/内存利用率高
 * <p>
 * 用法：
 * <pre>{@code
 * // 1. 启动 daemon（外部管理，如 systemd）
 * //    ./qmd-engine-server
 * //
 * // 2. Java 连接
 * var session = new DaemonIpcLlmSession(daemonProcess);
 * session.loadModel("embed", embedModelPath);
 * float[] vec = session.embed("Hello world", false);  // ~10ms
 * session.close();
 * }</pre>
 */
public class DaemonIpcLlmSession implements LlmSession {

    private static final Logger log = LoggerFactory.getLogger(DaemonIpcLlmSession.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Process daemonProcess;
    private final BufferedReader reader;
    private final BufferedWriter writer;
    private final AtomicInteger requestId = new AtomicInteger(1);
    private volatile boolean closed = false;

    /**
     * 连接到已启动的 daemon 进程。
     *
     * @param daemonProcess daemon 进程（由外部启动）
     */
    public DaemonIpcLlmSession(Process daemonProcess) {
        this.daemonProcess = daemonProcess;
        this.reader = new BufferedReader(new InputStreamReader(daemonProcess.getInputStream()));
        this.writer = new BufferedWriter(new OutputStreamWriter(daemonProcess.getOutputStream()));
        log.info("DaemonIpcLlmSession connected to daemon process");
    }

    /**
     * 启动并连接 daemon。
     *
     * @param serverPath qmd-engine-server 可执行文件路径
     */
    public static DaemonIpcLlmSession startAndConnect(Path serverPath) throws IOException {
        var pb = new ProcessBuilder(serverPath.toString(), "--daemon");
        pb.redirectErrorStream(false);
        Process process = pb.start();
        return new DaemonIpcLlmSession(process);
    }

    // ─── 模型管理 ──────────────────────────────────────

    /**
     * 加载模型到 daemon。
     *
     * @param type 模型类型（"embed", "reranker", "generator"）
     * @param path GGUF 模型路径
     */
    public void loadModel(String type, Path path) throws Exception {
        var params = JSON.createObjectNode();
        params.put("type", type);
        params.put("path", path.toString());
        call("load_model", params);
        log.info("Model loaded in daemon: type={}, path={}", type, path);
    }

    /**
     * 获取 daemon 状态。
     */
    public JsonNode status() throws Exception {
        return call("status", null);
    }

    /**
     * 探测 GPU 信息。
     *
     * @return GPU 信息（type, name, vram_total_mb, vram_free_mb, gpu_layers_recommended）
     */
    public JsonNode detectGpu() throws Exception {
        return call("detect_gpu", null);
    }

    // ─── LlmSession 实现 ──────────────────────────────

    @Override
    public float[] embed(String text, boolean isQuery) throws Exception {
        var params = JSON.createObjectNode();
        params.put("text", text);
        params.put("is_query", isQuery);

        JsonNode result = call("embed", params);
        JsonNode embeddingNode = result.get("embedding");

        float[] vec = new float[embeddingNode.size()];
        for (int i = 0; i < vec.length; i++) {
            vec[i] = (float) embeddingNode.get(i).asDouble();
        }
        return vec;
    }

    @Override
    public java.util.List<float[]> embedBatch(java.util.List<String> texts, boolean isQuery) throws Exception {
        if (texts.isEmpty()) {
            return java.util.List.of();
        }

        // 使用 daemon 的 batch_embed API（多 context 并行）
        var params = JSON.createObjectNode();
        var textsArray = params.putArray("texts");
        for (String text : texts) {
            textsArray.add(text);
        }
        params.put("is_query", isQuery);

        JsonNode result = call("batch_embed", params);
        JsonNode embeddings = result.get("embeddings");

        var results = new java.util.ArrayList<float[]>();
        for (JsonNode emb : embeddings) {
            float[] vec = new float[emb.size()];
            for (int i = 0; i < emb.size(); i++) {
                vec[i] = (float) emb.get(i).asDouble();
            }
            results.add(vec);
        }

        return results;
    }

    @Override
    public float rerank(String query, String document) throws Exception {
        var params = JSON.createObjectNode();
        params.put("query", query);
        params.put("document", document);

        JsonNode result = call("rerank", params);
        return (float) result.get("score").asDouble();
    }

    @Override
    public String generate(String prompt, String grammar, int maxTokens) throws Exception {
        var params = JSON.createObjectNode();
        params.put("prompt", prompt);
        if (grammar != null) params.put("grammar", grammar);
        params.put("max_tokens", maxTokens);

        JsonNode result = call("generate", params);
        return result.get("text").asText();
    }

    @Override
    public int tokenCount(String text) throws Exception {
        var params = JSON.createObjectNode();
        params.put("text", text);

        JsonNode result = call("token_count", params);
        return result.get("count").asInt();
    }

    @Override
    public void close() throws Exception {
        if (closed) return;
        closed = true;

        try {
            writer.close();
            reader.close();
        } catch (IOException ignored) {}

        daemonProcess.destroy();
        daemonProcess.waitFor();
        log.info("DaemonIpcLlmSession closed, daemon process terminated");
    }

    // ─── JSON-RPC 底层 ────────────────────────────────

    private JsonNode call(String method, JsonNode params) throws Exception {
        if (closed) throw new IllegalStateException("Session is closed");

        int id = requestId.getAndIncrement();
        ObjectNode request = JSON.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", id);
        request.put("method", method);
        if (params != null) request.set("params", params);

        String requestLine = JSON.writeValueAsString(request);
        log.debug("→ {}", requestLine);

        synchronized (writer) {
            writer.write(requestLine);
            writer.newLine();
            writer.flush();
        }

        String responseLine;
        synchronized (reader) {
            responseLine = reader.readLine();
        }

        if (responseLine == null) {
            throw new IOException("Daemon process closed unexpectedly");
        }

        log.debug("← {}", responseLine);

        JsonNode response = JSON.readTree(responseLine);

        // 错误检查
        if (response.has("error")) {
            JsonNode error = response.get("error");
            int code = error.get("code").asInt();
            String message = error.get("message").asText();
            throw new RuntimeException("JSON-RPC error " + code + ": " + message);
        }

        return response.get("result");
    }
}
