# Room, Media3 и Coil поставляют свои правила. Здесь — только наше.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# NewPipeExtractor: Rhino (JS-движок для расшифровки подписи) и nanojson используют рефлексию
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class com.grack.nanojson.** { *; }
-dontwarn org.mozilla.javascript.tools.**
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.**

# youtubedl-android (yt-dlp): Jackson разбирает JSON в эти классы через рефлексию
-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.databind.ext.**
-dontwarn org.apache.commons.compress.**

# yt-dlp (youtubedl-android) при первом запуске распаковывает Python через commons-compress, а тот создаёт классы
# дополнительных полей ZIP через Class.newInstance(). Без этих правил R8 убирает их конструкторы, распаковка падает
# («yt-dlp init: a31» — a31 = ExtraFieldUtils), и yt-dlp не работает: ни запасной способ получения звука, ни обновление.
# Проверяется задачей checkReleaseKeeps после каждой сборки release.
-keep class org.apache.commons.compress.archivers.zip.** { *; }
-keep class * implements org.apache.commons.compress.archivers.zip.ZipExtraField { <init>(); }
-keep class org.apache.commons.io.** { *; }
