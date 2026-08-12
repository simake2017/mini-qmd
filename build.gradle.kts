plugins {
    java
    application
}

group = "dev.mini"
version = "0.1.0"

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

tasks.withType<JavaCompile> {
    options.release.set(25)
}

repositories {
    mavenCentral()
}

dependencies {
    // Reactor
    implementation("io.projectreactor:reactor-core:3.7.6")

    // SQLite
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")

    // Logging
    implementation("org.slf4j:slf4j-api:2.0.17")
    implementation("ch.qos.logback:logback-classic:1.5.18")

    // YAML config
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.19.0")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.19.0")

    // CLI
    implementation("info.picocli:picocli:4.7.7")

    // Lombok (optional, for @Slf4j)
    compileOnly("org.projectlombok:lombok:1.18.38")
    annotationProcessor("org.projectlombok:lombok:1.18.38")

    // Testing
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.2")
    testImplementation("org.assertj:assertj-core:3.27.3")
    testImplementation("io.projectreactor:reactor-test:3.7.6")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
    }
}

application {
    mainClass.set("dev.mini.qmd.cli.QmdCli")
    applicationDefaultJvmArgs = listOf(
        "--enable-native-access=ALL-UNNAMED",
        "-Djava.library.path=/home/magene/runtime/ai/llama.cpp/build/bin"
    )
}

// Panama FFM 测试也需要 native access
tasks.test {
    jvmArgs(
        "--enable-native-access=ALL-UNNAMED",
        "-Djava.library.path=/home/magene/runtime/ai/llama.cpp/build/bin"
    )
}
