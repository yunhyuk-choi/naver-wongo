import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 버전의 단일 원천 — ../version.properties (릴리스 자산 version.json 도 여기서 만든다 — releaseAssets).
val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}

// 릴리스 서명 — 키스토어·비밀번호는 레포 밖에 둔다.
// 기본 자리: %USERPROFILE%\.nea-android\keystore.properties (env NEA_KEYSTORE_PROPERTIES 로 바꿀 수 있다).
// 키: storeFile · storePassword · keyAlias · keyPassword. 없으면 release 는 서명 없이 만들어진다.
val keystorePropsFile = file(
    System.getenv("NEA_KEYSTORE_PROPERTIES")
        ?: "${System.getProperty("user.home")}/.nea-android/keystore.properties"
)
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "com.naverentautopost.mobile"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.naverentautopost.mobile"
        minSdk = 26
        targetSdk = 36
        versionCode = versionProps.getProperty("versionCode").toInt()
        versionName = versionProps.getProperty("versionName")
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin")
    }
}

base {
    archivesName.set("naver-wongo-${versionProps.getProperty("versionName")}")
}

// GitHub 릴리스 자산 — 서명된 APK 와 version.json(앱의 AppVersion 이 읽는 모양)을 한 폴더에.
//   gradlew releaseAssets  →  app/build/release-assets/naver-wongo-<versionName>.apk + version.json
// 서명이 안 됐으면(키스토어 없음) 실패한다 — 폰이 설치하지 못하는 APK 를 내보내지 않는다.
val releaseAssets by tasks.registering {
    group = "distribution"
    description = "서명된 릴리스 APK + version.json → app/build/release-assets/"
    dependsOn("assembleRelease")
    val vCode = versionProps.getProperty("versionCode").toInt()
    val vName = versionProps.getProperty("versionName")
    val apkDir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
    val outDir = layout.buildDirectory.dir("release-assets").get().asFile
    outputs.dir(outDir)
    outputs.upToDateWhen { false }
    doLast {
        val signed = File(apkDir, "naver-wongo-$vName-release.apk")
        if (!signed.isFile) {
            throw GradleException("서명된 APK 가 없다: ${signed.name} — keystore.properties 를 확인해라 (README 「서명」)")
        }
        val name = "naver-wongo-$vName.apk"
        outDir.deleteRecursively()
        outDir.mkdirs()
        val bytes = signed.readBytes()
        File(outDir, name).writeBytes(bytes)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val doc = "{\n" +
            "  \"versionCode\": $vCode,\n" +
            "  \"versionName\": \"$vName\",\n" +
            "  \"apk\": \"$name\",\n" +
            "  \"size\": ${bytes.size},\n" +
            "  \"sha256\": \"$sha\"\n" +
            "}\n"
        File(outDir, "version.json").writeText(doc, Charsets.UTF_8)
        println("릴리스 자산: ${outDir.absolutePath}")
        println("  $name  ${bytes.size} B  sha256 $sha")
        println("  version.json  (versionCode $vCode · tag v$vName)")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    testImplementation("junit:junit:4.13.2")
}
