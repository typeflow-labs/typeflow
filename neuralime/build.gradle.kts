plugins {
    id("com.android.library")
}

android {
    namespace = "helium314.keyboard.neuralime"
    compileSdk = 37

    defaultConfig {
        minSdk = 24
        ndk {
            abiFilters.clear()
            abiFilters.addAll(listOf("arm64-v8a"))
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17", "-O3", "-fexceptions")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
        debug {
            isMinifyEnabled = false
        }
        create("debugNoMinify") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("debug")
        }
        create("nouserlib") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
        }
        create("runTests") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("debug")
        }
    }

    externalNativeBuild {
        cmake {
            path = File("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    ndkVersion = "28.0.13004108"

    androidResources {
        noCompress += listOf("onnx", "bin")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
}
