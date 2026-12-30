package com.gradescan.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gradescan.local.domain.update.GitHubReleaseChecker
import com.gradescan.local.domain.update.UpdateCheckResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GitHubReleaseCheckerInstrumentedTest {
    private val releasesJson = """
        [
          {
            "tag_name": "v0.2.0-beta.1",
            "name": "旧测试版",
            "html_url": "https://github.com/Gr402/grade-scan-app/releases/tag/v0.2.0-beta.1",
            "body": "old",
            "prerelease": true,
            "draft": false,
            "published_at": "2026-01-01T00:00:00Z"
          },
          {
            "tag_name": "v0.3.0-beta.2",
            "name": "新测试版",
            "html_url": "https://github.com/Gr402/grade-scan-app/releases/tag/v0.3.0-beta.2",
            "body": "new",
            "prerelease": true,
            "draft": false,
            "published_at": "2026-12-30T00:00:00Z"
          },
          {
            "tag_name": "v9.9.9",
            "name": "草稿",
            "html_url": "https://github.com/Gr402/grade-scan-app/releases/tag/v9.9.9",
            "body": "draft",
            "prerelease": false,
            "draft": true,
            "published_at": "2026-12-31T00:00:00Z"
          },
          {
            "tag_name": "not-a-version",
            "name": "无版本",
            "html_url": "javascript:alert(1)",
            "body": "",
            "prerelease": false,
            "draft": false
          }
        ]
    """.trimIndent()

    @Test fun parsesReleasesSkipsDraftsAndConstrainsExternalUrl() {
        val releases = GitHubReleaseChecker.parseReleases(releasesJson)
        assertEquals(3, releases.size)
        assertFalse(releases.any { it.tag == "v9.9.9" })
        val suspicious = releases.first { it.tag == "not-a-version" }
        assertEquals(GitHubReleaseChecker.RELEASES_PAGE_URL, suspicious.htmlUrl)
        val newBeta = releases.first { it.tag == "v0.3.0-beta.2" }
        assertEquals("新测试版", newBeta.name)
        assertTrue(newBeta.prerelease)
        assertEquals("new", newBeta.body)
    }

    @Test fun choosesGreatestVersionIncludingPrereleasesNotArrayOrder() {
        val releases = GitHubReleaseChecker.parseReleases(releasesJson)
        val available = GitHubReleaseChecker.evaluate("0.3.0-beta.1", releases)
        assertTrue(available is UpdateCheckResult.UpdateAvailable)
        assertEquals("v0.3.0-beta.2", (available as UpdateCheckResult.UpdateAvailable).latest.tag)

        val upToDate = GitHubReleaseChecker.evaluate("0.3.0", releases)
        assertTrue(upToDate is UpdateCheckResult.UpToDate)
        assertEquals("v0.3.0-beta.2", (upToDate as UpdateCheckResult.UpToDate).latestTag)

        val current = GitHubReleaseChecker.evaluate("0.3.0-beta.2", releases)
        assertTrue(current is UpdateCheckResult.UpToDate)
    }

    @Test fun emptyOrInvalidInputProducesFailureInsteadOfAnUpdate() {
        assertTrue(GitHubReleaseChecker.evaluate("0.3.0-beta.1", emptyList()) is UpdateCheckResult.Failure)
        val onlyInvalid = GitHubReleaseChecker.parseReleases(releasesJson).filter { it.tag == "not-a-version" }
        assertTrue(GitHubReleaseChecker.evaluate("0.3.0-beta.1", onlyInvalid) is UpdateCheckResult.Failure)
        assertTrue(GitHubReleaseChecker.evaluate("not-a-version", emptyList()) is UpdateCheckResult.Failure)
    }
}
