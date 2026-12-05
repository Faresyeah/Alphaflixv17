# AlphaFlix v17 — سجل التنفيذ والحالة

## الملخص الصريح

هذه جولة إصلاح مصدرية لمشروع Android/Kotlin وWebView وMedia3 وSupabase وCloudflare Workers وFirebase. أُضيفت إصلاحات لمزامنة الحسابات والحذف، وتسليم روابط الإشعارات، والمشغل، وWatch Party، وWorker، وGitHub Actions. **لم يُبنَ APK في هذه الجولة، ولم تُنشر خدمات خارجية، ولم تُختبر الوظائف على جهاز فعلي.** تشغيل Gradle Wrapper نفسه والفحوص الساكنة لا يثبتان أن تطبيق Android يُجمّع أو أن الخدمات تعمل.

## الإصلاحات المنفذة في المصدر

1. **عزل بيانات الحساب محلياً:** تفضيلات وProfiles كل حساب Supabase تُحفظ في مساحة SharedPreferences مشتقة من معرّف المستخدم؛ بيانات الضيف تبقى في مساحة التخزين القديمة. هذا يقلل تسرّب الملف المحلي بين الحسابات على الجهاز نفسه، ولا يرفع PIN أو كل الإعدادات إلى السحابة.
2. **استعادة الحساب والمزامنة:** بقيت مزامنة Profiles وFavorites وتقدم Continue Watching وفق timestamps وsoft-delete tombstones. عند نجاح تسجيل الدخول وفشل استعادة Profiles السحابية، لا يفتح التطبيق بملف بديل تلقائياً؛ تظهر رسالة تطلب إعادة المحاولة لتجنب الكتابة فوق حالة الحساب ببيانات محلية فارغة.
3. **الحذف والمفضلة والتقدم:** حذف المفضلة يرسل tombstone حتى لو لم يكن لها صف سابق في السحابة، وأضيف `deleteProgress()` للتقدم. رد المزامنة يعيد tombstones النهائية لتقدم المشاهدة كي تحذف الواجهة عناصر Continue Watching المحذوفة بعد مزامنة ناجحة. `PlayerActivity` يحذف التقدم السحابي عند اكتمال المحتوى.
4. **الجلسات وتسجيل الخروج:** أضيف مسار sign-out يمسح الجلسة المحلية حتى إذا تعذر إبطالها عن بعد، وربط الخروج الأصلي بواجهة تسجيل الدخول. يبقى التحقق من refresh/re-auth وإدارة الحساب الحقيقي بحاجة إلى اختبار Supabase.
5. **روابط الإشعارات:** تمرر `MainActivity` بيانات التنبيه إلى LoginActivity إذا لم توجد جلسة، وتحافظ LoginActivity عليها عند العودة. يحتفظ WebView بالرابط إلى أن تكتمل الصفحة ويفيد JavaScript بأنه استدعى فتح المحتوى؛ أضيفت محاولات إعادة محدودة. هذا إصلاح مصدر، وليس تحققاً من إشعار فعلي في حالات التطبيق المغلق أو PIN على جهاز.
6. **المشغل:** يمرر نوع المحتوى وAuto Next، ويُحذف التقدم عند اكتمال المشاهدة. لا تُزامن عناصر `offline:`، ولا تُلغى مهام الحفظ الموضوعة في الطابور عند الإغلاق، ويُمرر معرف الحلقة التالية حيث توفره الواجهة. هذه التغييرات لم تُختبر مع Media3 على جهاز؛ HLS Offline واختيار مصادر ترجمة موثوقة لا يزالان غير منفذين.
7. **Watch Party:** اعتماد عضوية الغرفة يرسل في ترويسة Bearer بدلاً من query string. عولج تحديث دور العضو، ورسائل إعادة الاتصال، واسم Worker في رسالة الخطأ. صُحح `Toast` داخل Runnable لاستخدام `this@RoomActivity` لتفادي تمرير كائن Runnable كمصدر Context.
8. **إشعارات Worker:** يجلب `worker/src/index.js` توكنات الأجهزة عبر صفحات مرتبة بحد 500 صف، ويجمع الصفحات قبل تعطيل التوكنات غير الصالحة كي لا يتغير offset أثناء القراءة بسبب التعديلات التي ينفذها Worker نفسه.
9. **Home وKids:** إصلاح استبعاد عناصر Continue Watching ذات tombstones بعد نجاح المزامنة، تثبيت تنبيه Kids أعلى Home، وتحسين تسمية «الأكثر مشاهدة» واسترجاع genres من metadata عندما تكون القائمة المحلية فارغة. يظل Kids Mode ترشيحاً محلياً يعتمد على metadata/الكلمات وليس قاعدة تصنيف عائلية موثوقة أو ضماناً أمنياً.
10. **Gradle Wrapper وGitHub Actions:** أضيفت `gradlew` و`gradlew.bat` و`gradle/wrapper/gradle-wrapper.jar` من Gradle الرسمي 8.2 مع الحفاظ على `gradle-wrapper.properties`. يتحقق GitHub Actions من JavaScript وWorker/XML ويشغل اختبار Durable Object ثم يبني Debug عبر `./gradlew`. Release صار يدوياً فقط عبر `workflow_dispatch`: الخيار `signed` يرفض المتابعة دون أسرار التوقيع الأربعة؛ والخيار `unsigned` متاح فقط باختيار صريح كأثر اختبار غير صالح لتوزيع المتجر. البناء الافتراضي لا ينشئ Release.

