const REANIME_API = 'https://api.reanime.to/api/v1'
const REANIME_BASE = 'https://reanime.to'
const ENC_DEC_BASE = 'https://enc-dec.app'
const FLIXCLOUD_BASE = 'https://flixcloud.cc'
const ANISURGE_FEC_API = 'https://fec.anisurge.lol/api'
const DEFAULT_REFERER = 'https://megaplay.buzz/'
const UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36'

const HEADERS = {
  'User-Agent': UA,
  Accept: 'application/json, text/plain, */*',
  'Accept-Language': 'en-US,en;q=0.9',
  Origin: 'https://www.anisurge.lol',
  Referer: 'https://www.anisurge.lol/',
}

const SOURCE_CANDIDATES = ['anikoto-m3', 'luna', 'vidhawk', 'hd1', '2dhive', 'animeya']

function isDeadCdn(url) {
  const u = String(url || '').toLowerCase()
  return u.includes('vmnow.online') || u.includes('gate-1-an')
}

function isDirectMedia(url) {
  const u = String(url || '').toLowerCase()
  if (/\/embed|embed-|\/e\/|player\.|\.html|\/watch\//.test(u)) return false
  return u.includes('.m3u8') || /\.(mp4|mkv)(\?|#|$)/.test(u)
}

function normalizeSubs(raw) {
  if (!Array.isArray(raw)) return undefined
  const out = []
  const seen = new Set()
  for (const s of raw) {
    const url = s?.url || s?.file
    if (!url || seen.has(url)) continue
    seen.add(url)
    const label = s?.label || s?.lang || 'English'
    out.push({ language: /english/i.test(label) ? 'en' : label, label, url })
  }
  return out.length ? out : undefined
}

export default function createProvider(ctx) {
  const { cache, logger, scraping, proxyUrl, resolveBestShowId } = ctx
  const anilistMap = new Map()

  async function getJson(url, timeout = 8000) {
    try {
      const r = await fetch(url, { headers: HEADERS, signal: AbortSignal.timeout(timeout) })
      if (r.ok) return await r.json()
    } catch {
      // fallback
    }
    try {
      const r = await scraping.fetch({ url, headers: HEADERS, timeout: { request: timeout } })
      if (r.statusCode === 200) return JSON.parse(r.body)
    } catch {
      // ignore
    }
    return null
  }

  async function search({ query }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `anilab5_search_${q.toLowerCase()}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const data = await getJson(`${REANIME_API}/search?q=${encodeURIComponent(q)}&limit=25`)
    const raw = Array.isArray(data?.results) ? data.results : []
    const shows = raw
      .filter((r) => r?.anime_id)
      .map((r) => {
        if (r.anilist_id) anilistMap.set(r.anime_id, String(r.anilist_id))
        const t = r.title || {}
        const name = t.english || t.romaji || t.native || r.anime_id
        const c = r.cover_image || {}
        return {
          _id: r.anime_id,
          id: r.anime_id,
          anilistId: r.anilist_id || undefined,
          name,
          englishName: t.english || name,
          nativeName: t.native || undefined,
          names: t,
          thumbnail: c.extra_large || c.large || c.medium || r.banner_image || undefined,
          bannerImage: r.banner_image || undefined,
          year: r.season_year || null,
          type: r.format || 'TV',
          status: r.status || undefined,
        }
      })
    if (shows.length) cache.set(cacheKey, shows, 1800)
    return shows
  }

  async function resolveAnilistId(animeId) {
    const s = String(animeId || '').trim()
    if (/^\d+$/.test(s)) return s
    if (anilistMap.has(s)) return anilistMap.get(s)
    const detail = await getJson(`${REANIME_API}/anime/${encodeURIComponent(s)}`)
    if (detail?.anilist_id) {
      const aid = String(detail.anilist_id)
      anilistMap.set(s, aid)
      return aid
    }
    return null
  }

  async function getEpisodes(showId) {
    const s = String(showId || '').trim()
    if (!s) return null
    const cacheKey = `anilab5_eps_${s}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    let realId = s
    if (/^\d+$/.test(s)) {
      const found = await search({ query: s })
      const hit = found.find((f) => String(f.anilistId) === s) || found[0]
      if (hit) realId = hit.id
    }

    const all = []
    let offset = 0
    const limit = 100
    while (offset < 1500) {
      const data = await getJson(
        `${REANIME_API}/anime/${encodeURIComponent(realId)}/episodes?limit=${limit}&offset=${offset}`
      )
      const batch = Array.isArray(data?.data) ? data.data : []
      if (!batch.length) break
      all.push(...batch)
      offset += batch.length
      if (offset >= (data?.total || all.length) || batch.length < limit) break
    }
    if (!all.length) return null

    const details = all.map((ep, i) => ({
      number: String(ep.episode_number ?? i + 1),
      title: ep.title && !/^episode\s+\d+$/i.test(ep.title) ? ep.title : undefined,
    }))
    const result = {
      episodes: details.map((d) => d.number),
      availableEpisodesDetail: details,
      description: '',
    }
    cache.set(cacheKey, result, 1800)
    return result
  }

  async function resolveReanimeFlix(alId, ep, aud) {
    try {
      const r = await fetch(`${REANIME_BASE}/api/flix/${alId}/${ep}`, {
        headers: { 'User-Agent': UA, Accept: 'application/json' },
        signal: AbortSignal.timeout(10000),
      })
      if (!r.ok) return []
      const data = await r.json()
      const servers = Array.isArray(data?.servers) ? data.servers : []
      const matched = servers.filter((s) => String(s.dataType || 'sub').toLowerCase() === aud)
      const targets = matched.length ? matched : servers
      const out = []
      for (const srv of targets.slice(0, 2)) {
        if (!srv?.dataLink) continue
        const rHtml = await fetch(srv.dataLink, {
          headers: { 'User-Agent': UA, Referer: `${REANIME_BASE}/` },
          signal: AbortSignal.timeout(10000),
        })
        if (!rHtml.ok) continue
        const html = await rHtml.text()
        const m = html.match(/type:\s*"data",\s*data:\s*(\{[\s\S]*?\})\s*,\s*uses:/)
        if (!m) continue
        const jsonStr = m[1].replace(
          /([{,])\s*([a-zA-Z_$][a-zA-Z0-9_$]*)\s*:\s*(?=["'\[{0-9tfn\-])/g,
          '$1"$2":'
        )
        const dataObj = JSON.parse(jsonStr)
        const rawSubs = dataObj.subtitles || []
        delete dataObj.subtitles
        const tokJson = await (
          await fetch(`${ENC_DEC_BASE}/api/dec-flixcloud?type=token`, {
            method: 'POST',
            headers: { 'User-Agent': UA, 'Content-Type': 'application/json' },
            body: JSON.stringify({ data: dataObj }),
            signal: AbortSignal.timeout(10000),
          })
        ).json()
        if (tokJson?.status !== 200 || !tokJson?.result?.token) continue
        const { token, context } = tokJson.result
        const streamResponse = await (
          await fetch(`${FLIXCLOUD_BASE}/api/m3u8/${token}`, {
            headers: { 'User-Agent': UA, Referer: `${FLIXCLOUD_BASE}/` },
            signal: AbortSignal.timeout(10000),
          })
        ).json()
        const stJson = await (
          await fetch(`${ENC_DEC_BASE}/api/dec-flixcloud?type=stream`, {
            method: 'POST',
            headers: { 'User-Agent': UA, 'Content-Type': 'application/json' },
            body: JSON.stringify({ data: { context, stream_response: streamResponse } }),
            signal: AbortSignal.timeout(10000),
          })
        ).json()
        const streamUrl = stJson?.result?.stream
        if (!streamUrl) continue
        const wPayload = stJson?.result?.context?.w_payload || ''
        const finalM3u8 =
          `${ENC_DEC_BASE}/api/parse-flixcloud?url=${encodeURIComponent(streamUrl)}` +
          `&w_payload=${encodeURIComponent(wPayload)}`
        out.push({
          sourceName: `AniLab5 ReAnime ${srv.serverName || 'HD'}`,
          links: [
            {
              resolutionStr: '1080p',
              link: finalM3u8,
              hls: true,
              headers: { Referer: `${FLIXCLOUD_BASE}/` },
            },
          ],
          subtitles: normalizeSubs(rawSubs),
          type: 'player',
          actualEpisodeNumber: ep,
        })
      }
      return out
    } catch (err) {
      logger.debug({ err: err.message }, '[AniLab5] ReAnime Flix fallback failed')
      return []
    }
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const ep = String(episodeNumber || '1').trim()
    const aud = mode === 'dub' ? 'dub' : 'sub'
    const alId = await resolveAnilistId(showId)
    if (!alId) return null

    const cacheKey = `anilab5_stream_${alId}_${ep}_${aud}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const sources = []
    for (const src of SOURCE_CANDIDATES.slice(0, 2)) {
      const qs = new URLSearchParams({
        action: 'batch_scrape',
        anilistId: alId,
        episode: ep,
        source: src,
      })
      const data = await getJson(`${ANISURGE_FEC_API}?${qs}`, 5000)
      if (!data || typeof data !== 'object') continue
      const bucket = data[aud]?.streams || []
      for (const st of bucket) {
        const url = st?.url
        if (!url || isDeadCdn(url)) continue
        const referer = st.headers?.Referer || DEFAULT_REFERER
        if (isDirectMedia(url)) {
          sources.push({
            sourceName: `AniLab5 ${src}`,
            links: [
              {
                resolutionStr: st.quality || '1080p',
                link: proxyUrl(url, referer),
                hls: url.includes('.m3u8'),
                headers: { Referer: referer },
              },
            ],
            subtitles: normalizeSubs(st.subtitles),
            type: 'player',
            actualEpisodeNumber: ep,
          })
        }
      }
      if (sources.length) break
    }

    if (!sources.length) {
      sources.push(...(await resolveReanimeFlix(alId, ep, aud)))
    }

    if (!sources.length) return null
    cache.set(cacheKey, sources, 900)
    return sources
  }

  return {
    name: 'anilab5',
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
