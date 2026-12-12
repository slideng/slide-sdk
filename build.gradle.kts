plugins {
    id("com.android.library") apply false
    id("com.vanniktech.maven.publish") apply false
}

allprojects {
    group = "ng.com.slide"
    version = providers.gradleProperty("VERSION_NAME").get()
}
