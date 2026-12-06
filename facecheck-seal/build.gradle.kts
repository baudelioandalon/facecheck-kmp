import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinSerialization)
    `maven-publish`
    signing
}

group = (findProperty("GROUP") as String?) ?: "org.borealnetwork"
version = (findProperty("VERSION_NAME") as String?) ?: "1.2.0"

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    androidTarget {
        @OptIn(ExperimentalKotlinGradlePluginApi::class)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
        publishLibraryVariants("release")
    }

    val xcf = XCFramework("FaceCheckSealSDK")

    listOf(
        iosArm64(),
        iosSimulatorArm64(),
        iosX64(),
    ).forEach { target ->
        target.binaries.framework {
            baseName = "FaceCheckSealSDK"
            isStatic = true
            xcf.add(this)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }

        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }

        androidUnitTest.dependencies {
            implementation(kotlin("test-junit"))
        }

        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
    }
}

android {
    namespace = "com.borealnetwork.facecheck.seal"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    buildToolsVersion = libs.versions.android.buildTools.get()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

val javadocJar by tasks.registering(Jar::class) {
    archiveClassifier.set("javadoc")
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        artifact(javadocJar)

        pom {
            name.set("FaceCheck Seal")
            description.set(
                "Verificador criptográfico Ed25519 multiplataforma (Android + iOS) " +
                    "para los sellos de autenticidad Powered by Allen / Verified by FaceCheck.",
            )
            url.set("https://facecheck.com.mx")
            inceptionYear.set("2026")

            licenses {
                license {
                    name.set("The Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    distribution.set("repo")
                }
            }
            developers {
                developer {
                    id.set("borealnetwork")
                    name.set("Boreal Network")
                    url.set("https://facecheck.com.mx")
                }
            }
            scm {
                url.set("https://github.com/baudelioandalon/facecheck-kmp")
                connection.set("scm:git:https://github.com/baudelioandalon/facecheck-kmp.git")
                developerConnection.set("scm:git:ssh://git@github.com/baudelioandalon/facecheck-kmp.git")
            }
        }
    }

    repositories {
        val centralUser = findProperty("mavenCentralUsername") as String?
        val centralPassword = findProperty("mavenCentralPassword") as String?

        if (!centralUser.isNullOrBlank() && !centralPassword.isNullOrBlank()) {
            maven {
                name = "mavenCentral"
                url = uri(
                    "https://ossrh-staging-api.central.sonatype.com" +
                        "/service/local/staging/deploy/maven2/",
                )
                credentials {
                    username = centralUser
                    password = centralPassword
                }
            }
        }

        maven {
            name = "localStaging"
            url = layout.buildDirectory.dir("staging-repo").get().asFile.toURI()
        }
    }
}

signing {
    val signingKey = (findProperty("signingInMemoryKey") as String?)
        ?.replace("\\n", "\n")
    val signingPassword = (findProperty("signingInMemoryKeyPassword") as String?) ?: ""

    isRequired = !signingKey.isNullOrBlank()
    if (!signingKey.isNullOrBlank()) {
        useInMemoryPgpKeys(signingKey, signingPassword)
        sign(publishing.publications)
    }
}

tasks.withType<AbstractPublishToMaven>().configureEach {
    dependsOn(tasks.withType<Sign>())
}
