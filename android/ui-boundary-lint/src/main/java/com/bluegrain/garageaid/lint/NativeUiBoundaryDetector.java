package com.bluegrain.garageaid.lint;

import com.android.tools.lint.client.api.UElementHandler;
import com.android.tools.lint.detector.api.Category;
import com.android.tools.lint.detector.api.Detector;
import com.android.tools.lint.detector.api.Implementation;
import com.android.tools.lint.detector.api.Issue;
import com.android.tools.lint.detector.api.JavaContext;
import com.android.tools.lint.detector.api.Scope;
import com.android.tools.lint.detector.api.Severity;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import org.jetbrains.kotlin.psi.KtFile;
import org.jetbrains.uast.UAnnotation;
import org.jetbrains.uast.UCallExpression;
import org.jetbrains.uast.UClass;
import org.jetbrains.uast.UElement;
import org.jetbrains.uast.UImportStatement;
import org.jetbrains.uast.UMethod;
import org.jetbrains.uast.USimpleNameReferenceExpression;
import org.jetbrains.uast.UTypeReferenceExpression;

import java.util.List;

public final class NativeUiBoundaryDetector extends Detector implements Detector.UastScanner {
    static final Issue ISSUE = Issue.create(
        "GarageAidNativeUiBoundary", "Native UI family boundary",
        "Phone and tablet own their visual components. Shared code provides data, services and accessibility semantics.",
        Category.CORRECTNESS, 8, Severity.ERROR,
        new Implementation(NativeUiBoundaryDetector.class, Scope.JAVA_FILE_SCOPE));

    @Override
    public List<Class<? extends UElement>> getApplicableUastTypes() {
        return List.of(UImportStatement.class, UCallExpression.class, USimpleNameReferenceExpression.class,
            UTypeReferenceExpression.class, UClass.class, UMethod.class);
    }

    @Override
    public UElementHandler createUastHandler(JavaContext context) {
        if (context.getUastFile() == null || context.getProject().isLibrary()) return null;
        // The debug harness supplies a synthetic screen to MediaProjection tests.
        if (context.file.toPath().endsWith("src/debug/java/com/bluegrain/garageaid/CaptureHarness.kt")) return null;
        String sourcePackage = context.getUastFile().getPackageName();
        boolean host = sourcePackage.equals(UiBoundaryRules.APP) && context.file.getName().equals("MainActivity.kt");
        boolean shared = UiBoundaryRules.family(sourcePackage).isEmpty();

        return new UElementHandler() {
            @Override
            public void visitImportStatement(UImportStatement node) {
                String target = UiBoundaryRules.importTarget(node.asSourceString());
                check(node, target);
            }

            @Override
            public void visitCallExpression(UCallExpression node) {
                PsiMethod target = node.resolve();
                PsiClass owner = target == null ? null : target.getContainingClass();
                if (shared && target != null && owner != null && isLayoutCall(target.getName(), owner)) {
                    report(node, "Install or inflate Android layouts inside a device family.");
                    return;
                }
                if (shared && target != null && target.isConstructor() && owner != null
                    && ("android.view.View".equals(owner.getQualifiedName())
                        || context.getEvaluator().extendsClass(owner, "android.view.View", true))) {
                    report(node, "Construct Android views inside a device family.");
                    return;
                }
                checkResolved(node, target);
            }

            private boolean isLayoutCall(String method, PsiClass owner) {
                String name = owner.getQualifiedName();
                if ("inflate".equals(method)) {
                    return "android.view.LayoutInflater".equals(name) || "android.view.View".equals(name)
                        || context.getEvaluator().extendsClass(owner, "android.view.LayoutInflater", true);
                }
                return ("setContentView".equals(method) || "addContentView".equals(method))
                    && ("android.app.Activity".equals(name) || "android.app.Dialog".equals(name)
                        || "android.view.Window".equals(name)
                        || context.getEvaluator().extendsClass(owner, "android.app.Activity", true)
                        || context.getEvaluator().extendsClass(owner, "android.app.Dialog", true)
                        || context.getEvaluator().extendsClass(owner, "android.view.Window", true));
            }

            @Override
            public void visitSimpleNameReferenceExpression(USimpleNameReferenceExpression node) {
                for (UElement parent = node.getUastParent(); parent != null; parent = parent.getUastParent()) {
                    if (parent instanceof UImportStatement) return;
                    if (parent instanceof UMethod || parent instanceof UClass) break;
                }
                checkResolved(node, node.resolve());
            }

            @Override
            public void visitTypeReferenceExpression(UTypeReferenceExpression node) {
                check(node, node.getType().getCanonicalText());
            }

            @Override
            public void visitClass(UClass node) {
                if (shared && context.getEvaluator().extendsClass(node.getJavaPsi(), "android.view.View", true)) {
                    report(node, "Declare app-owned Android views inside a device family.");
                }
            }

            @Override
            public void visitMethod(UMethod node) {
                if (!shared) return;
                for (UAnnotation annotation : node.getUAnnotations()) {
                    if (!"androidx.compose.runtime.Composable".equals(annotation.getQualifiedName())) continue;
                    if (sourcePackage.equals(UiBoundaryRules.APP) && context.file.getName().equals("UiFilesystem.kt")
                        && List.of("UiLocation", "UiDynamicDirectory").contains(node.getName())) continue;
                    report(node, "Place app-owned composable functions inside a device family.");
                }
            }

            private void checkResolved(UElement node, PsiElement element) {
                if (element == null) return;
                if (element instanceof PsiClass type && type.getQualifiedName() != null) {
                    check(node, type.getQualifiedName());
                    return;
                }
                if (element instanceof PsiMember member && member.getContainingClass() != null) {
                    PsiClass owner = member.getContainingClass();
                    String qualified = owner.getQualifiedName();
                    if (qualified != null) {
                        String family = UiBoundaryRules.family(qualified);
                        check(node, family.isEmpty() ? qualified : family + "." + member.getName());
                    }
                    return;
                }
                if (element.getContainingFile() instanceof KtFile file) {
                    String pkg = file.getPackageFqName().asString();
                    String name = element instanceof com.intellij.psi.PsiNamedElement named ? named.getName() : "";
                    check(node, pkg + "." + name);
                } else if (element.getContainingFile() instanceof PsiJavaFile file) {
                    check(node, file.getPackageName());
                }
            }

            private void check(UElement node, String target) {
                boolean selectsRoot = host && UiBoundaryRules.isRoot(target) &&
                    (node instanceof UImportStatement || inOnCreate(node));
                String violation = UiBoundaryRules.violation(sourcePackage, target, selectsRoot);
                if (violation != null) report(node, violation);
            }

            private boolean inOnCreate(UElement node) {
                for (UElement parent = node.getUastParent(); parent != null; parent = parent.getUastParent()) {
                    if (parent instanceof UMethod method) return method.getName().equals("onCreate");
                }
                return false;
            }

            private void report(UElement node, String message) {
                context.report(ISSUE, node, context.getLocation(node), message);
            }
        };
    }
}
