val signifyVersion = project.property("signifyVersion") as String

dependencies {
    // @PreAuthorize on KeriAttestationController — same reason document_vault carries this
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation(project(":support"))
    implementation(project(":organisation"))
    implementation(project(":blockchain_common"))
    implementation("id.veridian:signify:$signifyVersion")
}
