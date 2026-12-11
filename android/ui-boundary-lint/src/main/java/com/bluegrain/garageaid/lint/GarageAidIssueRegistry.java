package com.bluegrain.garageaid.lint;

import com.android.tools.lint.client.api.IssueRegistry;
import com.android.tools.lint.detector.api.Issue;

import java.util.List;

public final class GarageAidIssueRegistry extends IssueRegistry {
    @Override
    public int getApi() {
        return com.android.tools.lint.detector.api.ApiKt.CURRENT_API;
    }

    @Override
    public List<Issue> getIssues() {
        return List.of(NativeUiBoundaryDetector.ISSUE, NativeUiLayoutDetector.ISSUE);
    }
}
