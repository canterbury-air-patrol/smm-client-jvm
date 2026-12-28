plugins {
    kotlin("jvm") version "2.4.21"
    `java-library`
    `maven-publish`
}

group = "org.canterburyairpatrol"
version = "0.1.0-SNAPSHOT"

repositories { mavenCentral() }

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.squareup.okhttp3:okhttp-java-net-cookiejar:5.3.2")
    implementation("com.squareup.retrofit2:converter-gson:3.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.3.2")
}

publishing {
    publications {
        create<MavenPublication>("client") { from(components["java"]) }
    }
}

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
