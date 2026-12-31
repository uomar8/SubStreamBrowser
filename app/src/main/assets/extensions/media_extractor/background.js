/**
 * GeckoView Built-in WebExtension Background Script
 *
 * Depends on url_utils.js, dedupe_store.js, and manifest_parser.js loaded first via manifest.json.
 *  - webRequest.onBeforeSendHeaders: captures Referer, Origin, Cookie, User-Agent, Authorization
 *  - webRequest.onHeadersReceived + filterResponseData: reads HLS/DASH/VTT/SRT bodies across all iframes
 *  - webNavigation.onCommitted vs onHistoryStateUpdated: distinguishes hard nav from SPA soft nav
 *  - runtime.connectNative("substream_media"): pushes structured detections to Kotlin
 */
(function initBackground(root) {
  const NATIVE_APP = "substream_media";
  const MAX_BODY_BYTES = 1_500_000;

  const {
    SEGMENT_EXT_RE,
    NON_SUBTITLE_VTT_URL_RE,
    THUMBNAIL_VTT_BODY_RE,
    AD_VIDEO_URL_RE,
    BYPASS_HOSTS_RE,
    REPLAY_HEADER_NAMES,
    isRealHttpUrl,
    classifyVideo,
    classifySubtitle,
    setPendingHeaders,
    getPendingHeaders,
    deletePendingHeaders,
    clearNavState,
    recordHlsMasterChildren,
    shouldSkipLiveHls,
    rewriteM3U8Absolute,
    summarizeHlsMaster,
    extractHlsSubtitles,
    extractDashSubtitles,
    cleanYoutubePlaybackUrl,
    extractFromYoutubePlayerJson,
  } = root.SubStreamExt;

  let nativePort = null;
  let lastActiveTabId = null;
  try {
    browser.tabs.onActivated.addListener((info) => {
      if (info && info.tabId != null) lastActiveTabId = info.tabId;
    });
  } catch (_) {}

  function ensureNativePort() {
    if (nativePort) return nativePort;
    try {
      const port = browser.runtime.connectNative(NATIVE_APP);
      port.onMessage.addListener((msg) => {
        if (!msg || !msg.type) return;
        if (msg.type === "PAUSE_ALL_VIDEOS" || msg.type === "RESCAN_DOM") {
          browser.tabs.query({ active: true }).then((activeTabs) => {
            if (activeTabs && activeTabs.length > 0) {
              for (const tab of activeTabs) {
                if (tab.id != null) {
                  lastActiveTabId = tab.id;
                  browser.tabs.sendMessage(tab.id, { type: msg.type }).catch(() => {});
                }
              }
              return;
            }
            if (lastActiveTabId != null) {
              browser.tabs.sendMessage(lastActiveTabId, { type: msg.type }).catch(() => {});
            }
            browser.tabs.query({}).then((allTabs) => {
              for (const tab of (allTabs || [])) {
                if (tab.id != null && tab.id !== lastActiveTabId) {
                  browser.tabs.sendMessage(tab.id, { type: msg.type }).catch(() => {});
                }
              }
            }).catch(() => {});
          }).catch(() => {});
        }
      });
      port.onDisconnect.addListener(() => {
        if (nativePort === port) nativePort = null;
      });
      nativePort = port;
    } catch (_) {
      nativePort = null;
    }
    return nativePort;
  }

  function sendNative(payload) {
    try {
      const port = ensureNativePort();
      if (port) {
        port.postMessage(payload);
        return;
      }
      browser.runtime.sendNativeMessage(NATIVE_APP, payload).catch(() => {});
    } catch (_) {}
  }

  ensureNativePort();

  function emitHlsBody(body, url, headers, source, fallbackLabel) {
    const isSubPlaylist = !/#EXT-X-STREAM-INF:/i.test(body) && /\.vtt(?:[?#\s]|$)/im.test(body);
    if (isSubPlaylist) {
      sendNative({ type: "SUBTITLE_DETECTED", url, format: "hls-vtt", source, label: "HLS Subtitle", headers });
      return;
    }
    const isMaster = /#EXT-X-STREAM-INF:|#EXT-X-MEDIA:/i.test(body);
    if (isMaster) {
      recordHlsMasterChildren(body, url);
    } else if (shouldSkipLiveHls(url)) {
      return;
    }
    const synthetic = rewriteM3U8Absolute(body, url);
    const hlsSummary = summarizeHlsMaster(body);
    sendNative({
      type: "VIDEO_DETECTED",
      url,
      streamType: "hls",
      source,
      evidence: synthetic ? "synthetic-hls" : "hls-body",
      label: hlsSummary ? `HLS (${hlsSummary})` : fallbackLabel,
      syntheticPlaylistBody: synthetic,
      headers,
    });
    extractHlsSubtitles(body, url, headers, sendNative);
  }

  function subtitleLabelFromUrl(url) {
    const raw = (url.split("/").pop() || "").split("?")[0] || "Subtitle";
    try { return decodeURIComponent(raw); } catch (_) { return raw; }
  }

  // 1. Capture outgoing request headers so Media3 OkHttpDataSource can replay protected streams
  browser.webRequest.onBeforeSendHeaders.addListener(
    (details) => {
      if (!details.requestHeaders) return;
      const captured = {};
      for (const h of details.requestHeaders) {
        const key = (h.name || "").toLowerCase();
        if (REPLAY_HEADER_NAMES.has(key) && h.value) captured[h.name] = h.value;
      }
      if (Object.keys(captured).length > 0) setPendingHeaders(details.requestId, captured);
    },
    { urls: ["<all_urls>"] },
    ["requestHeaders"]
  );

  // 2. Sniff media & subtitle responses + read manifest/subtitle bodies via filterResponseData
  browser.webRequest.onHeadersReceived.addListener(
    (details) => {
      if (details.statusCode < 200 || details.statusCode >= 400) return;
      const url = details.url;
      if (BYPASS_HOSTS_RE.test(url)) return;
      let contentType = "";
      if (details.responseHeaders) {
        for (const h of details.responseHeaders) {
          if ((h.name || "").toLowerCase() === "content-type") {
            contentType = h.value || "";
            break;
          }
        }
      }
      const headers = getPendingHeaders(details.requestId);

      // Special case A: YouTube deciphered googlevideo.com/videoplayback streams
      const ytMedia = cleanYoutubePlaybackUrl(url);
      if (ytMedia) {
        if (ytMedia.isAudio) {
          sendNative({ type: "AUDIO_DETECTED", url: ytMedia.cleanUrl, streamType: ytMedia.streamType, source: "yt-playback", headers });
        } else {
          sendNative({
            type: "VIDEO_DETECTED",
            url: ytMedia.cleanUrl,
            streamType: ytMedia.streamType,
            source: "yt-playback",
            evidence: "webrequest",
            label: `YouTube Video (itag ${ytMedia.itag || ytMedia.streamType})`,
            headers,
          });
        }
        return;
      }

      // Special case A2: General demuxed audio streams
      const cleanCt = (contentType || "").split(";")[0].trim().toLowerCase();
      const isDemuxedAudio = (
        /^audio\/(mp4|webm|aac|mpeg|ogg)/i.test(cleanCt) ||
        /(?:DASH_AUDIO|CMAF_AUDIO|\/audio[_-]?\d*\.(?:mp4|m4a|webm)|v\.redd\.it\/[^/]+\/DASH_audio)/i.test(url)
      ) && !AD_VIDEO_URL_RE.test(url);
      if (isDemuxedAudio) {
        sendNative({
          type: "AUDIO_DETECTED",
          url,
          streamType: cleanCt.includes("webm") ? "webm" : "mp4",
          source: "gecko-demux-audio",
          headers,
        });
        return;
      }

      // Special case B: YouTube /youtubei/v1/player JSON
      if (url.includes("/youtubei/v1/player") && typeof browser.webRequest.filterResponseData === "function") {
        try {
          const filter = browser.webRequest.filterResponseData(details.requestId);
          const chunks = [];
          let totalBytes = 0;
          let exceeded = false;
          filter.ondata = (event) => {
            filter.write(event.data);
            if (exceeded) return;
            if (totalBytes + event.data.byteLength <= MAX_BODY_BYTES) {
              chunks.push(new Uint8Array(event.data));
              totalBytes += event.data.byteLength;
            } else {
              exceeded = true;
              chunks.length = 0;
            }
          };
          filter.onstop = () => {
            filter.close();
            if (exceeded || chunks.length === 0) return;
            try {
              const merged = new Uint8Array(totalBytes);
              let offset = 0;
              for (const c of chunks) { merged.set(c, offset); offset += c.byteLength; }
              extractFromYoutubePlayerJson(JSON.parse(new TextDecoder("utf-8").decode(merged)), headers, sendNative);
            } catch (_) {}
          };
          filter.onerror = () => { try { filter.close(); } catch (_) {} };
        } catch (_) {}
        return;
      }

      // Special case C: YouTube /api/timedtext captions
      if (url.includes("/api/timedtext")) {
        const langMatch = url.match(/[?&]lang=([^&]+)/i);
        const lang = langMatch ? decodeURIComponent(langMatch[1]).toLowerCase() : "und";
        const vttUrl = url.includes("fmt=json3") ? url.replace("fmt=json3", "fmt=vtt") : (url.includes("fmt=") ? url : `${url}${url.includes("?") ? "&" : "?"}fmt=vtt`);
        sendNative({
          type: "SUBTITLE_DETECTED",
          url: vttUrl,
          format: "vtt",
          source: "yt-timedtext",
          lang,
          label: `YouTube (${lang.toUpperCase()})`,
          isSelected: true,
          headers,
        });
        return;
      }

      const vidType = classifyVideo(url, contentType);
      const subFmt = !vidType ? classifySubtitle(url, contentType) : null;

      // Fallback: sniff disguised HLS/DASH/MP4/WebM/VTT/SRT by magic bytes / header text
      if (!vidType && !subFmt) {
        const sniffableType = details.type === "xmlhttprequest" || details.type === "media" || details.type === "other";
        const skipMime = cleanCt.includes("javascript") || cleanCt.includes("css") || cleanCt.includes("font") ||
          cleanCt.startsWith("image/") || cleanCt.includes("wasm") || cleanCt === "application/json";
        if (sniffableType && !skipMime && !SEGMENT_EXT_RE.test(url) && !AD_VIDEO_URL_RE.test(url) &&
            typeof browser.webRequest.filterResponseData === "function") {
          sniffUnknownResponse(details.requestId, url, headers);
        }
        return;
      }

      const canInspectBody = (vidType === "hls" || vidType === "dash" || subFmt !== null) &&
        typeof browser.webRequest.filterResponseData === "function";
      if (vidType && !(vidType === "hls" || vidType === "dash" ? canInspectBody : false)) {
        sendNative({ type: "VIDEO_DETECTED", url, streamType: vidType, source: "gecko-webrequest", evidence: "webrequest", headers });
      }

      if (canInspectBody) {
        inspectKnownMediaBody(details.requestId, url, vidType, subFmt, headers);
      } else if (subFmt) {
        sendNative({ type: "SUBTITLE_DETECTED", url, format: subFmt, source: "gecko-webrequest", label: subtitleLabelFromUrl(url), headers });
      }
    },
    { urls: ["<all_urls>"] },
    ["blocking", "responseHeaders"]
  );

  function sniffUnknownResponse(requestId, url, headers) {
    try {
      const filter = browser.webRequest.filterResponseData(requestId);
      const chunks = [];
      const headChunks = [];
      let totalBytes = 0;
      let headLen = 0;
      let detectedKind = null;
      let exceeded = false;

      function probeHead() {
        const probe = new Uint8Array(Math.min(headLen, 4096));
        let pOff = 0;
        for (const hc of headChunks) {
          const take = Math.min(hc.length, probe.length - pOff);
          if (take > 0) { probe.set(hc.subarray(0, take), pOff); pOff += take; }
        }
        if (probe.length >= 12 && probe[4] === 0x66 && probe[5] === 0x74 && probe[6] === 0x79 && probe[7] === 0x70) {
          sendNative({ type: "VIDEO_DETECTED", url, streamType: "mp4", source: "gecko-sniff", evidence: "webrequest", label: "Stream (MP4 sniffed)", headers });
          detectedKind = "none";
          return false;
        }
        if (probe.length >= 4 && probe[0] === 0x1a && probe[1] === 0x45 && probe[2] === 0xdf && probe[3] === 0xa3) {
          sendNative({ type: "VIDEO_DETECTED", url, streamType: "webm", source: "gecko-sniff", evidence: "webrequest", label: "Stream (WebM sniffed)", headers });
          detectedKind = "none";
          return false;
        }
        const head = new TextDecoder("utf-8").decode(probe.subarray(0, pOff)).replace(/^\uFEFF/, "").trimStart();
        if (/^#EXTM3U(?:\s|$)/i.test(head)) detectedKind = "hls";
        else if (/^<\?xml[\s\S]*?<MPD[\s>]|^<MPD[\s>]/i.test(head)) detectedKind = "dash";
        else if (/^WEBVTT(?:\s|$)/i.test(head)) detectedKind = "vtt";
        else if (/^\d+\s*\r?\n\d{2}:\d{2}:\d{2}[.,]\d{3}\s*-->/.test(head)) detectedKind = "srt";
        else { detectedKind = "none"; chunks.length = 0; return false; }
        return true;
      }

      filter.ondata = (event) => {
        filter.write(event.data);
        if (detectedKind === "none" || exceeded) return;
        const bytes = new Uint8Array(event.data);
        if (detectedKind === null) {
          headChunks.push(bytes);
          headLen += bytes.byteLength;
          if (headLen < 4096 && totalBytes + bytes.byteLength < 4096) {
            totalBytes += bytes.byteLength;
            chunks.push(bytes);
            return;
          }
          if (!probeHead()) return;
        }
        totalBytes += bytes.byteLength;
        if (totalBytes <= MAX_BODY_BYTES) chunks.push(bytes);
        else { exceeded = true; chunks.length = 0; }
      };

      filter.onstop = () => {
        filter.close();
        if (detectedKind === null && headLen > 0) probeHead();
        if (!detectedKind || detectedKind === "none" || exceeded || chunks.length === 0) return;
        try {
          const merged = new Uint8Array(totalBytes);
          let offset = 0;
          for (const c of chunks) { merged.set(c, offset); offset += c.byteLength; }
          const body = new TextDecoder("utf-8").decode(merged);
          if (detectedKind === "hls") {
            emitHlsBody(body, url, headers, "gecko-sniff", "HLS Stream (sniffed)");
          } else if (detectedKind === "dash") {
            sendNative({ type: "VIDEO_DETECTED", url, streamType: "dash", source: "gecko-sniff", evidence: "dash-body", label: "DASH Stream (sniffed)", headers });
            extractDashSubtitles(body, url, headers, sendNative);
          } else if (detectedKind === "vtt" || detectedKind === "srt") {
            if (detectedKind === "vtt" && (NON_SUBTITLE_VTT_URL_RE.test(url) || THUMBNAIL_VTT_BODY_RE.test(body.slice(0, 1500)))) return;
            sendNative({ type: "SUBTITLE_DETECTED", url, format: detectedKind, source: "gecko-sniff", label: subtitleLabelFromUrl(url), inlineContent: body, headers });
          }
        } catch (_) {}
      };
      filter.onerror = () => { try { filter.close(); } catch (_) {} };
    } catch (_) {}
  }

  function inspectKnownMediaBody(requestId, url, vidType, subFmt, headers) {
    let fallbackEmitted = false;
    function emitFallback() {
      if (fallbackEmitted) return;
      fallbackEmitted = true;
      if (vidType === "hls" || vidType === "dash") {
        sendNative({ type: "VIDEO_DETECTED", url, streamType: vidType, source: "gecko-webrequest", evidence: "webrequest", headers });
      } else if (subFmt) {
        sendNative({ type: "SUBTITLE_DETECTED", url, format: subFmt, source: "gecko-webrequest", label: subtitleLabelFromUrl(url), headers });
      }
    }
    try {
      const filter = browser.webRequest.filterResponseData(requestId);
      const chunks = [];
      let totalBytes = 0;
      let exceeded = false;

      filter.ondata = (event) => {
        filter.write(event.data);
        if (!exceeded) {
          totalBytes += event.data.byteLength;
          if (totalBytes <= MAX_BODY_BYTES) chunks.push(new Uint8Array(event.data));
          else { exceeded = true; chunks.length = 0; }
        }
      };

      filter.onstop = () => {
        filter.close();
        if (exceeded || chunks.length === 0) {
          emitFallback();
          return;
        }
        try {
          const merged = new Uint8Array(totalBytes);
          let offset = 0;
          for (const c of chunks) { merged.set(c, offset); offset += c.byteLength; }
          const body = new TextDecoder("utf-8").decode(merged);
          if (vidType === "hls" && body.includes("#EXTM3U")) {
            emitHlsBody(body, url, headers, "gecko-webrequest", undefined);
          } else if (vidType === "dash" && body.includes("<MPD")) {
            sendNative({ type: "VIDEO_DETECTED", url, streamType: "dash", source: "gecko-webrequest", evidence: "dash-body", headers });
            extractDashSubtitles(body, url, headers, sendNative);
          } else if (subFmt) {
            if (subFmt === "vtt" && THUMBNAIL_VTT_BODY_RE.test(body.slice(0, 1500))) return;
            sendNative({ type: "SUBTITLE_DETECTED", url, format: subFmt, source: "gecko-webrequest", label: subtitleLabelFromUrl(url), inlineContent: body, headers });
          } else {
            emitFallback();
          }
        } catch (_) {
          emitFallback();
        }
      };

      filter.onerror = () => {
        emitFallback();
        try { filter.close(); } catch (_) {}
      };
    } catch (_) {
      emitFallback();
    }
  }

  browser.webRequest.onCompleted.addListener((d) => { deletePendingHeaders(d.requestId); }, { urls: ["<all_urls>"] });
  browser.webRequest.onErrorOccurred.addListener((d) => { deletePendingHeaders(d.requestId); }, { urls: ["<all_urls>"] });

  // 3. Hard navigation vs. SPA soft navigation (active tab only, ignoring about:blank popups)
  browser.webNavigation.onCommitted.addListener((details) => {
    if (details.frameId !== 0 || !isRealHttpUrl(details.url)) return;
    browser.tabs.get(details.tabId).then((tab) => {
      if (tab && (tab.active || details.tabId === lastActiveTabId)) {
        lastActiveTabId = details.tabId;
        clearNavState();
        sendNative({ type: "NAVIGATION_HARD", url: details.url });
      }
    }).catch(() => {});
  });

  browser.webNavigation.onHistoryStateUpdated.addListener((details) => {
    if (details.frameId !== 0 || !isRealHttpUrl(details.url)) return;
    browser.tabs.get(details.tabId).then((tab) => {
      if (tab && (tab.active || details.tabId === lastActiveTabId)) {
        lastActiveTabId = details.tabId;
        clearNavState();
        sendNative({ type: "NAVIGATION_SPA", url: details.url });
        try {
          browser.tabs.sendMessage(details.tabId, { type: "RESCAN_DOM" }).catch(() => {});
        } catch (_) {}
      }
    }).catch(() => {});
  });

  // 4. Relay DOM / TextTrack / Blob subtitle / Torrent messages from content.js -> Kotlin
  browser.runtime.onMessage.addListener((msg, sender) => {
    if (sender && sender.tab && sender.tab.id != null) lastActiveTabId = sender.tab.id;
    if (!msg || !msg.type) return;
    sendNative(msg);
  });
})(globalThis);
