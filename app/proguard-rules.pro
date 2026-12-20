# SmartProxy ProGuard / R8 Rules
-keep class com.smart.proxy.DotMatrixView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# ZXing QR Code encoder
-dontwarn com.google.zxing.**
-keep class com.google.zxing.qrcode.** { *; }
