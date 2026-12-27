package com.panel.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalRepoFetcherTest {
    @Test
    fun githubRepositoryUrlUsesHttpsCodeloadArchive() {
        assertEquals(
            "https://codeload.github.com/owner/repo/zip/refs/heads/main",
            LocalRepoFetcher.archiveUrl("https://github.com/owner/repo", "main")
        )
    }

    @Test
    fun giteeRepositoryUrlUsesHttpsArchive() {
        assertEquals(
            "https://gitee.com/owner/repo/repository/archive/dev.zip",
            LocalRepoFetcher.archiveUrl("https://gitee.com/owner/repo", "dev")
        )
    }
}
