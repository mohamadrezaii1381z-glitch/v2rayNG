plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.hardvpn.openvpn"
    compileSdk = 37
    // Same pinned NDK as the AmneziaWG build, so one installed NDK builds both.
    ndkVersion = "26.1.10909125"

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            val abis = (project.findProperty("ABI_FILTERS") as? String)?.split(';')?.filter { it.isNotBlank() }
            abiFilters += abis ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
                targets += "hardvpn-openvpn"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
