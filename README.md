# كاشف الصفحة — PageInspector

**أداة مبرمج أندرويد: اسم التطبيق والحزمة والصفحة (Activity) الحالية، عائمة فوق أي تطبيق**
**An Android developer tool: current app, package and Activity, floating over any app**

زر دائري صغير ملتصق بالحافة؛ ضغطة تفتح لوحة مدمجة أول زر فيها
«✕ إخفاء»، واختفاء تلقائي بعد خمول قابل للضبط. كل سطر قابل للنسخ.

A small round edge button; a tap opens a compact panel whose first button
is "✕ Hide", with adjustable auto-hide. Every line is copyable.

## ⚠️ تصريح الخصوصية / Privacy declaration

- **النصوص التي تكتبها لا تُسجَّل أبدًا، وكلمات المرور مخفية دائمًا.**
  الأداة ترصد أسماء الصفحات والأزرار (resource-id) فقط، لا محتوى
  الحقول.
- **Text you type is never recorded, and passwords are always masked.**
  The tool observes page and button names (resource-id) only, never field
  contents.
- **كل البيانات محلية على هاتفك**: لا خادم ولا إعلانات ولا تتبع،
  وصلاحية `INTERNET` موجودة فقط لاتصال ADB بهاتفك أنت (انظر أدناه) —
  حتى الاتصال المحلي 127.0.0.1 يحتاجها في أندرويد.
- **All data stays on your phone**: no server, ads or tracking. The
  `INTERNET` permission exists only for the ADB connection to your own
  phone (below) — even loopback 127.0.0.1 needs it on Android.
- **عميل ADB يتصل بهاتفك أنت فقط**: العنوان الافتراضي 127.0.0.1:5555
  (adbd جهازك نفسه) وقابل للتعديل لعنوان تؤكده أنت. أول اتصال يطلب قبول
  بصمة RSA على شاشة الجهاز — قبولك هو موافقة المالك. لا يُرسل شيء لأي
  وجهة أخرى، ولا تنصّت على أوامر تطبيقات أخرى الداخلية.
