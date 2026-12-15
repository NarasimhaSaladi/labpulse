buildscript {
    repositories { google() }
    dependencies {
        // LiteRT-LM 0.20 ships Java 25 bytecode (class file 69); the D8 bundled with AGP 8.7 can't dex it.
        classpath("com.android.tools:r8:9.6.3")
    }
}

plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
}
