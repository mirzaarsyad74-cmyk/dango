const BASE = 'https://open.anistation.top'
const HEADERS = {
  'User-Agent': 'AniStation/3.0.2 (Android)',
  Accept: 'application/json',
}

function normalizeSubs(raw) {
  if (!Array.isArray(raw)) return undefined
  const out = []
  const seen = new Set()
  for (const s of raw) {
    if (!s?.url || seen.has(s.url)) continue
    seen.add(s.url)
    const label = s.lang || s.label || 'English'
    out.push({ language: /english/i.test(label) ? 'en' : label, label, url: s.url })
  }
  return out.length ? out : undefined
}

export default function createProvider(ctx) {
  const { cache, logger, proxyUrl, resolveBestShowId } = ctx
  const anilistToSlug = new Map()

  async function getJson(url, timeout = 12000) {
    try {
      const r = await fetch(url, { headers: HEADERS, signal: AbortSignal.timeout(timeout) })
      if (!r.ok) {
        logger.debug({ url, status: r.status }, '[AniStation] HTTP error')
        return null
      }
      return await r.json()
    } catch {
      return null
    }
  }

  async function search({ query }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `anistation_search_${q.toLowerCase()}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const data = await getJson(`${BASE}/v2/anime/search?query=${encodeURIComponent(q)}`)
    const raw = data?.data
    const list = Array.isArray(raw?.results) ? raw.results : Array.isArray(raw) ? raw : []
    const shows = list
      .filter((r) => r?.id)
      .map((r) => {
        if (r.anilistId) anilistToSlug.set(String(r.anilistId), String(r.id))
        const t = typeof r.title === 'object' ? r.title : { english: r.title }
        const name = t.english || t.romaji || String(r.id)
        return {
          _id: String(r.id),
          id: String(r.id),
          anilistId: r.anilistId || undefined,
          name,
          englishName: t.english || name,
          nativeName: t.native || undefined,
          names: t,
          thumbnail: r.cover || r.image || undefined,
          bannerImage: r.banner || undefined,
          year: r.year || r.releaseDate || null,
          type: r.format || 'TV',
          episodeCount: r.totalEpisodes || r.currentEpisode || null,
        }
      })
    if (shows.length) cache.set(cacheKey, shows, 1800)
    return shows
  }

  async function resolveSlug(showId) {
    const s = String(showId || '').trim()
    if (!/^\d+$/.test(s)) return s
    if (anilistToSlug.has(s)) return anilistToSlug.get(s)
    const found = await search({ query: s })
    if (found[0]?.id) {
      anilistToSlug.set(s, found[0].id)
      return found[0].id
    }
    return s
  }

  async function getEpisodes(showId) {
    const slug = await resolveSlug(showId)
    if (!slug) return null
    const cacheKey = `anistation_eps_${slug}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const data = await getJson(`${BASE}/v2/anime/episodes?animeId=${encodeURIComponent(slug)}`)
    const list = Array.isArray(data?.data) ? data.data : []
    if (!list.length) return null
    const details = list
      .filter((ep) => ep?.number != null)
      .sort((a, b) => Number(a.number) - Number(b.number))
      .map((ep) => ({
        number: String(ep.number),
        title: ep.title && !/^episode\s+\d+$/i.test(ep.title) ? ep.title : undefined,
      }))
    const res = {
      episodes: details.map((d) => d.number),
      availableEpisodesDetail: details,
      description: '',
    }
    cache.set(cacheKey, res, 1800)
    return res
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const slug = await resolveSlug(showId)
    const ep = String(episodeNumber || '1').trim()
    const aud = mode === 'dub' ? 'dub' : 'sub'
    const sources = []
    for (const prov of ['poko', 'mimi', 'shiro']) {
      const url =
        `${BASE}/v2/anime/sources?animeId=${encodeURIComponent(slug)}` +
        `&episodeNumber=${encodeURIComponent(ep)}&type=${aud}&providerId=${prov}`
      const data = await getJson(url, 9000)
      const sd = data?.data
      const list = Array.isArray(sd?.sources) ? sd.sources : []
      for (const s of list) {
        if (!s?.url) continue
        const referer =
          sd?.headers?.Referer ||
          (s.url.includes('megaplay') || prov === 'mimi'
            ? 'https://megaplay.buzz/'
            : s.url.includes('megavid') || prov === 'poko'
              ? 'https://megavid.buzz/'
              : `${BASE}/`)
        sources.push({
          sourceName: `AniStation ${prov.charAt(0).toUpperCase() + prov.slice(1)}`,
          links: [
            {
              resolutionStr: '1080p',
              link: proxyUrl(s.url, referer),
              hls: s.url.includes('.m3u8'),
              headers: { Referer: referer },
            },
          ],
          subtitles: normalizeSubs(sd?.subtitles),
          type: 'player',
          actualEpisodeNumber: ep,
        })
      }
    }
    return sources.length ? sources : null
  }

  return {
    name: 'anistation',
    search,
    getEpisodes,
    getStreamUrls,
    isDirectId: (showId) => {
      const s = String(showId || '').trim()
      return s.length > 0 && !/^\d+$/.test(s)
    },
    resolveShowId: (title, romaji) =>
      resolveBestShowId(title, romaji, async (variant) => {
        const res = await search({ query: variant })
        return res.map((r) => ({ id: r.id, title: r.name }))
      }),
  }
}
