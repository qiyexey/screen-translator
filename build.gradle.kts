// Top-level build file
plugins {
    // v1.18.0：8.5.2 → 8.6.0。唯一原因是要用 compileSdk 35（Android 15）——
    // AGP 8.5.x 的 compileSdk 上限是 34，写 35 会直接报不支持。
    // 8.6.0 要求 Gradle 8.7+，本工程正是 8.7，wrapper 不用动。
    id("com.android.application") version "8.6.0" apply false
    id("org.jetbrains.kotlin.android") version "2.1.20" apply false
}
