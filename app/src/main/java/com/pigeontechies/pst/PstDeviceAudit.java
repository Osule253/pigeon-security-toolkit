package com.pigeontechies.pst;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

public final class PstDeviceAudit {

    private PstDeviceAudit() {}

    public static JSONObject run(Context context) throws Exception {
        JSONObject report = new JSONObject();
        JSONArray checks = new JSONArray();

        int passed = 0;
        int warnings = 0;
        int information = 0;
        int unavailable = 0;

        report.put("tool", "Pigeon Device Security Audit");
        report.put("assessment_type", "Android device configuration audit");
        report.put("device", Build.MANUFACTURER + " " + Build.MODEL);
        report.put("android_version", Build.VERSION.RELEASE);
        report.put("sdk_version", Build.VERSION.SDK_INT);
        report.put("security_patch", Build.VERSION.SECURITY_PATCH);
        report.put("started_at", System.currentTimeMillis());

        // Android version
        add(checks, "ANDROID VERSION", "INFO",
                "Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")",
                "Check your device manufacturer's update support.");

        // Security patch level
        String patch = Build.VERSION.SECURITY_PATCH;
        if (patch != null && !patch.trim().isEmpty()) {
            add(checks, "ANDROID SECURITY PATCH", "INFO",
                    "Installed security patch: " + patch,
                    "Compare this date with the latest patch provided by your device manufacturer.");
        } else {
            add(checks, "ANDROID SECURITY PATCH", "UNAVAILABLE",
                    "Android did not provide a security patch date.",
                    "Check system updates in Android settings.");
        }

        // Screen lock
        try {
            KeyguardManager keyguard =
                    (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);

            if (keyguard == null) {
                add(checks, "DEVICE SCREEN LOCK", "UNAVAILABLE",
                        "Android did not provide screen-lock information.",
                        "Check your device security settings.");
            } else if (keyguard.isDeviceSecure()) {
                add(checks, "DEVICE SCREEN LOCK", "PASS",
                        "A secure screen lock is configured.",
                        "Keep your screen lock enabled.");
            } else {
                add(checks, "DEVICE SCREEN LOCK", "WARNING",
                        "No secure PIN, password or pattern lock was detected.",
                        "Configure a secure screen lock in Android settings.");
            }
        } catch (Exception e) {
            add(checks, "DEVICE SCREEN LOCK", "UNAVAILABLE",
                    "Screen-lock status could not be read.",
                    "Check your device security settings.");
        }

        // Developer options
        checkGlobalSetting(context, checks,
                "DEVELOPER OPTIONS",
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                "Developer options appear to be enabled.",
                "Developer options appear to be disabled.",
                "Disable developer options if you do not need them.");

        // USB debugging
        checkGlobalSetting(context, checks,
                "USB DEBUGGING",
                Settings.Global.ADB_ENABLED,
                "USB debugging appears to be enabled.",
                "USB debugging appears to be disabled.",
                "Disable USB debugging when it is not needed.");

        // Unknown app installation permission for PST
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                boolean allowed = context.getPackageManager()
                        .canRequestPackageInstalls();

                add(checks, "PST UNKNOWN-APP INSTALLATION",
                        allowed ? "WARNING" : "PASS",
                        allowed
                                ? "PST is allowed to request installation of external APK files."
                                : "PST is not currently allowed to install external APK files.",
                        "Only allow trusted applications to install APK files.");
            } catch (Exception e) {
                add(checks, "PST UNKNOWN-APP INSTALLATION", "UNAVAILABLE",
                        "Android did not provide this permission status.",
                        "Review PST's special app access settings.");
            }
        } else {
            add(checks, "PST UNKNOWN-APP INSTALLATION", "UNAVAILABLE",
                    "This check requires Android 8.0 or newer.",
                    "Review your device installation settings.");
        }

        // PST application information and permissions
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo info;

            if (Build.VERSION.SDK_INT >= 33) {
                info = pm.getPackageInfo(
                        context.getPackageName(),
                        PackageManager.PackageInfoFlags.of(
                                PackageManager.GET_PERMISSIONS));
            } else {
                info = pm.getPackageInfo(
                        context.getPackageName(),
                        PackageManager.GET_PERMISSIONS);
            }

            JSONObject app = new JSONObject();
            app.put("package", context.getPackageName());
            app.put("version", info.versionName == null
                    ? "Unknown" : info.versionName);
            app.put("target_sdk", info.applicationInfo.targetSdkVersion);
            report.put("application", app);

            String[] permissions = info.requestedPermissions;
            int[] flags = info.requestedPermissionsFlags;

            if (permissions != null && permissions.length > 0) {
                for (int i = 0; i < permissions.length; i++) {
                    boolean granted = flags != null
                            && i < flags.length
                            && (flags[i] & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0;

                    String permission = permissions[i];
                    String shortName = permission.substring(
                            permission.lastIndexOf('.') + 1);

                    add(checks, "PST PERMISSION: " + shortName,
                            granted ? "INFO" : "PASS",
                            granted
                                    ? "Permission is currently granted to PST."
                                    : "Permission is not currently granted to PST.",
                            "Only grant permissions required for features you use.");
                }
            } else {
                add(checks, "PST APP PERMISSIONS", "INFO",
                        "No requested permissions were listed.",
                        "Review permissions if app features change.");
            }
        } catch (Exception e) {
            add(checks, "PST APP INFORMATION", "UNAVAILABLE",
                    "Application information could not be read.",
                    "Restart PST and run the audit again.");
        }

        for (int i = 0; i < checks.length(); i++) {
            String status = checks.getJSONObject(i).optString("status");

            switch (status) {
                case "PASS":
                    passed++;
                    break;
                case "WARNING":
                    warnings++;
                    break;
                case "UNAVAILABLE":
                    unavailable++;
                    break;
                default:
                    information++;
                    break;
            }
        }

        JSONObject summary = new JSONObject();
        summary.put("total_checks", checks.length());
        summary.put("passed", passed);
        summary.put("warnings", warnings);
        summary.put("information", information);
        summary.put("unavailable", unavailable);

        report.put("summary", summary);
        report.put("checks", checks);
        report.put("finished_at", System.currentTimeMillis());

        return report;
    }

    private static void checkGlobalSetting(
            Context context,
            JSONArray checks,
            String title,
            String setting,
            String enabledText,
            String disabledText,
            String recommendation
    ) {
        try {
            int value = Settings.Global.getInt(
                    context.getContentResolver(), setting, -1);

            if (value == -1) {
                add(checks, title, "UNAVAILABLE",
                        "Android did not expose this setting.",
                        "Review the setting directly on your device.");
            } else if (value == 1) {
                add(checks, title, "WARNING",
                        enabledText, recommendation);
            } else {
                add(checks, title, "PASS",
                        disabledText, recommendation);
            }
        } catch (Exception e) {
            add(checks, title, "UNAVAILABLE",
                    "This setting could not be read.",
                    "Review the setting directly on your device.");
        }
    }

    private static void add(
            JSONArray checks,
            String title,
            String status,
            String detail,
            String recommendation
    ) {
        JSONObject item = new JSONObject();

        try {
            item.put("title", title);
            item.put("status", status);
            item.put("detail", detail);
            item.put("recommendation", recommendation);
            checks.put(item);
        } catch (Exception ignored) {
        }
    }
}
