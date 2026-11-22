package com.ransomguard.analysis;

public interface DetectionEngine {
    AnalysisResult analyze(AnalysisRequest request) throws DetectionEngineException;
}
