package com.bluegrain.garageaid.lint;

final class UiBoundaryRules {
    static final String APP = "com.bluegrain.garageaid";
    private static final String PHONE = APP + ".ui.phone";
    private static final String TABLET = APP + ".ui.tablet";
    static final String APP_LAYOUT = APP + ".R.layout";

    static String family(String name) {
        if (inPackage(name, PHONE)) return PHONE;
        if (inPackage(name, TABLET)) return TABLET;
        return "";
    }

    static String importTarget(String source) {
        return source.strip().replaceFirst("^import\\s+", "").split("[;\\s]", 2)[0];
    }

    static String violation(String sourcePackage, String target, boolean hostRootCall) {
        String family = family(sourcePackage);
        if (target.startsWith(APP_LAYOUT + ".") && !ownsLayout(family, target.substring(APP_LAYOUT.length() + 1))) {
            return "Reference app-owned layouts from their device family.";
        }
        String targetFamily = family(target);
        if (!targetFamily.isEmpty() && !family.equals(targetFamily) && !hostRootCall) {
            return "Keep native UI references inside their device family. The Android host may select the two roots.";
        }
        if (family.isEmpty() && isVisualApi(target)) {
            return "Place visual Compose and Android view code inside ui.phone or ui.tablet.";
        }
        return null;
    }

    static boolean ownsLayout(String family, String name) {
        return (!family.isEmpty() && family.equals(layoutFamily(name)));
    }

    static String layoutFamily(String name) {
        if (name.startsWith("phone_")) return PHONE;
        if (name.startsWith("tablet_")) return TABLET;
        return "";
    }

    static boolean isRoot(String target) {
        return target.equals(PHONE + ".PhoneRoot") || target.equals(TABLET + ".TabletRoot");
    }

    static boolean inPackage(String name, String namespace) {
        return name.equals(namespace) || name.startsWith(namespace + ".");
    }

    private static boolean isVisualApi(String target) {
        return inPackage(target, "androidx.compose.foundation")
            || inPackage(target, "androidx.compose.material")
            || inPackage(target, "androidx.compose.material3")
            || inPackage(target, "androidx.compose.animation")
            || inPackage(target, "androidx.compose.ui.layout")
            || inPackage(target, "androidx.compose.ui.draw")
            || inPackage(target, "androidx.compose.ui.graphics.drawscope")
            || inPackage(target, "androidx.compose.ui.window")
            || inPackage(target, "androidx.compose.ui.viewinterop")
            || inPackage(target, "android.widget")
            || inPackage(target, "android.app.Dialog")
            || inPackage(target, "android.app.AlertDialog")
            || inPackage(target, "android.webkit.WebView");
    }

    private UiBoundaryRules() {}
}
