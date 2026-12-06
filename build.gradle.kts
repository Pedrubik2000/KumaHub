plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    compileOnly("org.json:json:20240303")
    implementation("com.worksap.nlp:sudachi:0.8.2")
    testImplementation("org.json:json:20240303")
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.46.1.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.junit.jupiter:junit-jupiter:6.0.3")
    testImplementation("io.kotest:kotest-assertions-core:6.2.1")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:6.0.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.0.3")
}

tasks.test {
    useJUnitPlatform()
}
