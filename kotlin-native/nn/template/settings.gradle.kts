pluginManagement {
    val local = java.util.Properties()
    file("nn.local.properties").takeIf { it.isFile }?.inputStream()?.use { local.load(it) }
    val checkout = providers.gradleProperty("kotlinNnCheckout").orNull
        ?: System.getenv("KOTLIN_NN_CHECKOUT") ?: local.getProperty("kotlinNnCheckout")
    val repo = providers.gradleProperty("nnRepository").orNull
        ?: System.getenv("KOTLIN_NN_REPOSITORY") ?: local.getProperty("nnRepository")
    if (!repo.isNullOrBlank()) {
        repositories {
            maven {
                name = "kotlinNn"
                url = uri(repo)
                if (providers.gradleProperty("kotlinNnUsername").isPresent)
                    credentials(org.gradle.api.credentials.PasswordCredentials::class)
            }
        }
    } else {
        require(!checkout.isNullOrBlank()) { "Set kotlinNnCheckout or nnRepository in nn.local.properties" }
        includeBuild(file(checkout).resolve("kotlin-native/nn"))
    }
    plugins {
        id("io.github.syriku.kotlin-nn") version providers.gradleProperty("kotlinNnVersion").get()
    }
}

rootProject.name = "game"
