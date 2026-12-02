plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // Android has org.json built in; the desktop apps and the tests add the jar themselves.
    compileOnly("org.json:json:20240303")
    // Japanese splitter: its dictionary is downloaded by each app on first use.
    implementation("com.worksap.nlp:sudachi:0.8.2")
    testImplementation("org.json:json:20240303")
    // JdbcSqlDb only needs java.sql; the sqlite driver comes from the desktop app or the tests.
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.46.1.3")
    // The srs tests are JUnit 5 (+ kotest), the jiten/Fsrs6 tests JUnit 4 (run by the vintage engine).
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.junit.jupiter:junit-jupiter:6.0.3")
    testImplementation("io.kotest:kotest-assertions-core:6.2.1")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:6.0.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.0.3")
}

tasks.test {
    useJUnitPlatform()
}
