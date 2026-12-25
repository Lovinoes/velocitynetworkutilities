dependencies {
    implementation(project(":networkutilitiescommon"))
    compileOnly(rootProject.extra["velocityApi"] as String)
    annotationProcessor(rootProject.extra["velocityApi"] as String)
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveBaseName.set("VelocityNetworkUtilities")
    // No relocate() rules, and none needed: Velocity gives each plugin its own class loader,
    // which looks in the proxy, then in the plugin's own jar, and only then in other plugins. So
    // two plugins can bundle different versions of HikariCP or Jedis without meeting. SQLite
    // could not be relocated anyway, since its native library looks its classes up by name.
}
