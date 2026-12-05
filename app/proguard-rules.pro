# kotlinx.serialization keeps its generated serializers via its own consumer rules.
# Keep our @Serializable models' companion serializers explicitly for safety.
-keepclassmembers @kotlinx.serialization.Serializable class dev.hawl.routewidget.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.hawl.routewidget.**$$serializer { *; }
# Glance ActionCallback implementations are instantiated reflectively by class name.
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }
