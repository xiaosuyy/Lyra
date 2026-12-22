plugins {
    id("com.android.application") version "9.5.3" apply false
    id("com.android.library") version "9.5.3" apply false
    id("com.android.test") version "9.5.3" apply false
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("androidx.baselineprofile") version "1.6.0-alpha04" apply false
}

// Dependency locking / verification (intentionally NOT enabled yet):
// enabling lockAllConfigurations() or verification-metadata without the
// generated files committed makes every build fail. To adopt:
//   1. ./gradlew dependencies --write-locks        (writes gradle.lockfile per project)
//   2. ./gradlew --write-verification-metadata sha256 assembleDebug
//   3. review + commit android/**/gradle.lockfile and
//      android/gradle/verification-metadata.xml, then add:
//        allprojects { dependencyLocking { lockAllConfigurations() } }
//      and re-run step 1/2 whenever dependencies change (Dependabot PRs).
