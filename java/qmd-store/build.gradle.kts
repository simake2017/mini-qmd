dependencies {
    implementation(project(":qmd-common"))
    implementation(project(":qmd-llm"))

    // SQLite
    implementation("org.xerial:sqlite-jdbc:3.47.1.0")

    // YAML config
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.18.2")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
}
