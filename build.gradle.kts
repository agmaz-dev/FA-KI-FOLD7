plugins {
    id("com.android.application") version "9.5.3" apply false
    // AGP 9: Kotlin is built in (no org.jetbrains.kotlin.android). The Compose plugin also pins the Kotlin version.
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
