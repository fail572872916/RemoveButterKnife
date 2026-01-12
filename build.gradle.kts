import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "1.9.23"
    id("org.jetbrains.intellij") version "1.17.4"
}

group = "com.imiyar"
val buildDate = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMdd_HHmm"))
version = "1.0-${buildDate}"

repositories {
    mavenCentral()
    google()
}

intellij {
    // 使用旧版本的 IDE（2024.1 或更早）
    version = "2025.3.1.1"  // 兼容 1.x 插件的版本

    // 或者使用本地安装的 2024.1 版本
    // localPath.set("C:/path/to/idea-2024.1")

    plugins = listOf("java")
}

tasks {
    withType<JavaCompile> {
        sourceCompatibility = "11"
        targetCompatibility = "11"
    }

    withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
        kotlinOptions.jvmTarget = "11"
    }

    patchPluginXml {
        // 调整为旧版本的范围
        sinceBuild.set("252")  // 2024.1
        untilBuild.set("252.*")  // 只支持到 2024.1
    }

    signPlugin {
        certificateChain.set(System.getenv("CERTIFICATE_CHAIN"))
        privateKey.set(System.getenv("PRIVATE_KEY"))
        password.set(System.getenv("PRIVATE_KEY_PASSWORD"))
    }

    publishPlugin {
        token.set(System.getenv("PUBLISH_TOKEN"))
    }
}