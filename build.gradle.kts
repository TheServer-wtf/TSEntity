// Gradle build for the Paper 26.3 version (the merged culling tools use Paper's data components): gradle build,
// with Java 25; the plugin jar lands in build/libs. This is the only build (the old Maven pom.xml is gone).
plugins {
    java
}

group = "TheServer"
version = "1.5.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.205-stable")
    testImplementation("io.papermc.paper:paper-api:26.3.build.205-stable")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed"); showStandardStreams = true }
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}
