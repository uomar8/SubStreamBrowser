/**
 * Bounded header capture cache and HLS variant deduplication store.
 */
(function initDedupeStore(root) {
  const { toAbsUrl, canonicalStreamKey } = root.SubStreamExt;

  const pendingHeaders = new Map();
  const knownHlsChildUrls = new Set();
  const emittedLiveHlsKeys = new Set();

  function setPendingHeaders(requestId, headers) {
    pendingHeaders.set(requestId, { headers, ts: Date.now() });
    if (pendingHeaders.size > 400) {
      const firstKey = pendingHeaders.keys().next().value;
      pendingHeaders.delete(firstKey);
    }
  }

  function getPendingHeaders(requestId) {
    const entry = pendingHeaders.get(requestId);
    return entry ? entry.headers : {};
  }

  function deletePendingHeaders(requestId) {
    pendingHeaders.delete(requestId);
  }

  function clearNavState() {
    knownHlsChildUrls.clear();
    emittedLiveHlsKeys.clear();
  }

  function recordHlsMasterChildren(body, masterUrl) {
    if (!body) return;
    while (knownHlsChildUrls.size > 400) knownHlsChildUrls.delete(knownHlsChildUrls.values().next().value);
    const lines = body.replace(/\r\n/g, "\n").split("\n");
    let expectVariantUri = false;
    for (const raw of lines) {
      const line = raw.trim();
      if (!line) continue;
      if (line.startsWith("#EXT-X-MEDIA:")) {
        const m = line.match(/URI\s*=\s*"([^"]+)"/i);
        const abs = m ? toAbsUrl(m[1], masterUrl) : null;
        if (abs) knownHlsChildUrls.add(canonicalStreamKey(abs));
        continue;
      }
      if (line.startsWith("#EXT-X-STREAM-INF:")) {
        expectVariantUri = true;
        continue;
      }
      if (expectVariantUri && !line.startsWith("#")) {
        expectVariantUri = false;
        const abs = toAbsUrl(line, masterUrl);
        if (abs) knownHlsChildUrls.add(canonicalStreamKey(abs));
      }
    }
  }

  function shouldSkipLiveHls(url) {
    const cKey = canonicalStreamKey(url);
    if (knownHlsChildUrls.has(cKey) || emittedLiveHlsKeys.has(cKey)) return true;
    while (emittedLiveHlsKeys.size >= 200) emittedLiveHlsKeys.delete(emittedLiveHlsKeys.values().next().value);
    emittedLiveHlsKeys.add(cKey);
    return false;
  }

  root.SubStreamExt = Object.assign(root.SubStreamExt || {}, {
    setPendingHeaders,
    getPendingHeaders,
    deletePendingHeaders,
    clearNavState,
    recordHlsMasterChildren,
    shouldSkipLiveHls,
  });
})(globalThis);
