# SQLCipher for Android 通过 JNI 调用原生库，保留其全部类与 native 方法。
-keep class net.zetetic.database.** { *; }
# SILK 语音解码库通过 JNI 按类名/方法名调用原生实现，保留全部符号。
-keep class xyz.xxin.silkdecoder.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