## الفحوص المنفذة في هذه الحالة

- اكتمل `./gradlew --version` باستخدام Wrapper Gradle 8.2 بعد تنزيل التوزيعة الرسمية؛ هذا يثبت أن السكربت والـJAR يعملان للوصول إلى Gradle، **ولا يثبت تجميع Android**.
- نجح `node --check` لكلتا كتلتي JavaScript المضمنتين في `index.html`.
- نجح `node --input-type=module --check` لكل من `worker/src/index.js` و`worker/room-durable.js`.
- نجح `node worker/test-room-relay.mjs`: `Durable Object room relay integration tests passed.` الاختبار محلي باستخدام محاكاة لتخزين Durable Object.
- نجح `node worker/test-device-token-pagination.mjs`: تحقق من جلب 501 توكن عبر صفحتين مرتبتين (500 ثم بقية الصفوف) باستخدام محاكاة HTTP محلية.
- نجح تحليل 14 ملف Android XML باستخدام Python `ElementTree`، وتحليل YAML الخاص بـGitHub Actions باستخدام PyYAML في بيئة الفحص.
- أظهرت المراجعة الساكنة ملاحظتين مؤكدتين في تدفق الحساب/الإشعارات؛ عولجتا: سباق إرسال deep link قبل جاهزية WebView، وفتح التطبيق بملف بديل بعد فشل استعادة الملفات السحابية.
- لم تُجرَ ترجمة Kotlin/Android Gradle، ولم يُشغّل GitHub Actions.

## ما لا يزال غير مكتمل أو يحتاج إعداداً خارجياً

- **Android build والتوقيع:** لا يتوفر Android SDK/`sdkmanager` أو JDK 17 في بيئة Sandbox الحالية؛ الموجود Java 21 فقط. إعداد `armeabi-v7a` و`arm64-v8a` لا يثبت بناء APK أو تشغيله على أجهزة 32/64-bit. أسرار توقيع Release غير متاحة هنا.
- **Supabase:** اضبط `SUPABASE_URL` و`SUPABASE_ANON_KEY`، فعّل Auth، وطبّق ملفات SQL بالترتيب: `supabase/001_v17_schema.sql` ثم `supabase/migrations/002_phase7_sync_hardening.sql` ثم `supabase/migrations/003_favorite_sync_tombstones.sql`. لا يوجد اختبار حي لتسجيل الدخول، استعادة الحساب، RLS، تعارض الأجهزة، حذف الحساب أو استعادة كلمة المرور. سجل المشاهدة المعروض يعتمد جزئياً على Continue Watching ولا يمثل سجل أحداث كاملاً.
- **Firebase/FCM:** ملف `app/google-services.json` إعداد عميل ويتضمن `com.alphaflix.app`؛ لا يثبت تسجيل التوكن أو إرسال إشعار. يلزم إعداد Firebase، إذن إشعارات، اعتماد إرسال محفوظ في بيئة Worker، تكوين feed/Cron، واختبار على جهاز حقيقي. لا تضع Firebase private key أو service-role أو مفاتيح Worker داخل APK أو Git.
- **Cloudflare/Watch Party:** يلزم نشر Worker وربط Durable Object/SQLite وتطبيق إعدادات ومigrations حسب `worker/wrangler-room.toml`، ثم ضبط `ROOM_RELAY_URL` وإجراء اختبار اتصال بين أجهزة. نجاح محاكاة Node لا يثبت النشر أو التزامن في الثانية أو سلوك الشبكة الضعيفة.
- **المشغل والتنزيلات:** يلزم اختبار Media3/Auto Next/PiP/استئناف التشغيل/الترجمة على أجهزة فعلية. التنزيلات المباشرة تستخدم Android DownloadManager؛ HLS/m3u8 وتنزيل الترجمات والتحكم المضمون في pause/resume غير مدعومة.
- **التوصيات وKids:** التوصيات heuristic تعتمد على metadata المتاحة. لا يوجد Top 10 مستقل موثوق ولا تصنيف عمري مرجعي أو منع آمن لكل محتوى غير مصنف.

## إعداد GitHub Actions

في المستودع، يمكن ضبط Variables التالية حسب الحاجة: `ROOM_RELAY_URL`, `SUPABASE_URL`, `SUPABASE_ANON_KEY`, `CLOUDFLARE_API_URL`. بناء Debug يعمل تلقائياً على push وpull request بعد توفر JDK 17 وAndroid SDK 34 على GitHub runner. لطلب Release، شغّل `Build AlphaFlix APKs` يدوياً واختر `signed` أو `unsigned`. خيار `signed` يتطلب Secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. أما `unsigned` فهو للاختبار فقط ولا يصلح للنشر في Play Store.

نجاح GitHub Actions مستقبلاً سيثبت فقط الفحوص وتجميع APKs التي تنفذها المهمة في ذلك الالتزام؛ لن يثبت نشر Supabase/Firebase/Cloudflare ولا سلوك التطبيق على الهاتف.
