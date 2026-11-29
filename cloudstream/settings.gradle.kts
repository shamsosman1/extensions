rootProject.name = "CloudstreamExtensions"

// Every folder with a build.gradle.kts is one plugin (.cs3).
rootDir.listFiles()?.filter { it.isDirectory && File(it, "build.gradle.kts").exists() }?.forEach { include(it.name) }
