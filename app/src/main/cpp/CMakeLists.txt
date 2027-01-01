cmake_minimum_required(VERSION 3.22.1)

# Some Windows NDK installations include a Unix shell script named `ld.lld`
# next to the actual `ld.lld.exe`. Point Clang at the executable explicitly.
if (CMAKE_HOST_WIN32 AND ANDROID_NDK)
    set(SEVENZIP_LLD "${ANDROID_NDK}/toolchains/llvm/prebuilt/windows-x86_64/bin/ld.lld.exe")
    set(CMAKE_LINKER "${SEVENZIP_LLD}" CACHE FILEPATH "" FORCE)
    # The Android toolchain rewrites the *_INIT variables during its compiler
    # probe. Set the cache flags as well so a fresh Release configure uses the
    # executable linker instead of the extensionless ld.lld helper script.
    # The compiler probe itself consumes the *_INIT variables before the
    # project cache entries are available, so include the flag there too.
    set(CMAKE_C_FLAGS_INIT "-fuse-ld=${SEVENZIP_LLD}" CACHE STRING "" FORCE)
    set(CMAKE_CXX_FLAGS_INIT "-fuse-ld=${SEVENZIP_LLD}" CACHE STRING "" FORCE)
    set(CMAKE_EXE_LINKER_FLAGS "-fuse-ld=${SEVENZIP_LLD}" CACHE STRING "" FORCE)
    set(CMAKE_SHARED_LINKER_FLAGS "-fuse-ld=${SEVENZIP_LLD}" CACHE STRING "" FORCE)
    set(CMAKE_MODULE_LINKER_FLAGS "-fuse-ld=${SEVENZIP_LLD}" CACHE STRING "" FORCE)
    set(CMAKE_C_LINK_EXECUTABLE "<CMAKE_C_COMPILER> <FLAGS> <CMAKE_C_LINK_FLAGS> <LINK_FLAGS> -fuse-ld=${SEVENZIP_LLD} <OBJECTS> -o <TARGET> <LINK_LIBRARIES>" CACHE STRING "" FORCE)
    set(CMAKE_CXX_LINK_EXECUTABLE "<CMAKE_CXX_COMPILER> <FLAGS> <CMAKE_CXX_LINK_FLAGS> <LINK_FLAGS> -fuse-ld=${SEVENZIP_LLD} <OBJECTS> -o <TARGET> <LINK_LIBRARIES>" CACHE STRING "" FORCE)
endif()

project(subtitleedit_archive LANGUAGES C CXX)

# Resolve OrtGetApiBase from the same packaged shared library as the Java bindings.
add_library(subtitleedit_funasr SHARED funasr_jni.cpp)
target_include_directories(subtitleedit_funasr SYSTEM PRIVATE third_party/onnxruntime)
target_compile_features(subtitleedit_funasr PRIVATE cxx_std_17)
target_compile_options(subtitleedit_funasr PRIVATE -fexceptions -fvisibility=hidden -ffp-contract=off)
target_link_libraries(subtitleedit_funasr PRIVATE dl log)
target_link_options(subtitleedit_funasr PRIVATE "-Wl,-z,max-page-size=16384")
if (SEVENZIP_LLD AND EXISTS "${SEVENZIP_LLD}")
    target_link_options(subtitleedit_funasr PRIVATE "-fuse-ld=${SEVENZIP_LLD}")
endif()

