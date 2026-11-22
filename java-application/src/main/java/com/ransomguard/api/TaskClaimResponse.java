package com.ransomguard.api;

import com.ransomguard.analysis.AnalysisTaskRecord;

public record TaskClaimResponse(String status, AnalysisTaskRecord task) {
    public static TaskClaimResponse idle() {
        return new TaskClaimResponse("IDLE", null);
    }

    public static TaskClaimResponse assigned(AnalysisTaskRecord task) {
        return new TaskClaimResponse("ASSIGNED", task);
    }
}
