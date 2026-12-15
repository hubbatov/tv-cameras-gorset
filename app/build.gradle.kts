import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ktlint)
}

/**
 * Секреты не хранятся в репозитории: portal.json генерируется при сборке
 * из local.properties (не коммитится) или переменных окружения.
 */
fun localOrEnv(
    local: Properties,
    key: String,
    env: String,
): String =
    local.getProperty(key)?.takeIf { it.isNotBlank() }
        ?: System.getenv(env)?.takeIf { it.isNotBlank() }
        ?: ""

val localProps =
    Properties().apply {
        val file = rootProject.file("local.properties")
        if (file.exists()) file.reader(Charsets.UTF_8).use { load(it) }
    }

val portalBaseUrl =
    localOrEnv(localProps, "portal.baseUrl", "PORTAL_BASE_URL")
        .ifBlank { "http://forpost.gorcom.ru" }
val portalLogin = localOrEnv(localProps, "portal.login", "PORTAL_LOGIN")
val portalPassword = localOrEnv(localProps, "portal.password", "PORTAL_PASSWORD")
val portalObjectId =
    localOrEnv(localProps, "portal.objectId", "PORTAL_OBJECT_ID")
        .ifBlank { "0" }
val portalObjectName = localOrEnv(localProps, "portal.objectName", "PORTAL_OBJECT_NAME")

/**
 * Сборка в CI (ACTION_BUILD=1) идёт без секретов: portal.json получается
 * с пустым логином, и приложение откатывается на статический cameras.json.
 */
val ciBuild = System.getenv("ACTION_BUILD")?.isNotBlank() == true

val generatedPortalAssets = layout.buildDirectory.dir("generated/portalAssets")

val generatePortalConfig =
    tasks.register("generatePortalConfig") {
        outputs.dir(generatedPortalAssets)
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
        doLast {
            fun escape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

            val content =
                buildString {
                    appendLine("{")
                    appendLine("  \"baseUrl\": \"${escape(portalBaseUrl)}\",")
                    appendLine("  \"login\": \"${escape(if (ciBuild) "" else portalLogin)}\",")
                    appendLine("  \"password\": \"${escape(if (ciBuild) "" else portalPassword)}\",")
                    appendLine("  \"objectId\": ${portalObjectId.toIntOrNull() ?: 0},")
                    appendLine("  \"objectName\": \"${escape(portalObjectName)}\"")
                    appendLine("}")
                }
            val dir = generatedPortalAssets.get().asFile
            dir.mkdirs()
            File(dir, "portal.json").writeText(content)
        }
    }

android {
    namespace = "dev.rikhubbatov.tvcameras"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.rikhubbatov.tvcameras"
        minSdk = 21
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedPortalAssets.get().asFile)
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

tasks
    .matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }
    .configureEach { dependsOn(generatePortalConfig) }

ktlint {
    version.set(libs.versions.ktlint.get())
    android.set(true)
    // Стиль проекта задан в .editorconfig (4 пробела, LF).
    filter {
        exclude { it.file.path.contains("/build/") }
    }
}

// Стиль проверяется перед сборкой, чтобы форматирование не разъезжалось.
tasks.named("preBuild") { dependsOn("ktlintCheck") }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.tv.material)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.rtsp)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.ui)

    implementation(libs.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.ui.tooling.preview)
}
