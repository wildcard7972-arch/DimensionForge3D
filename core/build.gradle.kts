plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

// `./gradlew :core:run` starts the bridge on a computer, without rendering.
application { mainClass.set("com.adityakokare.dimensionforge.core.DevServerKt") }

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies { testImplementation("junit:junit:4.13.2") }
