# مساعدي الذكي — مشروع Android جاهز لبناء APK (Kotlin + OkHttp)

هذا المشروع يحوّل نفس منطق الملفين `metaai_client.py` و`ig_genai.py` إلى تطبيق Android أصلي بواجهة عربية (RTL) بوضع داكن/فاتح، وتشفير للتوكنات والكوكيز باستخدام **Android Keystore (AES-256-GCM)**.

---

## أولاً: استخراج ملف APK بدون Android Studio (عبر GitHub Actions)

1. فك ضغط ملف `MetaAIChat-Android.zip` على جهازك.
2. أنشئ مستودعاً جديداً (**Repository**) على GitHub (يُفضّل اختيار **Private**).
3. ارفع **محتويات** مجلد `MetaAIChat-Android/` إلى جذر المستودع على فرع `main`، وتأكد من وجود المجلد المخفي:
   - `.github/workflows/build-apk.yml`
   - `settings.gradle.kts`
   - `build.gradle.kts`
   - `gradle.properties`
   - مجلد `app/`
4. افتح تبويب **Actions** في المستودع؛ سيبدأ البناء تلقائياً (أو اضغط **Build Android APK → Run workflow**).
5. بعد انتهاء البناء (حوالي 2–4 دقائق)، اضغط على المهمة المكتملة وانزل إلى قسم **Artifacts** لتحميل `MetaAIChat-debug-apk`.
6. فك ضغط الملف المحمّل وستجد **`app-debug.apk`** — انقله لهاتفك وثبّته (فعّل التثبيت من مصادر غير معروفة عند الطلب).

*(ملاحظة: يمكن أيضاً رفع الملفات عبر Git من الطرفية حتى لا تضيع الملفات المخفية مثل `.github`:)*
```bash
cd MetaAIChat-Android
git init
git branch -M main
git add .
git commit -m "Initial Android project"
git remote add origin https://github.com/<USERNAME>/<REPO>.git
git push -u origin main
```

---

## ثانياً: البناء محلياً عبر Android Studio (بديل)

1. افتح مجلد `MetaAIChat-Android` في Android Studio.
2. انتظر اكتمال **Gradle Sync** (يتطلب JDK 17 وAndroid SDK 34).
3. من القائمة العلوية: **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
4. ستجد الملف الناتج في:
   `app/build/outputs/apk/debug/app-debug.apk`

---

## ثالثاً: إعداد الاتصال داخل التطبيق (بعد التثبيت)

1. **لمسار Meta AI:**
   - سجّل دخولك في `www.meta.ai` من المتصفح، افتح DevTools (`F12 → Network`)، فلتر `login` أو `proton` وانسخ `frl_access_token` من رأس `Authorization: Bearer ...` أو جسم الطلب.
   - ألصقه داخل إعدادات التطبيق واضغط **دخول (3 خطوات)**.
   - إذا انتهت جلسة الويب (`ecto_1_sess`) لاحقاً، اضغط **تجديد ecto1** فقط.
2. **لمسار Instagram:**
   - اختر وضع `Instagram (ig_genai)` من الإعدادات.
   - أدخل `sessionid` و`csrftoken` من كوكيز `instagram.com`.
3. **إعداد طلب GraphQL:**
   - افتح المحادثة في المتصفح (`F12 → Network → graphql`) وأرسل رسالة تجربة.
   - انسخ رقم `doc_id` وهيكل `variables` وأبدل نص الرسالة بالمتغير `{{PROMPT}}`.
   - إن ظهر رد دون استخراج النص تلقائياً، اضغط **عرض الرد الخام** أسفل الرسالة وضع مسار الحقل في `response_path` (مثل `data.node.text`).

---

## ملاحظات تقنية وأمنية

- **الأمان:** جميع التوكنات والكوكيز مشفّرة محلياً عبر Android Keystore ولا تُنسخ احتياطياً إلى السحابة (`allowBackup="false"`). لا تشارك هذه القيم ولا تضعها في كود عام.
- **البروكسي:** يدعم التطبيق `http://host:port` و`http://user:pass@host:port` و`socks5://host:port` (بدون مصادقة SOCKS5).
- **حدود الجلسات غير الرسمية:** قد يتغير رقم `doc_id` من طرف Meta أو يظهر `HTTP 429` عند تجاوز حد الطلبات.
