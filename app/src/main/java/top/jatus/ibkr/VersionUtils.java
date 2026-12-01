package top.jatus.ibkr;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compares release tags such as {@code v26.11.6} with the version baked into the APK.
 */
final class VersionUtils {
    private static final Pattern NUMBER = Pattern.compile("(\\d+)");
    private static final Pattern VERSION = Pattern.compile("^[vV]?\\d+(\\.\\d+)*$");

    private VersionUtils() {
    }

    static boolean isComparable(String version) {
        return version != null && VERSION.matcher(version.trim()).matches();
    }

    static boolean isNewer(String latest, String current) {
        int[] latestParts = parseVersion(latest);
        int[] currentParts = parseVersion(current);
        for (int i = 0; i < latestParts.length; i++) {
            if (latestParts[i] > currentParts[i]) {
                return true;
            }
            if (latestParts[i] < currentParts[i]) {
                return false;
            }
        }
        return false;
    }

    private static int[] parseVersion(String version) {
        int[] result = new int[4];
        if (version == null) {
            return result;
        }
        String cleaned = version.trim().replaceFirst("^[vV]", "");
        String[] parts = cleaned.split("\\.");
        for (int i = 0; i < result.length && i < parts.length; i++) {
            Matcher matcher = NUMBER.matcher(parts[i]);
            if (!matcher.find()) {
                break;
            }
            try {
                result[i] = Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                break;
            }
        }
        return result;
    }
}
