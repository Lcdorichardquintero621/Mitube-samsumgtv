plugins {
    kotlin("jvm") version "2.0.21"
    application
}

group = "mitube"
version = "1.0"

dependencies {
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}

application {
    mainClass.set("MainKt")
    applicationName = "mitube-server"
}

// La interfaz web (carpeta ../web) se incluye dentro del servidor
tasks.processResources {
    from("../web") {
        into("web")
    }
}
