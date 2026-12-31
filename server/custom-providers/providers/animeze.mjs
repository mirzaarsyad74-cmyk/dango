const MIRRORS = [
  'https://animeapi.riyalkrypton.workers.dev',
  'https://animezeapi.ze68.workers.dev',
  'https://animeapi.ranimationstudio0.workers.dev',
]

const HEADERS = {
  'User-Agent':
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
  Accept: 'application/json, text/plain, */*',
  'Accept-Language': 'en-US,en;q=0.9',
}

function isDummyStream(url) {
  if (!url) return true
  const u = String(url).toLowerCase()
  return u.includes('vmnow.online') || u.includes('gate-1-an')
}

function cleanEpNum(ep) {
  const m = String(ep || '1').match(/(\d+(?:\.\d+)?)/)
  if (!m) return '1'
  const n = Number(m[1])
  return Number.isInteger(n) ? String(n) : String(n)
}

function normalizeSubs(raw) {
  if (!Array.isArray(raw)) return undefined
  const out = []
  const seen = new Set()
  for (const s of raw) {
    const url = s?.file || s?.url
    if (!url || seen.has(url)) continue
    seen.add(url)
    const label = s?.label || s?.lang || s?.language || 'English'
    const lang = /english/i.test(label) ? 'en' : s?.lang || s?.language || label
    out.push({ language: lang, label, url })
  }
  return out.length ? out : undefined
}

export default function createProvider(ctx) {
  const { cache, logger, proxyUrl, resolveBestShowId } = ctx

  async function apiGet(pathStr, timeout = 10000) {
    const clean = String(pathStr).replace(/^\/+/, '')
    for (const base of MIRRORS) {
      try {
        const res = await fetch(`${base}/${clean}`, {
          headers: HEADERS,
          signal: AbortSignal.timeout(timeout),
        })
        if (!res.ok) continue
        const data = await res.json()
        if (data && typeof data === 'object' && !data.cloudflare_error && data.status !== 429) {
          if (data.success !== false) return data
        }
      } catch {
        // try next mirror
      }
    }
    return null
  }

  function toShow(item) {
    const id = String(item.slug || item.id || '').trim()
    const poster =
      typeof item.poster === 'object'
        ? item.poster?.original || item.poster?.thumbnail || ''
        : item.poster || ''
    const title = item.title || item.title_english || item.title_jp || id
    return {
      _id: id,
      id,
      name: title,
      englishName: item.title_english || title,
      nativeName: item.title_jp || undefined,
      names: {
        english: item.title_english || title,
        romaji: item.title || title,
        native: item.title_jp || undefined,
      },
      thumbnail: poster || undefined,
      episodeCount: item.episodes ?? null,
    }
  }

  async function search({ query }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `animeze_search_${q.toLowerCase()}`
    const cached = cache.get(cacheKey)
    if (cached) return cached
    const data = await apiGet(`api/search?q=${encodeURIComponent(q)}`)
    const items = Array.isArray(data?.data?.items) ? data.data.items : []
    const shows = items.map(toShow).filter((s) => s.id)
    if (shows.length) cache.set(cacheKey, shows, 1800)
    return shows
  }

  async function getEpisodes(showId) {
    const sid = String(showId || '').trim().split('/')[0]
    if (!sid) return null
    const cacheKey = `animeze_eps_${sid}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    let targetSlug = sid
    if (/^\d+$/.test(sid)) {
      const byAl = await apiGet(`api/anime/anilist/${sid}`)
      if (byAl?.data?.slug) targetSlug = String(byAl.data.slug)
    }

    const data = await apiGet(`api/anime/${encodeURIComponent(targetSlug)}/episodes`)
    const rawEps = Array.isArray(data?.data?.episodes) ? data.data.episodes : []
    const released = rawEps
      .filter((ep) => {
        const status = String(ep.status || '').trim().toLowerCase()
        return ep.is_released !== false && status !== 'not released yet'
      })
      .sort((a, b) => Number(a.number || 0) - Number(b.number || 0))
    if (!released.length) return null

    const details = released.map((ep) => {
      const num = String(ep.number)
      const rawTitle = String(ep.title || '').trim()
      const title = rawTitle.startsWith(`${num} `) ? rawTitle.slice(num.length + 1).trim() : rawTitle
      return { number: num, title: title || undefined }
    })
    const result = {
      episodes: details.map((d) => d.number),
      availableEpisodesDetail: details,
      description: '',
    }
    cache.set(cacheKey, result, 1800)
    return result
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const sid = String(showId || '').trim().split('/')[0]
    if (!sid) return null
    const ep = cleanEpNum(episodeNumber)
    const aud = mode === 'dub' ? 'dub' : 'sub'
    const cacheKey = `animeze_stream_${sid}_${ep}_${aud}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    let targetSlug = sid
    if (/^\d+$/.test(sid)) {
      const byAl = await apiGet(`api/anime/anilist/${sid}`)
      if (byAl?.data?.slug) targetSlug = String(byAl.data.slug)
      else return null
    }

    const servers = ['VidPlay', 'AniKoto', 'MegaCloud']
    const paths = [
      `api/anime/${encodeURIComponent(targetSlug)}/hls/${ep}?type=${aud}`,
      ...servers.map(
        (srv) =>
          `api/anime/${encodeURIComponent(targetSlug)}/hls/${ep}?type=${aud}&server=${encodeURIComponent(srv)}`
      ),
    ]

    const sources = []
    const seenUrls = new Set()
    const results = await Promise.all(paths.map((p) => apiGet(p, 9000)))
    for (let i = 0; i < results.length; i++) {
      const data = results[i]
      const d = data?.data
      if (!d) continue
      const streamUrl = d.hls_direct || d.hls_proxied
      if (!streamUrl || isDummyStream(streamUrl) || seenUrls.has(streamUrl)) continue
      seenUrls.add(streamUrl)
      const referer = d.referer || d.headers?.Referer || 'https://megaplay.buzz/'
      const label = d.server || (i === 0 ? 'AnimeZe Auto' : servers[i - 1])
      sources.push({
        sourceName: `AnimeZe ${label}`,
        links: [
          {
            resolutionStr: 'Auto',
            link: proxyUrl(streamUrl, referer),
            hls: true,
            headers: { Referer: referer },
          },
          ...(d.hls_direct
            ? [
                {
                  resolutionStr: 'Direct HLS',
                  link: d.hls_direct,
                  hls: true,
                  headers: { Referer: referer },
                },
              ]
            : []),
        ],
        subtitles: normalizeSubs(d.subtitles || d.tracks),
        type: 'player',
        actualEpisodeNumber: ep,
      })
    }

    if (!sources.length) {
      logger.debug({ showId, ep, aud }, '[AnimeZe] no streams found')
      return null
    }
    cache.set(cacheKey, sources, 900)
    return sources
  }

  return {
    name: 'animeze',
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
