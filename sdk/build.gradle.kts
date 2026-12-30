plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("com.vanniktech.maven.publish")
}

// Release version. The version sent to the backend is Constants.VERSION.
version = "0.1.0"

mavenPublishing {
    coordinates("com.mellowtel", "android-sdk", version.toString())
    publishToMavenCentral()
    // Signing is switched on by RELEASE_SIGNING_ENABLED in gradle.properties.

    pom {
        name.set("Mellowtel Android SDK")
        description.set("Lets Android apps earn by sharing a small part of the user's unused internet, with the user's consent.")
        inceptionYear.set("2026")
        url.set("https://github.com/mellowtel-inc/android-sdk")
        licenses {
            license {
                name.set("GNU Lesser General Public License v3.0")
                url.set("https://www.gnu.org/licenses/lgpl-3.0.txt")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("mellowtel")
                name.set("Mellowtel")
                url.set("https://www.mellow.tel")
            }
        }
        scm {
            url.set("https://github.com/mellowtel-inc/android-sdk")
            connection.set("scm:git:https://github.com/mellowtel-inc/android-sdk.git")
            developerConnection.set("scm:git:ssh://git@github.com/mellowtel-inc/android-sdk.git")
        }
    }
}

android {
    namespace = "com.mellowtel.sdk"
    compileSdk = 34

    buildFeatures { buildConfig = true }

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }

    sourceSets {
        getByName("main").java.srcDirs("src/main/kotlin")
        getByName("test").java.srcDirs("src/test/kotlin")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
