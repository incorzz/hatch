plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "pw.barateza.hatch.engine"
  compileSdk = 37

  defaultConfig {
    minSdk = 36
    consumerProguardFiles("consumer-rules.pro")
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

dependencies {
  implementation(libs.androidx.core.ktx)
  implementation(libs.okhttp)
  implementation(libs.jsch)
  implementation(libs.bouncycastle.prov)
  implementation(libs.kotlinx.coroutines.android)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
}
