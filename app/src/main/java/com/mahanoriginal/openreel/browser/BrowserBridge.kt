package com.mahanoriginal.openreel.browser

import android.webkit.JavascriptInterface

class BrowserBridge(
    private val onPopupBlockedCb: () -> Unit,
    private val onCosmeticBlockedCb: (Int) -> Unit,
    private val onMetadataCb: (url: String, title: String, coverUrl: String) -> Unit,
    private val onVideoProgressCb: (url: String, seconds: Double) -> Unit,
    private val onTrackerSnapshotCb: (snapshotJson: String) -> Unit = {},
    private val onRuleValidationResultCb: (reqId: String, resultJson: String) -> Unit = { _, _ -> }
) {
    @JavascriptInterface
    fun onPopupBlocked() {
        onPopupBlockedCb()
    }

    @JavascriptInterface
    fun onCosmeticBlocked(count: Int) {
        if (count > 0) onCosmeticBlockedCb(count)
    }

    @JavascriptInterface
    fun onPageMetadata(url: String, title: String, coverUrl: String) {
        onMetadataCb(url, title, coverUrl)
    }

    @JavascriptInterface
    fun onVideoProgress(url: String, seconds: Double) {
        onVideoProgressCb(url, seconds)
    }

    @JavascriptInterface
    fun onTrackerSnapshot(snapshotJson: String) {
        onTrackerSnapshotCb(snapshotJson)
    }

    @JavascriptInterface
    fun onRuleValidationResult(reqId: String, resultJson: String) {
        onRuleValidationResultCb(reqId, resultJson)
    }
}
