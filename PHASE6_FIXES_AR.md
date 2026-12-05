# AlphaFlix v17 — إصلاحات التشغيل (Phase 6 fixes)

## ما تم تغييره
- PlayerActivity يحفظ موضع التشغيل محلياً ويزامنه دورياً مع Supabase عند وجود جلسة صالحة.
- يسترجع موضع الحلقة من watch_history قبل بدء البث ويقارن مع الموضع المحلي.
- حفظ السجل السحابي يستعمل user_id المستخرج من JWT وprofile_id المحلي (UUID).
- تنزيلات Android الأصلية عبر DownloadManager للروابط المباشرة القابلة للتنزيل، مع إشعار النظام.
- HLS/M3U8 غير مدعوم كتنزيل ملف واحد عبر DownloadManager؛ يلزم Media3 DownloadService + HLS offline module ومصدر يدعم حفظ المقاطع.
- إصلاح احتفاظ قائمة حلقات الموسم بنسخة مستقلة في واجهة الويب.
- تحسين تصحيح انحراف Watch Party مع احتساب زمن إرسال الحالة وتجنب seek متكرر على jitter صغير.
- إضافة تعريفات Leanback optional وLEANBACK_LAUNCHER لأجهزة Android TV.
- إضافة worker/wrangler-room.toml لأن room-relay.js Worker منفصل عن API worker.

## إعداد Supabase
يجب تشغيل `supabase/001_v17_schema.sql` في SQL Editor. سياسة RLS في الجدول watch_history يجب أن تسمح للمستخدم الحالي فقط.

## إعداد Cloudflare للغرف
انشر Worker منفصلاً من مجلد worker باستخدام:
`wrangler deploy --config wrangler-room.toml`
ثم ضع رابط `alphaflix-v17-rooms...workers.dev` في ROOM_RELAY_URL داخل gradle.properties.
لا تضع رابط API worker نفسه إلا إذا أضفت مسارات الغرف إليه صراحة.

## حدود معلنة
- تنزيل MP4 مباشر فقط؛ HLS/M3U8 يحتاج تنفيذ Media3 offline downloads.
- Watch Party ما زال يعتمد على Worker relay. room-relay.js يستخدم ذاكرة isolate؛ يلزم Durable Objects أو KV حتى تبقى الغرف مستقرة عبر عدة isolates وإعادة تشغيل Worker.
- Auto Next في Kotlin يدعم next_realid/next_title/next_ep الممررة عبر AlphaBridge.openPlayerWithOptions. واجهة الويب تدير قائمة الموسم الحالية؛ الانتقال الآلي بين المواسم يحتاج جلب الموسم التالي من API.
- لم يتم تنفيذ بناء APK في هذه البيئة لعدم وجود gradle-wrapper.jar وAndroid SDK. يلزم Sync/Build على Android Studio قبل اعتماد Release.
