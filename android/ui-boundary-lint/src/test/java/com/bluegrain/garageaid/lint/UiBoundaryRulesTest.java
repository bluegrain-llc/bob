package com.bluegrain.garageaid.lint;

import org.junit.Test;

import static com.bluegrain.garageaid.lint.UiBoundaryRules.APP;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public final class UiBoundaryRulesTest {
    @Test
    public void phoneCannotImportATabletWidgetEvenThroughAnAlias() {
        String target = UiBoundaryRules.importTarget("import " + APP + ".ui.tablet.TaskAction as TabletAction");
        assertNotNull(UiBoundaryRules.violation(APP + ".ui.phone", target, false));
    }

    @Test
    public void hostMaySelectRootsAndSharedCodeMayUseSemantics() {
        assertNull(UiBoundaryRules.violation(APP, APP + ".ui.phone.PhoneRoot", true));
        assertNotNull(UiBoundaryRules.violation(APP, APP + ".ui.phone.TaskAction", false));
        assertNull(UiBoundaryRules.violation(APP, "androidx.compose.ui.semantics.SemanticsNode", false));
        assertNotNull(UiBoundaryRules.violation(APP, "androidx.compose.material3.Button", false));
    }
}
