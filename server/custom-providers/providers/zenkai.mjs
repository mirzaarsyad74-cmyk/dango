const REANIME_BASE = 'https://reanime.to'
const ENC_DEC_BASE = 'https://enc-dec.app'
const FLIXCLOUD_BASE = 'https://flixcloud.cc'
const UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'

const HEADERS = {
  'User-Agent': UA,
  Accept: 'application/json, text/plain, */*',
  'Accept-Language': 'en-US,en;q=0.9',
}

function normalizeSubs(raw) {
  if (!Array.isArray(raw)) return undefined
  const out = []
  const seen = new Set()
  for (const s of raw) {
    const url = s?.file || s?.url
    if (!url || seen.has(url)) continue
    seen.add(url)
    const label = s?.label || s?.lang || 'English'
    out.push({ language: /english/i.test(label) ? 'en' : label, label, url })
  }
  return out.length ? out : undefined
}

export default function createProvider(ctx) {
  const { cache, logger, anilist, proxyUrl } = ctx

  async function search({ query, page = 1 }) {
    const q = String(query || '').trim()
    if (!q) return []
    const gql = `query ($search: String, $page: Int, $perPage: Int) {
      Page(page: $page, perPage: $perPage) {
        media(search: $search, type: ANIME, sort: SEARCH_MATCH) {
          id
          title { romaji english native }
          coverImage { extraLarge large }
          bannerImage
          format
          status
          episodes
          seasonYear
          nextAiringEpisode { episode }
        }
      }
    }`
    try {
      const resp = await anilist.request(gql, { search: q, page, perPage: 20 })
      const list = resp?.data?.Page?.media || []
      return list.map((m) => {
        const title = m.title?.english || m.title?.romaji || String(m.id)
        let epCount = m.episodes || 0
        if (m.nextAiringEpisode?.episode) {
          epCount = Math.max(epCount, m.nextAiringEpisode.episode - 1)
        }
        return {
          _id: String(m.id),
          id: String(m.id),
          anilistId: m.id,
          name: title,
          englishName: m.title?.english || title,
          nativeName: m.title?.native || undefined,
          names: m.title || undefined,
          thumbnail: m.coverImage?.extraLarge || m.coverImage?.large || undefined,
          bannerImage: m.bannerImage || undefined,
          type: m.format || 'TV',
          status: m.status || undefined,
          year: m.seasonYear || null,
          episodeCount: epCount || null,
        }
      })
    } catch (err) {
      logger.debug({ err: err.message }, '[Zenkai] AniList search failed')
      return []
    }
  }

  async function getEpisodes(showId) {
    const id = String(showId || '').trim()
    if (!/^\d+$/.test(id)) return null
    const cacheKey = `zenkai_eps_${id}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const gql = `query ($id: Int) {
      Media(id: $id, type: ANIME) {
        id
        episodes
        nextAiringEpisode { episode }
      }
    }`
    try {
      const resp = await anilist.request(gql, { id: Number(id) })
      const media = resp?.data?.Media
      if (!media) return null
      let total = media.episodes || 0
      if (media.nextAiringEpisode?.episode) {
        total = Math.max(total, media.nextAiringEpisode.episode - 1)
      }
      if (total <= 0) total = 12
      const episodes = Array.from({ length: total }, (_, i) => String(i + 1))
      const result = { episodes, description: '' }
      cache.set(cacheKey, result, 3600)
      return result
    } catch {
      return null
    }
  }

  async function decryptFlixCloudServer(srv) {
    const dataLink = srv?.dataLink
    if (!dataLink) return null
    const rHtml = await fetch(dataLink, {
      headers: { ...HEADERS, Referer: `${REANIME_BASE}/` },
      signal: AbortSignal.timeout(10000),
    })
    if (!rHtml.ok) return null
    const html = await rHtml.text()
    const m = html.match(/type:\s*"data",\s*data:\s*(\{[\s\S]*?\})\s*,\s*uses:/)
    if (!m) return null
    const jsonStr = m[1].replace(
      /([{,])\s*([a-zA-Z_$][a-zA-Z0-9_$]*)\s*:\s*(?=["'\[{0-9tfn\-])/g,
      '$1"$2":'
    )
    let dataObj
    try {
      dataObj = JSON.parse(jsonStr)
    } catch {
      return null
    }
    const rawSubs = dataObj.subtitles || []
    delete dataObj.subtitles

    const rTok = await fetch(`${ENC_DEC_BASE}/api/dec-flixcloud?type=token`, {
      method: 'POST',
      headers: { ...HEADERS, 'Content-Type': 'application/json' },
      body: JSON.stringify({ data: dataObj }),
      signal: AbortSignal.timeout(10000),
    })
    if (!rTok.ok) return null
    const tokJson = await rTok.json()
    if (tokJson?.status !== 200 || !tokJson?.result?.token) return null
    const { token, context } = tokJson.result

    const rM3u8 = await fetch(`${FLIXCLOUD_BASE}/api/m3u8/${token}`, {
      headers: { ...HEADERS, Referer: `${FLIXCLOUD_BASE}/` },
      signal: AbortSignal.timeout(10000),
    })
    if (!rM3u8.ok) return null
    const streamResponse = await rM3u8.json()

    const rStream = await fetch(`${ENC_DEC_BASE}/api/dec-flixcloud?type=stream`, {
      method: 'POST',
      headers: { ...HEADERS, 'Content-Type': 'application/json' },
      body: JSON.stringify({ data: { context, stream_response: streamResponse } }),
      signal: AbortSignal.timeout(10000),
    })
    if (!rStream.ok) return null
    const stJson = await rStream.json()
    const streamUrl = stJson?.result?.stream
    if (!streamUrl) return null
    const wPayload = stJson?.result?.context?.w_payload || ''
    const finalM3u8 =
      `${ENC_DEC_BASE}/api/parse-flixcloud?url=${encodeURIComponent(streamUrl)}` +
      `&w_payload=${encodeURIComponent(wPayload)}`
    return {
      sourceName: `Zenkai ${srv.serverName || 'FlixCloud'}`,
      links: [
        {
          resolutionStr: '1080p',
          link: finalM3u8,
          hls: true,
          headers: { Referer: `${FLIXCLOUD_BASE}/` },
        },
        {
          resolutionStr: 'Auto (Proxy)',
          link: proxyUrl(finalM3u8, `${FLIXCLOUD_BASE}/`),
          hls: true,
          headers: { Referer: `${FLIXCLOUD_BASE}/` },
        },
      ],
      subtitles: normalizeSubs(rawSubs),
      type: 'player',
    }
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const id = String(showId || '').trim()
    const ep = String(episodeNumber || '1').trim()
    if (!/^\d+$/.test(id)) return null

    const cacheKey = `zenkai_stream_${id}_${ep}_${mode}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    try {
      const r = await fetch(`${REANIME_BASE}/api/flix/${id}/${ep}`, {
        headers: HEADERS,
        signal: AbortSignal.timeout(10000),
      })
      if (!r.ok) return null
      const data = await r.json()
      const servers = Array.isArray(data?.servers) ? data.servers : []
      if (!servers.length) return null

      const aud = mode === 'dub' ? 'dub' : 'sub'
      const matched = servers.filter(
        (s) => String(s.dataType || 'sub').toLowerCase() === aud
      )
      const targets = matched.length ? matched : servers

      const sources = []
      for (const srv of targets.slice(0, 3)) {
        try {
          const src = await decryptFlixCloudServer(srv)
          if (src) sources.push({ ...src, actualEpisodeNumber: ep })
        } catch (err) {
          logger.debug({ err: err.message, srv: srv.serverName }, '[Zenkai] decrypt failed')
        }
      }
      if (!sources.length) return null
      cache.set(cacheKey, sources, 900)
      return sources
    } catch (err) {
      logger.debug({ err: err.message, id, ep }, '[Zenkai] getStreamUrls failed')
      return null
    }
  }

  return {
    name: 'zenkai',
    search,
    getEpisodes,
    getStreamUrls,
    isDirectId: (showId) => /^\d+$/.test(String(showId || '').trim()),
  }
}
