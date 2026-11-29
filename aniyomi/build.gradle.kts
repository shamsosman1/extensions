// Versions copied from mo7AmMeD64/ar_aniyomi (AGP 9 compiles Kotlin itself, no kotlin-android plugin needed).
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.10")
    }
}

plugins {
    id("com.android.application") version "9.3.1" apply false
}
