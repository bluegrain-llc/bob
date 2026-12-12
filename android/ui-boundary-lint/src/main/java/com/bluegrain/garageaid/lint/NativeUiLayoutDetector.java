package com.bluegrain.garageaid.lint;

import com.android.resources.ResourceFolderType;
import com.android.tools.lint.detector.api.Category;
import com.android.tools.lint.detector.api.Implementation;
import com.android.tools.lint.detector.api.Issue;
import com.android.tools.lint.detector.api.ResourceXmlDetector;
import com.android.tools.lint.detector.api.Scope;
import com.android.tools.lint.detector.api.Severity;
import com.android.tools.lint.detector.api.XmlContext;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.util.Collection;
import java.util.List;

public final class NativeUiLayoutDetector extends ResourceXmlDetector {
    static final Issue ISSUE = Issue.create(
        "GarageAidNativeLayoutOwnership", "Device-family Android layouts",
        "App-owned layouts belong to one device family. Use the phone_ or tablet_ prefix and keep layout references within that family.",
        Category.CORRECTNESS, 8, Severity.ERROR, new Implementation(NativeUiLayoutDetector.class, Scope.RESOURCE_FILE_SCOPE));

    @Override
    public boolean appliesTo(ResourceFolderType folderType) {
        return folderType == ResourceFolderType.LAYOUT;
    }

    @Override
    public void visitDocument(XmlContext context, Document document) {
        if (context.getProject().isLibrary()) return;
        String family = UiBoundaryRules.layoutFamily(context.file.getName());
        if (family.isEmpty()) {
            var root = document.getDocumentElement();
            context.report(ISSUE, root, context.getLocation(root), "Give the layout a phone_ or tablet_ prefix.");
        }
        var elements = document.getElementsByTagName("*");
        for (int index = 0; index < elements.getLength(); index++) {
            Element element = (Element) elements.item(index);
            String viewClass = element.getTagName();
            if (viewClass.equals("view")) viewClass = element.getAttribute("class");
            String viewFamily = UiBoundaryRules.family(viewClass);
            if (!viewFamily.isEmpty() && !family.equals(viewFamily)) {
                context.report(ISSUE, element, context.getLocation(element), "Use custom views from the same device family.");
            }
        }
    }

    @Override
    public Collection<String> getApplicableAttributes() {
        return List.of("layout");
    }

    @Override
    public void visitAttribute(XmlContext context, Attr attribute) {
        if (context.getProject().isLibrary()) return;
        String reference = attribute.getValue();
        String family = UiBoundaryRules.layoutFamily(context.file.getName());
        if (reference.startsWith("@layout/")
            && !UiBoundaryRules.ownsLayout(family, reference.substring("@layout/".length()))) {
            context.report(ISSUE, attribute, context.getLocation(attribute), "Reference layouts from the same device family.");
        }
    }
}
