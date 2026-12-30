rootProject.name = "supp"

// The importers' contract, built along from the framework submodule at the repository's root.
includeBuild("../framework")

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
