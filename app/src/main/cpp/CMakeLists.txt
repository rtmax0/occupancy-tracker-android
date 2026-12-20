cmake_minimum_required(VERSION 3.22.1)
project(occupancy_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 帧转换库：YUV_420_888 → 模型输入（RGB letterbox）与预览位图。不依赖任何厂商库。
add_library(occupancy_frames SHARED frame_converter.cpp)
# 逐像素转换在采集线程上实时执行，debug 构建也必须开优化，否则处理跟不上码流、画面延迟会不断累积。
target_compile_options(occupancy_frames PRIVATE -O2)
target_link_libraries(occupancy_frames log jnigraphics)

# RKNN 推理封装库。头文件与 librknnrt.so 由 scripts/fetch-rknn-runtime.sh 获取；
# 缺失或当前 ABI 无对应运行库时编译为桩实现，应用仍可构建并回退到 CPU 推理。
set(RKNN_INCLUDE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/rknn/include)
set(RKNN_RUNTIME_LIB ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/librknnrt.so)

# OCCUPANCY_RKNN_RUNTIME_FETCHED 由 Gradle 传入，仅用于在运行库后补时触发重新配置。
message(STATUS "Gradle 检测到的 RKNN runtime：${OCCUPANCY_RKNN_RUNTIME_FETCHED}")

add_library(occupancy_rknn SHARED rknn_jni.cpp)
target_link_libraries(occupancy_rknn log)

if(EXISTS ${RKNN_INCLUDE_DIR}/rknn_api.h AND EXISTS ${RKNN_RUNTIME_LIB})
    message(STATUS "RKNN runtime 已集成：${RKNN_RUNTIME_LIB}")
    add_library(rknnrt SHARED IMPORTED)
    set_target_properties(rknnrt PROPERTIES IMPORTED_LOCATION ${RKNN_RUNTIME_LIB})
    target_include_directories(occupancy_rknn PRIVATE ${RKNN_INCLUDE_DIR})
    target_compile_definitions(occupancy_rknn PRIVATE OCCUPANCY_HAS_RKNN=1)
    target_link_libraries(occupancy_rknn rknnrt)
else()
    message(STATUS "未找到 ${ANDROID_ABI} 的 RKNN runtime，occupancy_rknn 以桩实现编译")
endif()
