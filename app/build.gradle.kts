plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.speedcam.gps"
    compileSdk = 35
    defaultConfig { applicationId = "com.speedcam.gps.stabilizertest"; minSdk = 29; targetSdk = 35; versionCode = 45; versionName = "10.38-fixpaket"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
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
    // SpeedCam Pro-köp via Google Play (v10.35). Riktig betalning kräver
    // Play Console-produkten "speedcam_pro" – se docs/PRO.md.
    implementation("com.android.billingclient:billing:7.1.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
