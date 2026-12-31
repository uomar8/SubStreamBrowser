/**
 * Shared URL, MIME, and media/subtitle classification helpers for SubStream WebExtension.
 */
(function initUrlUtils(root) {
  const VIDEO_EXT_RE = /\.(m3u8|mpd|mp4|webm|mkv|mov|m4v|ogv|ogg|3gp|3g2|mpeg|mpg|flv|f4v|avi|vob|mts|m2ts)(?:[?#]|$)/i;
  const SEGMENT_EXT_RE = /\.(ts|m4s|m4a|cmfv|cmfa|fmp4|aac)(?:[?#]|$)/i;
  const SUB_EXT_RE = /\.(vtt|srt|ass|ssa|ttml2?|dfxp)(?:[?#]|$)/i;
  const NON_SUBTITLE_VTT_URL_RE = /(?:thumb|thumbnail|storyboard|sprite|preview|chapter)s?[-_.]?\d*\.vtt(?:[?#]|$)/i;
  const THUMBNAIL_VTT_BODY_RE = /#xywh=\d+,\d+,\d+,\d+|\.(?:jpe?g|png|webp)(?:#xywh=|\s|$)/i;
  const VIDEO_MIME_RE = /^(video\/(mp4|webm|ogg|3gpp2?|quicktime|x-matroska|x-msvideo|avi|mpeg|mp2p|mp2t|x-flv|.*)|application\/(vnd\.apple\.mpegurl|x-mpegurl|dash\+xml))/i;
  const SUB_MIME_RE = /^(text\/(vtt|webvtt|srt|subrip|ass|ssa|x-srt|x-ass|x-ssa)|application\/(vtt|webvtt|srt|subrip|x-subrip|ttml\+xml|ttaf\+xml|dfxp\+xml|x-ass|x-ssa))/i;
  const AD_VIDEO_URL_RE = /(?:doubleclick\.net|googlesyndication\.com|googleadservices\.com|imasdk\.googleapis\.com|adservice\.|adserver\.|adsystem\.com|\/ads\/|\/ad[-_]|preroll|vast\.xml|vpaid|encrypted-vtbn\d*\.gstatic\.com\/video)/i;
  const BYPASS_HOSTS_RE = /(?:challenges\.cloudflare\.com|\/cdn-cgi\/|hcaptcha\.com|recaptcha\.net|arkoselabs\.com)/i;
  const REPLAY_HEADER_NAMES = new Set(["referer", "origin", "cookie", "user-agent", "authorization"]);
  const EPHEMERAL_STREAM_PARAMS = new Set(["_t", "t", "ts", "_", "seq", "rnd", "rand", "cb", "cachebuster", "m"]);

  function guessExt(url) {
    try {
      const p = new URL(url).pathname;
      const m = p.match(/\.([a-z0-9]{2,6})$/i);
      return m ? m[1].toLowerCase() : "";
    } catch (_) {
      return "";
    }
  }

  function toAbsUrl(raw, base) {
    try {
      const u = new URL(raw, base);
      return ["http:", "https:"].includes(u.protocol) ? u.href : null;
    } catch (_) {
      return null;
    }
  }

  function isRealHttpUrl(u) {
    return typeof u === "string" && (u.startsWith("http://") || u.startsWith("https://"));
  }

  function canonicalStreamKey(url) {
    try {
      const u = new URL(url);
      const kept = [];
      for (const [k, v] of u.searchParams.entries()) {
        if (!EPHEMERAL_STREAM_PARAMS.has(k.toLowerCase())) kept.push(`${k}=${v}`);
      }
      kept.sort();
      return `${u.origin}${u.pathname}${kept.length ? "?" + kept.join("&") : ""}`;
    } catch (_) {
      return url;
    }
  }

  function classifyVideo(url, contentType) {
    if (!url || SEGMENT_EXT_RE.test(url) || AD_VIDEO_URL_RE.test(url)) return null;
    const ct = (contentType || "").split(";")[0].trim().toLowerCase();
    const ext = guessExt(url);
    if (ext === "m3u8" || ct.includes("mpegurl")) return "hls";
    if (ext === "mpd" || ct.includes("dash+xml")) return "dash";
    if (["mp4", "m4v", "mov"].includes(ext) || ct === "video/mp4") return "mp4";
    if (ext === "webm" || ct === "video/webm") return "webm";
    if (VIDEO_MIME_RE.test(ct) || VIDEO_EXT_RE.test(url)) return ext || "video";
    return null;
  }

  function classifySubtitle(url, contentType) {
    if (!url || NON_SUBTITLE_VTT_URL_RE.test(url)) return null;
    const ct = (contentType || "").split(";")[0].trim().toLowerCase();
    const ext = guessExt(url);
    if (ext === "vtt" || ct.includes("vtt")) return "vtt";
    if (ext === "srt" || ct.includes("subrip") || ct.includes("srt")) return "srt";
    if (ext === "ttml" || ext === "ttml2" || ext === "dfxp" || ct.includes("ttml") || ct.includes("dfxp")) return "ttml";
    if (ext === "ass" || ext === "ssa" || ct.includes("ass") || ct.includes("ssa")) return "ass";
    if (SUB_MIME_RE.test(ct) || SUB_EXT_RE.test(url)) return ext || "vtt";
    return null;
  }

  root.SubStreamExt = Object.assign(root.SubStreamExt || {}, {
    VIDEO_EXT_RE,
    SEGMENT_EXT_RE,
    SUB_EXT_RE,
    NON_SUBTITLE_VTT_URL_RE,
    THUMBNAIL_VTT_BODY_RE,
    VIDEO_MIME_RE,
    SUB_MIME_RE,
    AD_VIDEO_URL_RE,
    BYPASS_HOSTS_RE,
    REPLAY_HEADER_NAMES,
    guessExt,
    toAbsUrl,
    isRealHttpUrl,
    canonicalStreamKey,
    classifyVideo,
    classifySubtitle,
  });
})(globalThis);
