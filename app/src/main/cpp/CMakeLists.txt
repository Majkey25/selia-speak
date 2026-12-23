cmake_minimum_required(VERSION 3.22.1)
project(selia_vox_lid LANGUAGES C)

set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${SELIA_SHERPA_AAR}")
file(SHA256 "${SELIA_SHERPA_AAR}" sherpa_sha256)
if(NOT sherpa_sha256 STREQUAL "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc")
    message(FATAL_ERROR "Verify the ONNX Runtime API and both Android ABIs before replacing the sherpa AAR")
endif()

# Link against the packaged runtime. The AAR supplies the runtime to the APK.
file(ARCHIVE_EXTRACT INPUT "${SELIA_SHERPA_AAR}" DESTINATION "${CMAKE_CURRENT_BINARY_DIR}"
    PATTERNS "jni/${ANDROID_ABI}/libonnxruntime.so")
add_library(selia_vox_lid SHARED vox_lid.c text_formatter.c pocket_voice.c native_memory.c)
target_include_directories(selia_vox_lid PRIVATE onnxruntime)
target_compile_features(selia_vox_lid PRIVATE c_std_11)
target_compile_options(selia_vox_lid PRIVATE -Wall -Wextra -Werror)
target_link_directories(selia_vox_lid PRIVATE "${CMAKE_CURRENT_BINARY_DIR}/jni/${ANDROID_ABI}")
target_link_libraries(selia_vox_lid PRIVATE onnxruntime)
