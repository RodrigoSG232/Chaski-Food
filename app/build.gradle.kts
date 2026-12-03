import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.google.services)
}

// LOCAL es el laboratorio ficticio; CONECTADO requiere elegirlo expresamente al compilar Debug.
val chaskiFirebaseMode = providers.gradleProperty("chaskiFirebaseMode").orNull?.uppercase() ?: "LOCAL"
require(chaskiFirebaseMode in setOf("LOCAL", "CONECTADO")) { "chaskiFirebaseMode debe ser LOCAL o CONECTADO" }
val chaskiEmulatorHost = providers.gradleProperty("chaskiEmulatorHost").orNull ?: "10.0.2.2"
require(chaskiEmulatorHost in setOf("10.0.2.2", "127.0.0.1")) { "Host de Emulator no permitido" }
val chaskiConnectedProjectId = providers.gradleProperty("chaskiConnectedProjectId").orNull.orEmpty()
require(chaskiConnectedProjectId.isEmpty() || chaskiConnectedProjectId.matches(Regex("[a-z0-9-]{6,30}"))) {
    "Identificador de proyecto Firebase inválido"
}
val chaskiCheckoutApiBaseUrl = providers.gradleProperty("chaskiCheckoutApiBaseUrl").orNull
val chaskiProductionProjectId = "chaski-food-9adba"
val chaskiProductionApiBaseUrl = "https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/"
if (chaskiCheckoutApiBaseUrl != null && chaskiFirebaseMode == "CONECTADO") {
    require(chaskiConnectedProjectId == chaskiProductionProjectId &&
        chaskiCheckoutApiBaseUrl == chaskiProductionApiBaseUrl) {
        "Checkout CONECTADO requiere foodApi HTTPS y el proyecto Firebase autorizado"
    }
}

val releaseSigningPropertiesFile = rootProject.file("keystore.properties")
val releaseSigningProperties = Properties().apply {
    if (releaseSigningPropertiesFile.isFile) {
        releaseSigningPropertiesFile.inputStream().use(::load)
    }
}
val releaseSigningConfigured = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .all { !releaseSigningProperties.getProperty(it).isNullOrBlank() }

// Google Services prioriza src/debug/google-services.json sobre google-services.json.
// Validar el mismo archivo antes de generar recursos evita instalar LOCAL con Firebase real.
abstract class ValidateDebugFirebaseConfiguration : DefaultTask() {
    @get:Input abstract val mode: Property<String>
    @get:Input abstract val debugJsonPath: Property<String>
    @get:Input abstract val rootJsonPath: Property<String>

    @TaskAction
    fun validate() {
        val debugJson = File(debugJsonPath.get())
        val rootJson = File(rootJsonPath.get())
        val selected = listOf(debugJson, rootJson).firstOrNull { it.isFile }
            ?: throw GradleException(
                "Falta google-services.json para Debug. LOCAL: copia " +
                    "app/src/debug/google-services.demo.json a app/src/debug/google-services.json. " +
                    "CONECTADO: coloca allí el JSON legítimo de chaski-food-9adba. " +
                    "No se modifican archivos personales."
            )
        val parsed = try {
            JsonSlurper().parse(selected) as? Map<*, *>
        } catch (_: Exception) {
            null
        }
        val projectId = (parsed?.get("project_info") as? Map<*, *>)?.get("project_id") as? String
        val packages = (parsed?.get("client") as? List<*>)?.mapNotNull { client ->
            ((client as? Map<*, *>)?.get("client_info") as? Map<*, *>)
                ?.get("android_client_info")?.let { it as? Map<*, *> }
                ?.get("package_name") as? String
        }.orEmpty()
        val expectedProject = if (mode.get() == "LOCAL") "demo-chaski-hu15" else "chaski-food-9adba"
        if (projectId != expectedProject || "com.chaskifood.app" !in packages) {
            throw GradleException(
                "Configuración Firebase Debug incompatible en " +
                    "${if (selected == debugJson) "app/src/debug/google-services.json" else "app/google-services.json"}: " +
                    "${mode.get()} requiere el proyecto $expectedProject y el paquete com.chaskifood.app. " +
                    "LOCAL: usa la plantilla google-services.demo.json; CONECTADO: usa el JSON legítimo. " +
                    "Conserva una copia de tu archivo personal antes de alternar."
            )
        }
    }
}
val validateDebugFirebaseConfiguration = tasks.register<ValidateDebugFirebaseConfiguration>("validateDebugFirebaseConfiguration") {
    mode.set(chaskiFirebaseMode)
    debugJsonPath.set(layout.projectDirectory.file("src/debug/google-services.json").asFile.absolutePath)
    rootJsonPath.set(layout.projectDirectory.file("google-services.json").asFile.absolutePath)
}
tasks.matching { it.name == "preDebugBuild" || it.name == "processDebugGoogleServices" }
    .configureEach { dependsOn(validateDebugFirebaseConfiguration) }

abstract class ValidateReleaseConfiguration : DefaultTask() {
    @get:Input abstract val rootPath: Property<String>
    @get:Input abstract val releaseJsonPath: Property<String>
    @get:Input abstract val rootJsonPath: Property<String>
    @get:Input abstract val signingPropertiesPath: Property<String>

