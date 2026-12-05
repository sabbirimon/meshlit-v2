cmake_minimum_required(VERSION 3.22.1)
project(vt_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# The VT byte pump is written in Zig.
#
# The two implementations are interchangeable from the Kotlin side:
# they produce the same packed int32 action buffer, so the decoder and
# the JNI signatures are identical. `scripts/check-vt-parser-parity.sh`
# proves the two agree byte for byte over a set of cases plus a
# pseudo-random soak, so swapping one for the other cannot change
# behaviour.
#
# Which one is built:
#
#  - zig  — the Zig implementation. It is the default when a Zig
#           toolchain is present.
#  - cpp  — the C++ implementation. It is the fallback when there is
#           no Zig toolchain, so a clean checkout still builds.
#
# MESHLIT_VT_BACKEND selects it explicitly: auto (default), zig or
# cpp. Setting it to `zig` fails the build if no toolchain is found,
# which is what CI should use to make sure the Zig path stays healthy.

set(MESHLIT_VT_BACKEND "auto" CACHE STRING "Which VT parser to build: auto, zig or cpp")
set_property(CACHE MESHLIT_VT_BACKEND PROPERTY STRINGS auto zig cpp)

set(meshlit_zig_dir "${CMAKE_CURRENT_SOURCE_DIR}/../zig")

# ---- Locate the Zig toolchain ------------------------------------------
#
# ZIG_ROOT wins if it is set. Otherwise the repository's vendored
# toolchain is used, then the PATH.

if(NOT ZIG_ROOT)
    file(GLOB _zig_candidates
         "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.toolchains/zig-*/zig"
         "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.toolchains/zig/zig")
    foreach(candidate ${_zig_candidates})
        if(EXISTS "${candidate}")
            get_filename_component(ZIG_ROOT "${candidate}/.." ABSOLUTE)
            break()
        endif()
    endforeach()
endif()

if(NOT ZIG_ROOT)
    find_program(_zig_on_path zig)
    if(_zig_on_path)
        get_filename_component(ZIG_ROOT "${_zig_on_path}/.." ABSOLUTE)
    endif()
endif()

set(_zig_available FALSE)
if(ZIG_ROOT AND EXISTS "${ZIG_ROOT}/zig")
    set(_zig_available TRUE)
endif()

if(MESHLIT_VT_BACKEND STREQUAL "cpp")
    set(_zig_available FALSE)
elseif(MESHLIT_VT_BACKEND STREQUAL "zig" AND NOT _zig_available)
    message(FATAL_ERROR
        "MESHLIT_VT_BACKEND=zig but no Zig toolchain was found. Set ZIG_ROOT "
        "to a Zig installation, or use -DMESHLIT_VT_BACKEND=cpp.")
endif()

# ---- Build ---------------------------------------------------------------

if(_zig_available)
    message(STATUS "VT parser: Zig (toolchain at ${ZIG_ROOT})")

    # Zig compiles its own source to a relocatable object; the NDK's
    # clang links that object into the shared library the JNI loader
    # opens by name. Splitting it this way keeps the Android libc, the
    # API level and the packaging rules in the NDK, where the rest of
    # the app's native code expects them.
    set(_zig_target "aarch64-linux-android")
    set(_zig_clang_triple "aarch64")
    if(ANDROID_ABI STREQUAL "armeabi-v7a")
        set(_zig_target "arm-linux-androideabi")
        set(_zig_clang_triple "armv7a")
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(_zig_target "x86_64-linux-android")
        set(_zig_clang_triple "x86_64")
    elseif(ANDROID_ABI STREQUAL "x86")
        set(_zig_target "x86-linux-android")
        set(_zig_clang_triple "i686")
    endif()

    set(_zig_object "${CMAKE_CURRENT_BINARY_DIR}/vt_zig.o")
    add_custom_command(
        OUTPUT "${_zig_object}"
        COMMAND "${ZIG_ROOT}/zig" build-obj
                -target ${_zig_target}
                -O ReleaseFast
                -D__ANDROID_API__=${ANDROID_PLATFORM_LEVEL}
                -fPIC
                -femit-bin=${_zig_object}
                "${meshlit_zig_dir}/vt_dispatch.zig"
        DEPENDS "${meshlit_zig_dir}/vt_dispatch.zig" "${meshlit_zig_dir}/vt_parser.zig"
        COMMENT "Compiling the Zig VT parser for ${ANDROID_ABI}"
        VERBATIM
    )

    # The Zig object carries the JNI entry points, so the shared
    # library needs no C++ sources of its own. CMake still needs a
    # language for the target, so C++ is declared and a placeholder
    # source keeps the linker step happy.
    add_library(vt_native SHARED
        "${CMAKE_CURRENT_SOURCE_DIR}/vt_dispatch_stub.cpp"
        "${_zig_object}"
    )
else()
    message(STATUS "VT parser: C++ (no Zig toolchain found)")
    add_library(vt_native SHARED
        "${CMAKE_CURRENT_SOURCE_DIR}/vt_parser.cpp"
        "${CMAKE_CURRENT_SOURCE_DIR}/vt_dispatch.cpp"
    )
endif()

# Expose only the JNI entry points; everything else is hidden.
target_compile_options(vt_native PRIVATE
    -fvisibility=hidden
    -fno-rtti
    -fno-exceptions
    -O3
    -DNDEBUG
)

find_library(log-lib log)
target_link_libraries(vt_native ${log-lib})
