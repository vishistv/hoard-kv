import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `maven-publish`
}

group = "dev.vishistv"
version = "0.1.0"

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget = JvmTarget.JVM_1_8
        // Compiling against the Java 8 API keeps the library usable on Android API 24.
        freeCompilerArgs.add("-Xjdk-release=1.8")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
    withSourcesJar()
}

dependencies {
    api(libs.kotlinx.coroutines.core)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifactId = "hoard"
            pom {
                name = "Hoard"
                description = "An embedded, crash safe key value store built on append only log segments."
                url = "https://github.com/vishistv/hoard-kv"
                licenses {
                    license {
                        name = "The Apache License, Version 2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    }
                }
                developers {
                    developer {
                        id = "vishistv"
                        name = "Vishist Varugeese"
                    }
                }
                scm {
                    url = "https://github.com/vishistv/hoard-kv"
                    connection = "scm:git:https://github.com/vishistv/hoard-kv.git"
                    developerConnection = "scm:git:ssh://git@github.com/vishistv/hoard-kv.git"
                }
            }
        }
    }
}
