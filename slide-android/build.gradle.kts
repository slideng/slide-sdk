plugins {
    id("com.android.library")
    id("com.vanniktech.maven.publish")
}

android {
    namespace = "ng.com.slide.android"
    compileSdk = 34
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
}

dependencies {
    api(project(":slide-core"))
    api("io.getstream:stream-webrtc-android:1.3.8")
}

mavenPublishing {
    publishToMavenCentral()
    if (providers.gradleProperty("signing.gnupg.keyName").isPresent) signAllPublications()
    coordinates("ng.com.slide", "slide-android", version.toString())
    pom {
        name.set("Slide Android")
        description.set("Slide client for native Android apps built on libwebrtc (AAR).")
        url.set("https://slide.com.ng")
        licenses { license { name.set("The Apache License, Version 2.0"); url.set("https://www.apache.org/licenses/LICENSE-2.0.txt") } }
        developers { developer { id.set("slide"); name.set("Slide"); url.set("https://slide.com.ng") } }
        scm { url.set("https://github.com/slideng/slide-sdk"); connection.set("scm:git:https://github.com/slideng/slide-sdk.git") }
    }
}



plugins.withId("signing") { extensions.configure<org.gradle.plugins.signing.SigningExtension>("signing") { useGpgCmd() } }
