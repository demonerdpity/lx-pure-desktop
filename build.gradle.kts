import org.jetbrains.compose.desktop.application.dsl.TargetFormat
plugins {
    kotlin("multiplatform") version "2.1.21"
    kotlin("plugin.compose") version "2.1.21"
    kotlin("plugin.serialization") version "2.1.21"
    id("org.jetbrains.compose") version "1.8.2"
}
version = "0.5.1"
kotlin {
    jvm("desktop")
    jvmToolchain(17)
    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.ui)
            implementation(compose.material3)
            implementation(compose.materialIconsExtended)
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("net.java.dev.jna:jna:5.17.0")
                implementation("net.java.dev.jna:jna-platform:5.17.0")
                implementation("com.squareup.okhttp3:okhttp:4.12.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
            }
        }
        val desktopTest by getting {
            dependencies { implementation(kotlin("test-junit")); implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2") }
        }
    }
}
compose.desktop {
    application {
        from(kotlin.targets["desktop"])
        mainClass = "com.lxpure.desktop.MainKt"
        jvmArgs += listOf(
            "-Djava.net.useSystemProxies=true",
            "-Dsun.java2d.d3d=false",
            "-Dskiko.renderApi=SOFTWARE_FAST",
            "-Xms16m",
            "-Xmx160m",
            "-XX:+UseSerialGC",
            "-XX:MaxHeapFreeRatio=20",
            "-XX:MinHeapFreeRatio=10",
            "-XX:CICompilerCount=2",
            "-XX:ReservedCodeCacheSize=48m",
            "-Xss256k",
            "-XX:SoftRefLRUPolicyMSPerMB=50"
        )
        nativeDistributions {
            targetFormats(TargetFormat.Exe)
            appResourcesRootDir.set(project.layout.projectDirectory.dir("build/desktop-resources"))
            packageName = "LXPureDeskKotlin"
            packageVersion = "0.5.1"
            vendor = "LX Pure Desk contributors"
            modules("java.desktop", "java.logging", "java.net.http", "java.sql", "jdk.crypto.ec", "jdk.unsupported")
            windows {
                iconFile.set(project.file("src/desktopMain/resources/lx/app-icon.ico"))
                perUserInstall = true
                dirChooser = true
                menuGroup = "轻雪音乐"
                shortcut = true
                menu = true
            }
        }
    }
}
