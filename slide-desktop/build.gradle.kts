plugins {
    `java-library`
    id("com.vanniktech.maven.publish")
}

tasks.withType<JavaCompile> { options.release.set(11); options.encoding = "UTF-8" }
tasks.withType<Javadoc> { (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:none", "-quiet") }

dependencies {
    api(project(":slide-core"))
    api("org.json:json:20240303")
    api("dev.onvoid.webrtc:webrtc-java:0.8.0")
}

mavenPublishing {
    publishToMavenCentral()
    if (providers.gradleProperty("signing.gnupg.keyName").isPresent) signAllPublications()
    coordinates("ng.com.slide", "slide-desktop", version.toString())
    pom {
        name.set("Slide Desktop (Swing/JVM)")
        description.set("Slide client for Java Swing / desktop JVM apps (Windows, macOS, Linux) built on webrtc-java.")
        url.set("https://slide.com.ng")
        licenses { license { name.set("The Apache License, Version 2.0"); url.set("https://www.apache.org/licenses/LICENSE-2.0.txt") } }
        developers { developer { id.set("slide"); name.set("Slide"); url.set("https://slide.com.ng") } }
        scm { url.set("https://github.com/slideng/slide-sdk"); connection.set("scm:git:https://github.com/slideng/slide-sdk.git") }
    }
}



plugins.withId("signing") { extensions.configure<org.gradle.plugins.signing.SigningExtension>("signing") { useGpgCmd() } }
