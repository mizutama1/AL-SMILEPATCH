package app.morphe.extension.nicovideo;

import android.app.Activity;
import android.app.Dialog;
import android.app.SearchManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONException;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * niconico 用 GmsCore Support 拡張クラス (簡易版)
 * 公式 morphe-patches の GmsCoreSupportPatch.java を基に、
 * 共通ライブラリ依存を排除して単体で動作するように簡略化
 *
 * 機能:
 * - MicroG-RE (app.revanced.android.gms) の検出・検証
 * - 公式署名での MicroG-RE のみを信頼
 * - 競合する MicroG バリアントの検出・アンインストール促進
 * - バッテリー最適化除外チェック・誘導
 * - バックグラウンド実行許可チェック・誘導 (Don't Kill My App)
 * - 古い MicroG の更新促進
 * - Root mount インストール時の検出・警告
 */
@SuppressWarnings("unused")
public final class GmsCoreSupportPatch {

    private static final String GMS_CORE_PACKAGE_NAME =
            getGmsCoreVendorGroupId() + ".android.gms";
    private static final Uri GMS_CORE_PROVIDER =
            Uri.parse("content://" + getGmsCoreVendorGroupId() + ".android.gsf.gservices/prefix");
    private static final String DONT_KILL_MY_APP_URL =
            "https://dontkillmyapp.com/";
    private static final String DONT_KILL_MY_APP_NAME_PARAMETER =
            "?app=MicroG";
    private static final String BUILD_MANUFACTURER =
            Build.MANUFACTURER.toLowerCase(Locale.ROOT).replace(" ", "-");

    /**
     * GitHub API URL for the latest stable MicroG-RE release.
     */
    private static final String MICROG_LATEST_RELEASE_API_URL =
            "https://api.github.com/repos/MorpheApp/MicroG-RE/releases/latest";

    /**
     * SHA-256 digest of the signing certificate used by official MicroG-RE releases.
     */
    private static final String OFFICIAL_MICROG_SIGNING_CERT_SHA256 =
            "0b6c9515afb195fac59601696ba0a7907a0b217ccf720b43148427ccf64343e7";

    private static final String[] CONFLICTING_GMS_PACKAGE_NAMES = {
            "com.mgoogle.android.gms",  // Older MicroG spoof builds.
            "org.microg.gms",           // Alternate MicroG package name.
    };

    private static final String EXTRA_UNINSTALL_ALL_USERS =
            "android.intent.extra.UNINSTALL_ALL_USERS";

    private static final long UNINSTALL_PROMPT_DELAY_MILLIS = 1500;

        private static volatile Boolean DONT_KILL_MY_APP_MANUFACTURER_SUPPORTED;

    /** パッチ時に元のパッケージ名が書き込まれる */
    @SuppressWarnings("SameReturnValue")
    private static String getOriginalPackageName() {
        return null; // Modified during patching.
    }

    /** 現在のパッケージ名が元のまま (root mount 等) かどうか */
    public static boolean isPackageNameOriginal() {
        String originalPackageName = getOriginalPackageName();
        return originalPackageName == null
                || originalPackageName.equals(getContext().getPackageName());
    }

    /** GmsCore ベンダー ID を返す (パッチ時に書き換わる) */
    @SuppressWarnings("SameReturnValue")
    public static String getGmsCoreVendorGroupId() {
        return "app.revanced"; // Modified during patching.
    }

    private static Context getContext() {
        try {
            Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
            Method currentApplication = activityThreadClass.getDeclaredMethod("currentApplication");
            currentApplication.setAccessible(true);
            return (Context) currentApplication.invoke(null);
        } catch (Throwable ignored) {
            // Fallback: use a dummy context that will fail gracefully
            return null;
        }
    }

    /**
     * メインアクティビティ起動時の GmsCore チェック
     * パッチ側から MainActivity.onCreate の先頭で呼び出される
     */
    public static void checkGmsCore(Activity context) {
        try {
            // Root mount なのに GmsCore パッチが含まれている場合の検出
            // リソースが読み込めない (パッチの文字列リソースが欠落) = root mount でパッチが当たっていない状態
            if (isPackageNameOriginal() && getResourceIdentifier("gms_core_dialog_title") == 0) {
                log("App is mounted with root, but GmsCore patch was included");
                showToastLong(context, "Do not include 'GmsCore support' patch with root install");
                open(context, "https://morphe.software");
                return;
            }

            // インストールされている MicroG バリアントを全スキャン
            List<VariantPackage> variants = findMicroGVariants(context);
            List<VariantPackage> conflicts = new ArrayList<>();
            boolean officialGmsCoreInstalled = false;

            for (VariantPackage variant : variants) {
                if (variant.officialMicroG) {
                    if (variant.userId == currentUserId()) {
                        officialGmsCoreInstalled = true;
                    }
                } else {
                    conflicts.add(variant);
                }
            }

            // 競合インストールがある場合
            boolean conflictsIgnored = false;
            if (!conflicts.isEmpty()) {
                final String conflictsSignature = conflictSignature(conflicts);
                String ignored = getSharedPref("gms_core_ignored_conflicts", "");
                conflictsIgnored = conflictsSignature.equals(ignored);

                if (!conflictsIgnored) {
                    showMicroGConflictDialog(context, conflicts, conflictsSignature);
                    return;
                }
            }

            // 公式 MicroG-RE がインストールされていない (かつ競合を無視していない)
            if (!officialGmsCoreInstalled && !conflictsIgnored) {
                log("GmsCore was not found");

                List<String> installedPackageNames = new ArrayList<>();
                for (VariantPackage variant : variants) {
                    if (!installedPackageNames.contains(variant.packageName)) {
                        installedPackageNames.add(variant.packageName);
                    }
                }

                for (int i = installedPackageNames.size() - 1; i >= 0; i--) {
                    uninstallForAllUsers(context, installedPackageNames.get(i));
                }

                showToastLong(context, getString("gms_core_toast_not_installed_message"));

                runOnMainThreadDelayed(() -> open(context, getGmsCoreDownload()),
                        UNINSTALL_PROMPT_DELAY_MILLIS * (installedPackageNames.size() + 1));
                return;
            }

            // 公式 MicroG-RE が入っている場合は更新チェック
            if (officialGmsCoreInstalled) {
                checkForMicroGUpdate(context);
            }

            // バッテリー最適化除外チェック
            if (context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
                log("Device is Android Automotive");
            } else if (batteryOptimizationsEnabled(context)) {
                log("GmsCore is not whitelisted from battery optimizations");

                if (getSharedPrefBool("gms_core_battery_optimization_dialog", true)) {
                    showBatteryOptimizationDialog(context,
                            "gms_core_dialog_not_whitelisted_using_battery_optimizations_message",
                            "gms_core_dialog_continue_text",
                            (dialog, id) -> openGmsCoreDisableBatteryOptimizationsIntent(context));
                    return;
                }
            }

            // バックグラウンド実行許可チェック
            try (var client = context.getContentResolver().acquireContentProviderClient(GMS_CORE_PROVIDER)) {
                if (client == null) {
                    log("GmsCore is not running in the background");

                    if (getSharedPrefBool("gms_core_battery_optimization_dialog", true)) {
                        checkIfDontKillMyAppSupportsManufacturer();

                        showBatteryOptimizationDialog(context,
                                "gms_core_dialog_not_whitelisted_not_allowed_in_background_message",
                                "gms_core_dialog_open_website_text",
                                (dialog, id) -> openDontKillMyApp(context));
                    }
                }
            }
        } catch (Exception ex) {
            log("checkGmsCore failure: " + ex.getMessage());
        }
    }

    // ──────────────────────────────────────────────────────────────────
    // MicroG スキャン・検証ロジック
    // ──────────────────────────────────────────────────────────────────

    private static List<VariantPackage> findMicroGVariants(Context context) {
        List<VariantPackage> variants = new ArrayList<>();
        final int currentUserId = currentUserId();

        scanUser(context, currentUserId, null, variants);

        try {
            UserManager userManager = (UserManager) context.getSystemService(Context.USER_SERVICE);
            if (userManager != null) {
                List<UserHandle> profiles = userManager.getUserProfiles();
                for (UserHandle handle : profiles) {
                    int userId = userHandleIdentifier(handle);
                    if (userId < 0 || userId == currentUserId) continue;
                    scanUser(context, userId, handle, variants);
                }
            }
        } catch (Exception ex) {
            log("Could not check for MicroG variants: " + ex.getMessage());
        }

        return variants;
    }

    private static String[] getMicroGPackageNames() {
        List<String> packageNames = new ArrayList<>();
        addPackageName(packageNames, GMS_CORE_PACKAGE_NAME);
        for (String packageName : CONFLICTING_GMS_PACKAGE_NAMES) {
            addPackageName(packageNames, packageName);
        }
        return packageNames.toArray(new String[0]);
    }

    private static void addPackageName(List<String> packageNames, String packageName) {
        if (packageName != null && !packageNames.contains(packageName)) {
            packageNames.add(packageName);
        }
    }

    private static void scanUser(Context context, int userId, UserHandle handle,
                                 List<VariantPackage> variants) {
        for (String packageName : getMicroGPackageNames()) {
            PackageInfo info = getPackageInfoForUser(context, packageName, userId, handle);
            if (info == null) continue;

            final boolean officialMicroG = packageName.equals(GMS_CORE_PACKAGE_NAME)
                    && matchesSigningCert(info);

            variants.add(new VariantPackage(packageName, userId, info.versionName, officialMicroG));
        }
    }

    private static int currentUserId() {
        return Process.myUid() / 100000;
    }

        private static PackageInfo getPackageInfoForUser(Context context, String packageName, int userId,
                                                      UserHandle handle) {
        if (userId == currentUserId()) {
            try {
                return context.getPackageManager().getPackageInfo(packageName, signatureFlags());
            } catch (PackageManager.NameNotFoundException ex) {
                return null;
            }
        }

        if (handle != null && CREATE_CONTEXT_AS_USER != null) {
            try {
                Context userContext = (Context) CREATE_CONTEXT_AS_USER.invoke(context, handle, 0);
                if (userContext != null) {
                    return userContext.getPackageManager()
                            .getPackageInfo(packageName, signatureFlags());
                }
            } catch (PackageManager.NameNotFoundException ex) {
                return null;
            } catch (InvocationTargetException | IllegalAccessException ex) {
                if (ex.getCause() instanceof PackageManager.NameNotFoundException) return null;
            }
        }

        if (PACKAGE_MANAGER_GET_PACKAGE_INFO_AS_USER == null) {
            return null;
        }
        try {
            return (PackageInfo) PACKAGE_MANAGER_GET_PACKAGE_INFO_AS_USER.invoke(
                    context.getPackageManager(), packageName, signatureFlags(), userId);
        } catch (InvocationTargetException | IllegalAccessException ex) {
            return null;
        }
    }

    private static int userHandleIdentifier(UserHandle handle) {
        try {
            if (USER_HANDLE_GET_IDENTIFIER == null) return -1;
            Object result = USER_HANDLE_GET_IDENTIFIER.invoke(handle);
            return result instanceof Integer ? (Integer) result : -1;
        } catch (InvocationTargetException | IllegalAccessException ex) {
            return -1;
        }
    }

        private static final Method CREATE_CONTEXT_AS_USER = getCreateContextAsUserMethod();

        private static final Method PACKAGE_MANAGER_GET_PACKAGE_INFO_AS_USER = getPackageInfoAsUserMethod();

        private static final Method USER_HANDLE_GET_IDENTIFIER = getUserHandleIdentifierMethod();

        @SuppressWarnings("JavaReflectionMemberAccess")
    private static Method getCreateContextAsUserMethod() {
        try {
            return Context.class.getMethod("createContextAsUser", UserHandle.class, int.class);
        } catch (NoSuchMethodException ex) {
            return null;
        }
    }

        @SuppressWarnings("JavaReflectionMemberAccess")
    private static Method getPackageInfoAsUserMethod() {
        try {
            return PackageManager.class.getMethod(
                    "getPackageInfoAsUser", String.class, int.class, int.class);
        } catch (NoSuchMethodException ex) {
            return null;
        }
    }

        @SuppressWarnings("JavaReflectionMemberAccess")
    private static Method getUserHandleIdentifierMethod() {
        try {
            return UserHandle.class.getMethod("getIdentifier");
        } catch (NoSuchMethodException ex) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static int signatureFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return PackageManager.GET_SIGNING_CERTIFICATES;
        }
        return PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    private static boolean matchesSigningCert(PackageInfo packageInfo) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (packageInfo.signingInfo == null) return false;
                if (matchesAnySigningCert(packageInfo.signingInfo.getApkContentsSigners())) {
                    return true;
                }
                return matchesAnySigningCert(packageInfo.signingInfo.getSigningCertificateHistory());
            }
            return matchesAnySigningCert(packageInfo.signatures);
        } catch (Exception ex) {
            return false;
        }
    }

    private static boolean matchesAnySigningCert(Signature[] signatures) {
        if (signatures == null) return false;
        for (Signature signature : signatures) {
            if (OFFICIAL_MICROG_SIGNING_CERT_SHA256.equalsIgnoreCase(
                    sha256Hex(signature.toByteArray()))) {
                return true;
            }
        }
        return false;
    }

        private static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception ex) {
            return null;
        }
    }

    private static String conflictSignature(List<VariantPackage> conflicts) {
        List<String> entries = new ArrayList<>();
        for (VariantPackage variant : conflicts) {
            entries.add(variant.packageName + "@" + variant.userId + "@" + variant.versionName);
        }
        Collections.sort(entries);

        StringBuilder signature = new StringBuilder();
        for (String entry : entries) {
            if (!signature.isEmpty()) signature.append(';');
            signature.append(entry);
        }
        return signature.toString();
    }

    // ──────────────────────────────────────────────────────────────────
    // ダイアログ表示・ユーザーアクション
    // ──────────────────────────────────────────────────────────────────

    private static void showMicroGConflictDialog(Activity context, List<VariantPackage> conflicts,
                                                  String conflictsSignature) {
        runOnMainThreadDelayed(() -> {
            StringBuilder list = new StringBuilder();
            for (VariantPackage variant : conflicts) {
                if (!list.isEmpty()) list.append('\n');
                list.append(variant.toString());
            }

            // 簡易ダイアログ (CustomDialog なし)
            new android.app.AlertDialog.Builder(context)
                    .setTitle(getString("gms_core_dialog_title"))
                    .setMessage(getString("gms_core_dialog_conflict_message") + "\n" + list)
                    .setPositiveButton(getString("gms_core_dialog_uninstall_text"), (dialog, which) ->
                            uninstallConflictingMicroG(context, conflicts))
                    .setNegativeButton(getString("gms_core_dialog_ignore_text"), (dialog, which) ->
                            saveSharedPref("gms_core_ignored_conflicts", conflictsSignature))
                    .setCancelable(true)
                    .show();
        }, 100);
    }

    private static void uninstallConflictingMicroG(Activity context, List<VariantPackage> conflicts) {
        List<String> packageNames = new ArrayList<>();
        for (VariantPackage variant : conflicts) {
            if (!packageNames.contains(variant.packageName)) {
                packageNames.add(variant.packageName);
            }
        }

        for (int i = 0, size = packageNames.size(); i < size; i++) {
            String packageName = packageNames.get(i);
            runOnMainThreadDelayed(() -> uninstallForAllUsers(context, packageName),
                    UNINSTALL_PROMPT_DELAY_MILLIS * i);
        }
    }

    @SuppressWarnings("deprecation")
    private static void uninstallForAllUsers(Context context, String packageName) {
        try {
            Intent intent = new Intent(Intent.ACTION_UNINSTALL_PACKAGE,
                    Uri.parse("package:" + packageName));
            intent.putExtra(EXTRA_UNINSTALL_ALL_USERS, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Exception ex) {
            log("Could not uninstall: " + packageName + " " + ex.getMessage());
        }
    }

    private record VariantPackage(String packageName, int userId, String versionName,
                                   boolean officialMicroG) {
                @Override
        public String toString() {
            return (versionName == null) ? packageName : versionName;
        }
    }

    private static void showOutdatedMicroGDialog(Activity context, String installedVersion, String latestVersion) {
        runOnMainThreadDelayed(() -> {
            new android.app.AlertDialog.Builder(context)
                    .setTitle(getString("gms_core_dialog_title"))
                    .setMessage(getString("gms_core_dialog_outdated_message", installedVersion, latestVersion))
                    .setPositiveButton(getString("gms_core_dialog_update_text"), (dialog, which) ->
                            open(context, getGmsCoreDownload()))
                    .setNegativeButton(getString("gms_core_dialog_ignore_text"), (dialog, which) ->
                            saveSharedPref("gms_core_ignored_version", latestVersion))
                    .setCancelable(true)
                    .show();
        }, 100);
    }

    private static void checkForMicroGUpdate(Activity context) {
        runOnBackgroundThread(() -> {
            try {
                String installedVersionName = context.getPackageManager()
                        .getPackageInfo(GMS_CORE_PACKAGE_NAME, 0).versionName;
                if (installedVersionName == null || parseVersion(installedVersionName) == null) {
                    return;
                }

                String latestVersionName = fetchLatestMicroGVersion();
                if (latestVersionName == null || compareVersions(installedVersionName, latestVersionName) >= 0) {
                    return;
                }

                String ignoredVersion = getSharedPref("gms_core_ignored_version", "");
                if (!ignoredVersion.isEmpty() && compareVersions(latestVersionName, ignoredVersion) <= 0) {
                    return;
                }

                runOnMainThread(() -> showOutdatedMicroGDialog(context, installedVersionName, latestVersionName));
            } catch (Exception ex) {
                log("Could not check for MicroG update: " + ex.getMessage());
            }
        });
    }

        private static String fetchLatestMicroGVersion() {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(MICROG_LATEST_RELEASE_API_URL);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(true);

            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }

            java.io.InputStream is = connection.getInputStream();
            java.util.Scanner s = new java.util.Scanner(is).useDelimiter("\\A");
            String response = s.hasNext() ? s.next() : "";
            s.close();

            // Simple JSON parsing for "tag_name"
            int tagIndex = response.indexOf("\"tag_name\"");
            if (tagIndex >= 0) {
                int colonIndex = response.indexOf(':', tagIndex);
                int quoteIndex = response.indexOf('"', colonIndex + 1);
                int endQuoteIndex = response.indexOf('"', quoteIndex + 1);
                if (quoteIndex >= 0 && endQuoteIndex > quoteIndex) {
                    String tagName = response.substring(quoteIndex + 1, endQuoteIndex);
                    return tagName.isEmpty() ? null : tagName;
                }
            }
            return null;
        } catch (Exception ex) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static int compareVersions(String a, String b) {
        int[] av = parseVersion(a);
        int[] bv = parseVersion(b);
        if (av == null || bv == null) return 0;
        final int groupsToCheck = 2;
        for (int i = 0; i < groupsToCheck; i++) {
            if (av[i] != bv[i]) return Integer.compare(av[i], bv[i]);
        }
        return 0;
    }

        private static int[] parseVersion(String versionName) {
        if (versionName == null) return null;
        String[] parts = versionName.split("-")[0].split("\\.");
        int[] parsed = new int[3];
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            try {
                parsed[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                if (i == 0) return null;
                break;
            }
        }
        return parsed;
    }

    private static void showBatteryOptimizationDialog(Activity context,
                                                       String dialogMessageRef,
                                                       String positiveButtonTextRef,
                                                       DialogInterface.OnClickListener onPositiveClickListener) {
        runOnMainThreadDelayed(() -> {
            new android.app.AlertDialog.Builder(context)
                    .setTitle(getString("gms_core_dialog_title"))
                    .setMessage(getString(dialogMessageRef))
                    .setPositiveButton(getString(positiveButtonTextRef), onPositiveClickListener)
                    .setCancelable(true)
                    .show();
        }, 100);
    }

    private static void openGmsCoreDisableBatteryOptimizationsIntent(Activity activity) {
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        intent.setData(Uri.fromParts("package", GMS_CORE_PACKAGE_NAME, null));
        activity.startActivityForResult(intent, 0);
    }

    private static void checkIfDontKillMyAppSupportsManufacturer() {
        runOnBackgroundThread(() -> {
            HttpURLConnection connection = null;
            try {
                long start = System.currentTimeMillis();
                URL url = new URL(DONT_KILL_MY_APP_URL + "/api/v2/" + BUILD_MANUFACTURER + ".json");
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                connection.setRequestMethod("GET");

                final boolean supported = connection.getResponseCode() == 200;
                log("Manufacturer is " + (supported ? "" : "NOT ")
                        + "listed on DontKillMyApp: " + BUILD_MANUFACTURER
                        + " fetch took: " + (System.currentTimeMillis() - start) + "ms");
                DONT_KILL_MY_APP_MANUFACTURER_SUPPORTED = supported;
            } catch (Exception ex) {
                log("Could not check if manufacturer is listed on DontKillMyApp: " + ex.getMessage());
                DONT_KILL_MY_APP_MANUFACTURER_SUPPORTED = null;
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private static void openDontKillMyApp(Activity activity) {
        final Boolean manufacturerSupported = DONT_KILL_MY_APP_MANUFACTURER_SUPPORTED;

        String manufacturerPageToOpen;
        if (manufacturerSupported == null) {
            manufacturerPageToOpen = "";
        } else if (manufacturerSupported) {
            manufacturerPageToOpen = BUILD_MANUFACTURER;
        } else {
            manufacturerPageToOpen = "general";
        }

        open(activity, DONT_KILL_MY_APP_URL + manufacturerPageToOpen + DONT_KILL_MY_APP_NAME_PARAMETER);
    }

    private static boolean batteryOptimizationsEnabled(Context context) {
        PowerManager powerManager = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return powerManager != null && !powerManager.isIgnoringBatteryOptimizations(GMS_CORE_PACKAGE_NAME);
    }

    private static String getGmsCoreDownload() {
        return switch (getGmsCoreVendorGroupId()) {
            case "app.revanced" -> "https://morphe.software/microg";
            default -> getGmsCoreVendorGroupId() + ".android.gms";
        };
    }

    private static void open(Activity context, String queryOrLink) {
        log("Opening link: " + queryOrLink);

        Intent intent;
        try {
            new URL(queryOrLink);
            intent = new Intent(Intent.ACTION_VIEW, Uri.parse(queryOrLink));
        } catch (MalformedURLException e) {
            intent = new Intent(Intent.ACTION_WEB_SEARCH);
            intent.putExtra(SearchManager.QUERY, queryOrLink);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);

        System.exit(0);
    }

    // ──────────────────────────────────────────────────────────────────
    // ヘルパーメソッド (共通ライブラリの代替)
    // ──────────────────────────────────────────────────────────────────

    private static void log(String message) {
        android.util.Log.d("GmsCoreSupportPatch", message);
    }

    private static void showToastLong(Context context, String message) {
        if (context != null) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show();
        }
    }

    private static int getResourceIdentifier(String name) {
        try {
            Context ctx = getContext();
            if (ctx != null) {
                return ctx.getResources().getIdentifier(name, "string", ctx.getPackageName());
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private static String getString(String name) {
        try {
            Context ctx = getContext();
            if (ctx != null) {
                int id = ctx.getResources().getIdentifier(name, "string", ctx.getPackageName());
                if (id != 0) return ctx.getString(id);
            }
        } catch (Throwable ignored) {}
        return name; // fallback
    }

    private static String getString(String name, Object... args) {
        try {
            Context ctx = getContext();
            if (ctx != null) {
                int id = ctx.getResources().getIdentifier(name, "string", ctx.getPackageName());
                if (id != 0) return ctx.getString(id, args);
            }
        } catch (Throwable ignored) {}
        return name; // fallback
    }

    private static String getSharedPref(String key, String defaultValue) {
        try {
            Context ctx = getContext();
            if (ctx != null) {
                return ctx.getSharedPreferences("morphe_gms_core_prefs", Context.MODE_PRIVATE)
                        .getString(key, defaultValue);
            }
        } catch (Throwable ignored) {}
        return defaultValue;
    }

    private static boolean getSharedPrefBool(String key, boolean defaultValue) {
        try {
            Context ctx = getContext();
            if (ctx != null) {
                return ctx.getSharedPreferences("morphe_gms_core_prefs", Context.MODE_PRIVATE)
                        .getBoolean(key, defaultValue);
            }
        } catch (Throwable ignored) {}
        return defaultValue;
    }

    private static void saveSharedPref(String key, String value) {
        try {
            Context ctx = getContext();
            if (ctx != null) {
                ctx.getSharedPreferences("morphe_gms_core_prefs", Context.MODE_PRIVATE)
                        .edit().putString(key, value).apply();
            }
        } catch (Throwable ignored) {}
    }

    private static void runOnMainThread(Runnable r) {
        try {
            android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
            handler.post(r);
        } catch (Throwable ignored) {}
    }

    private static void runOnMainThreadDelayed(Runnable r, long delayMillis) {
        try {
            android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
            handler.postDelayed(r, delayMillis);
        } catch (Throwable ignored) {}
    }

    private static void runOnBackgroundThread(Runnable r) {
        new Thread(r).start();
    }
}