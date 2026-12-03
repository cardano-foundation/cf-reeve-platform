import info.solidsoft.gradle.pitest.PitestTask
import org.gradle.api.JavaVersion.VERSION_21
import org.jreleaser.model.Active
import org.jreleaser.model.Signing.Mode

plugins {
    java
    id("io.spring.dependency-management") version "1.1.7"
    id("io.github.ben-manes.versions") version "0.67.0"
    id("info.solidsoft.pitest") version "1.19.0"
    id("com.diffplug.spotless") version "8.12.0"
    id("maven-publish")
    id("jacoco")
    id("org.sonarqube") version "7.6.0.18749"
    id("org.cyclonedx.bom") version "3.6.1"
    id("org.jreleaser") version "1.19.0"
}

jreleaser {
    signing {
        active = Active.ALWAYS
        mode = Mode.COMMAND
    }
    deploy {
        maven {
            mavenCentral {
                create("release-deploy") {
                    active = (Active.ALWAYS)
                    url = "https://central.sonatype.com/api/v1/publisher"
                    sign = true
                    sourceJar = true
                    javadocJar = true
                    snapshotSupported = true
                    verifyPom = true
                    stagingRepository("build/staging-deploy")
                }
            }
        }
    }
}

allprojects {
    repositories {
        mavenLocal()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }


}

// Deployable application modules: built and tested with the platform, but never published as libraries.
val applicationModules = setOf("cf-application", "cf_netsuite_altavia_erp_connector")

