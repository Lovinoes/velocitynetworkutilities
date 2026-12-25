plugins {
    `java-library`
}

dependencies {
    api("com.zaxxer:HikariCP:7.1.0")
    api("org.postgresql:postgresql:42.7.15")
    api("org.mariadb.jdbc:mariadb-java-client:3.5.11")
    api("org.xerial:sqlite-jdbc:3.55.0.0")
    api("redis.clients:jedis:8.1.0")
    api("org.yaml:snakeyaml:2.7")

    // Adventure is a standalone, platform-agnostic library (also used outside Velocity), so
    // referencing it here does not couple this module to the proxy. compileOnly because every
    // Velocity plugin that ends up loading this class gets Adventure from the proxy at runtime.
    compileOnly("net.kyori:adventure-api:5.2.0")
    compileOnly("net.kyori:adventure-text-minimessage:5.2.0")
    compileOnly("net.kyori:adventure-text-serializer-legacy:5.2.0")
}

tasks.named("shadowJar") {
    enabled = false
}
