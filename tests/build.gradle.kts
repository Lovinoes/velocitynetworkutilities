// Every *Check is a small program that tests one thing. AllChecks runs them all, and "build" runs
// AllChecks. Nothing here is ever deployed.
dependencies {
    listOf("networkutilitiescommon", "velocitynetworkutilities", "playeruuidcachevelocity", "velocitynetworkvanish",
            "velocitynetworkchat", "velocitynetworkplayerinfo", "velocitynetworkmoderation", "velocitynetworkvotes", "papernetworkchat",
            "papernetworkvanish", "papernetworkvotes")
        .forEach { implementation(project(":$it")) }
    implementation(rootProject.extra["velocityApi"] as String)
    implementation(rootProject.extra["paperApi"] as String)
    implementation("net.luckperms:api:5.5")
    implementation("maven.modrinth:placeholderapi:2.12.3") { isTransitive = false }
}

tasks.named("shadowJar") {
    enabled = false
}

// ./gradlew :tests:checks            everything
// ./gradlew :tests:checks -Ponly=Mute  only checks with that in their name
val checks = tasks.register<JavaExec>("checks") {
    group = "verification"
    description = "Runs every check program."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("AllChecks")
    // The checks read the shipped configs and language files straight from the modules.
    workingDir = rootDir
    // SQLite loads a native library, which Java otherwise warns about.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    args(layout.buildDirectory.dir("checks").get().asFile.path, providers.gradleProperty("only").getOrElse(""))
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
}

tasks.named("check") {
    dependsOn(checks)
}
