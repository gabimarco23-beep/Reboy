cmake_minimum_required(VERSION 3.22.1)
project(reboy_frontend C)

# Frontal libretro de ReBoy : charge les cœurs mGBA / SameBoy / melonDS (bibliothèques .so)
add_library(reboy_frontend SHARED reboy_libretro.c)
target_compile_options(reboy_frontend PRIVATE -O2 -Wall)
target_link_libraries(reboy_frontend log dl EGL GLESv3)
# Pages mémoire de 16 Ko (Android 15+ et téléphones récents)
target_link_options(reboy_frontend PRIVATE "-Wl,-z,max-page-size=16384")
