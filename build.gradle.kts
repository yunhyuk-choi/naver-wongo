// AGP 9 는 Kotlin 을 내장한다(kotlin-android 플러그인을 적용하지 않는다).
// 아래 kotlin.android 는 apply false — 내장 Kotlin 이 쓸 KGP 버전을 Compose 컴파일러와 맞추는 핀이다.
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.android") version "2.4.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10" apply false
}
