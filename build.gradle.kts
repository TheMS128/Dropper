plugins {
    application
    id("org.graalvm.buildtools.native") version "0.11.1"
}

group = "dropper"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    // Only runtime dependency: QR encoder (pure Java, works in native-image without config).
    implementation("com.google.zxing:core:3.5.3")

    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Bytecode for Java 21: runs on any JDK 21+, builds with GraalVM 21+.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
}

application {
    mainClass.set("dropper.Main")
}

tasks.test {
    useJUnitPlatform()
}

// Fat jar: `java -jar build/libs/dropper-1.0.0.jar` without a classpath.
tasks.jar {
    manifest { attributes("Main-Class" to "dropper.Main") }
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
}

graalvmNative {
    // Use GRAALVM_HOME / JAVA_HOME instead of Gradle toolchain discovery.
    toolchainDetection.set(false)
    binaries {
        named("main") {
            imageName.set("dropper")
            mainClass.set("dropper.Main")
            buildArgs.addAll(
                "--no-fallback",
                // Do not use CPU instructions of the build machine: the .exe runs on older x64 CPUs too.
                "-march=compatibility",
            )
        }
    }
}
