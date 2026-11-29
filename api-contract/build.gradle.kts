plugins {
    `java-library`
    `maven-publish`
}

// Constants only: no Android or Kotlin dependency, so any Java/Kotlin Android client can use it.
group = "com.aure.clustertune"
version = "1.0.0"

java {
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

publishing {
    publications {
        create<MavenPublication>("contract") {
            artifactId = "api-contract"
            from(components["java"])
        }
    }
}
