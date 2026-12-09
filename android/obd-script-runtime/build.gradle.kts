import java.security.MessageDigest

plugins { `java-library` }
java { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
dependencies { api("org.mozilla:rhino:1.9.2") }
val rhinoJar = configurations.runtimeClasspath.get().singleFile
abstract class VerifyRhinoTask : DefaultTask() {
    @get:InputFile abstract val artifact: RegularFileProperty
    @TaskAction fun verify() {
        val hash = MessageDigest.getInstance("SHA-256").digest(artifact.get().asFile.readBytes()).joinToString("") { "%02x".format(it) }
        check(hash == "0d28c18bb7d60c736556700ac2d51e2e1bf11b173fe5a16f9893092abc7e3d90") { "Rhino checksum mismatch" }
    }
}
val verifyRhino by tasks.registering(VerifyRhinoTask::class) { artifact.set(rhinoJar) }
tasks.named("compileJava") { dependsOn(verifyRhino) }
