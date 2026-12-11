plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.cryptoassistant.scalper"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.cryptoassistant.scalper"
        minSdk = 26
        targetSdk = 35
        versionCode = 13
        versionName = "0.13.0"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
