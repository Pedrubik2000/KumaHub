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
    testImplementation("junit:junit:4.13.2")
}