# Direct CPU ASR runtime. Kaldi Native Fbank provides the SenseVoice frontend and
# the real FFT used by the Qwen log-mel extractor.
set(ASR_DEPS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/asr")
set(KNF "${ASR_DEPS}/kaldi-native-fbank/csrc")
add_library(subtitleedit_speech SHARED
    speech_ort.cpp sensevoice_ort.cpp qwen_asr_ort.cpp nemo_ort.cpp
    "${KNF}/feature-fbank.cc" "${KNF}/feature-functions.cc" "${KNF}/feature-window.cc"
    "${KNF}/kaldi-math.cc" "${KNF}/mel-computations.cc" "${KNF}/rfft.cc"
    "${ASR_DEPS}/kissfft/kiss_fft.c" "${ASR_DEPS}/kissfft/kiss_fftr.c")
target_include_directories(subtitleedit_speech SYSTEM PRIVATE third_party/onnxruntime "${ASR_DEPS}" "${ASR_DEPS}/kissfft")
target_compile_features(subtitleedit_speech PRIVATE cxx_std_17)
target_compile_options(subtitleedit_speech PRIVATE -fvisibility=hidden -ffp-contract=off)
target_link_libraries(subtitleedit_speech PRIVATE dl log)
target_link_options(subtitleedit_speech PRIVATE "-Wl,-z,max-page-size=16384")
if (SEVENZIP_LLD AND EXISTS "${SEVENZIP_LLD}")
    target_link_options(subtitleedit_speech PRIVATE "-fuse-ld=${SEVENZIP_LLD}")
endif()


# A separate headless handle reads subtitle tracks through the packaged libmpv
# client API without changing the editor's global playback instance.
add_library(subtitleedit_mpv_probe SHARED mpv_subtitle_probe.cpp)
target_compile_features(subtitleedit_mpv_probe PRIVATE cxx_std_17)
target_compile_options(subtitleedit_mpv_probe PRIVATE -fexceptions -fvisibility=hidden)
target_link_libraries(subtitleedit_mpv_probe PRIVATE dl)
target_link_options(subtitleedit_mpv_probe PRIVATE "-Wl,-z,max-page-size=16384")
if (SEVENZIP_LLD AND EXISTS "${SEVENZIP_LLD}")
    target_link_options(subtitleedit_mpv_probe PRIVATE "-fuse-ld=${SEVENZIP_LLD}")
endif()

set(SEVENZIP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/7zip")
file(GLOB SEVENZIP_C CONFIGURE_DEPENDS "${SEVENZIP_DIR}/C/*.c")
file(GLOB SEVENZIP_COMMON CONFIGURE_DEPENDS "${SEVENZIP_DIR}/CPP/Common/*.cpp")
file(GLOB SEVENZIP_MYWIN CONFIGURE_DEPENDS "${SEVENZIP_DIR}/CPP/myWindows/*.cpp")
file(GLOB SEVENZIP_ARCHIVE CONFIGURE_DEPENDS
    "${SEVENZIP_DIR}/CPP/7zip/Archive/*.cpp"
    "${SEVENZIP_DIR}/CPP/7zip/Archive/*/*.cpp")
file(GLOB SEVENZIP_COMPRESS CONFIGURE_DEPENDS "${SEVENZIP_DIR}/CPP/7zip/Compress/*.cpp")
file(GLOB SEVENZIP_CORE CONFIGURE_DEPENDS "${SEVENZIP_DIR}/CPP/7zip/Common/*.cpp")
file(GLOB SEVENZIP_CRYPTO CONFIGURE_DEPENDS "${SEVENZIP_DIR}/CPP/7zip/Crypto/*.cpp")
set(SEVENZIP_WIN
    "${SEVENZIP_DIR}/CPP/Windows/FileDir.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/FileFind.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/FileIO.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/FileName.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/PropVariant.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/PropVariantConv.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/PropVariantUtils.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/System.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/TimeUtils.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/ErrorMsg.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/FileLink.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/SystemInfo.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/Synchronization.cpp")
set(SEVENZIP_UI_COMMON_NAMES
    ArchiveCommandLine ArchiveExtractCallback ArchiveOpenCallback Bench DefaultName
    EnumDirItems Extract ExtractingFilePath HashCalc LoadCodecs OpenArchive PropIDUtils
    SetProperties SortUtils TempFiles Update UpdateAction UpdateCallback UpdatePair UpdateProduce)
set(SEVENZIP_UI_COMMON)
foreach(name IN LISTS SEVENZIP_UI_COMMON_NAMES)
    list(APPEND SEVENZIP_UI_COMMON "${SEVENZIP_DIR}/CPP/7zip/UI/Common/${name}.cpp")
endforeach()
set(SEVENZIP_UI_CONSOLE_NAMES
    BenchCon ConsoleClose ExtractCallbackConsole HashCon List Main MainAr
    OpenCallbackConsole PercentPrinter UpdateCallbackConsole UserInputUtils)
set(SEVENZIP_UI_CONSOLE)
foreach(name IN LISTS SEVENZIP_UI_CONSOLE_NAMES)
    list(APPEND SEVENZIP_UI_CONSOLE "${SEVENZIP_DIR}/CPP/7zip/UI/Console/${name}.cpp")
endforeach()
set(SEVENZIP_SOURCES
    ${SEVENZIP_C} ${SEVENZIP_COMMON} ${SEVENZIP_MYWIN} ${SEVENZIP_ARCHIVE}
    ${SEVENZIP_COMPRESS} ${SEVENZIP_CORE} ${SEVENZIP_CRYPTO} ${SEVENZIP_WIN}
    ${SEVENZIP_UI_COMMON} ${SEVENZIP_UI_CONSOLE})
list(REMOVE_DUPLICATES SEVENZIP_SOURCES)
list(FILTER SEVENZIP_SOURCES EXCLUDE REGEX "/C/Util/")
list(FILTER SEVENZIP_SOURCES EXCLUDE REGEX "/7zip/Bundles/")
list(FILTER SEVENZIP_SOURCES EXCLUDE REGEX "/7zip/UI/(Agent|Client7z|Explorer|Far|FileManager|GUI)/")
list(FILTER SEVENZIP_SOURCES EXCLUDE REGEX "/Windows/(Control|Process|Resource|Shell|Memory|FileMapping|Dll|Registry)")
list(FILTER SEVENZIP_SOURCES EXCLUDE REGEX "/7zip/(Archive|Compress)/DllExports")
list(FILTER SEVENZIP_SOURCES EXCLUDE REGEX "/7zip/UI/Common/CompressCall")
list(FILTER SEVENZIP_SOURCES EXCLUDE REGEX "/7zip/Archive/ArchiveExports")

set(SEVENZIP_REQUIRED_WIN
    "${SEVENZIP_DIR}/CPP/Windows/ErrorMsg.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/FileLink.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/SystemInfo.cpp"
    "${SEVENZIP_DIR}/CPP/Windows/Synchronization.cpp")
list(APPEND SEVENZIP_SOURCES ${SEVENZIP_REQUIRED_WIN})

add_library(subtitleedit_7zip SHARED ${SEVENZIP_SOURCES} official7zip_jni.cpp official7zip_extract.cpp)
target_include_directories(subtitleedit_7zip PRIVATE
    "${SEVENZIP_DIR}/C" "${SEVENZIP_DIR}/CPP" "${SEVENZIP_DIR}/CPP/Common"
    "${SEVENZIP_DIR}/CPP/Windows" "${SEVENZIP_DIR}/CPP/myWindows"
    "${SEVENZIP_DIR}/CPP/include_windows")
target_compile_definitions(subtitleedit_7zip PRIVATE ENV_UNIX NDEBUG _FILE_OFFSET_BITS=64 Z7_PROG_VARIANT_Z)
target_compile_options(subtitleedit_7zip PRIVATE -O2 -fexceptions -fvisibility=hidden -Wno-error=c++11-narrowing)
if (SEVENZIP_LLD AND EXISTS "${SEVENZIP_LLD}")
    target_link_options(subtitleedit_7zip PRIVATE "-fuse-ld=${SEVENZIP_LLD}")
endif()
target_link_options(subtitleedit_7zip PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(subtitleedit_7zip PRIVATE log)

# TagLib uses format-specific tag writers, so audio metadata changes do not
# remux or re-encode the audio payload. Keep its static-library options local:
function(subtitleedit_add_taglib)
    set(BUILD_SHARED_LIBS OFF)
    set(BUILD_TESTING OFF)
    set(BUILD_EXAMPLES OFF)
    set(BUILD_BINDINGS OFF)
    set(VISIBILITY_HIDDEN ON)
    set(WITH_MOD OFF)
    set(WITH_SHORTEN OFF)
    set(WITH_ZLIB ON)
    # Always use the pinned vendored UTF conversion headers, including on hosts
    # that happen to have an unrelated utf8cpp package installed.
    set(CMAKE_DISABLE_FIND_PACKAGE_utf8cpp TRUE)
    set(utf8cpp_INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/taglib/3rdparty/utfcpp/source")
    set(TAGLIB_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/taglib")
    set(TAGLIB_BINARY_DIR "${CMAKE_CURRENT_BINARY_DIR}/taglib")
    add_subdirectory("${TAGLIB_SOURCE_DIR}" "${TAGLIB_BINARY_DIR}" EXCLUDE_FROM_ALL)
    set_target_properties(tag PROPERTIES POSITION_INDEPENDENT_CODE ON)
    target_compile_options(tag PRIVATE -fexceptions -frtti)
    target_compile_definitions(tag PRIVATE _FILE_OFFSET_BITS=64)

    add_library(subtitleedit_tags SHARED media_tags_jni.cpp)
    target_compile_features(subtitleedit_tags PRIVATE cxx_std_17)
    target_compile_options(subtitleedit_tags PRIVATE -fexceptions -frtti -fvisibility=hidden)
    target_compile_definitions(subtitleedit_tags PRIVATE _FILE_OFFSET_BITS=64)
    target_include_directories(subtitleedit_tags PRIVATE
        "${TAGLIB_SOURCE_DIR}/taglib"
        "${TAGLIB_BINARY_DIR}"
        "$<TARGET_PROPERTY:tag,INCLUDE_DIRECTORIES>")
    target_link_libraries(subtitleedit_tags PRIVATE tag log)
    target_link_options(subtitleedit_tags PRIVATE "-Wl,-z,max-page-size=16384")
    if (SEVENZIP_LLD AND EXISTS "${SEVENZIP_LLD}")
        target_link_options(subtitleedit_tags PRIVATE "-fuse-ld=${SEVENZIP_LLD}")
    endif()
endfunction()
subtitleedit_add_taglib()