subprojects {
    val isPublishedLibrary = project.name !in applicationModules

    apply(plugin = "java")
    apply(plugin = "java-library")
    apply(plugin = "io.spring.dependency-management")
    apply(plugin = "io.github.ben-manes.versions")
    apply(plugin = "info.solidsoft.pitest")
    apply(plugin = "com.diffplug.spotless")
    if (isPublishedLibrary) {
        apply(plugin = "maven-publish")
    }
    apply(plugin = "jacoco")
    apply(plugin = "org.sonarqube")

    sourceSets {
        named("main") {
            java {
                setSrcDirs(listOf("src/main/java"))
            }
            resources {
                setSrcDirs(listOf("src/main/resources"))
            }
        }
    }

    java {
        sourceCompatibility = VERSION_21
        if (isPublishedLibrary) {
            withJavadocJar()
            withSourcesJar()
        }
    }

    tasks.withType<JavaCompile> {
        options.compilerArgs.add("-parameters")
    }

    configurations {
        compileOnly {
            extendsFrom(configurations.annotationProcessor.get())
        }
    }

    extra["springBootVersion"] = "3.5.8"
    extra["springCloudVersion"] = "2025.0.1"
    extra["jMoleculesVersion"] = "2023.1.0"
    extra["flyway.version"] = "10.20.1"
    extra["testcontainers.version"] = "1.21.4"
    extra["junitVersion"] = "5.13.1"
    extra["junitPlatformVersion"] = "1.13.1"

    dependencies {
        implementation("org.springframework.data:spring-data-envers")

        implementation("org.flywaydb:flyway-core")
        implementation("org.flywaydb:flyway-database-postgresql")

        // needed to store json via JPA in PostgreSQL for
        // Hibernate 6.6, 6.5, 6.4, and 6.3
        implementation("io.hypersistence:hypersistence-utils-hibernate-63:3.8.3")

        runtimeOnly("io.micrometer:micrometer-registry-prometheus")
        runtimeOnly("org.postgresql:postgresql")

        annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
        annotationProcessor("org.springframework.boot:spring-boot-actuator-autoconfigure")
        implementation("org.springframework.boot:spring-boot-starter-actuator")
        implementation("org.springframework.boot:spring-boot-starter-cache")

        testRuntimeOnly("org.junit.platform:junit-platform-launcher")

        testImplementation("org.springframework.boot:spring-boot-starter-test")
        testImplementation("org.springframework.boot:spring-boot-testcontainers")

        testImplementation("org.testcontainers:junit-jupiter")
        testImplementation("org.testcontainers:postgresql")

        runtimeOnly("org.springframework.boot:spring-boot-properties-migrator")
        implementation("io.vavr:vavr:0.10.4")
        implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")

        implementation("org.scribe:scribe:1.3.7") // needed for OAuth 1.0 for NetSuite Module

        implementation("javax.xml.bind:jaxb-api:2.3.0")
        implementation("org.glassfish.jaxb:jaxb-runtime:2.3.2") // needed for OAuth 1.0 for NetSuite Module

        implementation("com.networknt:json-schema-validator:1.5.1")

        implementation("com.google.guava:guava:33.3.0-jre")

        implementation("org.apache.commons:commons-collections4:4.4")
        implementation("org.javers:javers-core:7.6.1")

        implementation("com.bloxbean.cardano:cardano-client-crypto:0.6.0")
        implementation("com.bloxbean.cardano:cardano-client-backend-blockfrost:0.6.0")
        implementation("com.bloxbean.cardano:cardano-client-quicktx:0.6.0")

        implementation("org.mapstruct:mapstruct:1.5.5.Final")
        annotationProcessor("org.mapstruct:mapstruct-processor:1.5.5.Final")
        annotationProcessor("org.projectlombok:lombok-mapstruct-binding:0.2.0")

        compileOnly("org.projectlombok:lombok:1.18.32")
        annotationProcessor("org.projectlombok:lombok:1.18.32")
        implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.8.15")
        testCompileOnly("org.projectlombok:lombok:1.18.32")
        testAnnotationProcessor("org.projectlombok:lombok:1.18.32")
        testImplementation("io.rest-assured:rest-assured:5.5.0")
        testImplementation("org.wiremock:wiremock-standalone:3.6.0")
        testImplementation("net.jqwik:jqwik:1.9.3") // Jqwik for property-based testing
        testImplementation("org.assertj:assertj-core:3.26.0")
        testImplementation("org.pitest:pitest-junit5-plugin:1.2.1")
    }

    dependencyManagement {
        imports {
            mavenBom("org.springframework.boot:spring-boot-dependencies:${property("springBootVersion")}")
            mavenBom("org.springframework.cloud:spring-cloud-dependencies:${property("springCloudVersion")}")
            mavenBom("org.jmolecules:jmolecules-bom:${property("jMoleculesVersion")}")
            mavenBom("org.junit:junit-bom:${property("junitVersion")}")
        }
        dependencies {
            dependency("org.junit.jupiter:junit-jupiter:${property("junitVersion")}")
            dependency("org.junit.jupiter:junit-jupiter-api:${property("junitVersion")}")
            dependency("org.junit.jupiter:junit-jupiter-engine:${property("junitVersion")}")
            dependency("org.junit.jupiter:junit-jupiter-migrationsupport:${property("junitVersion")}")
            dependency("org.junit.jupiter:junit-jupiter-params:${property("junitVersion")}")
            dependency("org.junit.platform:junit-platform-commons:${property("junitPlatformVersion")}")
            dependency("org.junit.platform:junit-platform-engine:${property("junitPlatformVersion")}")
            dependency("org.junit.platform:junit-platform-launcher:${property("junitPlatformVersion")}")
            dependency("org.junit.platform:junit-platform-reporting:${property("junitPlatformVersion")}")
            dependency("org.junit.vintage:junit-vintage-engine:${property("junitVersion")}")
        }
    }

    tasks {
//        val ENABLE_PREVIEW = "--enable-preview"

        withType<JavaCompile> {
            options.encoding = "UTF-8"
//            options.compilerArgs.add(ENABLE_PREVIEW)
            //options.compilerArgs.add("-Xlint:preview")
        }

        withType<Jar> {
            archiveBaseName.set("lob-platform-${project.name}")
        }

        withType<Test> {
            useJUnitPlatform()
//            jvmArgs(ENABLE_PREVIEW)
            finalizedBy("jacocoTestReport")
        }

        withType<PitestTask> {
//            jvmArgs(ENABLE_PREVIEW)
        }

        withType<JavaExec> {
//            jvmArgs(ENABLE_PREVIEW)
        }

        withType<JacocoReport> {
            reports {
                xml.required.set(true) // XML report for SonarCloud
                html.required.set(true) // HTML report for local use
            }

//            sourceDirectories.setFrom(files("src/main/java"))
            executionData.setFrom(fileTree(layout.buildDirectory).include("jacoco/test.exec"))
        }
    }

    sonar {
        properties {
            property("sonar.java.enablePreview", "false")

            property("sonar.exclusions", "" +
                    "**/views/**, " +
                    "**/requests/**, " +
                    "**/entity/**, " +
                    "**/config/**, " +
                    "**/domain/**, " +
                    "**/dto/**, " +
                    "**/enums/**, " +
                    "**/repository/**, " +
                    "**/spring_web/**," +
                    "**/spring_audit/**")
        }
    }

    spotless {
        java {
            target("**/src/**/*.java")

            // Exclude target directory
            targetExclude("**/target/**/*.java")

            // Remove wildcard imports
            removeUnusedImports()

            // Define the import order
            importOrder("java", "jakarta", "javax", "lombok", "org.springframework", "", "org.junit", "org.cardanofoundation", "#")

            // Trim trailing whitespace
            trimTrailingWhitespace()

            // Set indentation: 2 spaces per tab
            leadingTabsToSpaces(2)

            // Ensure files end with a newline
            endWithNewline()
        }
    }

    pitest {
        //adds dependency to org.pitest:pitest-junit5-plugin and sets "testPlugin" to "junit5"
        jvmArgs.add("--enable-preview")
        //targetClasses.set(setOf("org.cardanofoundation.lob.app.*"))
        //targetTests.set(setOf("org.cardanofoundation.lob.app.accounting_reporting_core.*"))
        exportLineCoverage = true
        timestampedReports = false
        threads = 2
        //junit5PluginVersion.set("1.2.2")
        outputFormats.set(listOf("HTML"))
        mutators.set(listOf("DEFAULTS"))
        //mutationThreshold.set(20)
    }

    if (isPublishedLibrary) {
        publishing {
            publications {
                create<MavenPublication>("mavenJava") {
                    from(components["java"])
                    artifactId = "cf-lob-platform-" + project.name
                    pom {
                        name = project.name
                        description = "Reeve, also known as Ledger on the Blockchain (LOB), empowers organizations to securely record and share critical financial data on the Cardano blockchain, ensuring its integrity and verifiability for all stakeholders."
                        url = "https://github.com/cardano-foundation/cf-reeve-platform/"
                        licenses {
                            license {
                                name = "Apache License 2.0"
                                url = "https://www.apache.org/licenses/LICENSE-2.0"
                            }
                        }
                        developers {
                            developer {
                                id = "CF"
                                name = "Cardano Foundation"
                            }
                        }
                        scm {
                            connection = "scm:git:git://github.com/cardano-foundation/cf-reeve-platform/"
                            developerConnection = "scm:git:ssh://git@github.com:cardano-foundation/cf-reeve-platform.git"
                            url = "https://github.com/cardano-foundation/cf-reeve-platform/"
                        }
                    }
                }
            }

            repositories {
                // Aggregate release in local build directory which jrelease uses to deploy to Maven Central.
                maven {
                    name = "build"
                    url = uri(File(rootProject.projectDir.path, "build/staging-deploy"))
                }
                if (!System.getenv("GITLAB_MAVEN_REGISTRY_URL").isNullOrBlank()) {
                    maven {
                        name = "gitlabPrivate"
                        url = uri(System.getenv("GITLAB_MAVEN_REGISTRY_URL") ?: "")
                        credentials(HttpHeaderCredentials::class) {
                            name = "PRIVATE-TOKEN"
                            value = System.getenv("GITLAB_MAVEN_REGISTRY_PASS") ?: ""
                        }
                        authentication {
                            create("header", HttpHeaderAuthentication::class)
                        }
                    }
                }
            }
        }

    }
}

project.logger.lifecycle("*** Build version: " + version)
