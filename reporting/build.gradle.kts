val openCsvVersion = project.property("openCsvVersion") as String

dependencies {
    implementation("org.jmolecules:jmolecules-events")
    implementation("org.jmolecules:jmolecules-ddd")

    implementation("org.springframework.boot:spring-boot-starter-security")

    implementation(project(":blockchain_reader"))
    implementation(project(":blockchain_common"))
    implementation(project(":organisation"))
    implementation(project(":support"))
    implementation(project(":accounting_reporting_core"))
    // vLEI Publish & Attest: PublishingSetModule SPI + PublishingSetApi (reached via ObjectProvider, so
    // reporting keeps working with lob.keri-attestation.enabled=false).
    implementation(project(":keri_attestation"))

    implementation("com.opencsv:opencsv:$openCsvVersion")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa")
    testImplementation("org.springframework.boot:spring-boot-starter-validation")
}
