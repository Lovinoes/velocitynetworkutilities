dependencies {
    compileOnly(rootProject.extra["paperApi"] as String)
    // Only its own classes are used, and only when it is installed. What it needs itself, Paper has.
    compileOnly("maven.modrinth:placeholderapi:2.12.3") { isTransitive = false }
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveBaseName.set("PaperNetworkVotes")
}
