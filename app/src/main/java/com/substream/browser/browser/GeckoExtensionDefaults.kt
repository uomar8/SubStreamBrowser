package com.substream.browser.browser

/**
 * Curated Firefox add-on catalog and extension constants extracted from [GeckoBrowserManager]
 * for clean line-count headroom.
 */
internal object GeckoExtensionDefaults {
    const val EXT_URI = "resource://android/assets/extensions/media_extractor/"
    const val EXT_ID = "media-extractor@substream.browser"
    const val NATIVE_APP_ID = "substream_media"
    const val ADGUARD_XPI_URL =
        "https://addons.mozilla.org/firefox/downloads/latest/adguard-adblocker/latest.xpi"
    const val ADGUARD_ID_HINT = "adguard"

    val curatedAddons = listOf(
        FirefoxAddonState(
            key = "adguard",
            name = "AdGuard AdBlocker",
            idHint = "adguard",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/adguard-adblocker/latest.xpi",
            description = "Blocks ads, popups & trackers cleanly",
        ),
        FirefoxAddonState(
            key = "ublock",
            name = "uBlock Origin",
            idHint = "ublock",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi",
            description = "Lightweight wide-spectrum content blocker",
        ),
        FirefoxAddonState(
            key = "darkreader",
            name = "Dark Reader",
            idHint = "darkreader",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/darkreader/latest.xpi",
            description = "Force dark theme on bright websites",
        ),
        FirefoxAddonState(
            key = "sponsorblock",
            name = "SponsorBlock",
            idHint = "sponsorblock",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/sponsorblock/latest.xpi",
            description = "Skip sponsor segments on YouTube",
        ),
    )
}
