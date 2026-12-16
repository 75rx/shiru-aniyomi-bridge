const BASE_URL = '__BRIDGE_BASE_URL__';

function stableHash40(input) {
  let h1 = 0x811c9dc5;
  let h2 = 0x9e3779b9;
  let h3 = 0x85ebca6b;
  let h4 = 0xc2b2ae35;
  let h5 = 0x27d4eb2f;
  for (let i = 0; i < input.length; i++) {
    const c = input.charCodeAt(i);
    h1 = Math.imul(h1 ^ c, 0x01000193) >>> 0;
    h2 = Math.imul(h2 ^ (c + i), 0x85ebca6b) >>> 0;
    h3 = Math.imul(h3 ^ (c * 31), 0xc2b2ae35) >>> 0;
    h4 = Math.imul(h4 ^ (c << 3), 0x27d4eb2f) >>> 0;
    h5 = Math.imul(h5 ^ (c + 17), 0x165667b1) >>> 0;
  }
  return [h1, h2, h3, h4, h5]
    .map(n => n.toString(16).padStart(8, '0'))
    .join('');
}

function normalizeTitle(s) {
  return String(s || '')
    .toLowerCase()
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function scoreMatch(candidateTitle, queryTitles) {
  const normCandidate = normalizeTitle(candidateTitle);
  if (!normCandidate) return 0;
  let best = 0;
  for (const raw of queryTitles || []) {
    const normQuery = normalizeTitle(raw);
    if (!normQuery) continue;
    if (normCandidate === normQuery) return 100;
    if (normCandidate.includes(normQuery) || normQuery.includes(normCandidate)) {
      best = Math.max(best, 75);
      continue;
    }
    const qWords = new Set(normQuery.split(' ').filter(w => w.length > 2));
    const cWords = new Set(normCandidate.split(' ').filter(w => w.length > 2));
    if (qWords.size && cWords.size) {
      let hits = 0;
      for (const w of qWords) if (cWords.has(w)) hits++;
      best = Math.max(best, Math.round((hits / qWords.size) * 60));
    }
  }
  return best;
}

function pickEpisode(episodes, targetEp, isMovie) {
  if (!Array.isArray(episodes) || !episodes.length) return null;
  if (isMovie || targetEp == null) {
    return episodes.find(e => Number(e.episodeNumber) === 1) || episodes[0];
  }
  const num = Number(targetEp);
  const exact = episodes.find(e => Math.abs(Number(e.episodeNumber) - num) < 0.01);
  if (exact) return exact;
  const byName = episodes.find(e => {
    const m = String(e.name || '').match(/(\d+(?:\.\d+)?)/);
    return m && Math.abs(Number(m[1]) - num) < 0.01;
  });
  return byName || null;
}

function computeSeeders(video, preferredQuality) {
  const label = `${video.quality || ''} ${video.videoTitle || ''}`.toLowerCase();
  let score = 100;
  if (label.includes('2160') || label.includes('4k')) score = 600;
  else if (label.includes('1080')) score = 500;
  else if (label.includes('720')) score = 350;
  else if (label.includes('480')) score = 200;
  if (preferredQuality && preferredQuality !== 'any' && label.includes(preferredQuality)) {
    score += 250;
  }
  return score;
}

export default new class AniyomiBridgeSource {
  settings = {};

  async validate() {
    try {
      const res = await fetch(`${BASE_URL}/health`, { cache: 'no-store' });
      if (!res.ok) return false;
      const data = await res.json();
      return data?.status === 'ok';
    } catch {
      return false;
    }
  }

  async #searchTitle(titleText, sourceIdFilter) {
    const searchParams = new URLSearchParams({ query: titleText });
    if (sourceIdFilter) searchParams.set('sourceId', sourceIdFilter);

    const searchRes = await fetch(`${BASE_URL}/search?${searchParams.toString()}`);
    if (!searchRes.ok) {
      throw new Error(`Aniyomi Bridge search failed with HTTP ${searchRes.status}`);
    }
    const animeResults = await searchRes.json();
    return Array.isArray(animeResults) ? animeResults : [];
  }

  async #searchAndResolve(query, isMovie) {
    const rawTitles = Array.isArray(query?.titles) && query.titles.length
      ? query.titles
      : (query?.media?.title ? Object.values(query.media.title).filter(Boolean) : []);
    const titles = [];
    const seenNorm = new Set();
    for (const t of rawTitles) {
      const trimmed = String(t || '').trim();
      if (!trimmed) continue;
      const norm = normalizeTitle(trimmed);
      if (!seenNorm.has(norm)) {
        seenNorm.add(norm);
        titles.push(trimmed);
      }
    }
    if (!titles.length) return [];

    const sourceIdFilter = (this.settings?.sourceId || '').trim();
    let animeResults = [];
    for (const candidateTitle of titles.slice(0, 3)) {
      animeResults = await this.#searchTitle(candidateTitle, sourceIdFilter);
      if (animeResults.length) break;
    }
    if (!animeResults.length) return [];

    const bestPerSource = new Map();
    for (const item of animeResults) {
      const score = scoreMatch(item.title, titles);
      const prev = bestPerSource.get(item.sourceId);
      if (!prev || score > prev.score) {
        bestPerSource.set(item.sourceId, { item, score });
      }
    }

    const candidates = Array.from(bestPerSource.values())
      .sort((a, b) => b.score - a.score)
      .slice(0, 6);

    const preferredQuality = this.settings?.preferredQuality || query?.resolution || '1080';
    const alwaysProxy = this.settings?.alwaysProxy !== false;
    const epNumber = query?.episode;

    const allResults = [];
    await Promise.allSettled(
      candidates.map(async ({ item, score }) => {
        const epParams = new URLSearchParams({
          sourceId: item.sourceId,
          animeUrl: item.url,
        });
        const epRes = await fetch(`${BASE_URL}/episodes?${epParams.toString()}`);
        if (!epRes.ok) return;
        const episodes = await epRes.json();
        const targetEp = pickEpisode(episodes, epNumber, isMovie);
        if (!targetEp) return;

        const vidParams = new URLSearchParams({
          sourceId: item.sourceId,
          episodeUrl: targetEp.url,
        });
        const vidRes = await fetch(`${BASE_URL}/videos?${vidParams.toString()}`);
        if (!vidRes.ok) return;
        const videos = await vidRes.json();
        if (!Array.isArray(videos)) return;

        for (const video of videos) {
          const hasHeaders = video.headers && Object.keys(video.headers).length > 0;
          const streamUrl = (alwaysProxy || hasHeaders) ? video.proxyUrl : video.videoUrl;
          if (!streamUrl) continue;
          const epTag = isMovie
            ? ''
            : ` - ${String(epNumber ?? Math.max(1, Math.round(targetEp.episodeNumber || 1))).padStart(2, '0')}`;
          const qualityLabel = video.quality || video.videoTitle || 'Stream';
          allResults.push({
            title: `[Aniyomi - ${item.sourceName}] ${item.title}${epTag} (${qualityLabel})`,
            link: streamUrl,
            hash: stableHash40(`${item.sourceId}|${targetEp.url}|${video.videoUrl}|${qualityLabel}`),
            seeders: computeSeeders(video, preferredQuality),
            leechers: 0,
            downloads: 1,
            accuracy: score >= 75 ? 'high' : 'medium',
            size: 0,
            date: new Date().toISOString(),
            type: 'alt',
          });
        }
      })
    );

    return allResults;
  }

  async single(query) {
    return this.#searchAndResolve(query, false);
  }

  async batch() {
    return [];
  }

  async movie(query) {
    return this.#searchAndResolve(query, true);
  }
}();
