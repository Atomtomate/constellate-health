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
}

dependencies {
    implementation(libs.clikt)
    implementation(libs.sqlite.jdbc)

    testImplementation(libs.kotlin.test)
}

tasks.test {
    useJUnitPlatform()
}
