import java.io.File
import java.util.Base64

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    // namespace behålls som com.speedcam.gps (kodpaket/BuildConfig);
    // applicationId är det publika paketnamnet på Google Play (v10.40,
    // Olegs val). OBS: nytt applicationId = separat app på telefonen,
    // gamla testinstallationen (com.speedcam.gps.stabilizertest) och
    // dess inställningar/data följer inte med.
    namespace = "com.speedcam.gps"
    compileSdk = 35
    defaultConfig { applicationId = "com.speedcamgps.app"; minSdk = 29; targetSdk = 35; versionCode = 56; versionName = "10.49-pipgeometri"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    // BuildConfig.DEBUG styr testupplåsningen: bara i debug-build,
    // aldrig i release/AAB (v10.40).
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            // Ingen minifiering ännu: håll releasebygget så likt det
            // testade debugbygget som möjligt inför första Play-
            // uppladdningen. Signering sker med Olegs upload keystore
            // (se docs/PLAY-CHECKLIST.md) – inga nycklar i repot.
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.media3:media3-transformer:1.6.1")
    implementation("androidx.media3:media3-effect:1.6.1")
    val cameraX = "1.4.1"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.camera:camera-core:$cameraX")
    implementation("androidx.camera:camera-camera2:$cameraX")
    implementation("androidx.camera:camera-lifecycle:$cameraX")
    implementation("androidx.camera:camera-video:$cameraX")
    implementation("androidx.camera:camera-view:$cameraX")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    // SpeedCam Pro-prenumeration via Google Play (v10.40). Riktig
    // betalning kräver Play Console-prenumerationen "speedcam_pro"
    // med base plans monthly/yearly – se docs/PRO.md.
    implementation("com.android.billingclient:billing:7.1.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}

// v10.39: launcher-ikonens PNG:er ligger base64-kodade som text i
// icon-base64/ (binära filer kan inte laddas upp via GitHub-connectorn).
// Den här uppgiften avkodar dem till src/main/res/ före resursbearbetning,
// så en ren checkout (t.ex. GitHub Actions) bygger utan PNG:er i repot.
// Idempotent: skriver bara filer vars innehåll skiljer sig.
// OBS: java.* måste importeras (överst i filen) – i Gradle Kotlin DSL
// skuggar `java`-extensionen paketet, så java.util.Base64/java.io.File
// ger "Unresolved reference: util/io" (Actions #146).
val iconResDir = layout.projectDirectory.dir("src/main/res").asFile
val iconSrcDir = layout.projectDirectory.dir("icon-base64").asFile
val decodeLauncherIcons = tasks.register("decodeLauncherIcons") {
    description = "Avkodar base64-ikonen i icon-base64/ till src/main/res/"
    doLast {
        val resDir = iconResDir
        val srcDir = iconSrcDir
        srcDir.listFiles { f -> f.extension == "b64" }
            ?.sortedBy { it.name }
            ?.forEach { file ->
                var targets: List<String> = emptyList()
                val b64 = StringBuilder()
                fun flush() {
                    if (targets.isEmpty()) return
                    val bytes = Base64.getMimeDecoder().decode(b64.toString())
                    targets.forEach { target ->
                        val out = File(resDir, target)
                        out.parentFile.mkdirs()
                        if (!out.exists() || !out.readBytes().contentEquals(bytes)) {
                            out.writeBytes(bytes)
                        }
                    }
                    b64.clear()
                }
                file.forEachLine { line ->
                    val t = line.trim()
                    when {
                        t.startsWith("===") -> {
                            flush()
                            targets = t.removePrefix("===").trim()
                                .split(",").map { it.trim() }
                        }
                        t.startsWith("#") || t.isEmpty() -> Unit
                        else -> b64.append(t)
                    }
                }
                flush()
            }
    }
}
tasks.matching {
    it.name == "preBuild" ||
        (it.name.contains("Resources") &&
            (it.name.startsWith("merge") || it.name.startsWith("process") ||
                it.name.startsWith("generate") || it.name.startsWith("package")))
}.configureEach { dependsOn(decodeLauncherIcons) }
