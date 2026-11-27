# Eado Plus Cockpit Launcher (Android 13 / 14 / 15)

## 1. فتح المشروع وبناء ملف APK في Android Studio
1. افتح برنامج **Android Studio** واختر **Open** ثم حدد مجلد `EadoPlusCockpitLauncher`.
2. انتظر حتى ينتهي Gradle من تحميل مكتبة `MapLibre Native` وأدوات البناء.
3. (اختياري) لاستبدال رسمة السيارة بصورتك المفرغة الخاصة: ضع ملف `ic_eado_car.png` داخل المسار:
   `app/src/main/res/drawable/ic_eado_car.png` (واحذف `ic_eado_car.xml`).
4. من القائمة العلوية اختر:
   **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**
5. ستجد ملف التثبيت جاهزاً في:
   `app/build/outputs/apk/debug/app-debug.apk`

## 2. التثبيت على جهاز Carlinkit وتشغيل الخريطة الأوفلاين
1. انقل ملف `app-debug.apk` إلى جهاز الكارلينكت وثبّته.
2. افتح التطبيق مرة واحدة لمنحه صلاحية الموقع الجغرافي (`GPS`) ولينشئ مجلد الملفات الخاص به.
3. ضع ملف خريطة السعودية/الرياض والقصيم الأوفلاين بصيغة `.mbtiles` باسم `saudi_offline.mbtiles` داخل المسار:
   `/Android/data/com.custom.eado.cockpit/files/saudi_offline.mbtiles`
4. من إعدادات نظام الكارلينكت، عيّن **Eado Plus Cockpit** كتطبيق الشاشة الرئيسية الافتراضي (**Default Home App**)، وأبقِ **الزر العائم (Floating Ball)** مفعّلاً كمرجع سريع للرجوع في وضع ملء الشاشة الكامل.
