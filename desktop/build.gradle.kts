import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    jvmToolchain(17)
    sourceSets["main"].kotlin.srcDir("../comum/src")
    sourceSets["test"].kotlin.srcDir("../comum/test")
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.13.0")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.json:json:20250517")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("com.tianscar.javasound:javasound-aac:0.9.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    testImplementation("junit:junit:4.13.2")
}

compose.desktop.application {
    mainClass = "br.com.festamix.MainKt"
    jvmArgs("-Xmx768m", "-splash:\$APPDIR/resources/abertura.png")
    nativeDistributions {
        targetFormats(TargetFormat.Msi)
        packageName = "Festa Mix"
        packageVersion = "1.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        appResourcesRootDir.set(project.layout.projectDirectory.dir("recursos"))
        description = "Mixer de festa com busca no YouTube"
        modules("java.logging", "java.naming", "java.sql", "jdk.unsupported", "jdk.crypto.ec")
        windows {
            iconFile.set(project.file("icone.ico"))
            perUserInstall = true
            shortcut = true
            menu = true
            upgradeUuid = "6f0a4b53-6a0c-4c5e-9d0e-2f4c1b7a9e31"
        }
    }
}
