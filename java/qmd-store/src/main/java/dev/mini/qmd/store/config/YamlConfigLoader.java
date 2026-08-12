package dev.mini.qmd.store.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * YAML 配置加载器 — 从 ~/.config/qmd/index.yml 或 .qmd/index.yaml 加载集合配置。
 * <p>
 * 搜索顺序：
 * <ol>
 *   <li>{@code QMD_CONFIG_PATH} 环境变量指定的路径</li>
 *   <li>当前目录的 {@code .qmd/index.yaml}（项目级配置）</li>
 *   <li>{@code ~/.config/qmd/index.yml}（全局配置）</li>
 * </ol>
 *
 * @see CollectionConfig 配置模型
 */
public class YamlConfigLoader {

    private static final Logger log = LoggerFactory.getLogger(YamlConfigLoader.class);

    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * 加载配置文件。
     *
     * @return 配置对象；如果找不到配置文件则返回空配置
     */
    public static CollectionConfig load() {
        // 1. 环境变量
        String envPath = System.getenv("QMD_CONFIG_PATH");
        if (envPath != null) {
            Path path = Path.of(envPath);
            if (Files.exists(path)) {
                log.info("从环境变量加载配置: {}", path);
                return loadFromFile(path);
            }
        }

        // 2. 项目级配置
        Path projectConfig = findProjectConfig();
        if (projectConfig != null) {
            log.info("加载项目级配置: {}", projectConfig);
            return loadFromFile(projectConfig);
        }

        // 3. 全局配置
        Path globalConfig = getGlobalConfigPath();
        if (Files.exists(globalConfig)) {
            log.info("加载全局配置: {}", globalConfig);
            return loadFromFile(globalConfig);
        }

        log.info("未找到配置文件，使用空配置");
        return CollectionConfig.empty();
    }

    /**
     * 从指定文件加载配置。
     */
    public static CollectionConfig loadFromFile(Path path) {
        try {
            return YAML_MAPPER.readValue(path.toFile(), CollectionConfig.class);
        } catch (IOException e) {
            log.error("加载配置失败: {} - {}", path, e.getMessage());
            return CollectionConfig.empty();
        }
    }

    /**
     * 保存配置到文件。
     */
    public static void save(CollectionConfig config, Path path) throws IOException {
        Files.createDirectories(path.getParent());
        YAML_MAPPER.writeValue(path.toFile(), config);
        log.info("配置已保存: {}", path);
    }

    private static Path findProjectConfig() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            Path config = current.resolve(".qmd/index.yaml");
            if (Files.exists(config)) return config;
            config = current.resolve(".qmd/index.yml");
            if (Files.exists(config)) return config;
            current = current.getParent();
        }
        return null;
    }

    private static Path getGlobalConfigPath() {
        String xdgConfig = System.getenv("XDG_CONFIG_HOME");
        Path configHome = (xdgConfig != null)
                ? Path.of(xdgConfig)
                : Path.of(System.getProperty("user.home"), ".config");
        return configHome.resolve("qmd/index.yml");
    }
}
