import java.util.Properties
import java.security.MessageDigest
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val garageaid = Properties().apply {
    val file = rootProject.file("garageaid.properties").takeIf { it.exists() }
        ?: rootProject.file("bob.properties")
    file.takeIf { it.exists() }?.reader(Charsets.UTF_8)?.use { load(it) }
}
val obdQualification = providers.gradleProperty("garageaidObdQualification").orNull == "true"
val obdQualificationRoot = providers.gradleProperty("garageaidObdQualificationRoot").orNull
check(obdQualificationRoot == null || obdQualification &&
    providers.gradleProperty("garageaidObdScripts").orNull == "true") {
    "A test OBD root requires the qualification application with scripts enabled"
}
val distributionBuild = providers.gradleProperty("garageaidDistribution").orNull == "true"
val deployment = providers.gradleProperty("garageaidEnvironment").orElse("local").get()
check(deployment in setOf("local", "prod", "testenv")) { "Choose prod or testenv with garageaidEnvironment" }
check(!obdQualification || deployment != "prod" && !distributionBuild) {
    "Adapter qualification builds require a test backend"
}
val productionServerUrl = "https://garageaid.bluegrain.org"
val localTestServerUrl = "http://100.83.203.0:18787"
val connectionEnvironment = mapOf(
    "serverUrl" to "GARAGEAID_APP_SERVER_URL",
    "bearerToken" to "GARAGEAID_APP_BEARER_TOKEN",
    "previousServerUrls" to "GARAGEAID_APP_PREVIOUS_SERVER_URLS",
)
fun configString(key: String): String {
    val environment = connectionEnvironment.getValue(key)
    val value = if (distributionBuild) "" else when (deployment) {
        "prod" -> when (key) {
            "serverUrl" -> productionServerUrl
            "bearerToken" -> providers.environmentVariable(environment).orNull
                ?.takeIf { it.isNotBlank() } ?: error("Set GARAGEAID_APP_BEARER_TOKEN for prod")
            else -> providers.environmentVariable(environment).orElse("").get()
        }
        "testenv" -> when (key) {
            "serverUrl" -> localTestServerUrl
            "bearerToken" -> providers.environmentVariable("GARAGEAID_TESTENV_APP_BEARER_TOKEN").orNull
                ?.takeIf { it.isNotBlank() }
                ?: garageaid.getProperty("bearerToken")?.takeIf {
                    garageaid.getProperty("serverUrl")?.trimEnd('/') == localTestServerUrl && it.isNotBlank()
                }
                ?: error("Set GARAGEAID_TESTENV_APP_BEARER_TOKEN for the local Tailscale deployment")
            else -> ""
        }
        else -> providers.environmentVariable(environment)
            .orElse(garageaid.getProperty(key, "")).get()
    }
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""
}
fun obdFingerprint(paths: List<String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    paths.forEach { path ->
        digest.update(path.toByteArray(Charsets.UTF_8)); digest.update(0.toByte())
        digest.update(rootProject.file("../$path").readBytes())
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
val obdReaderHash = obdFingerprint(listOf("android/app/src/main/java/com/bluegrain/garageaid/ObdReader.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdPlan.kt", "android/app/src/main/java/com/bluegrain/garageaid/ObdTransport.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdUsbSerial.kt", "android/app/src/main/java/com/bluegrain/garageaid/ObdUsb.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdBluetooth.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdDrivers.kt", "android/app/src/main/java/com/bluegrain/garageaid/ObdDriverCatalog.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdBasicFaults.kt", "android/app/src/main/assets/obd/drivers.json"))
val obdSourceHash = MessageDigest.getInstance("SHA-256").digest(rootProject.file("../diagnostics/standard-core-reviews.json").readBytes())
    .joinToString("") { "%02x".format(it) }
val obdScriptHostHash = obdFingerprint(listOf("android/obd-script-lock.json",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdAdapterSetup.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdBluetooth.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdDrivers.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdScriptLink.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdScriptReadPolicy.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdScriptPackages.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdScriptProcesses.kt",
    "android/app/src/main/java/com/bluegrain/garageaid/ObdScriptService.kt"))
android {
    namespace = "com.bluegrain.garageaid"
    compileSdk = 36
    defaultConfig {
        applicationId = if (deployment == "testenv") "com.bluegrain.garageaid.testenv" else "com.bluegrain.garageaid"
        if (obdQualification) applicationId = "com.bluegrain.garageaid.obdqualification"
        minSdk = 30
        targetSdk = 36
        buildConfigField("String", "OBD_READER_SHA256", "\"$obdReaderHash\"")
        buildConfigField("String", "OBD_SOURCE_REVIEW_SHA256", "\"$obdSourceHash\"")
        buildConfigField("String", "OBD_SCRIPT_HOST_SHA256", "\"$obdScriptHostHash\"")
        versionCode = 52
        versionName = "0.11.18"
        // Parked until explicitly re-enabled in source; no runtime setting enables it.
        buildConfigField("boolean", "HEADSET_ENABLED", "false")
        buildConfigField("boolean", "OBD_SCRIPTS_ENABLED", (providers.gradleProperty("garageaidObdScripts").orNull == "true").toString())
        buildConfigField("boolean", "OBD_TRIALS_ENABLED",
            (obdQualification &&
                providers.gradleProperty("garageaidObdScripts").orNull == "true").toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "DEFAULT_SERVER_URL", configString("serverUrl"))
        buildConfigField("String", "PREVIOUS_SERVER_URLS", configString("previousServerUrls"))
        buildConfigField("String", "DEFAULT_BEARER_TOKEN", configString("bearerToken"))
    }
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources.excludes += "META-INF/DEPENDENCIES"
        resources.pickFirsts += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    lintChecks(project(":ui-boundary-lint"))
    implementation(project(":obd-script-runtime"))
    implementation("com.herohan:UVCAndroid:1.0.13")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    annotationProcessor("androidx.room:room-compiler:2.6.1")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Only asset packaging needs the model; JVM tests and lint work without it.
val verifySpeechModel by tasks.registering {
    // Capture the file at configuration time, not the Gradle script at execution.
    val acousticModel = layout.projectDirectory.file("src/main/assets/vosk-model-small-en-us-0.15/am/final.mdl").asFile
    doLast {
        check(acousticModel.isFile) { "Run ../scripts/fetch-model.sh before building GarageAid" }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    // A separate prerequisite also runs when merged assets come from cache.
    dependsOn(verifySpeechModel)
}

// First production activation requires a separately reviewed root and hardware qualification.
// The property currently enables development/qualification builds only.
val rejectUnqualifiedObdRelease by tasks.registering {
    val requested = providers.gradleProperty("garageaidObdScripts").orNull == "true"
    doLast { check(!requested) { "Production OBD script activation awaits provisioned trust and signed hardware qualification; use a qualification debug build" } }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(rejectUnqualifiedObdRelease) }

// A new native widget or setting must enter discovery before any APK can be built.
val verifyUiCatalog by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir.parentFile)
    commandLine("python3", "scripts/ui_catalog.py", "--check")
}
tasks.named("preBuild").configure { dependsOn(verifyUiCatalog) }

abstract class StageObdQualificationRoot : DefaultTask() {
    @get:InputFile abstract val rootFile: RegularFileProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction
    fun stage() {
        rootFile.get().asFile.copyTo(assets.file("obd/scripts/root.gaobd").get().asFile, overwrite = true)
    }
}

// A separately supplied public test root is packaged only in the qualification debug APK.
if (obdQualificationRoot != null) {
    val input = rootProject.file(obdQualificationRoot)
    check(input.isFile && input.length() in 1..65536) { "Provide a signed public OBD qualification root" }
    val stageObdQualificationRoot = tasks.register<StageObdQualificationRoot>("stageObdQualificationRoot") {
        rootFile.set(input)
        assets.set(layout.buildDirectory.dir("generated/obd-qualification-assets"))
    }
    androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(stageObdQualificationRoot, StageObdQualificationRoot::assets)
    }
}
