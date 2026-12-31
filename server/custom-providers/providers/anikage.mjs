const BASE = 'https://anikage.cc'
const UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36'

const HEADERS = {
  'User-Agent': UA,
  Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
  'Accept-Language': 'en-US,en;q=0.9',
  Referer: `${BASE}/`,
}

export default function createProvider(ctx) {
  const { cache, logger, anilist, cheerio, scraping, proxyUrl } = ctx

  async function search({ query, page = 1 }) {
    const q = String(query || '').trim()
    if (!q) return []
    const gql = `query ($search: String, $page: Int) {
      Page(page: $page, perPage: 20) {
        media(search: $search, type: ANIME, sort: SEARCH_MATCH) {
          id
          title { romaji english native }
          coverImage { extraLarge large }
          episodes
          status
          seasonYear
        }
      }
    }`
    try {
      const resp = await anilist.request(gql, { search: q, page })
      const list = resp?.data?.Page?.media || []
      return list.map((m) => ({
        _id: String(m.id),
        id: String(m.id),
        anilistId: m.id,
        name: m.title?.english || m.title?.romaji || String(m.id),
        englishName: m.title?.english || m.title?.romaji,
        thumbnail: m.coverImage?.extraLarge || m.coverImage?.large || undefined,
        episodeCount: m.episodes || null,
        year: m.seasonYear || null,
        status: m.status || undefined,
      }))
    } catch {
      return []
    }
  }

  async function getEpisodes(showId) {
    const id = String(showId || '').trim()
    if (!/^\d+$/.test(id)) return null
    const cacheKey = `anikage_eps_${id}`
    const cached = cache.get(cacheKey)
    if (cached) return cached
    try {
      const resp = await anilist.request(
        'query($id:Int){Media(id:$id,type:ANIME){episodes nextAiringEpisode{episode}}}',
        { id: Number(id) }
      )
      const media = resp?.data?.Media
      if (!media) return null
      let total = media.episodes || 0
      if (media.nextAiringEpisode?.episode) {
        total = Math.max(total, media.nextAiringEpisode.episode - 1)
      }
      if (total <= 0) total = 12
      const res = {
        episodes: Array.from({ length: total }, (_, i) => String(i + 1)),
        description: '',
      }
      cache.set(cacheKey, res, 3600)
      return res
    } catch {
      return null
    }
  }

  async function getStreamUrls(showId, episodeNumber) {
    const id = String(showId || '').trim()
    const ep = String(episodeNumber || '1').trim()
    if (!/^\d+$/.test(id)) return null
    const watchUrl = `${BASE}/anime/watch/${id}?ep=${ep}`
    let html = null
    try {
      const r = await fetch(watchUrl, { headers: HEADERS, signal: AbortSignal.timeout(10000) })
      if (r.ok) html = await r.text()
    } catch {
      try {
        const r = await scraping.fetch({
          url: watchUrl,
          headers: HEADERS,
          timeout: { request: 10000 },
        })
        if (r.statusCode === 200) html = r.body
      } catch (err) {
        logger.debug({ err: err.message }, '[Anikage] fetch failed')
      }
    }
    if (html) {
      const m3u8 = html.match(/https?:\/\/[^'"\s]+\.m3u8[^'"\s]*/)
      if (m3u8) {
        return [
          {
            sourceName: 'Anikage Direct HD',
            links: [
              {
                resolutionStr: '1080p',
                link: proxyUrl(m3u8[0], `${BASE}/`),
                hls: true,
                headers: { Referer: `${BASE}/` },
              },
            ],
            type: 'player',
            actualEpisodeNumber: ep,
          },
        ]
      }
      const $ = cheerio.load(html)
      const iframeSrc = $('iframe').first().attr('src')
      if (iframeSrc) {
        return [
          {
            sourceName: 'Anikage Embed',
            links: [{ resolutionStr: 'Embed', link: iframeSrc, hls: false }],
            type: 'iframe',
            actualEpisodeNumber: ep,
          },
        ]
      }
    }
    return [
      {
        sourceName: 'Anikage Player (Embed)',
        links: [{ resolutionStr: 'Embed', link: watchUrl, hls: false }],
        type: 'iframe',
        actualEpisodeNumber: ep,
      },
    ]
  }

  return {
    name: 'anikage',
    search,
    getEpisodes,
    getStreamUrls,
    isDirectId: (showId) => /^\d+$/.test(String(showId || '').trim()),
  }
}
