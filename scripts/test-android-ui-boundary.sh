#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
fixture=$(mktemp -d android/app/src/main/java/lint_probe.XXXXXX)
log=$(mktemp)
resources=android/app/src/main/res/layout
shared_xml="$resources/garageaid_shared_ui_probe.xml"
tablet_xml="$resources/tablet_garageaid_ui_probe.xml"
phone_xml="$resources/phone_garageaid_ui_probe.xml"
trap 'rm -rf -- "$fixture"; rm -f -- "$log"' EXIT
mkdir -p "$resources"
for layout in "$shared_xml" "$tablet_xml" "$phone_xml"; do
    if [[ -e "$layout" ]]; then
        echo "Lint fixture already exists: $layout" >&2
        exit 1
    fi
done
trap 'rm -rf -- "$fixture"; rm -f -- "$log" "$shared_xml" "$tablet_xml" "$phone_xml"; rmdir "$resources" 2>/dev/null || true' EXIT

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

if android/gradlew -p android :app:lintDebug --console=plain "$@" > "$log" 2>&1; then
    cat "$log"
    echo 'Android lint accepted the forbidden native UI fixtures' >&2
    exit 1
fi
report=android/app/build/intermediates/lint_intermediate_text_report/debug/lintReportDebug/lint-results-debug.txt
for source in CrossFamilyImport SharedWidgetImport SharedAndroidView SharedLayout SharedContentView SharedPlatformDialog CrossFamilyLayout; do
    if ! grep -F "$fixture/$source.kt:" "$report" | grep -E 'Error: .*\[GarageAidNativeUiBoundary([[:space:]]|\])'; then
        cat "$log"
        echo "Missing boundary diagnostic for $source" >&2
        exit 1
    fi
done
while read -r layout line message; do
    if ! grep -F "$layout:$line: Error: $message " "$report" | grep -E '\[GarageAidNativeLayoutOwnership([[:space:]]|\])'; then
        cat "$log"
        echo "Missing layout ownership diagnostic for $layout:$line" >&2
        exit 1
    fi
done <<EOF
$shared_xml 1 Give the layout a phone_ or tablet_ prefix.
$phone_xml 4 Reference layouts from the same device family.
$phone_xml 5 Use custom views from the same device family.
$phone_xml 7 Use custom views from the same device family.
EOF
