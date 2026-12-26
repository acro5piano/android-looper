import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val cmakeVersion = "4.1.2"

android {
    namespace = "app.guitarlooper"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "app.guitarlooper"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
                cppFlags += listOf("-std=c++17")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        prefab = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = cmakeVersion
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // The host JNI library can only be bound to one class loader per JVM.
                test.forkEvery = 1
                test.dependsOn(buildHostNative)
                test.systemProperty("looper.hostLib", hostLibFile.absolutePath)
                test.testLogging {
                    events("passed", "failed", "skipped")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.core)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.oboe)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

// ---------------------------------------------------------------------------
// Host (desktop) build of the native audio core, used by unit tests.
// The same C++ core that runs inside the Oboe callback is compiled for the
// build machine so transport, looping and mixing rules can be tested offline.
// ---------------------------------------------------------------------------
val sdkDir: String = run {
    val props = Properties()
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { props.load(it) }
    props.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: ""
}
val hostCmake = "$sdkDir/cmake/$cmakeVersion/bin/cmake"
val hostBuildDir = layout.buildDirectory.dir("host-native").get().asFile
val hostLibFile = File(hostBuildDir, "liblooper_host.so")
val javaHome: String = System.getProperty("java.home")

val configureHostNative by tasks.registering(Exec::class) {
    group = "verification"
    description = "Configures the host build of the native audio core."
    inputs.file("src/test/cpp/CMakeLists.txt")
    outputs.file(File(hostBuildDir, "build.ninja"))
    commandLine(
        hostCmake, "-S", file("src/test/cpp").absolutePath, "-B", hostBuildDir.absolutePath,
        "-G", "Ninja", "-DCMAKE_MAKE_PROGRAM=$sdkDir/cmake/$cmakeVersion/bin/ninja",
        "-DCMAKE_BUILD_TYPE=RelWithDebInfo", "-DJAVA_HOME_DIR=$javaHome",
    )
}

val buildHostNative by tasks.registering(Exec::class) {
    group = "verification"
    description = "Builds the host native audio core, its C++ tests and the host JNI library."
    dependsOn(configureHostNative)
    inputs.dir("src/main/cpp/core")
    inputs.dir("src/main/cpp/jni")
    inputs.dir("src/test/cpp")
    outputs.file(hostLibFile)
    outputs.file(File(hostBuildDir, "looper_core_tests"))
    commandLine(hostCmake, "--build", hostBuildDir.absolutePath)
}

val hostNativeTest by tasks.registering(Exec::class) {
    group = "verification"
    description = "Runs the C++ audio core tests on the build machine."
    dependsOn(buildHostNative)
    commandLine(File(hostBuildDir, "looper_core_tests").absolutePath)
}

tasks.named("check") { dependsOn(hostNativeTest) }
