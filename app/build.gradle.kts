plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ksp)
  alias(libs.plugins.hilt)
}

// Release signing: keystore path/password from env, falling back to the team keystore next to the repo.
val ksFile = file(System.getenv("BRAKEBOL_KEYSTORE") ?: "../../keys/wrc-release.jks")
val ksPass = System.getenv("BRAKEBOL_KEYSTORE_PASS") ?: "wrcRelease2026"

android {
  namespace = "com.brakebol.app"
  compileSdk = 34
  buildToolsVersion = "35.0.0"
  defaultConfig {
    applicationId = "com.brakebol.app"
    minSdk = 26
    targetSdk = 34
    versionCode = 2
    versionName = "2.1.0"
    // MapLibre ships native code: phones (arm64/armv7) + x86_64 emulators
    ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    buildConfigField("String", "USER_AGENT", "\"BrakeBol/2.1.0 (Android; com.brakebol.app; road-safety app)\"")
  }
  signingConfigs {
    create("rel") {
      storeFile = ksFile
      storePassword = ksPass; keyAlias = "wrc"; keyPassword = ksPass
    }
  }
  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (ksFile.exists()) signingConfig = signingConfigs.getByName("rel")
    }
  }
  compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
  kotlinOptions { jvmTarget = "17" }
  buildFeatures { compose = true; buildConfig = true }
  packaging {
    resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/versions/9/previous-compilation-data.bin") }
    jniLibs { useLegacyPackaging = true } // compress MapLibre's native libraries → smaller download
  }
  lint { checkReleaseBuilds = false; abortOnError = false }
  sourceSets["main"].assets.srcDirs("src/main/assets", "../data")
  testOptions { unitTests.isReturnDefaultValues = true }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
  implementation(project(":engine"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.splashscreen)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.service)
  implementation(libs.androidx.navigation.compose)
  implementation(platform(libs.compose.bom))
  implementation(libs.compose.ui)
  implementation(libs.compose.ui.tooling.preview)
  implementation(libs.compose.material3)
  implementation(libs.compose.material.icons)
  debugImplementation(libs.compose.ui.tooling)
  implementation(libs.hilt.android)
  ksp(libs.hilt.compiler)
  implementation(libs.androidx.hilt.navigation.compose)
  implementation(libs.androidx.hilt.work)
  ksp(libs.androidx.hilt.compiler)
  implementation(libs.room.runtime)
  implementation(libs.room.ktx)
  ksp(libs.room.compiler)
  implementation(libs.datastore.preferences)
  implementation(libs.work.runtime)
  implementation(libs.coroutines.android)
  implementation(libs.coroutines.play.services)
  implementation(libs.serialization.json)
  implementation(libs.retrofit)
  implementation(libs.retrofit.kotlinx.serialization)
  implementation(libs.okhttp)
  implementation(libs.okhttp.logging)
  implementation(libs.play.services.location)
  implementation(libs.timber)
  implementation(libs.maplibre)

  testImplementation(libs.junit)
  testImplementation(kotlin("test"))
  testImplementation(libs.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
}
