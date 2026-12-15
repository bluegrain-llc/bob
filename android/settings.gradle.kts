pluginManagement {
    repositories {
        google()
        // Hosted runners can exhaust Maven Central's shared-IP rate limit.
        // https://docs.cloud.google.com/docs/buildpacks/java#google_cloud_hosted_maven_central_mirror
        if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}
rootProject.name = "GarageAid"
include(":app")
include(":ui-boundary-lint")
include(":obd-script-runtime")

providers.gradleProperty("garageaidUiBoundaryProbeDir").orNull?.let { directory ->
    include(":ui-boundary-probe")
    project(":ui-boundary-probe").projectDir = file(directory)
}
