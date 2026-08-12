package dev.mini.qmd.chunk.ast;

import dev.mini.qmd.chunk.Chunk;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AST-aware chunker for code files.
 * <p>
 * Detects function/class/method boundaries using regex heuristics.
 * Future: integrate tree-sitter for precise AST parsing.
 * <p>
 * Supported languages:
 * - Java/Kotlin/C#/C/C++/Go/Rust: function/class/method detection
 * - Python: def/class detection
 * - JavaScript/TypeScript: function/class/const/let/var detection
 */
public class AstChunker {

    // Language-specific patterns for detecting code boundaries
    private static final Pattern JAVA_FUNCTION = Pattern.compile(
        "^\\s*(public|private|protected|static|final|abstract|synchronized|native)?\\s*" +
        "[\\w<>\\[\\],\\s]+\\s+\\w+\\s*\\([^)]*\\)\\s*(throws\\s+[\\w,\\s]+)?\\s*\\{",
        Pattern.MULTILINE
    );

    private static final Pattern JAVA_CLASS = Pattern.compile(
        "^\\s*(public|private|protected)?\\s*(static|final|abstract)?\\s*(class|interface|enum|record)\\s+\\w+",
        Pattern.MULTILINE
    );

    private static final Pattern PYTHON_DEF = Pattern.compile(
        "^\\s*(async\\s+)?def\\s+\\w+\\s*\\([^)]*\\)\\s*(->[^:]+)?:",
        Pattern.MULTILINE
    );

    private static final Pattern PYTHON_CLASS = Pattern.compile(
        "^\\s*class\\s+\\w+\\s*(\\([^)]*\\))?\\s*:",
        Pattern.MULTILINE
    );

    private static final Pattern JS_FUNCTION = Pattern.compile(
        "^\\s*(export\\s+)?(async\\s+)?function\\s+\\w+\\s*\\([^)]*\\)|" +
        "^\\s*(export\\s+)?(const|let|var)\\s+\\w+\\s*=\\s*(async\\s+)?\\([^)]*\\)\\s*=>|" +
        "^\\s*(export\\s+)?class\\s+\\w+",
        Pattern.MULTILINE
    );

    private static final Pattern GO_FUNC = Pattern.compile(
        "^\\s*func\\s+(\\([^)]+\\)\\s+)?\\w+\\s*\\([^)]*\\)",
        Pattern.MULTILINE
    );

    private static final Pattern RUST_FN = Pattern.compile(
        "^\\s*(pub\\s+)?(async\\s+)?fn\\s+\\w+\\s*(<[^>]+>)?\\s*\\([^)]*\\)",
        Pattern.MULTILINE
    );

    /**
     * Detect language from file extension.
     */
    public static String detectLanguage(String filename) {
        if (filename == null) return "unknown";
        String lower = filename.toLowerCase();
        if (lower.endsWith(".java") || lower.endsWith(".kt") || lower.endsWith(".kts")) return "java";
        if (lower.endsWith(".cs")) return "csharp";
        if (lower.endsWith(".c") || lower.endsWith(".cpp") || lower.endsWith(".cc") || lower.endsWith(".h") || lower.endsWith(".hpp")) return "cpp";
        if (lower.endsWith(".py")) return "python";
        if (lower.endsWith(".js") || lower.endsWith(".jsx") || lower.endsWith(".ts") || lower.endsWith(".tsx")) return "javascript";
        if (lower.endsWith(".go")) return "go";
        if (lower.endsWith(".rs")) return "rust";
        return "unknown";
    }

    /**
     * Chunk code file using AST-aware boundaries.
     *
     * @param code     Source code
     * @param filename Filename (for language detection)
     * @param maxChunkSize Maximum chunk size in characters
     * @param overlap Overlap between chunks in characters
     * @return List of chunks
     */
    public List<Chunk> chunk(String code, String filename, int maxChunkSize, int overlap) {
        String language = detectLanguage(filename);
        List<Integer> boundaries = detectBoundaries(code, language);

        // If no boundaries detected, fall back to simple chunking
        if (boundaries.isEmpty()) {
            return simpleChunk(code, maxChunkSize, overlap);
        }

        // Add start and end boundaries
        List<Integer> allBoundaries = new ArrayList<>();
        allBoundaries.add(0);
        allBoundaries.addAll(boundaries);
        if (allBoundaries.getLast() < code.length()) {
            allBoundaries.add(code.length());
        }

        // Create chunks respecting maxChunkSize
        List<Chunk> chunks = new ArrayList<>();
        int start = 0;

        for (int i = 1; i < allBoundaries.size(); i++) {
            int end = allBoundaries.get(i);

            // If chunk would be too large, split at maxChunkSize
            if (end - start > maxChunkSize) {
                int splitPoint = start + maxChunkSize;
                // Find nearest boundary before splitPoint
                for (int j = i - 1; j >= 0; j--) {
                    if (allBoundaries.get(j) <= splitPoint && allBoundaries.get(j) > start) {
                        splitPoint = allBoundaries.get(j);
                        break;
                    }
                }
                chunks.add(new Chunk(code.substring(start, splitPoint), start));
                start = Math.max(start + 1, splitPoint - overlap);
                i--; // Re-process from new start
            } else if (i == allBoundaries.size() - 1 || allBoundaries.get(i + 1) - start > maxChunkSize) {
                // Add chunk
                chunks.add(new Chunk(code.substring(start, end), start));
                start = Math.max(start + 1, end - overlap);
            }
        }

        return chunks;
    }

    /**
     * Detect code boundaries (function/class/method start positions).
     */
    private List<Integer> detectBoundaries(String code, String language) {
        List<Integer> boundaries = new ArrayList<>();

        List<Pattern> patterns = getPatternsForLanguage(language);
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(code);
            while (matcher.find()) {
                boundaries.add(matcher.start());
            }
        }

        // Sort and deduplicate
        boundaries.sort(Integer::compareTo);
        List<Integer> deduplicated = new ArrayList<>();
        int last = -1;
        for (int b : boundaries) {
            if (b > last) {
                deduplicated.add(b);
                last = b;
            }
        }

        return deduplicated;
    }

    /**
     * Get regex patterns for language.
     */
    private List<Pattern> getPatternsForLanguage(String language) {
        return switch (language) {
            case "java", "csharp" -> List.of(JAVA_CLASS, JAVA_FUNCTION);
            case "cpp" -> List.of(JAVA_CLASS, JAVA_FUNCTION); // Similar syntax
            case "python" -> List.of(PYTHON_CLASS, PYTHON_DEF);
            case "javascript" -> List.of(JS_FUNCTION);
            case "go" -> List.of(GO_FUNC);
            case "rust" -> List.of(RUST_FN);
            default -> List.of();
        };
    }

    /**
     * Simple chunking (no AST awareness).
     */
    private List<Chunk> simpleChunk(String code, int maxChunkSize, int overlap) {
        List<Chunk> chunks = new ArrayList<>();
        int start = 0;
        while (start < code.length()) {
            int end = Math.min(start + maxChunkSize, code.length());
            chunks.add(new Chunk(code.substring(start, end), start));
            start = Math.min(end, start + maxChunkSize - overlap);
            if (start >= code.length()) break;
        }
        return chunks;
    }
}
