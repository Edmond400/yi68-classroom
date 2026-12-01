plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
}

val signingValues = listOf("YI68_KEYSTORE", "YI68_STORE_PASSWORD", "YI68_KEY_ALIAS", "YI68_KEY_PASSWORD")
    .associateWith { providers.environmentVariable(it).orNull?.takeIf(String::isNotBlank) }
val hasReleaseSigning = signingValues.values.all { it != null }
require(hasReleaseSigning || signingValues.values.all { it == null }) {
    "Supply all four YI68 signing environment variables, or none for an unsigned compile check."
}

android {
    namespace = "cn.thuart68.app"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "cn.thuart68.app"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("yi68TestVersionCode").orNull?.toInt() ?: 2
        versionName = "1.0.1"
        resValue("string", "app_name", "艺68")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "SITE_ORIGIN", "\"https://thuart68.cn\"")
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        if (hasReleaseSigning) create("localRelease") {
            storeFile = file(signingValues.getValue("YI68_KEYSTORE")!!)
            storePassword = signingValues.getValue("YI68_STORE_PASSWORD")
            keyAlias = signingValues.getValue("YI68_KEY_ALIAS")
            keyPassword = signingValues.getValue("YI68_KEY_PASSWORD")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "艺68测试版")
        }
        release {
            isDebuggable = false
            isMinifyEnabled = false
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("localRelease")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.google.android.material:material:1.13.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
