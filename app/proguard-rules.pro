# ── Glowpath R8 / ProGuard rules ──────────────────────────────────────────

# Читаемые стектрейсы при крашах и ЧИТАЕМЫЙ журнал (captureOrigin):
# без этих атрибутов R8 затирал бы имена файлов и номера строк.
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*

# РЕАЛЬНЫЕ имена классов/методов в журнале. Зачем: AppLogger.captureOrigin()
# берёт метод-источник из стека и ФИЛЬТРУЕТ собственные кадры по имени класса
# com.musicplayer.data.log.AppLogger. В обфусцированной сборке класс становился
# «e», фильтр не срабатывал, и все записи журнала показывали e.c(SourceFile:2) —
# вместо «какой метод за что отвечал» (прямое требование пользователя).
# keepnames = keep,allowshrinking: имена сохраняются, неиспользуемый код
# по-прежнему удаляется. Безопасно для сборки.
-keepnames class com.musicplayer.** { *; }

# NanoHTTPD (локальный сервер now-playing для Hikka/ExteraGram)
-keep class fi.iki.elonen.** { *; }
-dontwarn fi.iki.elonen.**

# Jsoup ссылается на необязательные аннотации/библиотеки
-dontwarn org.jspecify.annotations.**
-dontwarn javax.annotation.**
-dontwarn com.google.re2j.**

# Lottie / Coil / OkHttp / Okio — свои consumer-rules подхватываются автоматически,
# здесь только подавляем предупреждения об опциональных зависимостях
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Material Color Utilities (HCT) лежит в исходниках проекта и вызывается статически
-keep class com.google.material.color.** { *; }
