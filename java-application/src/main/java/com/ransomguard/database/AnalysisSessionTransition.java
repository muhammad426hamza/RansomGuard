package com.ransomguard.database;

/** Describes an atomic move from one analysis window to the next. */
public record AnalysisSessionTransition(AnalysisSession previousSession, AnalysisSession activeSession) {
}
