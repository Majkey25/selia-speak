plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val sherpaAar = layout.projectDirectory.file("libs/sherpa-onnx-1.13.6.aar")
val robolectricSdkDirectory = layout.buildDirectory.dir("robolectric-sdks")
// Match Robolectric 4.17's instrumented SDKs for the API 28 and 29 test suites.
val robolectricSdkJars = listOf("9-robolectric-4913185-2-i7", "10-robolectric-5803371-i7").map { version ->
    configurations.detachedConfiguration(dependencies.create("org.robolectric:android-all-instrumented:$version"))
        .apply { isTransitive = false }
}
val prepareRobolectricSdks by tasks.registering(Sync::class) {
    from(robolectricSdkJars)
    into(robolectricSdkDirectory)
}

android {
    namespace = "cz.localvoice.app"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.majkeylab.seliaspeak"
        minSdk = 28
        targetSdk = 36
        // Each GitHub preview and Play upload uses its preview number, so every published APK is an upgrade.
        versionCode = 134
        versionName = "0.1.0-preview.134"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild.cmake.arguments += "-DSELIA_SHERPA_AAR=${sherpaAar.asFile.invariantSeparatorsPath}"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        // Phones are arm64. Debug builds also run on x86_64 emulators; release APKs leave those libraries out.
        debug {
            ndk {
                abiFilters += listOf("x86_64")
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.dependsOn(prepareRobolectricSdks)
            it.inputs.dir(robolectricSdkDirectory).withPathSensitivity(PathSensitivity.RELATIVE)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricSdkDirectory.get().asFile.absolutePath)
        }
    }

    packaging {
        jniLibs.useLegacyPackaging = true
        // The app loads sherpa's JNI library; the standalone C and C++ wrappers are unused.
        jniLibs.excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(files(sherpaAar))
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.0")
    implementation("com.squareup.okhttp3:okhttp:5.4.0")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")

    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    testImplementation("junit:junit:4.13.2")
    testImplementation(kotlin("test"))
    testImplementation("org.json:json:20260719")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.4.0")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.4.0")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.06.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
