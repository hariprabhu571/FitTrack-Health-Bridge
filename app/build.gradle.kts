plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
// The pinned, attributed exercise catalog is packaged in every APK; no runtime download.
val workoutAssetDir = layout.buildDirectory.dir("generated/workoutAssets")
val workoutSource = providers.environmentVariable("FITTRACK_EXERCISE_CHECKOUT")
val workoutCache = providers.environmentVariable("FITTRACK_EXERCISE_CACHE_ROOT")
val workoutDerivativeCache = providers.environmentVariable("FITTRACK_EXERCISE_DERIVATIVE_CACHE_ROOT")
val prepareWorkoutAssets by tasks.registering(Exec::class) {
  workingDir(rootProject.projectDir)
  inputs.files(rootProject.file("scripts/prepare_workout_assets.py"), rootProject.file("scripts/verify_workout_apk.py"), rootProject.file("scripts/workout_media_manifest.json"), rootProject.file("scripts/theme_workout_assets.py"), rootProject.file("scripts/workout_theme_requirements.txt"))
  inputs.property("optionalSourceCheckout", workoutSource.orElse(""))
  outputs.dir(workoutAssetDir)
  commandLine("python3", rootProject.file("scripts/prepare_workout_assets.py").absolutePath,
    "--output", workoutAssetDir.get().dir("workout").asFile.absolutePath)
  workoutSource.orNull?.let { args("--source", it) }
  workoutCache.orNull?.let { args("--cache-root", it) }
  workoutDerivativeCache.orNull?.let { args("--derivative-cache-root", it) }
}
tasks.named("preBuild").configure { dependsOn(prepareWorkoutAssets) }
android { 
 sourceSets.getByName("main").assets.srcDir(workoutAssetDir)
 androidResources { noCompress += "webp" }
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
 // Local JVM tests exercise real JSON serialization rather than Android SDK stubs.
 testImplementation("org.json:json:20240303")
 implementation("com.github.elinkthings:AILinkSecretAndroid:2.0.0")
 implementation("androidx.activity:activity-ktx:1.9.3")
 implementation("androidx.health.connect:connect-client:1.1.0")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}