pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(providers.gradleProperty("meshlitSdkRepository").getOrElse("../../build/sdk-maven")) } }
            filter { includeGroup("com.meshlit") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "meshlit-sdk-consumer"
