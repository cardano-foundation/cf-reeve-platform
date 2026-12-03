plugins {
    java
    id("org.springframework.boot") version "3.5.8"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.graalvm.buildtools.native") version "0.10.6"
    id("io.github.ben-manes.versions") version "0.67.0"
    jacoco
}

springBoot {
    buildInfo()
}

group = "org.cardano.foundation"
version = "1.8.0"
java.sourceCompatibility = JavaVersion.VERSION_21

// support postgres 17
extra["flyway.version"] = "10.20.1"

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

repositories {
    mavenCentral()
    maven { url = uri("https://repo.spring.io/milestone") }
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")

    testImplementation("io.rest-assured:rest-assured:5.4.0")
    testImplementation("org.wiremock:wiremock-standalone:3.9.1")

    implementation("org.springframework.boot:spring-boot-starter-cache")
    testCompileOnly("org.springframework.boot:spring-boot-starter-test")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-web")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    runtimeOnly("org.springframework.boot:spring-boot-properties-migrator")

    runtimeOnly("io.micrometer:micrometer-registry-prometheus")

    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")


    val lombokVersion = "1.18.34"
    compileOnly("org.projectlombok:lombok:$lombokVersion")
    annotationProcessor("org.projectlombok:lombok:$lombokVersion")

    testCompileOnly("org.projectlombok:lombok:$lombokVersion")
    testAnnotationProcessor("org.projectlombok:lombok:$lombokVersion")

    implementation("com.querydsl:querydsl-jpa")
    annotationProcessor("com.querydsl:querydsl-apt")

    // Aligned with yaci-store 2.0.2's transitive cardano-client-lib 0.7.2 (avoids a 0.6.x / 0.7.x split).
    val cardanoClientVersion = "0.7.2"
    implementation("com.bloxbean.cardano:cardano-client-crypto:$cardanoClientVersion")
    implementation("com.bloxbean.cardano:cardano-client-backend-blockfrost:$cardanoClientVersion")

    implementation("io.blockfrost:blockfrost-java:0.1.3")

    implementation("io.vavr:vavr:0.10.4")

    // yaci-store dependencies (upgraded 0.1.6 -> 2.0.2; 2.x is where the plugin subsystem / @Plugin joinpoints exist)
    val yaciStoreVersion = "2.0.2"
    implementation("com.bloxbean.cardano:yaci-store-spring-boot-starter:$yaciStoreVersion")
    implementation("com.bloxbean.cardano:yaci-store-blocks-spring-boot-starter:$yaciStoreVersion")
    implementation("com.bloxbean.cardano:yaci-store-transaction-spring-boot-starter:$yaciStoreVersion")
    implementation("com.bloxbean.cardano:yaci-store-metadata-spring-boot-starter:$yaciStoreVersion")
    // Utxo store: enables UTXO indexing (address_utxo / tx_input tables) and the @Plugin(key="utxo.unspent.save")
    // joinpoint that the address MVEL filter in application.yaml hooks. Defaults to enabled (store.utxo.enabled=true).
    implementation("com.bloxbean.cardano:yaci-store-utxo-spring-boot-starter:$yaciStoreVersion")
    
    runtimeOnly("org.postgresql:postgresql")

    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.3.0")

    implementation("me.paulschwarz:spring-dotenv:4.0.0")
}

tasks.withType<Test> {
    useJUnitPlatform()
}

tasks.test {
    finalizedBy(tasks.jacocoTestReport)
}
tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        csv.required.set(true)
    }
}

val healthcheckMainClass = "org.cardano.foundation.lob.health.Healthcheck"

val healthcheckJar = tasks.register<Jar>("healthcheckJar") {
    dependsOn(tasks.named("classes"))
    archiveBaseName.set("healthcheck")
    archiveVersion.set("")
    from(sourceSets.main.get().output) {
        include(healthcheckMainClass.replace('.', '/') + ".class")
    }
    manifest {
        attributes["Main-Class"] = healthcheckMainClass
    }
}

tasks.named("assemble") {
    dependsOn(healthcheckJar)
}

tasks.bootJar {
    archiveClassifier = "all"
}
