#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
project=$(mktemp -d)
trap 'rm -rf -- "$project"' EXIT
fixture="$project/src/main/java"
resources="$project/src/main/res/layout"
mkdir -p "$fixture" "$resources"
shared_xml="$resources/garageaid_shared_ui_probe.xml"
tablet_xml="$resources/tablet_garageaid_ui_probe.xml"
phone_xml="$resources/phone_garageaid_ui_probe.xml"
log="$project/lint.log"

cat > "$project/build.gradle.kts" <<'EOF'
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bluegrain.garageaid"
    compileSdk = 36
    defaultConfig { minSdk = 30 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    lintChecks(project(":ui-boundary-lint"))
}
EOF
cat > "$project/src/main/AndroidManifest.xml" <<'EOF'
<manifest />
EOF
cat > "$fixture/TaskAction.kt" <<'EOF'
package com.bluegrain.garageaid.ui.tablet

object TaskAction
EOF

cat > "$fixture/CrossFamilyImport.kt" <<'EOF'
package com.bluegrain.garageaid.ui.phone

import com.bluegrain.garageaid.ui.tablet.TaskAction as TabletAction
EOF
cat > "$fixture/SharedWidgetImport.kt" <<'EOF'
package com.bluegrain.shared

import com.bluegrain.garageaid.ui.tablet.TaskAction
EOF
cat > "$fixture/SharedAndroidView.kt" <<'EOF'
package com.bluegrain.shared

internal fun sharedWidget(context: android.content.Context) = android.view.View(context)
EOF
cat > "$fixture/SharedLayout.kt" <<'EOF'
package com.bluegrain.shared

internal fun sharedLayout(context: android.content.Context) =
    android.view.LayoutInflater.from(context).inflate(android.R.layout.simple_list_item_1, null)
EOF
cat > "$fixture/SharedContentView.kt" <<'EOF'
package com.bluegrain.shared

internal fun sharedContentView(activity: android.app.Activity) =
    activity.setContentView(android.R.layout.simple_list_item_1)
EOF
cat > "$fixture/SharedPlatformDialog.kt" <<'EOF'
package com.bluegrain.shared

internal fun sharedPicker(context: android.content.Context) =
    android.app.DatePickerDialog(context, null, 2026, 11, 11)
EOF
cat > "$fixture/CrossFamilyLayout.kt" <<'EOF'
package com.bluegrain.garageaid.ui.phone

import com.bluegrain.garageaid.R

internal fun crossFamilyLayout() = R.layout.tablet_garageaid_ui_probe
EOF
cat > "$fixture/TabletLayoutProbe.kt" <<'EOF'
package com.bluegrain.garageaid.ui.tablet

class TabletLayoutProbe(context: android.content.Context, attrs: android.util.AttributeSet?) :
    android.view.View(context, attrs)
EOF

cat > "$shared_xml" <<'EOF'
<View xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="match_parent" />
EOF
cp "$shared_xml" "$tablet_xml"
cat > "$phone_xml" <<'EOF'
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="match_parent">
    <include layout="@layout/tablet_garageaid_ui_probe" />
    <com.bluegrain.garageaid.ui.tablet.TabletLayoutProbe
        android:layout_width="match_parent" android:layout_height="wrap_content" />
    <view class="com.bluegrain.garageaid.ui.tablet.TabletLayoutProbe"
        android:layout_width="match_parent" android:layout_height="wrap_content" />
</FrameLayout>
EOF

# The fixture exercises the detector. Confirm the production app still consumes it.
android/gradlew -p android :app:dependencyInsight --configuration lintChecks \
    --dependency ui-boundary-lint --console=plain "$@" > "$log" 2>&1 || {
        cat "$log"
        exit 1
    }
if ! grep -Fxq 'project :ui-boundary-lint' "$log"; then
    cat "$log"
    echo 'The Android app must use the native UI lint plugin' >&2
    exit 1
fi

if android/gradlew -p android :ui-boundary-probe:lintDebug --console=plain -PgarageaidUiBoundaryProbeDir="$project" "$@" > "$log" 2>&1; then
    cat "$log"
    echo 'Android lint accepted the forbidden native UI fixtures' >&2
    exit 1
fi
report="$project/build/intermediates/lint_intermediate_text_report/debug/lintReportDebug/lint-results-debug.txt"
if [[ ! -f "$report" ]]; then
    cat "$log"
    echo 'Android lint failed before producing the native UI fixture report' >&2
    exit 1
fi
for source in CrossFamilyImport SharedWidgetImport SharedAndroidView SharedLayout SharedContentView SharedPlatformDialog CrossFamilyLayout; do
    if ! grep -F "src/main/java/$source.kt:" "$report" | grep -E 'Error: .*\[GarageAidNativeUiBoundary([[:space:]]|\])'; then
        cat "$log"
        echo "Missing boundary diagnostic for $source" >&2
        exit 1
    fi
done
while read -r layout line message; do
    if ! grep -F "src/main/res/layout/$layout:$line: Error: $message " "$report" | grep -E '\[GarageAidNativeLayoutOwnership([[:space:]]|\])'; then
        cat "$log"
        echo "Missing layout ownership diagnostic for $layout:$line" >&2
        exit 1
    fi
done <<EOF
garageaid_shared_ui_probe.xml 1 Give the layout a phone_ or tablet_ prefix.
phone_garageaid_ui_probe.xml 4 Reference layouts from the same device family.
phone_garageaid_ui_probe.xml 5 Use custom views from the same device family.
phone_garageaid_ui_probe.xml 7 Use custom views from the same device family.
EOF