- **The ADB client connects only to your own phone**: default
  127.0.0.1:5555 (your device's own adbd), editable to an address you
  confirm. First connection asks you to accept the RSA fingerprint on the
  device screen — your acceptance is the owner's consent. Nothing is sent
  anywhere else, and other apps' internal commands are not intercepted.
- أسطر logcat الحساسة محجوبة، والأوامر الخطرة في وحدة ADB تحتاج تأكيدًا.
- Sensitive logcat lines are redacted, and dangerous ADB commands require
  confirmation.

استخدمها على جهازك أنت، أو جهاز تملك إذن صاحبه الصريح.

Use it on your own device, or one whose owner explicitly consented.

## المزايا / Features

- **جلسات تسجيل**: خط زمني واحد للصفحات والأحداث والعلامات، يُحفظ
  تدريجيًا فلا يضيع عند إغلاق التطبيق، مع بحث وفلترة وملخص احترافي
  وتصدير نص منظم وJSON.
- **Recording sessions**: one timeline of pages, events and markers, saved
  incrementally so it survives the app closing, with search, filters, a
  professional summary, and structured text/JSON export.
- **أمر ADB مكافئ لكل فعل مرصود** (فتح صفحة، نقر، تمرير) مولّد من
  الحدث وحدود العنصر؛ ما لا أمر صادق له يظهر تعليقًا بلا اختراع.
  وتصدير الجلسة سكريبت إعادة تشغيل `.sh`.
- **An equivalent ADB command for every observed action** (open page, tap,
  swipe) generated from the event and element bounds; where no honest
  command exists it shows a comment instead of inventing one. Sessions
  export as replay `.sh` scripts.
- **وحدة أوامر ADB** جاهزة وحرة مع تسجيل حرفي لكل تنفيذ ومخرجاته، وبث
  logcat حي بفلاتر أثناء الجلسة.
- **ADB command console**, preset and free-form, logging every execution
  and its output verbatim, plus live filtered logcat during a session.
- **سجل موزع حسب التطبيقات**، صفحات أي تطبيق مثبت، صفحات النظام
  المعروفة، مختبر Intent، تفاصيل المكونات، وتوليد كود Kotlin/Java
  وأمر ADB لكل صفحة.
- **Per-app log**, pages of any installed app, known system pages, an
  Intent lab, component details, and Kotlin/Java code plus ADB command
  generation per page.

بصراحة: صفحات Compose وWebView قد لا تحمل اسمًا برمجيًا مرئيًا، فتقول
الأداة ذلك صراحة بدل اختراع اسم. اقتران Wireless Debugging غير منفذ؛
فتح منفذ 5555 يكون من كمبيوتر بأمر `adb tcpip 5555` ويُغلق عند إعادة
تشغيل الهاتف.

Honestly: Compose and WebView pages may have no visible programmatic
name, and the tool says so instead of inventing one. Wireless Debugging
pairing is not implemented; port 5555 is opened from a computer with
`adb tcpip 5555` and closes on reboot.

## الصلاحيات / Permissions

إمكانية وصول لرصد الصفحة الحالية، رسم فوق التطبيقات للعائمة، قائمة
التطبيقات، إحصاءات الاستخدام كبديل اختياري لاسم الحزمة فقط، اهتزاز،
إشعارات اختيارية أثناء التسجيل، و`INTERNET` لاتصال ADB المحلي فقط.

Accessibility to observe the current page, draw-over-apps for the
overlay, app list, usage stats as an optional package-name-only fallback,
vibrate, optional notifications while recording, and `INTERNET` only for
the local ADB connection.

## البناء / Building

المتطلبات: JDK 17 وAndroid SDK (build-tools 34). البناء بدون Gradle:

Requirements: JDK 17 and the Android SDK (build-tools 34). No Gradle:

```sh
export ANDROID_HOME="$HOME/Android/Sdk"
./build.sh            # ينتج PageInspector.apk / produces PageInspector.apk
```

عند أول بناء يولّد السكربت مفتاح توقيع خاصًا بك (`pageinspector-release.p12`
و`signing.properties`) — احتفظ بهما خارج Git ولا تشاركهما؛ بدونهما لا
يمكن تحديث نسخة مثبتة بمفتاح مختلف.

On first build the script generates your own signing key
(`pageinspector-release.p12` and `signing.properties`) — keep both out of Git
and never share them; without them an installed copy cannot be updated
under a different key.

## المطوّر والتواصل / Developer and contact

**Dev Mishari** — قسم «معلوماتي» داخل التطبيق يجمع روابط التواصل:
واتساب، تيليغرام [@TheLoneSpider](https://t.me/TheLoneSpider)،
قناة تيليغرام [TheLoneSpiderDev](https://t.me/TheLoneSpiderDev)،
إنستغرام [@dev_mishari](https://instagram.com/dev_mishari)،
يوتيوب [@thelonespiderdev](https://youtube.com/@thelonespiderdev)،
وGitHub: [devmishari2007/PageInspector](https://github.com/devmishari2007/PageInspector).

**Dev Mishari** — the in-app "About the developer" section collects
the contact links: WhatsApp, Telegram
[@TheLoneSpider](https://t.me/TheLoneSpider), Telegram channel
[TheLoneSpiderDev](https://t.me/TheLoneSpiderDev), Instagram
[@dev_mishari](https://instagram.com/dev_mishari), YouTube
[@thelonespiderdev](https://youtube.com/@thelonespiderdev), and
GitHub: [devmishari2007/PageInspector](https://github.com/devmishari2007/PageInspector).

## الرخصة / License

MIT — انظر [LICENSE](LICENSE). / MIT — see [LICENSE](LICENSE).
