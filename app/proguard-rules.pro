# R8 rules for the release build. Libraries ship their own consumer rules (Room keeps its
# generated *_Impl classes, Compose and AndroidX theirs); only what they miss goes here.

# SQLCipher: its native library calls back into these classes through JNI by name.
-keep class net.zetetic.database.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# Stack traces stay readable with the mapping file; keep line numbers in them.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
