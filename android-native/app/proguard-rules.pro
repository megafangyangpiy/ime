# 保持 librime_jni.so 通过 JNI 反射查找的最小桥接类不被混淆或裁剪
-keep class com.osfans.trime.core.** { *; }
-keepclassmembers class com.osfans.trime.core.** { *; }
