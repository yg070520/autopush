package top.jatus.ibkr;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Checks GitHub releases for a newer build and installs it from inside the app.
 *
 * <p>CI bakes the release tag into {@code versionName}, so a release is newer when its
 * tag is numerically greater. Builds without a tag version (local builds, or APKs from
 * before this scheme) fall back to comparing the publish time with {@code BUILD_TIME}.</p>
 */
public final class UpdateChecker {
    private static final String TAG = "UpdateChecker";
    private static final String LATEST_RELEASE_URL =
            "https://api.github.com/repos/yg070520/autopush/releases/latest";
    private static final long PUBLISH_TOLERANCE_MS = 15L * 60L * 1000L;
    private static volatile boolean sChecked = false;
    private static File sPendingApk;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private UpdateChecker() {
    }

    public static void check(final Activity activity) {
        if (sChecked) {
            return;
        }
        sChecked = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection connection = null;
                try {
                    URL url = new URL(LATEST_RELEASE_URL);
                    connection = (HttpURLConnection) url.openConnection();
                    connection.setRequestMethod("GET");
                    connection.setConnectTimeout(8000);
                    connection.setReadTimeout(8000);
                    connection.setRequestProperty("Accept", "application/vnd.github+json");
                    connection.setRequestProperty("User-Agent", "jatus-ibkr-android");

                    int responseCode = connection.getResponseCode();
                    if (responseCode != HttpURLConnection.HTTP_OK) {
                        sChecked = false;
                        Log.w(TAG, "GitHub release check returned HTTP " + responseCode);
                        return;
                    }

                    StringBuilder response = new StringBuilder();
                    InputStream input = connection.getInputStream();
                    BufferedReader reader = new BufferedReader(new InputStreamReader(input, "UTF-8"));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        response.append(line);
                    }
                    reader.close();

                    JSONObject release = new JSONObject(response.toString());
                    final String tag = release.optString("tag_name", "");
                    final String htmlUrl = release.optString("html_url", "");
                    String notes = release.optString("body", "");
                    final String downloadUrl = findApkUrl(release);
                    long publishedMs = parseTime(release.optString("published_at", ""));
                    if (publishedMs <= 0) {
                        publishedMs = parseTime(release.optString("created_at", ""));
                    }

                    String currentVersion = BuildConfig.VERSION_NAME;
                    boolean newer;
                    if (VersionUtils.isComparable(tag)
                            && VersionUtils.isComparable(currentVersion)) {
                        newer = VersionUtils.isNewer(tag, currentVersion);
                        Log.i(TAG, "Release " + tag + " vs installed " + currentVersion
                                + " -> newer=" + newer);
                    } else {
                        newer = publishedMs > 0
                                && publishedMs > BuildConfig.BUILD_TIME + PUBLISH_TOLERANCE_MS;
                        Log.i(TAG, "Release " + tag + " published " + publishedMs
                                + ", build " + BuildConfig.BUILD_TIME + " -> newer=" + newer);
                    }
                    if (!newer) {
                        return;
                    }

                    Log.i(TAG, "Update available: " + tag);
                    final String message = notes == null || notes.trim().isEmpty()
                            ? "发现新版本 " + tag
                            : notes;
                    final String targetUrl = downloadUrl.isEmpty() ? htmlUrl : downloadUrl;

                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (activity.isFinishing()) {
                                return;
                            }
                            new AlertDialog.Builder(activity)
                                    .setTitle("发现新版本 " + tag)
                                    .setMessage(message)
                                    .setPositiveButton("立即更新",
                                            new DialogInterface.OnClickListener() {
                                                @Override
                                                public void onClick(DialogInterface dialog, int which) {
                                                    if (downloadUrl.isEmpty()) {
                                                        openUrl(activity, targetUrl);
                                                    } else {
                                                        downloadAndInstall(activity, downloadUrl, tag);
                                                    }
                                                }
                                            })
                                    .setNegativeButton("以后再说", null)
                                    .setCancelable(true)
                                    .show();
                        }
                    });
                } catch (Exception e) {
                    sChecked = false;
                    Log.w(TAG, "Release check failed", e);
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
        }, "update-check").start();
    }

    private static String findApkUrl(JSONObject release) {
        JSONArray assets = release.optJSONArray("assets");
        if (assets == null) {
            return "";
        }
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String name = asset.optString("name", "");
            if (name.endsWith(".apk")) {
                return asset.optString("browser_download_url", "");
            }
        }
        return "";
    }

    private static long parseTime(String value) {
        if (value == null) {
            return -1L;
        }
        String text = value.trim();
        if (text.length() < 19) {
            return -1L;
        }
        try {
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            String base = text.substring(0, 19);
            if (text.endsWith("Z")) {
                format.setTimeZone(TimeZone.getTimeZone("UTC"));
                return format.parse(base).getTime();
            }
            int offsetIndex = -1;
            for (int i = 19; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '+' || c == '-') {
                    offsetIndex = i;
                    break;
                }
            }
            if (offsetIndex > 0 && text.length() >= offsetIndex + 6) {
                int sign = text.charAt(offsetIndex) == '-' ? -1 : 1;
                int hours = Integer.parseInt(text.substring(offsetIndex + 1, offsetIndex + 3));
                int minutes = Integer.parseInt(text.substring(offsetIndex + 4, offsetIndex + 6));
                format.setTimeZone(TimeZone.getTimeZone("UTC"));
                long utc = format.parse(base).getTime();
                return utc - sign * (hours * 60L + minutes) * 60000L;
            }
            return format.parse(base).getTime();
        } catch (Exception e) {
            Log.w(TAG, "Cannot parse release time: " + text, e);
            return -1L;
        }
    }

    private static void openUrl(Activity activity, String url) {
        if (url == null || url.isEmpty()) {
            return;
        }
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Log.w(TAG, "Cannot open update URL", e);
        }
    }

    private static void downloadAndInstall(final Activity activity, final String url,
                                           final String tag) {
        final ProgressDialog progress = new ProgressDialog(activity);
        progress.setTitle("正在下载 " + tag);
        progress.setMessage("准备下载…");
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progress.setMax(100);
        progress.setCancelable(false);
        progress.show();

        new Thread(new Runnable() {
            @Override
            public void run() {
                File result = null;
                String error = null;
                HttpURLConnection connection = null;
                try {
                    File dir = apkDir(activity);
                    if (!dir.exists() && !dir.mkdirs()) {
                        throw new java.io.IOException("无法创建下载目录");
                    }
                    File[] stale = dir.listFiles();
                    if (stale != null) {
                        for (File old : stale) {
                            old.delete();
                        }
                    }
                    File target = new File(dir, "jatus-ibkr" + tag + ".apk");

                    connection = (HttpURLConnection) new URL(url).openConnection();
                    connection.setInstanceFollowRedirects(true);
                    connection.setConnectTimeout(15000);
                    connection.setReadTimeout(30000);
                    connection.setRequestProperty("User-Agent", "jatus-ibkr-android");

                    int code = connection.getResponseCode();
                    if (code != HttpURLConnection.HTTP_OK) {
                        throw new java.io.IOException("HTTP " + code);
                    }
                    int total = connection.getContentLength();
                    InputStream input = connection.getInputStream();
                    FileOutputStream output = new FileOutputStream(target);
                    byte[] buffer = new byte[16 * 1024];
                    long downloaded = 0L;
                    int lastPercent = -1;
                    int count;
                    while ((count = input.read(buffer)) > 0) {
                        output.write(buffer, 0, count);
                        downloaded += count;
                        if (total > 0) {
                            int percent = (int) (downloaded * 100L / total);
                            if (percent != lastPercent) {
                                lastPercent = percent;
                                updateProgress(progress, percent);
                            }
                        }
                    }
                    output.close();
                    input.close();
                    result = target;
                    Log.i(TAG, "APK downloaded to " + target);
                } catch (Exception e) {
                    error = e.getMessage();
                    Log.w(TAG, "APK download failed", e);
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }

                final File file = result;
                final String message = error;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        progress.dismiss();
                        if (file == null) {
                            Toast.makeText(activity, "下载失败：" + message,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        sPendingApk = file;
                        installPending(activity);
                    }
                });
            }
        }, "apk-download").start();
    }

    private static void updateProgress(final ProgressDialog progress, final int percent) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                if (progress.isShowing()) {
                    progress.setProgress(percent);
                    progress.setMessage(percent + "%");
                }
            }
        });
    }

    public static void onResume(final Activity activity) {
        if (sPendingApk != null) {
            installPending(activity);
        }
    }

    private static void installPending(final Activity activity) {
        final File apk = sPendingApk;
        if (apk == null || !apk.exists()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(activity)
                    .setTitle("需要安装权限")
                    .setMessage("请允许本应用安装应用，返回后会自动继续安装。")
                    .setPositiveButton("去设置", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            try {
                                Intent intent = new Intent(
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + activity.getPackageName()));
                                activity.startActivity(intent);
                            } catch (Exception e) {
                                Log.w(TAG, "Cannot open install settings", e);
                            }
                        }
                    })
                    .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            sPendingApk = null;
                        }
                    })
                    .show();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(activity,
                    BuildConfig.APPLICATION_ID + ".fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
            sPendingApk = null;
        } catch (Exception e) {
            Log.w(TAG, "Cannot start installer", e);
            Toast.makeText(activity, "无法启动安装器：" + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private static File apkDir(Activity activity) {
        return new File(activity.getCacheDir(), "apk");
    }
}
