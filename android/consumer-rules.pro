# Keep rules applied to the consuming app's R8 run (consumerProguardFiles in
# build.gradle), so an app built with minifyEnabled true needs no rules of its
# own for this SDK.

# The bridge. Nitro's C++ side finds HybridAcousticConnectRN by its JNI name and
# calls its no-arg constructor (nitrogen/generated/android/AcousticConnectRNOnLoad.cpp);
# nothing in Java code instantiates it, so without this R8 removes the class and
# the app fails with ClassNotFoundException. The whole package is kept rather
# than that one class: every override of the spec is called from C++ by name,
# and the package is small.
-keep class com.acousticconnectrn.** { *; }

# Nitro-generated spec, structs and variants, constructed and called from C++.
# Not every one carries @Keep or @DoNotStrip, so the package is kept here.
-keep class com.margelo.nitro.acousticconnectrn.** { *; }

# Connect Android SDK. Every connect, eocore and tealeaf AAR the bridge accepts
# (acousticSupportedRange in build.gradle) was published without consumer
# rules, and a published AAR never changes, so the bridge carries them until
# its floor is raised past the first AAR that ships its own. With only the
# bridge kept, a minified app runs out of memory at startup inside EOCore's
# error logging. Whole packages are kept, so R8 does not shrink the SDK; the
# narrower set is the SDK's to define in its own rules.
-keep class com.acoustic.connect.android.** { *; }
-keep class com.tl.** { *; }
-keep class com.ibm.eo.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
