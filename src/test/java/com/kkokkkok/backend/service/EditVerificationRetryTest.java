package com.kkokkkok.backend.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EditVerificationRetryTest {
    @Test
    void onlyAReInspectionThatEndedWithoutAResultIsStartedAgain() {
        assertTrue(EditService.verificationNeedsRetry("failed"));
        assertTrue(EditService.verificationNeedsRetry("cancelled"));
        assertTrue(EditService.verificationNeedsRetry(null));
        assertFalse(EditService.verificationNeedsRetry("queued"));
        assertFalse(EditService.verificationNeedsRetry("processing"));
        assertFalse(EditService.verificationNeedsRetry("completed"));
    }
}
