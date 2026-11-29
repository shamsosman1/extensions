pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "AniyomiExtensions"

// Every src/<lang>/<name> folder is one extension APK.
File(rootDir, "src").listFiles()?.filter { it.isDirectory }?.forEach { lang ->
    lang.listFiles()?.filter { File(it, "build.gradle").exists() }?.forEach { include("src:${lang.name}:${it.name}") }
}
