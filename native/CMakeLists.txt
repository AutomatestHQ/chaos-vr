# SPDX-License-Identifier: MIT
cmake_minimum_required(VERSION 3.22.1)
project(chaosvr LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_compile_options(-Wall -Wextra -Werror)

option(CHAOSVR_BUILD_TESTS "Build host-side C++ unit tests" OFF)

add_library(chaosvr_core STATIC
    src/version.cpp
    src/eye_ring.cpp
    src/atw_compositor.cpp
    src/cardoo_optics.cpp
    src/kid_ipd.cpp
    src/imu_tracker.cpp
    src/voxel_mesher.cpp
    src/voxel_bastion.cpp
    src/world_catalog.cpp
    src/sgsr_pipeline.cpp
    src/optical_flow.cpp
    src/thermal_governor.cpp
    src/depth_pipeline.cpp
    src/dibr_synth.cpp
    src/hrtf_mixer.cpp
    src/hrtf_session.cpp
    src/touch_shield.cpp
    src/acoustic_limiter.cpp
    src/remote_play_pipeline.cpp
)

target_include_directories(chaosvr_core PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
)

if(ANDROID)
    add_library(chaosvr SHARED
        src/jni_bridge.cpp
    )
    target_link_libraries(chaosvr
        chaosvr_core
        GLESv3
        EGL
        android
        log
        nativewindow
    )
endif()

if(CHAOSVR_BUILD_TESTS AND NOT ANDROID)
    enable_testing()
    add_executable(test_foundation tests/test_foundation.cpp)
    target_link_libraries(test_foundation PRIVATE chaosvr_core)
    target_include_directories(test_foundation PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME foundation COMMAND test_foundation)

    add_executable(test_w1_core_vr tests/test_w1_core_vr.cpp)
    target_link_libraries(test_w1_core_vr PRIVATE chaosvr_core)
    target_include_directories(test_w1_core_vr PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w1_core_vr COMMAND test_w1_core_vr)

    add_executable(test_w5_worlds tests/test_w5_worlds.cpp)
    target_link_libraries(test_w5_worlds PRIVATE chaosvr_core)
    target_include_directories(test_w5_worlds PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w5_worlds COMMAND test_w5_worlds)

    add_executable(test_w2_sgsr_thermal tests/test_w2_sgsr_thermal.cpp)
    target_link_libraries(test_w2_sgsr_thermal PRIVATE chaosvr_core)
    target_include_directories(test_w2_sgsr_thermal PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w2_sgsr_thermal COMMAND test_w2_sgsr_thermal)

    add_executable(test_w3_depth tests/test_w3_depth.cpp)
    target_link_libraries(test_w3_depth PRIVATE chaosvr_core)
    target_include_directories(test_w3_depth PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w3_depth COMMAND test_w3_depth)

    add_executable(test_w4_media_hrtf tests/test_w4_media_hrtf.cpp)
    target_link_libraries(test_w4_media_hrtf PRIVATE chaosvr_core)
    target_include_directories(test_w4_media_hrtf PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w4_media_hrtf COMMAND test_w4_media_hrtf)

    add_executable(test_w6_safety tests/test_w6_safety.cpp)
    target_link_libraries(test_w6_safety PRIVATE chaosvr_core)
    target_include_directories(test_w6_safety PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w6_safety COMMAND test_w6_safety)

    add_executable(test_w7_remote_play tests/test_w7_remote_play.cpp)
    target_link_libraries(test_w7_remote_play PRIVATE chaosvr_core)
    target_include_directories(test_w7_remote_play PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w7_remote_play COMMAND test_w7_remote_play)

    add_executable(test_w8_omni_projections tests/test_w8_omni_projections.cpp)
    target_link_libraries(test_w8_omni_projections PRIVATE chaosvr_core)
    target_include_directories(test_w8_omni_projections PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w8_omni_projections COMMAND test_w8_omni_projections)

    add_executable(test_w9_minecraft_survival_vr tests/test_w9_minecraft_survival_vr.cpp)
    target_link_libraries(test_w9_minecraft_survival_vr PRIVATE chaosvr_core)
    target_include_directories(test_w9_minecraft_survival_vr PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w9_minecraft_survival_vr COMMAND test_w9_minecraft_survival_vr)

    add_executable(test_w10_nether_and_bow_combat tests/test_w10_nether_and_bow_combat.cpp)
    target_link_libraries(test_w10_nether_and_bow_combat PRIVATE chaosvr_core)
    target_include_directories(test_w10_nether_and_bow_combat PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    add_test(NAME w10_nether_and_bow_combat COMMAND test_w10_nether_and_bow_combat)

    add_executable(test_w11_atw_thermal_cas_pacing tests/test_w11_atw_thermal_cas_pacing.cpp)
    target_link_libraries(test_w11_atw_thermal_cas_pacing PRIVATE chaosvr_core)
    target_include_directories(test_w11_atw_thermal_cas_pacing PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
    target_compile_definitions(test_w11_atw_thermal_cas_pacing PRIVATE
        CHAOSVR_REPO_ROOT="${CMAKE_CURRENT_SOURCE_DIR}/.."
    )
    add_test(NAME w11_atw_thermal_cas_pacing COMMAND test_w11_atw_thermal_cas_pacing)
endif()
