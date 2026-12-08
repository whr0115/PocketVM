cmake_minimum_required(VERSION 3.22.1)
project("pocketvm_pty" LANGUAGES C)

add_library(pty_bridge SHARED pty_bridge.c)

target_compile_options(pty_bridge PRIVATE -Wall -Wextra -O2)

# Android 15 的 16KB 页设备要求 ELF LOAD 段按 16KB 对齐。
# NDK r28+ 默认已对齐；显式写一份是为了在旧工具链上也不翻车。
target_link_options(pty_bridge PRIVATE "LINKER:-z,max-page-size=16384")

target_link_libraries(pty_bridge log)
