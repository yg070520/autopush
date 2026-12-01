package top.jatus.ibkr;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.TextView;

public class ForegroundAppAccessibilityService extends AccessibilityService {

    private static final String MONITOR_PREFERENCES = "foreground_app_monitor";
    private static final String AUTOMATION_ENABLED_KEY = "automation_enabled";
    private static final String PACKAGE_OVERLAY_ENABLED_KEY = "package_overlay_enabled";
    private static final long DUPLICATE_EVENT_WINDOW_MILLIS = 300L;
    private static final long LAUNCHER_STOP_DELAY_MILLIS = 10_000L;
    private static final String BETTBOX_PACKAGE = "com.appshub.bettbox";
    private static final String BETTBOX_CONTROL_ACTIVITY =
        "com.appshub.bettbox.TempActivity";
    private static final String BETTBOX_ACTION_START =
        "com.appshub.bettbox.action.START";
    private static final String BETTBOX_ACTION_STOP =
        "com.appshub.bettbox.action.STOP";

    private String lastPackageName;
    private long lastEventTimeMillis;
    private boolean bettboxRequestedRunning;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable stopBettboxWhenStillOnLauncher = () -> {
        if (bettboxRequestedRunning && isLauncherPackage(lastPackageName)) {
            controlBettbox(BETTBOX_ACTION_STOP);
            bettboxRequestedRunning = false;
        }
    };
    private AppListStore appListStore;
    private WindowManager windowManager;
    private TextView packageNameView;
    private SharedPreferences monitorPreferences;
    private final SharedPreferences.OnSharedPreferenceChangeListener monitorPreferenceListener =
            (preferences, key) -> {
                if (AUTOMATION_ENABLED_KEY.equals(key) && !isAutomationEnabled(this)) {
                    mainHandler.removeCallbacks(stopBettboxWhenStillOnLauncher);
                    bettboxRequestedRunning = false;
                }
                if (PACKAGE_OVERLAY_ENABLED_KEY.equals(key) && !isPackageOverlayEnabled(this)) {
                    removePackageNameOverlay();
                }
            };

    public static boolean isAutomationEnabled(Context context) {
        return context.getSharedPreferences(MONITOR_PREFERENCES, MODE_PRIVATE)
                .getBoolean(AUTOMATION_ENABLED_KEY, true);
    }

    public static void setAutomationEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(MONITOR_PREFERENCES, MODE_PRIVATE)
                .edit()
                .putBoolean(AUTOMATION_ENABLED_KEY, enabled)
                .apply();
    }

    public static boolean isPackageOverlayEnabled(Context context) {
        return context.getSharedPreferences(MONITOR_PREFERENCES, MODE_PRIVATE)
                .getBoolean(PACKAGE_OVERLAY_ENABLED_KEY, true);
    }

    public static void setPackageOverlayEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(MONITOR_PREFERENCES, MODE_PRIVATE)
                .edit()
                .putBoolean(PACKAGE_OVERLAY_ENABLED_KEY, enabled)
                .apply();
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        appListStore = new AppListStore(this);
        monitorPreferences = getSharedPreferences(MONITOR_PREFERENCES, MODE_PRIVATE);
        monitorPreferences.registerOnSharedPreferenceChangeListener(monitorPreferenceListener);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || event.getPackageName() == null) {
            return;
        }

        String packageName = event.getPackageName().toString();
        long eventTimeMillis = System.currentTimeMillis();
        if (packageName.equals(lastPackageName)
            && eventTimeMillis - lastEventTimeMillis < DUPLICATE_EVENT_WINDOW_MILLIS) {
            return;
        }

        lastPackageName = packageName;
        lastEventTimeMillis = eventTimeMillis;

        if (isPackageOverlayEnabled(this)) {
            showPackageName(packageName);
        } else {
            removePackageNameOverlay();
        }

        if (isAutomationEnabled(this)) {
            updateBettboxState(packageName);
        } else {
            mainHandler.removeCallbacks(stopBettboxWhenStillOnLauncher);
        }
    }

    @Override
    public void onInterrupt() {
        mainHandler.removeCallbacks(stopBettboxWhenStillOnLauncher);
        removePackageNameOverlay();
    }

    private void showPackageName(String packageName) {
        if (packageNameView == null) {
            windowManager = getSystemService(WindowManager.class);
            packageNameView = createPackageNameView();
            WindowManager.LayoutParams layoutParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    -3);
            layoutParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            layoutParams.y = dpToPixels(96);
            windowManager.addView(packageNameView, layoutParams);
        }

        packageNameView.setText(packageName);
    }

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacks(stopBettboxWhenStillOnLauncher);
        removePackageNameOverlay();
        if (monitorPreferences != null) {
            monitorPreferences.unregisterOnSharedPreferenceChangeListener(monitorPreferenceListener);
        }
        if (appListStore != null) {
            appListStore.close();
        }
        super.onDestroy();
    }

    private TextView createPackageNameView() {
        TextView textView = new TextView(this);
        int horizontalPadding = dpToPixels(12);
        int verticalPadding = dpToPixels(8);
        textView.setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding);
        textView.setTextColor(Color.WHITE);
        textView.setTextSize(14);

        GradientDrawable background = new GradientDrawable();
        background.setColor(0xCC202124);
        background.setCornerRadius(dpToPixels(6));
        textView.setBackground(background);
        return textView;
    }

    private void removePackageNameOverlay() {
        if (packageNameView != null && windowManager != null) {
            windowManager.removeView(packageNameView);
        }
        packageNameView = null;
        windowManager = null;
    }

    private void updateBettboxState(String packageName) {
        if (isControlledApp(packageName) && !bettboxRequestedRunning) {
            mainHandler.removeCallbacks(stopBettboxWhenStillOnLauncher);
            controlBettbox(BETTBOX_ACTION_START);
            bettboxRequestedRunning = true;
            return;
        }

        if (!isLauncherPackage(packageName)) {
            mainHandler.removeCallbacks(stopBettboxWhenStillOnLauncher);
            return;
        }

        if (bettboxRequestedRunning) {
            mainHandler.removeCallbacks(stopBettboxWhenStillOnLauncher);
            mainHandler.postDelayed(stopBettboxWhenStillOnLauncher, LAUNCHER_STOP_DELAY_MILLIS);
        }
    }

    private boolean isControlledApp(String packageName) {
        return appListStore != null && appListStore.contains(packageName);
    }

    private boolean isLauncherPackage(String packageName) {
        Intent homeIntent = new Intent(Intent.ACTION_MAIN);
        homeIntent.addCategory(Intent.CATEGORY_HOME);
        homeIntent.setPackage(packageName);
        return getPackageManager().resolveActivity(homeIntent, 0) != null;
    }

    private void controlBettbox(String action) {
        Intent intent = new Intent(action);
        intent.setComponent(new ComponentName(BETTBOX_PACKAGE, BETTBOX_CONTROL_ACTIVITY));
        intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TASK
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            startActivity(intent);
        } catch (RuntimeException ignored) {
            // Bettbox may not be installed or may reject the external control intent.
        }
    }

    private int dpToPixels(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }
}