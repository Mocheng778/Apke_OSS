plugins {
    alias(libs.plugins.agp.lib)
}

android {
    namespace = "org.apkesu.stub"
}

dependencies {
    implementation(libs.androidx.annotation.jvm)
}
