plugins {
    id("org.springframework.boot") version "3.5.3"
    id("io.spring.dependency-management") version "1.1.7"
}

dependencies {
    implementation(project(":qmd-llm"))
    implementation(project(":qmd-search"))
    implementation(project(":qmd-store"))
    implementation(project(":qmd-mcp"))
    implementation(project(":qmd-common"))

    // Spring Boot WebFlux（反应式 Web 框架）
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    // WebSocket（反应式）
    implementation("org.springframework.boot:spring-boot-starter-websocket")

    // Jackson JSON（Spring Boot 管理版本）
    implementation("com.fasterxml.jackson.core:jackson-databind")

    // YAML 配置解析（QMD index.yaml）
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")

    // 测试
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("io.projectreactor:reactor-test")
}

// Spring Boot fat jar 配置
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveClassifier.set("")
}
