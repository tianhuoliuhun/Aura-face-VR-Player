package com.example.vr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubUpdateCheckerTest {

    @Test
    fun newerPatchAndMinorVersionsReturnTrue() {
        assertTrue(GitHubUpdateChecker.isNewerVersion("v2.8.20", "2.8.19"))
        assertTrue(GitHubUpdateChecker.isNewerVersion("v2.9.0", "2.8.19"))
        assertTrue(GitHubUpdateChecker.isNewerVersion("3.0.0", "2.8.19"))
    }

    @Test
    fun sameOrOlderVersionsReturnFalse() {
        assertFalse(GitHubUpdateChecker.isNewerVersion("v2.8.19", "2.8.19"))
        assertFalse(GitHubUpdateChecker.isNewerVersion("v2.8.18", "2.8.19"))
        assertFalse(GitHubUpdateChecker.isNewerVersion("v2.7.99", "2.8.19"))
    }

    @Test
    fun differentSegmentCountsCompareCleanly() {
        assertTrue(GitHubUpdateChecker.isNewerVersion("v2.8.19.1", "2.8.19"))
        assertFalse(GitHubUpdateChecker.isNewerVersion("v2.8", "2.8.19"))
    }
}
