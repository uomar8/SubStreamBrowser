/**
 * GeckoView WebExtension Content Script (runs in all frames at document_start)
 *
 * Complements background.js network sniffing by detecting:
 *  - Which <video> is actively playing + its currentTime, duration, resolution
 *  - Which <track> / video.textTracks / Vidstack <media-player> track is currently selected (mode === "showing")
 *  - Programmatic VTTCues (serialized to WebVTT)
 *  - Blob subtitles created via URL.createObjectURL(blob)
 */
(function initContentExtractor() {
  // Never touch Cloudflare Turnstile or anti-bot challenge frames so browser stays 100% genuine Firefox
  const BYPASS_HOSTS_RE = /(?:challenges\.cloudflare\.com|\/cdn-cgi\/|hcaptcha\.com|recaptcha\.net|arkoselabs\.com)/i;
  if (BYPASS_HOSTS_RE.test(window.location.href)) return;

  const NON_SUBTITLE_VTT_URL_RE = /(?:thumb|thumbnail|storyboard|sprite|preview|chapter)s?[-_.]?\d*\.vtt(?:[?#]|$)/i;
  const MAX_BLOB_BYTES = 2 * 1024 * 1024;

  function toAbsUrl(raw) {
    if (!raw || typeof raw !== "string") return "";
    try {
      const u = new URL(raw, document.baseURI || window.location.href);
      return ["http:", "https:", "blob:", "data:"].includes(u.protocol) ? u.href : "";
    } catch (_) {
      return "";
    }
  }

  function sendToBg(payload) {
    try {
      browser.runtime.sendMessage(payload).catch(() => {});
    } catch (_) {}
  }

  function cuesToVtt(cues) {
    if (!cues || cues.length === 0) return null;
    const pad = (n, w = 2) => String(Math.floor(n)).padStart(w, "0");
    const fmt = (sec) => {
      const h = Math.floor(sec / 3600);
      const m = Math.floor((sec % 3600) / 60);
      const s = Math.floor(sec % 60);
      const ms = Math.round((sec - Math.floor(sec)) * 1000);
      return `${pad(h)}:${pad(m)}:${pad(s)}.${pad(ms, 3)}`;
    };
    const out = ["WEBVTT", ""];
    for (let i = 0; i < cues.length; i++) {
      const c = cues[i];
      if (!c || typeof c.text !== "string") continue;
      out.push(`${fmt(c.startTime)} --> ${fmt(c.endTime)}`);
      out.push(c.text.trim());
      out.push("");
    }
    return out.join("\n");
  }

  function detectFormatFromText(text) {
    if (!text) return null;
    const head = text.replace(/^\uFEFF/, "").trimStart().slice(0, 256);
    if (/^WEBVTT(?:\s|$)/i.test(head)) return "vtt";
    if (/^\d+\s*\r?\n\d{2}:\d{2}:\d{2}[.,]\d{3}\s*-->/.test(head)) return "srt";
    if (/^<tt[\s>]/i.test(head) || /<ttml[\s>]/i.test(head)) return "ttml";
    if (/^\[Script Info\]/i.test(head)) return "ass";
    return null;
  }

  function inspectVideo(video) {
    if (!video || video.tagName !== "VIDEO") return;
    const src = toAbsUrl(video.currentSrc || video.src || "");
    const isPlaying = !video.paused && !video.ended && video.readyState >= 2;

    if (src) {
      sendToBg({
        type: "DOM_VIDEO_STATE",
        url: src,
        isPlaying,
        currentTime: Number.isFinite(video.currentTime) ? video.currentTime : 0,
        duration: Number.isFinite(video.duration) ? video.duration : 0,
        width: video.videoWidth || 0,
        height: video.videoHeight || 0,
        label: video.getAttribute("data-title") || video.title || document.title || "",
        pageUrl: window.location.href,
      });
    }

    const trackElByTextTrack = new Map();
    for (const trackEl of video.querySelectorAll("track")) {
      if (trackEl.track) trackElByTextTrack.set(trackEl.track, trackEl);
      if (trackEl.kind && !["subtitles", "captions"].includes(trackEl.kind.toLowerCase())) continue;
      const trackUrl = toAbsUrl(trackEl.src);
      if (!trackUrl || NON_SUBTITLE_VTT_URL_RE.test(trackUrl)) continue;
      const isShowing = trackEl.track ? trackEl.track.mode === "showing" : Boolean(trackEl.default);
      let trackFmt = "vtt";
      try { const p = new URL(trackUrl, location.href).pathname.toLowerCase(); if (p.endsWith(".srt")) trackFmt = "srt"; else if (p.endsWith(".ass")) trackFmt = "ass"; } catch (_) {}
      sendToBg({
        type: "SUBTITLE_DETECTED",
        url: trackUrl,
        format: trackFmt,
        source: "dom-track",
        lang: (trackEl.srclang || "und").toLowerCase(),
        label: trackEl.label || trackEl.srclang || "Subtitle",
        isSelected: isShowing,
        isDefault: Boolean(trackEl.default),
      });
    }

    if (video.textTracks) {
      for (let i = 0; i < video.textTracks.length; i++) {
        const tt = video.textTracks[i];
        if (!["subtitles", "captions"].includes(tt.kind)) continue;
        const linkedEl = trackElByTextTrack.get(tt);
        const trackUrl = linkedEl ? toAbsUrl(linkedEl.src) : "";
        const isShowing = tt.mode === "showing";
        const inlineVtt = !trackUrl && tt.cues && tt.cues.length > 0 ? cuesToVtt(tt.cues) : null;
        if (!trackUrl && !inlineVtt) continue;
        sendToBg({
          type: "SUBTITLE_DETECTED",
          url: trackUrl || `texttrack://${i}/${tt.language || "und"}`,
          format: "vtt",
          source: trackUrl ? "dom-track" : "texttrack-cues",
          lang: (tt.language || "und").toLowerCase(),
          label: tt.label || tt.language || `Track #${i + 1}`,
          isSelected: isShowing,
          inlineContent: inlineVtt,
        });
      }

      if (!video.__substreamBound) {
        video.__substreamBound = true;
        video.textTracks.addEventListener("change", () => inspectVideo(video));
        video.textTracks.addEventListener("addtrack", () => inspectVideo(video));
      }
    }
  }

  function inspectCustomPlayers(root) {
    if (!root || !root.querySelectorAll) return;
    // Vidstack (<media-player>) custom caption tracks
    for (const player of root.querySelectorAll("media-player, [data-media-player]")) {
      try {
        if (!player.__substreamPlayerBound) {
          player.__substreamPlayerBound = true;
          for (const ev of ["text-track-change", "text-tracks-change", "play", "pause"]) {
            player.addEventListener(ev, () => inspectCustomPlayers(document));
          }
        }
        const wrapped = player.wrappedJSObject || player;
        const tracks = wrapped.textTracks;
        if (!tracks) continue;
        const list = typeof tracks.toArray === "function" ? tracks.toArray() : Array.from(tracks);
        for (const t of list) {
          if (!t || !["subtitles", "captions"].includes(String(t.kind || "").toLowerCase())) continue;
          const url = toAbsUrl(t.src || "");
          if (!url || NON_SUBTITLE_VTT_URL_RE.test(url)) continue;
          let fmt = "vtt";
          try { const p = new URL(url, location.href).pathname.toLowerCase(); if (p.endsWith(".srt")) fmt = "srt"; else if (p.endsWith(".ass")) fmt = "ass"; } catch (_) {}
          sendToBg({
            type: "SUBTITLE_DETECTED",
            url,
            format: fmt,
            source: "vidstack-player",
            lang: String(t.language || "und").toLowerCase(),
            label: t.label || t.language || "Player Subtitle",
            isSelected: t.mode === "showing",
            isDefault: Boolean(t.default),
          });
        }
      } catch (_) {}
    }
  }

  function pauseAllVideos(root = document) {
    if (!root || !root.querySelectorAll) return;
    for (const v of root.querySelectorAll("video")) {
      try { if (!v.paused) v.pause(); } catch (_) {}
    }
    for (const p of root.querySelectorAll("media-player")) {
      try {
        const wrapped = p.wrappedJSObject || p;
        if (typeof wrapped.pause === "function") wrapped.pause();
      } catch (_) {}
    }
    for (const el of root.querySelectorAll("*")) {
      if (el.shadowRoot) pauseAllVideos(el.shadowRoot);
    }
  }

  function scanYoutubePage() {
    if (!location.hostname.includes("youtube.com")) return;
    try {
      const page = window.wrappedJSObject || window;
      const pr = page.ytInitialPlayerResponse;
      if (!pr) return;
      const urlVid = new URLSearchParams(location.search).get("v");
      const prVid = pr.videoDetails && pr.videoDetails.videoId;
      if (urlVid && prVid && urlVid !== prVid) return;
      const title = (pr.videoDetails && pr.videoDetails.title) || document.title || "YouTube Video";
      const sd = pr.streamingData;
      if (sd) {
        if (sd.hlsManifestUrl) {
          sendToBg({
            type: "VIDEO_DETECTED",
            url: sd.hlsManifestUrl,
            streamType: "hls",
            source: "yt-initial",
            evidence: "hls-body",
            label: `${title} (YT HLS)`,
          });
        }
        if (Array.isArray(sd.formats)) {
          for (const f of sd.formats) {
            if (f && f.url) {
              const q = f.qualityLabel || (f.height ? `${f.height}p` : "MP4");
              sendToBg({
                type: "VIDEO_DETECTED",
                url: f.url,
                streamType: (f.mimeType || "").includes("webm") ? "webm" : "mp4",
                source: "yt-initial",
                evidence: "webrequest",
                label: `${title} (${q})`,
              });
            }
          }
        }
      }
      const tracks = pr.captions &&
        pr.captions.playerCaptionsTracklistRenderer &&
        pr.captions.playerCaptionsTracklistRenderer.captionTracks;
      if (Array.isArray(tracks)) {
        for (const t of tracks) {
          if (!t || !t.baseUrl) continue;
          const absBase = toAbsUrl(t.baseUrl);
          if (!absBase) continue;
          const vttUrl = absBase.includes("fmt=") ? absBase : `${absBase}&fmt=vtt`;
          const label = (t.name && (t.name.simpleText || (t.name.runs && t.name.runs[0] && t.name.runs[0].text))) || t.languageCode || "YouTube CC";
          sendToBg({
            type: "SUBTITLE_DETECTED",
            url: vttUrl,
            format: "vtt",
            source: "yt-initial",
            lang: (t.languageCode || "und").toLowerCase(),
            label,
          });
        }
      }
    } catch (_) {}
  }

  function scanTorrentLinks(root) {
    if (!root || !root.querySelectorAll) return;
    const seen = new Set();
    for (const a of root.querySelectorAll("a[href]")) {
      if (seen.size >= 24) break;
      const href = (a.getAttribute("href") || "").trim();
      if (!href) continue;
      const isMagnet = /^magnet:\?/i.test(href);
      const abs = isMagnet ? href : toAbsUrl(href);
      const isTorrent = !isMagnet && abs && /\.torrent(?:[?#]|$)/i.test(abs);
      if ((!isMagnet && !isTorrent) || !abs || seen.has(abs)) continue;
      seen.add(abs);
      let label = (a.textContent || "").trim().replace(/\s+/g, " ").slice(0, 60);
      if (isMagnet && (!label || /magnet/i.test(label))) {
        const m = href.match(/[?&]dn=([^&]+)/i);
        if (m) try { label = decodeURIComponent(m[1].replace(/\+/g, " ")); } catch (_) {}
      } else if (isTorrent && (!label || /^(?:torrent(?:\s+file)?|download|\.torrent)$/i.test(label))) {
        const parentText = (a.parentElement && a.parentElement.textContent || "").trim().replace(/\s+/g, " ");
        const beforeParen = parentText.split("(")[0].trim();
        if (beforeParen && beforeParen.length >= 2 && beforeParen.length <= 60) {
          label = beforeParen;
        } else {
          try {
            const fname = decodeURIComponent(new URL(abs).pathname.split("/").pop() || "").replace(/\.torrent$/i, "");
            if (fname) label = fname;
          } catch (_) {}
        }
      }
      sendToBg({
        type: "TORRENT_DETECTED",
        url: abs,
        label: label || (isMagnet ? "Magnet Stream" : "Torrent File"),
      });
    }
  }

  const DIRECT_VIDEO_LINK_RE = /\.(m3u8|mpd|mp4|mkv|webm|mov|m4v|ts)(?:[?#]|$)/i;
  const DIRECT_SUB_LINK_RE = /\.(srt|vtt|ass|ssa)(?:[?#]|$)/i;

  function scanDirectMediaLinks(root) {
    if (!root || !root.querySelectorAll) return;
    const seen = new Set();
    for (const a of root.querySelectorAll("a[href]")) {
      if (seen.size >= 20) break;
      const abs = toAbsUrl((a.getAttribute("href") || "").trim());
      if (!abs || seen.has(abs)) continue;
      const vMatch = abs.match(DIRECT_VIDEO_LINK_RE);
      if (vMatch) {
        seen.add(abs);
        const ext = vMatch[1].toLowerCase();
        const st = ext === "m3u8" ? "hls" : ext === "mpd" ? "dash" : ext;
        const rawLabel = (a.textContent || "").trim().replace(/\s+/g, " ").slice(0, 55);
        const fname = decodeURIComponent(abs.split("/").pop().split("?")[0] || "").slice(0, 55);
        sendToBg({
          type: "VIDEO_DETECTED",
          url: abs,
          streamType: st,
          source: "dom-link",
          evidence: "dom-video",
          label: rawLabel && rawLabel.length >= 3 && !/^download$/i.test(rawLabel) ? rawLabel : (fname || `Sample (${ext.toUpperCase()})`),
        });
        continue;
      }
      const sMatch = abs.match(DIRECT_SUB_LINK_RE);
      if (sMatch && !NON_SUBTITLE_VTT_URL_RE.test(abs)) {
        seen.add(abs);
        const fmt = sMatch[1].toLowerCase();
        const rawLabel = (a.textContent || "").trim().replace(/\s+/g, " ").slice(0, 55);
        sendToBg({
          type: "SUBTITLE_DETECTED",
          url: abs,
          format: fmt,
          source: "dom-link",
          lang: "und",
          label: rawLabel || "Linked Subtitle",
        });
      }
    }
  }

  function scanDom(root = document) {
    if (!root || !root.querySelectorAll) return;
    for (const v of root.querySelectorAll("video")) inspectVideo(v);
    inspectCustomPlayers(root);
    scanTorrentLinks(root);
    scanDirectMediaLinks(root);
    if (root === document) scanYoutubePage();
    for (const el of root.querySelectorAll("*")) {
      if (el.shadowRoot) scanDom(el.shadowRoot);
    }
  }

  // Capture blob subtitles created by JS players (PlayBridge pattern)
  try {
    const page = window.wrappedJSObject;
    if (page && page.URL && typeof exportFunction === "function") {
      const origCreate = page.URL.createObjectURL;
      page.URL.createObjectURL = exportFunction(function (blob) {
        const blobUrl = Reflect.apply(origCreate, this, arguments);
        try {
          if (blob && blob.size > 0 && blob.size <= MAX_BLOB_BYTES && !/^(video|audio|image)\//i.test(blob.type || "")) {
            blob.text().then((text) => {
              const fmt = detectFormatFromText(text);
              if (!fmt) return;
              sendToBg({
                type: "SUBTITLE_DETECTED",
                url: blobUrl,
                format: fmt,
                source: "blob-url",
                label: `Captured Blob Subtitle (${fmt.toUpperCase()})`,
                inlineContent: text,
              });
            }).catch(() => {});
          }
        } catch (_) {}
        return blobUrl;
      }, page);
    }
  } catch (_) {}

  for (const evt of ["play", "pause", "loadedmetadata", "loadeddata"]) {
    document.addEventListener(
      evt,
      (e) => {
        if (e.target instanceof HTMLVideoElement) inspectVideo(e.target);
      },
      true
    );
  }

  let domScanTimer = null;
  function scheduleDomScan(delayMs = 400) {
    if (domScanTimer) clearTimeout(domScanTimer);
    domScanTimer = setTimeout(() => { domScanTimer = null; scanDom(); }, delayMs);
  }

  try {
    const mo = new MutationObserver((mutations) => {
      for (const m of mutations) {
        for (const n of m.addedNodes) {
          if (n instanceof Element && (n.matches("video,audio,source,track,a[href^='magnet:']") || n.querySelector("video,source,track,a[href^='magnet:']"))) {
            scheduleDomScan(350);
            return;
          }
        }
      }
    });
    mo.observe(document.documentElement || document, { childList: true, subtree: true });
  } catch (_) {}

  window.addEventListener("yt-navigate-finish", () => scheduleDomScan(350));

  browser.runtime.onMessage.addListener((msg) => {
    if (!msg) return;
    if (msg.type === "RESCAN_DOM") {
      scanDom();
      const videos = document.querySelectorAll("video").length;
      const torrents = document.querySelectorAll("a[href^='magnet:'], a[href*='.torrent']").length;
      const tracks = document.querySelectorAll("track").length;
      sendToBg({ type: "RESCAN_COMPLETE", videos, torrents, tracks });
    }
    if (msg.type === "PAUSE_ALL_VIDEOS") pauseAllVideos();
  });

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", () => scanDom());
  } else {
    scanDom();
  }
})();
