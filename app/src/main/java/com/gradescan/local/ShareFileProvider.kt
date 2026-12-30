package com.gradescan.local

import androidx.core.content.FileProvider

/**
 * Production FileProvider for sharing generated ZIPs with WeChat. A named subclass keeps it
 * separate from the debug-only `androidx.core.content.FileProvider` (`.debugfiles`) provider so
 * both can coexist in debug builds.
 */
class ShareFileProvider : FileProvider()
