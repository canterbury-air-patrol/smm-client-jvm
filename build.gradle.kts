import com.vanniktech.maven.publish.DeploymentValidation

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    `java-library`
    id("org.jlleitschuh.gradle.ktlint") version "15.0.1"
    id("org.jetbrains.dokka") version "2.3.1"
    id("com.vanniktech.maven.publish") version "0.37.0"
}

group = "org.canterburyairpatrol"
version = providers.gradleProperty("releaseVersion").getOrElse("0.1.0-SNAPSHOT")

repositories { mavenCentral() }

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // Compile against the Java 17 API whichever JDK runs the build. Newer ones add methods to List.
        freeCompilerArgs.add("-Xjdk-release=17")
    }
    // Run updateKotlinAbi and review the api directory after an intended API change.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation {
        filters.exclude.byNames.add("**serializer")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.squareup.okhttp3:okhttp-java-net-cookiejar:5.5.1")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:3.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    constraints {
        add("ktlint", "ch.qos.logback:logback-classic:1.6.10") {
            because("ktlint 1.5.0 selects a release with known vulnerabilities")
        }
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true, validateDeployment = DeploymentValidation.PUBLISHED)
    if (providers.gradleProperty("releaseVersion").isPresent) {
        signAllPublications()
    }

    pom {
        name.set("SMM client for Kotlin and Java")
        description.set("JVM client for Search Management Map")
        val repository = "github.com/canterbury-air-patrol/smm-client-jvm"
        url.set("https://$repository")
        licenses {
            license {
                name.set("GNU Lesser General Public License, version 2.1 or later")
                url.set("https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html")
            }
        }
        developers {
            developer {
                id.set("canterbury-air-patrol")
                name.set("Canterbury Air Patrol")
                url.set("https://github.com/canterbury-air-patrol")
            }
        }
        scm {
            url.set("https://$repository")
            connection.set("scm:git:https://$repository.git")
            developerConnection.set("scm:git:ssh://git@$repository.git")
        }
    }
}

tasks.withType<JavaCompile>().configureEach { options.release.set(17) }

tasks.test {
    exclude("**/SmmIntegrationTest.class")
}

tasks.register<Test>("integrationTest") {
    description = "Exercise the disposable SMM server started by test-integration.sh"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/SmmIntegrationTest.class")
    // A new server and database are provisioned for every run.
    outputs.upToDateWhen { false }
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
}
