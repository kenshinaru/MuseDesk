# kotlinx-serialization: model data dipertahankan
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class app.musedesk.data.** {
    *** Companion;
}
-keepclasseswithmembers class app.musedesk.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.musedesk.data.**$$serializer { *; }
-keep class app.musedesk.data.** { *; }

# Widget provider direferensikan dari manifest
-keep class app.musedesk.QuickAskWidget { *; }
-keep class app.musedesk.MainActivity { *; }
-keep class app.musedesk.DeskApp { *; }
