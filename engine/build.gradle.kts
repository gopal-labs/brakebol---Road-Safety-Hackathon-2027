// Pure Kotlin (JVM) – every BrakeBol rule plus OpenStreetMap parsing/curve detection. No Android dependencies.
plugins { alias(libs.plugins.kotlin.jvm) }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
  implementation(libs.serialization.json)
  testImplementation(kotlin("test"))
  testImplementation(libs.junit)
}
tasks.test {
  useJUnit()
  testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
