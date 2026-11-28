plugins {
    alias(libs.plugins.kotlinJvm)
    application
}

dependencies {
    implementation(project(":shared")) {
        exclude(group = "org.bytedeco", module = "javacv-platform")
    }
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("top.ghhccghk.yadea.simulator.MainKt")
}

distributions {
    main {
        contents {
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        }
    }
}
