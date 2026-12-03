plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}
group = "com.meshlit"
version = "0.1.0-alpha03"
android {
    namespace = "com.meshlit.sdk"
    compileSdk = 37
    defaultConfig { minSdk = 24 }
    publishing { singleVariant("release") { withSourcesJar() } }
}
publishing {
    repositories { maven { name = "privateLocal"; url = uri(rootProject.layout.buildDirectory.dir("sdk-maven")) } }
    publications {
        register<MavenPublication>("release") {
            artifactId = "meshlit-sdk"
            afterEvaluate { from(components["release"]) }
        }
    }
}
