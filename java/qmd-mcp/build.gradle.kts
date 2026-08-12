dependencies {
    implementation(project(":qmd-common"))
    implementation(project(":qmd-store"))
    implementation(project(":qmd-search"))
    implementation(project(":qmd-llm"))

    // Jackson
    implementation("com.fasterxml.jackson.core:jackson-databind")
}
