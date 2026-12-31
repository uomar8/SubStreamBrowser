/**
 * HLS/DASH manifest parsing, SSAI ad stripping, and YouTube player JSON extraction.
 */
(function initManifestParser(root) {
  const { SUB_MIME_RE, guessExt, toAbsUrl, classifySubtitle } = root.SubStreamExt;
  const SSAI_AD_SEGMENT_RE = /(?:\/ads\/|\/ad[-_]|preroll|midroll|postroll|ad_segment|stitched|bumper|doubleclick\.net|googlesyndication\.com|dai\.google\.com\/ondemand\/ad)/i;

  function parseM3U8Attributes(attrLine) {
    const attrs = {};
    const re = /([A-Z0-9-]+)=("([^"]*)"|[^,]*)/g;
    let m;
    while ((m = re.exec(attrLine)) !== null) {
      attrs[m[1]] = m[3] !== undefined ? m[3] : m[2];
    }
    return attrs;
  }

  function rewriteM3U8Absolute(body, masterUrl) {
    if (!body || !body.includes("#EXTM3U")) return null;
    const isMaster = /#EXT-X-STREAM-INF:|#EXT-X-MEDIA:/i.test(body);
    const hasSsaiMarkers = /#EXT-X-CUE-OUT|#EXT-X-DATERANGE:[^\n]*(?:CLASS="[^"]*\b(?:ad|ads|scte|promo|bumper)\b[^"]*"|SCTE35-OUT=)/i.test(body) || SSAI_AD_SEGMENT_RE.test(body);
    if (!isMaster && !hasSsaiMarkers) return null;

    const lines = body.replace(/\r\n/g, "\n").split("\n");
    const out = [];
    let inCueOutAd = false;
    let skipNextSegmentUri = false;
    let strippedAds = 0;

    for (let i = 0; i < lines.length; i++) {
      const trimmed = lines[i].trim();
      if (!trimmed) continue;

      if (/^#EXT-X-CUE-OUT(?::|$)/i.test(trimmed)) {
        inCueOutAd = true;
        strippedAds++;
        continue;
      }
      if (/^#EXT-X-CUE-IN(?::|$)/i.test(trimmed)) {
        inCueOutAd = false;
        continue;
      }
      if (inCueOutAd) {
        if (!trimmed.startsWith("#")) strippedAds++;
        continue;
      }
      if (/^#EXT-X-DATERANGE:/i.test(trimmed) && /CLASS="[^"]*\b(?:ad|ads|scte|promo|bumper)\b[^"]*"|SCTE35-OUT=/i.test(trimmed)) {
        strippedAds++;
        continue;
      }

      if (trimmed.startsWith("#EXTINF:")) {
        let nextUri = "";
        for (let j = i + 1; j < lines.length; j++) {
          const cand = lines[j].trim();
          if (cand && !cand.startsWith("#")) { nextUri = cand; break; }
        }
        if (nextUri && SSAI_AD_SEGMENT_RE.test(nextUri)) {
          skipNextSegmentUri = true;
          strippedAds++;
          continue;
        }
        out.push(trimmed);
        continue;
      }

      if (trimmed.startsWith("#")) {
        const rewritten = trimmed.replace(/(URI\s*=\s*")([^"]*)(")/gi, (_m, a, uri, c) => {
          const abs = toAbsUrl(uri, masterUrl);
          return abs ? `${a}${abs}${c}` : `${a}${uri}${c}`;
        });
        out.push(rewritten);
        continue;
      }

      if (skipNextSegmentUri || SSAI_AD_SEGMENT_RE.test(trimmed)) {
        skipNextSegmentUri = false;
        strippedAds++;
        continue;
      }
      out.push(toAbsUrl(trimmed, masterUrl) || trimmed);
    }

    if (inCueOutAd) return null;
    if (!isMaster && strippedAds === 0) return null;
    return out.join("\n");
  }

  function friendlyCodecFromList(codecsStr) {
    if (!codecsStr) return "";
    const lower = codecsStr.toLowerCase();
    if (lower.includes("av01")) return "AV1";
    if (lower.includes("hev1") || lower.includes("hvc1")) return "HEVC";
    if (lower.includes("vp09") || lower.includes("vp9")) return "VP9";
    if (lower.includes("vp08") || lower.includes("vp8")) return "VP8";
    if (lower.includes("avc1") || lower.includes("avc3")) return "H.264";
    return "";
  }

  function summarizeHlsMaster(body) {
    let maxHeight = 0;
    let codec = "";
    for (const rawLine of body.split(/\r?\n/)) {
      const line = rawLine.trim();
      if (!line.startsWith("#EXT-X-STREAM-INF:")) continue;
      const attrs = parseM3U8Attributes(line.slice("#EXT-X-STREAM-INF:".length));
      if (attrs.RESOLUTION) {
        const h = parseInt(attrs.RESOLUTION.split("x")[1] || "0", 10);
        if (h > maxHeight) maxHeight = h;
      }
      if (!codec && attrs.CODECS) {
        codec = friendlyCodecFromList(attrs.CODECS);
      }
    }
    const parts = [];
    if (maxHeight > 0) parts.push(`${maxHeight}p`);
    if (codec) parts.push(codec);
    return parts.join(" · ");
  }

  function extractHlsSubtitles(body, manifestUrl, headers, emit) {
    if (!body || !body.includes("#EXTM3U")) return;
    const lines = body.split(/\r?\n/);
    let idx = 0;
    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (!line.startsWith("#EXT-X-MEDIA:")) continue;
      const attrs = parseM3U8Attributes(line.slice("#EXT-X-MEDIA:".length));
      if ((attrs.TYPE || "").toUpperCase() !== "SUBTITLES") continue;
      const subUrl = toAbsUrl(attrs.URI, manifestUrl);
      if (!subUrl) continue;
      idx++;
      emit({
        type: "SUBTITLE_DETECTED",
        url: subUrl,
        format: guessExt(subUrl) === "m3u8" ? "hls-vtt" : (classifySubtitle(subUrl, "") || "vtt"),
        source: "hls-manifest",
        lang: (attrs.LANGUAGE || "und").toLowerCase(),
        label: attrs.NAME || attrs.LANGUAGE || `HLS Subtitle ${idx}`,
        isDefault: (attrs.DEFAULT || "").toUpperCase() === "YES",
        headers,
      });
    }
  }

  function extractDashSubtitles(xmlText, manifestUrl, headers, emit) {
    if (!xmlText || !xmlText.includes("<MPD")) return;
    try {
      const doc = new DOMParser().parseFromString(xmlText, "application/xml");
      for (const set of doc.querySelectorAll("AdaptationSet")) {
        const contentType = (set.getAttribute("contentType") || "").toLowerCase();
        const mimeType = (set.getAttribute("mimeType") || "").toLowerCase();
        if (contentType !== "text" && !SUB_MIME_RE.test(mimeType)) continue;
        const lang = (set.getAttribute("lang") || "und").toLowerCase();
        const label = set.getAttribute("label") || lang.toUpperCase();
        for (const baseEl of set.querySelectorAll("BaseURL")) {
          const subUrl = toAbsUrl((baseEl.textContent || "").trim(), manifestUrl);
          if (!subUrl) continue;
          emit({
            type: "SUBTITLE_DETECTED",
            url: subUrl,
            format: classifySubtitle(subUrl, mimeType) || "vtt",
            source: "dash-manifest",
            lang,
            label: `${label} (DASH)`,
            headers,
          });
        }
      }
    } catch (_) {}
  }

  function cleanYoutubePlaybackUrl(rawUrl) {
    try {
      const u = new URL(rawUrl);
      if (!u.hostname.includes("googlevideo.com") || !u.pathname.includes("/videoplayback")) return null;
      const mime = (u.searchParams.get("mime") || "").toLowerCase();
      if (!mime.startsWith("video/") && !mime.startsWith("audio/")) return null;
      for (const p of ["range", "rn", "rbuf", "ump", "srfvp", "alr"]) {
        u.searchParams.delete(p);
      }
      const itag = u.searchParams.get("itag") || "";
      return {
        cleanUrl: u.toString(),
        isAudio: mime.startsWith("audio/"),
        streamType: mime.includes("webm") ? "webm" : "mp4",
        itag,
      };
    } catch (_) {
      return null;
    }
  }

  function extractFromYoutubePlayerJson(data, headers, emit) {
    if (!data || typeof data !== "object") return;
    const title = (data.videoDetails && data.videoDetails.title) || "YouTube Video";
    const sd = data.streamingData;
    if (sd) {
      if (sd.hlsManifestUrl) {
        emit({
          type: "VIDEO_DETECTED",
          url: sd.hlsManifestUrl,
          streamType: "hls",
          source: "yt-player-json",
          evidence: "hls-body",
          label: `${title} (YT HLS)`,
          headers,
        });
      }
      if (Array.isArray(sd.formats)) {
        for (const f of sd.formats) {
          if (f && f.url) {
            const q = f.qualityLabel || (f.height ? `${f.height}p` : "MP4");
            emit({
              type: "VIDEO_DETECTED",
              url: f.url,
              streamType: (f.mimeType || "").includes("webm") ? "webm" : "mp4",
              source: "yt-player-json",
              evidence: "webrequest",
              label: `${title} (${q})`,
              headers,
            });
          }
        }
      }
    }
    const tracks = data.captions &&
      data.captions.playerCaptionsTracklistRenderer &&
      data.captions.playerCaptionsTracklistRenderer.captionTracks;
    if (Array.isArray(tracks)) {
      for (const t of tracks) {
        if (!t || !t.baseUrl) continue;
        const absBase = toAbsUrl(t.baseUrl, "https://www.youtube.com");
        if (!absBase) continue;
        const vttUrl = absBase.includes("fmt=") ? absBase : `${absBase}${absBase.includes("?") ? "&" : "?"}fmt=vtt`;
        const label = (t.name && (t.name.simpleText || (t.name.runs && t.name.runs[0] && t.name.runs[0].text))) || t.languageCode || "YouTube CC";
        emit({
          type: "SUBTITLE_DETECTED",
          url: vttUrl,
          format: "vtt",
          source: "yt-captions",
          lang: (t.languageCode || "und").toLowerCase(),
          label,
          headers,
        });
      }
    }
  }

  root.SubStreamExt = Object.assign(root.SubStreamExt || {}, {
    parseM3U8Attributes,
    rewriteM3U8Absolute,
    summarizeHlsMaster,
    extractHlsSubtitles,
    extractDashSubtitles,
    cleanYoutubePlaybackUrl,
    extractFromYoutubePlayerJson,
  });
})(globalThis);
