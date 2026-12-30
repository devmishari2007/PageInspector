package com.defha.pageinspector;

import android.provider.Settings;

/** Known system settings pages. Every action is a real Settings.ACTION_* constant (compile-checked). */
public final class Catalog {
    private Catalog() {}
    public static final class Item {
        public final String nameAr, constName, action, note;
        public final boolean needsPackageUri;
        Item(String n, String c, String a, String note, boolean uri) {
            nameAr = n; constName = c; action = a; this.note = note; needsPackageUri = uri;
        }
        public String kotlin() {
            if (needsPackageUri)
                return "val intent = Intent(Settings." + constName + ")\n"
                     + "intent.data = Uri.parse(\"package:com.example.app\") // ضع حزمة التطبيق\n"
                     + "startActivity(intent)";
            return "startActivity(Intent(Settings." + constName + "))";
        }
    }
    private static Item i(String n, String c, String a) { return new Item(n, c, a, "", false); }
    private static Item i(String n, String c, String a, String note) { return new Item(n, c, a, note, false); }

    public static final Item[] ITEMS = {
        i("الإعدادات الرئيسية", "ACTION_SETTINGS", Settings.ACTION_SETTINGS),
        i("Wi-Fi", "ACTION_WIFI_SETTINGS", Settings.ACTION_WIFI_SETTINGS),
        i("الشبكة والإنترنت (لاسلكي)", "ACTION_WIRELESS_SETTINGS", Settings.ACTION_WIRELESS_SETTINGS,
          "منها نقطة الاتصال والتوصيل في أغلب الأجهزة"),
        i("بلوتوث", "ACTION_BLUETOOTH_SETTINGS", Settings.ACTION_BLUETOOTH_SETTINGS),
        i("وضع الطيران", "ACTION_AIRPLANE_MODE_SETTINGS", Settings.ACTION_AIRPLANE_MODE_SETTINGS),
        i("نقاط الوصول APN", "ACTION_APN_SETTINGS", Settings.ACTION_APN_SETTINGS),
        i("استخدام البيانات", "ACTION_DATA_USAGE_SETTINGS", Settings.ACTION_DATA_USAGE_SETTINGS),
        i("VPN", "ACTION_VPN_SETTINGS", Settings.ACTION_VPN_SETTINGS),
        i("NFC", "ACTION_NFC_SETTINGS", Settings.ACTION_NFC_SETTINGS),
        i("الموقع", "ACTION_LOCATION_SOURCE_SETTINGS", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        i("إمكانية الوصول", "ACTION_ACCESSIBILITY_SETTINGS", Settings.ACTION_ACCESSIBILITY_SETTINGS),
        new Item("الظهور فوق التطبيقات (لتطبيق)", "ACTION_MANAGE_OVERLAY_PERMISSION",
                 Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "يحتاج package: uri", true),
        i("الوصول للاستخدام", "ACTION_USAGE_ACCESS_SETTINGS", Settings.ACTION_USAGE_ACCESS_SETTINGS),
        new Item("معلومات تطبيق", "ACTION_APPLICATION_DETAILS_SETTINGS",
                 Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "يحتاج package: uri", true),
        i("كل التطبيقات", "ACTION_MANAGE_APPLICATIONS_SETTINGS", Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
        i("التطبيقات الافتراضية", "ACTION_MANAGE_DEFAULT_APPS_SETTINGS", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        i("خيارات المطوّر", "ACTION_APPLICATION_DEVELOPMENT_SETTINGS", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
          "قد لا تفتح قبل تفعيل وضع المطوّر"),
        i("توفير البطارية", "ACTION_BATTERY_SAVER_SETTINGS", Settings.ACTION_BATTERY_SAVER_SETTINGS),
        i("تجاهل تحسين البطارية", "ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS",
          Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        i("التخزين الداخلي", "ACTION_INTERNAL_STORAGE_SETTINGS", Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
        i("اللغة", "ACTION_LOCALE_SETTINGS", Settings.ACTION_LOCALE_SETTINGS),
        i("التاريخ والوقت", "ACTION_DATE_SETTINGS", Settings.ACTION_DATE_SETTINGS),
        i("الأمان", "ACTION_SECURITY_SETTINGS", Settings.ACTION_SECURITY_SETTINGS),
        i("الخصوصية", "ACTION_PRIVACY_SETTINGS", Settings.ACTION_PRIVACY_SETTINGS),
        i("الشاشة", "ACTION_DISPLAY_SETTINGS", Settings.ACTION_DISPLAY_SETTINGS),
        i("الصوت", "ACTION_SOUND_SETTINGS", Settings.ACTION_SOUND_SETTINGS),
        i("الإشعارات (كل التطبيقات)", "ACTION_ALL_APPS_NOTIFICATION_SETTINGS",
          Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS),
        i("عدم الإزعاج", "ACTION_ZEN_MODE_PRIORITY_SETTINGS", Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS),
        i("لوحة المفاتيح والإدخال", "ACTION_INPUT_METHOD_SETTINGS", Settings.ACTION_INPUT_METHOD_SETTINGS),
        i("الشاشة الرئيسية الافتراضية", "ACTION_HOME_SETTINGS", Settings.ACTION_HOME_SETTINGS),
        i("حول الهاتف", "ACTION_DEVICE_INFO_SETTINGS", Settings.ACTION_DEVICE_INFO_SETTINGS),
        i("الحسابات / إضافة حساب", "ACTION_ADD_ACCOUNT", Settings.ACTION_ADD_ACCOUNT),
        i("المزامنة", "ACTION_SYNC_SETTINGS", Settings.ACTION_SYNC_SETTINGS),
        i("تثبيت تطبيقات غير معروفة", "ACTION_MANAGE_UNKNOWN_APP_SOURCES",
          Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
        i("الوصول لكل الملفات", "ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION",
          Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
    };
}
