import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Second moteur de Nox : llama.cpp, pour les modèles au format GGUF (Qwen, Llama, Mistral…,
// versions communautaires comprises). LiteRT-LM garde les .litertlm ; un seul moteur chargé à la fois.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.application.nox.gguf"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 31
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                arguments += "-DCMAKE_BUILD_TYPE=Release"
                if (System.getenv("NOX_CCACHE") == "1") {
                    arguments += listOf("-DCMAKE_C_COMPILER_LAUNCHER=ccache", "-DCMAKE_CXX_COMPILER_LAUNCHER=ccache")
                }
            }
        }
        consumerProguardFiles("consumer-rules.pro")
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}
