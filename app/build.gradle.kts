import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signingStoreFile = providers.environmentVariable("DISPATCHER_SIGNING_STORE_FILE").orNull
val signingStorePassword = providers.environmentVariable("DISPATCHER_SIGNING_STORE_PASSWORD").orNull
val signingKeyAlias = providers.environmentVariable("DISPATCHER_SIGNING_KEY_ALIAS").orNull
val signingKeyPassword = providers.environmentVariable("DISPATCHER_SIGNING_KEY_PASSWORD").orNull

android {
    namespace = "ru.bruce.dispatcherinbox"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.bruce.dispatcherinbox"
        minSdk = 26
        targetSdk = 36
        versionCode = 20
        versionName = "0.6.14"
        val suppliedUpdateUrl = providers.gradleProperty("updateManifestUrl").orNull.orEmpty().trim()
        val updateUrl = suppliedUpdateUrl.ifBlank { "https://raw.githubusercontent.com/dedtsss/dispatcher-android-inbox/main/updates/update.json" }
        if (updateUrl.isNotEmpty()) {
            val uri = URI(updateUrl)
            require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.fragment == null)
            require(updateUrl.none { it.isISOControl() || it == '"' || it == '\\' })
        }
        buildConfigField("String", "UPDATE_MANIFEST_URL", "\"$updateUrl\"")
        manifestPlaceholders["usesCleartextTraffic"] = "false"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val stableSigningConfig = if (
        listOf(
            signingStoreFile,
            signingStorePassword,
            signingKeyAlias,
            signingKeyPassword,
        ).all { !it.isNullOrBlank() } && file(signingStoreFile!!).isFile
    ) {
        signingConfigs.create("stable") {
            storeFile = file(signingStoreFile)
            storePassword = signingStorePassword
            keyAlias = signingKeyAlias
            keyPassword = signingKeyPassword
        }
    } else {
        null
    }

    buildTypes {
        debug {
            manifestPlaceholders["usesCleartextTraffic"] = "true"
            stableSigningConfig?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
            if (providers.environmentVariable("DISPATCHER_UNSIGNED_RELEASE").orNull != "true") {
                stableSigningConfig?.let { signingConfig = it }
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    sourceSets.getByName("androidTest").java.srcDir("../scripts/upgrade")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")

    implementation(composeBom)
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.navigation:navigation-compose:2.9.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    kapt("androidx.room:room-compiler:2.7.2")

    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")

    implementation("com.google.android.gms:play-services-auth:21.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.13.1")

    androidTestImplementation("androidx.work:work-testing:2.10.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

kapt {
    arguments { arg("room.schemaLocation", "$projectDir/schemas") }
}

// Debug и Release экспортируют одну Room-схему; сериализуем запись общего файла v5.
tasks.configureEach {
    if (name == "kaptDebugKotlin") {
        mustRunAfter("kaptReleaseKotlin")
    }
}
