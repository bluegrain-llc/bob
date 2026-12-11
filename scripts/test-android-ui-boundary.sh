#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
fixture=$(mktemp -d android/app/src/main/java/lint_probe.XXXXXX)
log=$(mktemp)
trap 'rm -rf -- "$fixture"; rm -f -- "$log"' EXIT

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

if android/gradlew -p android :app:lintDebug --console=plain "$@" > "$log" 2>&1; then
    cat "$log"
    echo 'Android lint accepted the forbidden native UI fixtures' >&2
    exit 1
fi
report=android/app/build/intermediates/lint_intermediate_text_report/debug/lintReportDebug/lint-results-debug.txt
for source in CrossFamilyImport SharedWidgetImport SharedAndroidView; do
    if ! grep -F "$fixture/$source.kt:" "$report" | grep -E 'Error: .*\[GarageAidNativeUiBoundary([[:space:]]|\])'; then
        cat "$log"
        echo "Missing boundary diagnostic for $source" >&2
        exit 1
    fi
done
