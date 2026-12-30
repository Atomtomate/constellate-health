plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("constellate.health.MainKt")
    applicationName = "supp"
    // The list is printed in UTF-8 whatever the locale says.
    applicationDefaultJvmArgs = listOf("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
}

dependencies {
    implementation(libs.clikt)
    implementation(libs.sqlite.jdbc)
    implementation(libs.constellate.importer)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
}

tasks.test {
    useJUnitPlatform()
}
