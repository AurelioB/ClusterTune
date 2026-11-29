plugins { id("com.android.application") }

android {
    namespace = "com.aure.clustertune.testapps"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.aure.clustertune.fixture"
        minSdk = 31
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    flavorDimensions += "letter"
    productFlavors {
        listOf("A", "B", "C", "D").forEach { letter ->
            create(letter.lowercase()) {
                dimension = "letter"
                applicationIdSuffix = ".${letter.lowercase()}"
                resValue("string", "app_name", "ClusterTune Test $letter")
                resValue("string", "app_letter", letter)
            }
        }
        // Separate test client UID for the external API permission boundary; never in app APKs.
        create("api") {
            dimension = "letter"
            applicationIdSuffix = ".api"
            resValue("string", "app_name", "ClusterTune API Test")
            resValue("string", "app_letter", "API")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // The API probe uses the same public contract that client apps copy or depend on.
    "apiImplementation"(project(":api-contract"))
}
