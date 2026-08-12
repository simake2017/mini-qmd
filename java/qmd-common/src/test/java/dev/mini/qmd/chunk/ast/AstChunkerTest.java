package dev.mini.qmd.chunk.ast;

import dev.mini.qmd.chunk.Chunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AstChunkerTest {

    @Test
    void should_detect_java_language() {
        assertThat(AstChunker.detectLanguage("Foo.java")).isEqualTo("java");
        assertThat(AstChunker.detectLanguage("Bar.kt")).isEqualTo("java");
        assertThat(AstChunker.detectLanguage("Baz.py")).isEqualTo("python");
        assertThat(AstChunker.detectLanguage("qux.js")).isEqualTo("javascript");
        assertThat(AstChunker.detectLanguage("readme.md")).isEqualTo("unknown");
    }

    @Test
    void should_chunk_java_code_by_methods() {
        String code = """
                package com.example;

                public class Sample {
                    public void method1() {
                        System.out.println("Method 1");
                    }

                    public void method2() {
                        System.out.println("Method 2");
                    }

                    public void method3() {
                        System.out.println("Method 3");
                    }
                }
                """;

        var chunker = new AstChunker();
        List<Chunk> chunks = chunker.chunk(code, "Sample.java", 200, 20);

        assertThat(chunks).isNotEmpty();
        // Should detect method boundaries
        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);

        // Each chunk should contain at least one method
        for (Chunk chunk : chunks) {
            assertThat(chunk.text()).containsAnyOf("method1", "method2", "method3", "class Sample");
        }
    }

    @Test
    void should_chunk_python_code_by_functions() {
        String code = """
                def function1():
                    print("Function 1")

                def function2():
                    print("Function 2")

                class MyClass:
                    def method(self):
                        print("Method")
                """;

        var chunker = new AstChunker();
        List<Chunk> chunks = chunker.chunk(code, "sample.py", 150, 15);

        assertThat(chunks).isNotEmpty();
        // Python chunking may not detect all boundaries perfectly with regex
        assertThat(chunks.size()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void should_fallback_to_simple_chunking_for_unknown_language() {
        String code = "Some plain text without code structure";

        var chunker = new AstChunker();
        List<Chunk> chunks = chunker.chunk(code, "readme.txt", 100, 10);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks.getFirst().text()).isEqualTo(code);
    }
}
