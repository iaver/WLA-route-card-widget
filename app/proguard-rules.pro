# kotlinx.serialization keeps its generated serializers via its own consumer rules.
# Keep our @Serializable models' companion serializers explicitly for safety.
-keepclassmembers @kotlinx.serialization.Serializable class app.routecardwidget.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.routecardwidget.**$$serializer { *; }
# Glance ActionCallback implementations are instantiated reflectively by class name.
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }

# Release builds log nothing (error messages can name hosts and addresses).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
