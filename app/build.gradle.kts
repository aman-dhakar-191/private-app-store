plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// CI passes these from the git tag (v1.2.3 -> 1.2.3) and the run number.
val storeVersionName = (findProperty("versionName") as String?) ?: "0.1.0"
val storeVersionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1

android {
    namespace = "com.amandhakar.appstore"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.amandhakar.appstore"
        minSdk = 26
        targetSdk = 35
        versionCode = storeVersionCode
        versionName = storeVersionName

        // Where the store reads its list of apps from.
        buildConfigField(
            "String",
            "CATALOG_URL",
            "\"https://raw.githubusercontent.com/aman-dhakar-191/private-app-store/main/catalog.json\"",
        )
        // Where app icons are read from (icons/<package>.png in the store repo, or a path given in the catalog).
        buildConfigField(
            "String",
            "RAW_BASE_URL",
            "\"https://raw.githubusercontent.com/aman-dhakar-191/private-app-store/main/\"",
        )
        // Latest release of every app and of the store, written by the "Release index" workflow.
        buildConfigField(
            "String",
            "INDEX_URL",
            "\"https://raw.githubusercontent.com/aman-dhakar-191/private-app-store/index/index.json\"",
        )
        // Where the store looks for new versions of itself.
        buildConfigField("String", "STORE_REPO", "\"aman-dhakar-191/private-app-store\"")
    }

    signingConfigs {
        // Set by CI from repository secrets. Every release must be signed with the
        // same key, otherwise Android refuses to install it as an update.
        val keystore = System.getenv("KEYSTORE_FILE")
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    // Agent Tools SDK, from the AgentBridge release (see settings.gradle.kts).
    implementation("aman-dhakar-191:agent-tools-sdk:0.17.0@aar")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
}
