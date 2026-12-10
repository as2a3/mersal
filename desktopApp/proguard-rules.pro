# Rules for the minified release build (createReleaseDistributable, packageRelease*).

# BouncyCastle builds the device's TLS certificate. It looks up some classes by name at run time,
# so keep it whole rather than let shrinking drop what it reaches by reflection. Its jars are
# signed: build.gradle.kts strips those signatures after ProGuard, which rewrites the classes.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
