plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "com.cloudata.niduvia"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.cloudata.niduvia"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.0.3"
        resValue("string", "app_name", "Faro de Cloudata")
        testInstrumentationRunner = "com.cloudata.niduvia.SmokeInstrumentation"
    }
    buildTypes {
        release { isMinifyEnabled = false; isShrinkResources = false }
        debug { applicationIdSuffix = ".debug"; resValue("string", "app_name", "Faro de Cloudata · piloto") }
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = true; checkReleaseBuilds = true }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
}
