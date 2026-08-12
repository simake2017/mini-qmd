plugins {
    java
}

allprojects {
    group = "dev.mini.qmd"
    version = "0.1.0"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java")

    java {
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }

    dependencies {
        // 日志（版本由子模块或 Spring Boot 管理）
        implementation("org.slf4j:slf4j-api:2.0.16")

        // 测试
        testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
        testImplementation("org.assertj:assertj-core:3.26.3")
        testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    }

    tasks.test {
        useJUnitPlatform()
        jvmArgs(
            "--enable-native-access=ALL-UNNAMED",
            "-Djava.library.path=../../cpp/build/engine",
            "-Dspring.classformat.ignore=true"
        )
    }
}
