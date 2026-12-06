plugins {
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinAndroid)
    alias(libs.plugins.composeCompiler)
    `maven-publish`
    signing
}

group = (findProperty("GROUP") as String?) ?: "org.borealnetwork"
version = (findProperty("VERSION_NAME") as String?) ?: "1.2.0"

android {
    namespace = "com.borealnetwork.facecheck.seal.compose"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    buildToolsVersion = libs.versions.android.buildTools.get()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    buildFeatures {
        compose = true
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":facecheck-seal"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
}

val javadocJar by tasks.registering(Jar::class) {
    archiveClassifier.set("javadoc")
}

publishing {
    publications {
        register<MavenPublication>("release") {
            afterEvaluate {
                from(components["release"])
            }
            artifact(javadocJar)

            pom {
                name.set("FaceCheck Seal Compose")
                description.set(
                    "Componentes Jetpack Compose para el sello verificado Powered by Allen / " +
                        "Verified by FaceCheck.",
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
