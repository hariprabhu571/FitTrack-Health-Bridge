plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
 namespace = "com.fittrack.healthbridge"
 compileSdk = 36
 defaultConfig { applicationId = "com.fittrack.healthbridge"; minSdk = 28; targetSdk = 35; versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1).coerceAtLeast(1); versionName = "0.2" }
 val signingPath = System.getenv("FITTRACK_KEYSTORE_PATH")
 val signingPassword = System.getenv("FITTRACK_KEYSTORE_PASSWORD")
 val signingAlias = System.getenv("FITTRACK_KEY_ALIAS")
 val signingKeyPassword = System.getenv("FITTRACK_KEY_PASSWORD")
 if (!signingPath.isNullOrBlank() && !signingPassword.isNullOrBlank() && !signingAlias.isNullOrBlank() && !signingKeyPassword.isNullOrBlank()) {
  signingConfigs { create("fittrack") {
   storeFile = file(signingPath)
   storePassword = signingPassword
   keyAlias = signingAlias
   keyPassword = signingKeyPassword
  } }
  buildTypes { getByName("release") { signingConfig = signingConfigs.getByName("fittrack"); isMinifyEnabled = false } }
 }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
}
dependencies {
 testImplementation("junit:junit:4.13.2")
 implementation("com.github.elinkthings:AILinkSecretAndroid:2.0.0")
 implementation("androidx.activity:activity-ktx:1.9.3")
 implementation("androidx.health.connect:connect-client:1.1.0")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}