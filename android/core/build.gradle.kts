plugins { alias(libs.plugins.kotlin.jvm) }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(libs.coroutines.core)
    implementation(libs.snakeyaml)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(kotlin("test"))
}

tasks.test { useJUnit() }
