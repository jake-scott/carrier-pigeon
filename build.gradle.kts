// The Android Gradle plugin brings libraries with known vulnerabilities onto
// the build's classpath: Bouncy Castle 1.80.2 (GHSA-9pwp-9qqc-pr26,
// GHSA-qp49-qgx5-5m26, fixed in 1.85) and Guava 33.4.0 (GHSA-xxph-c9ww-hj94,
// fixed in 33.7.2). They run at build time only; nothing of them ends up in
// the app. Raise them until AGP does.
buildscript {
    dependencies {
        constraints {
            classpath(libs.bouncycastle.bcprov)
            classpath(libs.bouncycastle.bcpkix)
            classpath(libs.bouncycastle.bcutil)
            classpath(libs.guava)
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
