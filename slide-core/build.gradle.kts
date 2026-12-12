plugins {
    `java-library`
    id("com.vanniktech.maven.publish")
}

tasks.withType<JavaCompile> { options.release.set(8); options.encoding = "UTF-8" }
tasks.withType<Javadoc> { (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:none", "-quiet") }

dependencies {
    // org.json is excluded: Android ships its own, the desktop module adds the JVM one.
    api("io.socket:socket.io-client:2.1.0") { exclude(group = "org.json", module = "json") }
    compileOnly("org.json:json:20240303")
}

mavenPublishing {
    publishToMavenCentral()
    if (providers.gradleProperty("signing.gnupg.keyName").isPresent) signAllPublications()
    coordinates("ng.com.slide", "slide-core", version.toString())
    pom {
        name.set("Slide Core")
        description.set("Platform-neutral client for Slide (slide.com.ng) audio/video meetings: signaling, chat, files, host controls, AI notes.")
        url.set("https://slide.com.ng")
        licenses { license { name.set("The Apache License, Version 2.0"); url.set("https://www.apache.org/licenses/LICENSE-2.0.txt") } }
        developers { developer { id.set("slide"); name.set("Slide"); url.set("https://slide.com.ng") } }
        scm { url.set("https://github.com/slideng/slide-sdk"); connection.set("scm:git:https://github.com/slideng/slide-sdk.git") }
    }
}



plugins.withId("signing") { extensions.configure<org.gradle.plugins.signing.SigningExtension>("signing") { useGpgCmd() } }
