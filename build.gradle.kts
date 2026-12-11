plugins {
    kotlin("jvm")
    kotlin("plugin.allopen")
    id("io.quarkus")
    id("org.openapi.generator")
    id("com.diffplug.spotless") version "8.12.0"
}

repositories {
    mavenCentral()
}

val quarkusPlatformGroupId: String by project
val quarkusPlatformArtifactId: String by project
val quarkusPlatformVersion: String by project

dependencies {
    implementation(enforcedPlatform("$quarkusPlatformGroupId:$quarkusPlatformArtifactId:$quarkusPlatformVersion"))
    implementation("io.quarkus:quarkus-kotlin")
    implementation("io.quarkus:quarkus-config-yaml")
    implementation("io.quarkus:quarkus-rest")
    implementation("io.quarkus:quarkus-rest-jackson")
    implementation("io.quarkus:quarkus-rest-client-jackson")
    implementation("io.quarkus:quarkus-smallrye-openapi")
    implementation("io.quarkus:quarkus-hibernate-validator")
    implementation("io.github.oshai:kotlin-logging-jvm:7.0.14")
    implementation("io.quarkus:quarkus-micrometer-registry-prometheus")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("com.networknt:json-schema-validator:2.0.8")
    implementation("com.jayway.jsonpath:json-path:2.9.0")
    implementation("com.nimbusds:nimbus-jose-jwt")
    implementation("io.quarkus:quarkus-jdbc-postgresql")
    implementation("io.quarkus:quarkus-liquibase")
    implementation("io.quarkus:quarkus-cache")
    implementation("io.quarkiverse.jooq:quarkus-jooq:2.2.0")
    implementation("io.quarkus:quarkus-smallrye-health")
    implementation("io.quarkus:quarkus-smallrye-fault-tolerance")
    implementation("dev.cel:cel:0.13.1")
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8")
    implementation("com.google.cloud:google-cloud-recaptchaenterprise:3.100.0")

    testImplementation("io.quarkus:quarkus-junit5")
    testImplementation("io.rest-assured:rest-assured")
    testImplementation("org.wiremock:wiremock-standalone:3.13.2")
    testImplementation("org.assertj:assertj-core:3.27.7")
    testImplementation("org.testcontainers:testcontainers-postgresql:2.0.2")
    testImplementation("com.google.api.grpc:grpc-google-cloud-recaptchaenterprise-v1:3.100.0")
}

configurations.all {
    resolutionStrategy.force("com.google.guava:guava:33.7.2-jre", "net.minidev:json-smart:2.5.2")
}

configurations.runtimeClasspath {
    resolutionStrategy.activateDependencyLocking()
}

group = "io.altera"
version = "0.1.0-SNAPSHOT"

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

kotlin {
    jvmToolchain(25)
}

allOpen {
    annotation("jakarta.ws.rs.Path")
    annotation("jakarta.enterprise.context.ApplicationScoped")
    annotation("io.quarkus.test.junit.QuarkusTest")
}

// jOOQ code generation: a throwaway Postgres (Testcontainers) runs the production Liquibase changelog and jOOQ generates
// Kotlin from the resulting schema, so the generated code always matches the migrations.
val jooqVersion = "3.20.3"
val jooqOutput = layout.buildDirectory.dir("generated/jooq")
val codegen: SourceSet by sourceSets.creating

dependencies {
    "codegenImplementation"(
        enforcedPlatform("$quarkusPlatformGroupId:$quarkusPlatformArtifactId:$quarkusPlatformVersion"),
    )
    "codegenImplementation"("org.jooq:jooq-codegen:$jooqVersion")
    "codegenImplementation"("org.testcontainers:testcontainers-postgresql:2.0.2")
    "codegenImplementation"("org.liquibase:liquibase-core")
    "codegenImplementation"("org.postgresql:postgresql")
}

val generateJooq by tasks.registering(JavaExec::class) {
    classpath = codegen.runtimeClasspath + files("src/main/resources")
    mainClass.set("onboarding.codegen.GenerateJooqKt")
    args(jooqOutput.get().asFile.path)
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
    inputs.dir("src/main/resources/db")
    outputs.dir(jooqOutput)
    environment("TESTCONTAINERS_RYUK_DISABLED", "true")
}

sourceSets["main"].kotlin.srcDir(jooqOutput)

tasks.named("compileKotlin") { dependsOn(generateJooq) }

tasks.withType<Test> {
    systemProperty("java.util.logging.manager", "org.jboss.logmanager.LogManager")
    // Ryuk (Testcontainers reaper) fails to start on Podman; test resources stop their own containers.
    environment("TESTCONTAINERS_RYUK_DISABLED", "true")
}

// API-first: the contract in META-INF/openapi.yaml is the source of truth; JAX-RS interfaces and models are generated.
openApiGenerate {
    generatorName.set("kotlin-server")
    library.set("jaxrs-spec")
    inputSpec.set("$projectDir/src/main/resources/META-INF/openapi.yaml")
    outputDir.set(
        layout.buildDirectory
            .dir("generated/openapi")
            .get()
            .asFile.path,
    )
    apiPackage.set("onboarding.bff.api.generated")
    modelPackage.set("onboarding.bff.api.generated.model")
    configOptions.set(
        mapOf(
            "interfaceOnly" to "true",
            "useJakartaEe" to "true",
            "useCoroutines" to "false",
            "returnResponse" to "true",
            "useBeanValidation" to "true",
            "serializationLibrary" to "jackson",
        ),
    )
}

sourceSets["main"].kotlin.srcDir(layout.buildDirectory.dir("generated/openapi/src/main/kotlin"))

tasks.named("compileKotlin") { dependsOn("openApiGenerate") }

tasks.named("openApiGenerate") {
    val generatedSources = layout.buildDirectory.dir("generated/openapi/src/main/kotlin")
    val validOnContainer =
        Regex(
            """@field:Valid\s+(?=(?:@field:NotNull\s+)?val (?:`\w+`|\w+): """ +
                """(?:kotlin\.collections\.(Map|List)|NextStep\b))""",
        )

    doLast {
        generatedSources.get().asFileTree.forEach { file ->
            file.writeText(file.readText().replace(validOnContainer, ""))
        }
    }
}

// Fails the build when the contract is not a valid OpenAPI document.
openApiValidate {
    inputSpec.set("$projectDir/src/main/resources/META-INF/openapi.yaml")
    recommend.set(true)
}

tasks.named("check") { dependsOn("openApiValidate") }

val ktlintVersion = "1.8.0"
val formatFiles = providers.gradleProperty("formatFiles").orNull?.split(",")

fun formatTargets(
    all: String,
    extension: String,
): Any = formatFiles?.let { files(it.filter { file -> file.endsWith(extension) }) } ?: all

spotless {
    kotlin {
        target(formatTargets("src/**/*.kt", ".kt"))
        ktlint(ktlintVersion)
    }
    kotlinGradle {
        target(formatTargets("*.gradle.kts", ".kts"))
        ktlint(ktlintVersion)
    }
}

if (System.getenv("CI") == null) {
    tasks.named("compileKotlin") { dependsOn("spotlessApply") }
}
