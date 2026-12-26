plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
// Optional public client configuration supplied by the developer's local Gradle properties
// or environment. Never commit a service key, dashboard credentials or actual account data.
val cloudUrl = providers.gradleProperty("FITTRACK_CLOUD_URL").orElse(providers.environmentVariable("FITTRACK_CLOUD_URL")).orElse("").get().trim()
val cloudPublishableKey = providers.gradleProperty("FITTRACK_CLOUD_PUBLISHABLE_KEY").orElse(providers.environmentVariable("FITTRACK_CLOUD_PUBLISHABLE_KEY")).orElse("").get().trim()
require((cloudUrl.isEmpty() && cloudPublishableKey.isEmpty()) ||
    (Regex("https://[a-z0-9]{20}\\.supabase\\.co/?").matches(cloudUrl) && Regex("sb_publishable_[A-Za-z0-9_-]{10,285}").matches(cloudPublishableKey))) {
    "Configure the project HTTPS URL and publishable client key together; never use a service-role key."
}
// The signed APK contains a verified compact bootstrap, not full animations.
val workoutAssetDir = layout.buildDirectory.dir("generated/workoutAssets")
val workoutBootstrap = providers.environmentVariable("FITTRACK_WORKOUT_BOOTSTRAP")
val workoutBootstrapCache = providers.environmentVariable("FITTRACK_WORKOUT_BOOTSTRAP_CACHE_ROOT")
val prepareWorkoutAssets by tasks.registering(Exec::class) {
  workingDir(rootProject.projectDir)
  inputs.files(rootProject.file("scripts/prepare_cloud_workout_assets.py"), rootProject.file("scripts/verify_workout_apk.py"), rootProject.file("scripts/workout_media_manifest.json"), rootProject.file("scripts/workout_release_lock.json"))
  inputs.property("optionalLocalBootstrap", workoutBootstrap.orElse(""))
  workoutBootstrap.orNull?.let { inputs.file(it) }
  outputs.dir(workoutAssetDir)
  commandLine("python3", rootProject.file("scripts/prepare_cloud_workout_assets.py").absolutePath,
    "--output", workoutAssetDir.get().dir("workout").asFile.absolutePath)
  workoutBootstrap.orNull?.let { args("--bundle", it) }
  workoutBootstrapCache.orNull?.let { args("--cache-root", it) }
}
tasks.named("preBuild").configure { dependsOn(prepareWorkoutAssets) }
android { 
 sourceSets.getByName("main").assets.srcDir(workoutAssetDir)
 androidResources { noCompress += "webp" }
 namespace = "com.fittrack.healthbridge"
 compileSdk = 36
 buildFeatures { buildConfig = true }
 defaultConfig {
  applicationId = "com.fittrack.healthbridge"; minSdk = 28; targetSdk = 35; versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1).coerceAtLeast(1); versionName = "0.2"
  buildConfigField("String", "FITTRACK_CLOUD_URL", "\"$cloudUrl\"")
  buildConfigField("String", "FITTRACK_CLOUD_PUBLISHABLE_KEY", "\"$cloudPublishableKey\"")
 }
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
 // Local JVM tests exercise real JSON serialization rather than Android SDK stubs.
 testImplementation("org.json:json:20240303")
 implementation("com.github.elinkthings:AILinkSecretAndroid:2.0.0")
 implementation("androidx.activity:activity-ktx:1.9.3")
 implementation("androidx.health.connect:connect-client:1.1.0")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}