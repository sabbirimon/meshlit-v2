plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    sourceSets.main {
        kotlin.srcDir("../core-inference/src/main/kotlin")
        // meshlit-sdk is an Android library, so this JVM module cannot depend
        // on it as a project. WorkerEndpoint is plain JVM code, so the source
        // is compiled here instead.
        kotlin.srcDir("../meshlit-sdk/src/main/kotlin")
        kotlin.include("**/models/AdaptiveCpuPolicy.kt","**/CpuWorkGate.kt", "**/models/ModelRuntimeOptions.kt", "**/models/ModelFiles.kt", "**/pipeline/ClusterNegotiation.kt", "**/pipeline/LayerPlacement.kt","**/pipeline/RpcTunnel.kt", "**/sdk/WorkerEndpoint.kt")
    }
    sourceSets.test {
        kotlin.srcDir("../core-inference/src/test/kotlin")
        kotlin.include("**/AdaptiveCpuPolicyTest.kt", "**/models/GgufMetadataTest.kt", "**/pipeline/ClusterNegotiationTest.kt", "**/pipeline/LayerPlacementTest.kt","**/pipeline/RpcTunnelTest.kt")
    }
}
sourceSets.test { resources.srcDir("../core-inference/src/test/resources") }
dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

// The desktop tests call the same native admission kernel as the Android bridge.
val placementLibraries = project(":core-inference").layout.buildDirectory.dir("host-placement/lib")
tasks.test {
    dependsOn(":core-inference:buildHostPlacement")
    systemProperty("java.library.path", placementLibraries.get().asFile.absolutePath)
}