    @TaskAction
    fun validate() {
        val releaseJson = File(releaseJsonPath.get())
        val rootJson = File(rootJsonPath.get())
        val selectedJson = listOf(releaseJson, rootJson).firstOrNull { it.isFile }
            ?: throw GradleException(
                "Falta Firebase para Release. Coloca el google-services.json legítimo en " +
                    "app/google-services.json o app/src/release/google-services.json."
            )
        val parsed = try {
            JsonSlurper().parse(selectedJson) as? Map<*, *>
        } catch (_: Exception) {
            null
        }
        val projectId = (parsed?.get("project_info") as? Map<*, *>)?.get("project_id") as? String
        val packages = (parsed?.get("client") as? List<*>)?.mapNotNull { client ->
            ((client as? Map<*, *>)?.get("client_info") as? Map<*, *>)
                ?.get("android_client_info")?.let { it as? Map<*, *> }
                ?.get("package_name") as? String
        }.orEmpty()
        if (projectId != "chaski-food-9adba" || "com.chaskifood.app" !in packages) {
            throw GradleException(
                "Firebase Release debe usar chaski-food-9adba y el paquete com.chaskifood.app."
            )
        }

        val signingFile = File(signingPropertiesPath.get())
        if (!signingFile.isFile) {
            throw GradleException(
                "Falta keystore.properties. Copia keystore.properties.example, completa los datos " +
                    "de tu clave de subida y conserva ambos secretos fuera de Git."
            )
        }
        val signing = Properties().apply { signingFile.inputStream().use(::load) }
        val required = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
        val missing = required.filter { signing.getProperty(it).isNullOrBlank() }
        if (missing.isNotEmpty()) {
            throw GradleException("Faltan propiedades de firma Release: ${missing.joinToString()}.")
        }
        val keyStorePath = signing.getProperty("storeFile")
        val keyStore = File(keyStorePath).let { if (it.isAbsolute) it else File(rootPath.get(), keyStorePath) }
        if (!keyStore.isFile) {
            throw GradleException("No existe la clave de subida indicada por storeFile: $keyStorePath")
        }
    }
}
val validateReleaseConfiguration = tasks.register<ValidateReleaseConfiguration>("validateReleaseConfiguration") {
    rootPath.set(rootProject.layout.projectDirectory.asFile.absolutePath)
    releaseJsonPath.set(layout.projectDirectory.file("src/release/google-services.json").asFile.absolutePath)
    rootJsonPath.set(layout.projectDirectory.file("google-services.json").asFile.absolutePath)
    signingPropertiesPath.set(releaseSigningPropertiesFile.absolutePath)
}
tasks.matching { it.name == "preReleaseBuild" || it.name == "processReleaseGoogleServices" }
    .configureEach { dependsOn(validateReleaseConfiguration) }

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

android {
    namespace = "com.chaskifood.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.chaskifood.app"
        minSdk = 24
        targetSdk = 37
        versionCode = 5
        versionName = "1.3.0-e6"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Configurar una URL HTTPS real antes de distribuir Release.
        buildConfigField("String", "API_BASE_URL", "\"https://unconfigured.invalid/\"")
        buildConfigField("String", "ELIGIBILITY_API_BASE_URL", "\"https://unconfigured.invalid/\"")
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = rootProject.file(releaseSigningProperties.getProperty("storeFile"))
                storePassword = releaseSigningProperties.getProperty("storePassword")
                keyAlias = releaseSigningProperties.getProperty("keyAlias")
                keyPassword = releaseSigningProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("String", "FIREBASE_MODE", "\"$chaskiFirebaseMode\"")
            buildConfigField("String", "EMULATOR_HOST",
                "\"${if (chaskiFirebaseMode == "LOCAL") chaskiEmulatorHost else ""}\"")
            buildConfigField("String", "CONNECTED_FIREBASE_PROJECT_ID", "\"$chaskiConnectedProjectId\"")
            if (chaskiFirebaseMode == "LOCAL") {
                buildConfigField("String", "API_BASE_URL", "\"http://$chaskiEmulatorHost:3000/api/v1/\"")
                buildConfigField("String", "ELIGIBILITY_API_BASE_URL",
                    "\"http://$chaskiEmulatorHost:5001/demo-chaski-hu15/southamerica-west1/foodApi/api/v1/\"")
            } else {
                buildConfigField("String", "ELIGIBILITY_API_BASE_URL",
                    "\"${chaskiCheckoutApiBaseUrl ?: "https://unconfigured.invalid/"}\"")
            }
        }
        release {
            buildConfigField("String", "FIREBASE_MODE", "\"CONECTADO\"")
            buildConfigField("String", "EMULATOR_HOST", "\"\"")
            buildConfigField("String", "CONNECTED_FIREBASE_PROJECT_ID", "\"$chaskiProductionProjectId\"")
            buildConfigField("String", "API_BASE_URL", "\"$chaskiProductionApiBaseUrl\"")
            buildConfigField("String", "ELIGIBILITY_API_BASE_URL", "\"$chaskiProductionApiBaseUrl\"")
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets {
        getByName("androidTest").assets.directories.add("$projectDir/schemas")
    }
}

dependencies {
    // Core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.maplibre.android)
    implementation(libs.coil.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation("com.github.PhilJay.MPAndroidChart:MPChartCompose:v4.0.1")
    implementation(libs.vico.compose.m3)
    implementation(libs.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    testImplementation(libs.work.testing)
    androidTestImplementation(libs.work.testing)

    // Lifecycle
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    // Navigation
    implementation(libs.androidx.navigation.compose)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // Network
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // Firebase & Auth
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.storage)
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.functions)
    implementation(libs.credentials)
    implementation(libs.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.play.services.auth)

    // Tests
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.room.testing)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
