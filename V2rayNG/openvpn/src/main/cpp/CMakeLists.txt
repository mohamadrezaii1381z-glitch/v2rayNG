cmake_minimum_required(VERSION 3.22)
project(hardvpn_openvpn C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(DEPS ${CMAKE_CURRENT_SOURCE_DIR}/../../../third_party)
foreach(required openvpn3/client/ovpncli.cpp mbedtls/framework/CMakeLists.txt asio/asio/include/asio.hpp lz4/lib/lz4.c)
    if(NOT EXISTS ${DEPS}/${required})
        message(FATAL_ERROR "Missing ${required}. Run: git submodule update --init --recursive")
    endif()
endforeach()

# Keeps the folders of the build machine, which can hold a user name, out of the library.
# On Windows the compiler writes some NDK paths with backslashes, so both spellings are mapped.
get_filename_component(MODULE_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/../../.. ABSOLUTE)
foreach(mapping "${MODULE_ROOT}|." "${ANDROID_NDK}|ndk")
    string(REPLACE "|" ";" mapping "${mapping}")
    list(GET mapping 0 folder)
    list(GET mapping 1 replacement)
    file(TO_CMAKE_PATH "${folder}" folder)
    file(TO_NATIVE_PATH "${folder}" native_folder)
    add_compile_options("-ffile-prefix-map=${folder}=${replacement}")
    if(NOT native_folder STREQUAL folder)
        add_compile_options("-ffile-prefix-map=${native_folder}=${replacement}")
    endif()
endforeach()
# Lambda names in debug information ignore the mapping, and debug APKs are packaged unstripped.
add_compile_options($<$<CONFIG:Debug>:-g0>)

set(ENABLE_PROGRAMS OFF CACHE BOOL "" FORCE)
set(ENABLE_TESTING OFF CACHE BOOL "" FORCE)
set(USE_STATIC_MBEDTLS_LIBRARY ON CACHE BOOL "" FORCE)
set(USE_SHARED_MBEDTLS_LIBRARY OFF CACHE BOOL "" FORCE)
set(MBEDTLS_FATAL_WARNINGS OFF CACHE BOOL "" FORCE)
set(DISABLE_PACKAGE_CONFIG_AND_INSTALL ON CACHE BOOL "" FORCE)
add_subdirectory(${DEPS}/mbedtls mbedtls EXCLUDE_FROM_ALL)
# Since 3.6.3 mbedTLS refuses a client handshake without an expected DNS name. OpenVPN has none:
# it checks the server against the profile's own CA, and verify-x509-name and remote-cert-tls
# are enforced by the core. Remove this once the OpenVPN 3 core sets the name itself.
target_compile_definitions(mbedtls PRIVATE
        MBEDTLS_SSL_CLI_ALLOW_WEAK_CERTIFICATE_VERIFICATION_WITHOUT_HOSTNAME)

add_library(hardvpn_lz4 STATIC ${DEPS}/lz4/lib/lz4.c)
target_include_directories(hardvpn_lz4 PUBLIC ${DEPS}/lz4/lib)

# ovpncli.cpp is compiled together with the JNI glue, as the core requires: its log and
# transport configuration comes from per-target definitions.
add_library(hardvpn-openvpn SHARED
        openvpn_jni.cpp
        ${DEPS}/openvpn3/client/ovpncli.cpp
        ${DEPS}/openvpn3/openvpn/crypto/data_epoch.cpp)
target_include_directories(hardvpn-openvpn PRIVATE
        ${DEPS}/openvpn3
        ${DEPS}/openvpn3/client
        ${DEPS}/asio/asio/include)
target_compile_definitions(hardvpn-openvpn PRIVATE
        ASIO_STANDALONE
        USE_ASIO
        USE_MBEDTLS
        HAVE_LZ4)
target_compile_options(hardvpn-openvpn PRIVATE -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(hardvpn-openvpn PRIVATE
        -Wl,--gc-sections
        -Wl,--exclude-libs,ALL
        # Required by devices with 16 KB memory pages; NDK 26 still defaults to 4 KB.
        -Wl,-z,max-page-size=16384)
target_link_libraries(hardvpn-openvpn PRIVATE mbedtls mbedx509 mbedcrypto hardvpn_lz4)
