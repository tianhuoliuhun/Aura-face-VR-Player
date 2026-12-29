plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

dependencies {
    api("org.slf4j:slf4j-api:2.0.11")
    implementation("commons-io:commons-io:2.16.1")
    implementation("com.google.re2j:re2j:1.6")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("com.squareup.okhttp:okhttp:2.7.5")
}
