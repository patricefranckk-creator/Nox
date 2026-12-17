cmake_minimum_required(VERSION 3.22.1)
project("nox_gguf" LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp, récupéré à la configuration (le CI a le réseau) et figé sur le commit
# déjà éprouvé dans Lia : le pont est écrit pour l'API C de ce commit.
include(FetchContent)
FetchContent_Declare(
    llama_cpp
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG        3f545beccee69d9975f466ec7e45fd9aacd8ba90
    GIT_SHALLOW    TRUE
)

# ggml en bibliothèques partagées (libggml*.so) : le moteur d'images (:imagegen) lie sa propre
# copie de ggml en statique et masquée, les deux ne se confondent pas.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
# CPU seulement : Vulkan a fait planter le pilote du Honor dans Lia.
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
# Un module CPU par famille de puces ARM, chargé à l'exécution : le plus rapide que la puce accepte
# (dot-product, int8 matmul). Sans ça, ggml vise l'ARMv8.0 et lit le prompt 2 à 4 fois plus lentement.
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)

FetchContent_MakeAvailable(llama_cpp)

foreach(nox_backend ggml-cpu
        ggml-cpu-android_armv8.0_1 ggml-cpu-android_armv8.2_1 ggml-cpu-android_armv8.2_2 ggml-cpu-android_armv8.6_1
        ggml-cpu-android_armv9.0_1 ggml-cpu-android_armv9.2_1 ggml-cpu-android_armv9.2_2)
    if (TARGET ${nox_backend})
        set_target_properties(${nox_backend} PROPERTIES LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
    endif()
endforeach()

add_library(nox_gguf SHARED gguf_bridge.cpp)

target_include_directories(nox_gguf PRIVATE
    ${llama_cpp_SOURCE_DIR}/common
    ${llama_cpp_SOURCE_DIR}/include
    ${llama_cpp_SOURCE_DIR}/ggml/include
)

target_link_libraries(nox_gguf llama llama-common android log)
