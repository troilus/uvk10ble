pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // usb-serial-for-android (K-head CH340 / CP210x / FTDI / PL2303)
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "UVK10Rail"
include(":app")
