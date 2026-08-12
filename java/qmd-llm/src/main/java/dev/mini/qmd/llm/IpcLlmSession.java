package dev.mini.qmd.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.List;

/**
 * IPC LLM 会话 — 通过子进程调用 C++ qmd-cli 实现嵌入。
 * <p>
 * 架构：
 * <pre>
 * Java Web Server
 *   ↓ ProcessBuilder + stdio
 * C++ qmd-cli embed &lt;model&gt; &lt;text&gt;
 *   ↓ 链接 libqmd-engine.a
 * llama.cpp (libllama.a + libggml.a)
 * </pre>
 * <p>
 * 协议：每行一个 float，共 n_embd 行（如 768 行）。
 * 错误输出到 stderr，正常输出到 stdout。
 * <p>
 * 性能考量：
 * - 每次调用启动新进程（~100ms 开销）
 * - 模型每次重新加载（~1-2s）
 * - 阶段 0 可接受；阶段 1 改为长驻 daemon
 */
public class IpcLlmSession implements LlmSession {

    private static final Logger log = LoggerFactory.getLogger(IpcLlmSession.class);

    private final Path cliPath;
    private final Path modelPath;
    private final int nEmbd;

    public IpcLlmSession(Path cliPath, Path modelPath, int nEmbd) {
        this.cliPath = cliPath;
        this.modelPath = modelPath;
        this.nEmbd = nEmbd;
    }

    @Override
    public float[] embed(String text, boolean isQuery) throws Exception {
        var cmd = new java.util.ArrayList<String>();
        cmd.add(cliPath.toString());
        cmd.add("embed");
        cmd.add(modelPath.toString());
        cmd.add(text);
        if (isQuery) cmd.add("--query");

        var pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);

        log.debug("IPC embed: text='{}', isQuery={}",
                  text.substring(0, Math.min(50, text.length())), isQuery);

        var process = pb.start();

        // 读取 stdout（float 数组）
        float[] result = new float[nEmbd];
        int idx = 0;
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null && idx < nEmbd) {
                try {
                    result[idx++] = Float.parseFloat(line.trim());
                } catch (NumberFormatException e) {
                    log.warn("Failed to parse float: '{}'", line);
                }
            }
        }

        // 读取 stderr（日志）
        try (var errReader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
            String line;
            while ((line = errReader.readLine()) != null) {
                if (line.startsWith("[info]")) {
                    log.debug("C++ {}", line);
                } else if (line.contains("error") || line.contains("Error")) {
                    log.warn("C++ {}", line);
                } else {
                    log.trace("C++ {}", line);
                }
            }
        }

        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new RuntimeException("qmd-cli embed failed with exit code " + exitCode);
        }

        if (idx != nEmbd) {
            throw new RuntimeException("Expected " + nEmbd + " floats, got " + idx);
        }

        return result;
    }

    @Override
    public List<float[]> embedBatch(List<String> texts, boolean isQuery) throws Exception {
        // 阶段 0：串行调用（每次启动新进程）
        // 阶段 1 优化：daemon 模式 + batch API
        var results = new java.util.ArrayList<float[]>();
        for (String text : texts) {
            results.add(embed(text, isQuery));
        }
        return results;
    }

    @Override
    public float rerank(String query, String document) throws Exception {
        var cmd = new java.util.ArrayList<String>();
        cmd.add(cliPath.toString());
        cmd.add("rerank");
        cmd.add(modelPath.toString());
        cmd.add(query);
        cmd.add(document);

        var pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);

        log.debug("IPC rerank: query='{}', doc='{}'",
                  query.substring(0, Math.min(50, query.length())),
                  document.substring(0, Math.min(50, document.length())));

        var process = pb.start();

        // 读取 stdout（单个 float）
        float score = 0.0f;
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line = reader.readLine();
            if (line != null) {
                try {
                    score = Float.parseFloat(line.trim());
                } catch (NumberFormatException e) {
                    log.warn("Failed to parse rerank score: '{}'", line);
                }
            }
        }

        // 读取 stderr（日志）
        try (var errReader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
            String line;
            while ((line = errReader.readLine()) != null) {
                if (line.startsWith("[info]")) {
                    log.debug("C++ {}", line);
                } else if (line.contains("error") || line.contains("Error")) {
                    log.warn("C++ {}", line);
                } else {
                    log.trace("C++ {}", line);
                }
            }
        }

        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new RuntimeException("qmd-cli rerank failed with exit code " + exitCode);
        }

        return score;
    }

    @Override
    public String generate(String prompt, String grammar, int maxTokens) throws Exception {
        var cmd = new java.util.ArrayList<String>();
        cmd.add(cliPath.toString());
        cmd.add("generate");
        cmd.add(modelPath.toString());
        cmd.add(prompt);
        cmd.add(String.valueOf(maxTokens));

        var pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);

        log.debug("IPC generate: prompt='{}', maxTokens={}",
                  prompt.substring(0, Math.min(50, prompt.length())), maxTokens);

        var process = pb.start();

        // 读取 stdout（生成的文本）
        StringBuilder output = new StringBuilder();
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append("\n");
            }
        }

        // 读取 stderr（日志）
        try (var errReader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
            String line;
            while ((line = errReader.readLine()) != null) {
                if (line.startsWith("[info]")) {
                    log.debug("C++ {}", line);
                } else if (line.contains("error") || line.contains("Error")) {
                    log.warn("C++ {}", line);
                } else {
                    log.trace("C++ {}", line);
                }
            }
        }

        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new RuntimeException("qmd-cli generate failed with exit code " + exitCode);
        }

        return output.toString().trim();
    }

    @Override
    public int tokenCount(String text) throws Exception {
        // 阶段 1 不实现（需要额外的 CLI 命令）
        throw new UnsupportedOperationException("tokenCount not implemented in Phase 1");
    }
}
