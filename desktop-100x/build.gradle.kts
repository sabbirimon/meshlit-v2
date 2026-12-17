plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

// The engine is loaded from a directory the desktop app knows about,
// and the tests need the same directory. The property is the one the
// host sets, so the tests read the engine the same way the app does.
tasks.withType<Test>().configureEach {
    systemProperty(
        "compose.application.resources.dir",
        rootProject.file("desktopApp/build/local-resources").absolutePath,
    )
}

// The desktop check drives the JNI binding from a small Java program,
// and it needs the same classpath the app runs against. Asking Gradle
// for it here keeps the check from guessing at jar paths.
tasks.register("printRuntimeClasspath") {
    // The file collection is captured at configuration time: the
    // configuration cache does not allow a configuration to be
    // resolved during execution.
    val entries = configurations.named("runtimeClasspath").map { it.incoming.files }
    doLast {
        entries.get().files.forEach { println(it.absolutePath) }
    }
}
