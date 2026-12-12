# 송출 부품은 JNI(네이티브)에서 자바 클래스를 이름으로 찾으므로 그대로 둠
-keep class com.pedro.** { *; }
-keep class io.github.thibaultbee.srtdroid.** { *; }
-keep class com.herohan.** { *; }
-keep class com.serenegiant.** { *; }
-keep class com.jiangdg.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-dontwarn com.pedro.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
