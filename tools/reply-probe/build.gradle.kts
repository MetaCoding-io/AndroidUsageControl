// Test-only app that posts MessagingStyle notifications with a RemoteInput reply, so
// Doorman's mirror reply forwarding can be checked on a device without third-party apps.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.usagecontrol.replyprobe"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.usagecontrol.replyprobe"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
}
