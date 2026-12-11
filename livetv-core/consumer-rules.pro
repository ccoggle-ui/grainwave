# Tink 1.8.0 ships its own consumer ProGuard/R8 rules via META-INF/proguard
# in the tink-android jar, so consumers of :livetv-core need no additional
# rules for the pinned version. No -keep or -dontwarn rules are added here.
