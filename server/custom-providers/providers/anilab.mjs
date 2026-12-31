const ANILAB_BASE = 'https://anilab2.amdapi.click/api'
const PLAY_BASE = 'https://play.anidb.app/api'
const ANIDB_BASE = 'https://anidb.app'

const ANILAB_HEADERS = {
  'User-Agent': 'okhttp/4.12.0',
  Accept: 'application/json',
  'Content-Type': 'application/json',
  'app-id': 'com.xo.anilab',
  'app-version': '105',
  'os-version': '34',
}

const KYOTO_HEADERS = {
  'User-Agent': 'okhttp/4.12.0',
  Accept: 'application/json',
  Referer: 'https://play.app/',
  'X-Requested-With': 'PLAY',
}

const ANIDB_HEADERS = {
  'User-Agent':
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36',
  Accept: 'application/json, text/html, */*',
  'X-Requested-With': 'XMLHttpRequest',
  Referer: 'https://anidb.app/',
}

function toPostId(id) {
  const n = Number(String(id || '').trim())
  if (!Number.isFinite(n) || n <= 0) return String(id || '').trim()
  return n < 500000000 ? String(n + 1000000000) : String(n)
}

export default function createProvider(ctx) {
  const { cache, logger, proxyUrl, resolveBestShowId } = ctx

  async function getJson(url, headers, timeout = 8000) {
    try {
      const r = await fetch(url, { headers, signal: AbortSignal.timeout(timeout) })
      if (!r.ok) return null
      return await r.json()
    } catch {
      return null
    }
  }

  async function getText(url, headers, timeout = 8000) {
    try {
      const r = await fetch(url, { headers, signal: AbortSignal.timeout(timeout) })
      if (!r.ok) return null
      return await r.text()
    } catch {
      return null
    }
  }

  async function fetchPost(id) {
    const pid = toPostId(id)
    const cacheKey = `anilab_post_${pid}`
    const cached = cache.get(cacheKey)
    if (cached) return cached
    const data = await getJson(`${ANILAB_BASE}/post?id=${encodeURIComponent(pid)}`, ANILAB_HEADERS)
    if (data && typeof data === 'object') cache.set(cacheKey, data, 3600)
    return data
  }

  async function search({ query }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `anilab_search_${q.toLowerCase()}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const terms = [q]
    const andVar = q.replace(/\band\b/gi, '&')
    if (andVar !== q) terms.push(andVar)
    const ampVar = q.replace(/&/g, 'and')
    if (ampVar !== q) terms.push(ampVar)

    const rawPosts = []
    const seen = new Set()
    for (const term of terms) {
      const data = await getJson(
        `${ANILAB_BASE}/search?query=${encodeURIComponent(term)}`,
        ANILAB_HEADERS
      )
      for (const p of data?.posts || []) {
        const pid = String(p.id)
        if (!seen.has(pid)) {
          seen.add(pid)
          rawPosts.push(p)
        }
      }
      if (rawPosts.length) break
    }

    const top = rawPosts.slice(0, 15)
    const details = await Promise.all(top.map((p) => fetchPost(p.id)))
    const shows = top.map((p, i) => {
      const d = details[i] || {}
      const pid = String(p.id)
      const title = d.title || p.title || `Anime #${pid}`
      return {
        _id: pid,
        id: pid,
        name: title,
        englishName: title,
        thumbnail: d.poster || p.poster || undefined,
        description: d.overview || undefined,
        score: d.score ?? null,
      }
    })
    if (shows.length) cache.set(cacheKey, shows, 1800)
    return shows
  }

  async function fetchEpList(showId) {
    const pid = toPostId(showId)
    for (const c of [
      { url: `${PLAY_BASE}/anime/${pid}/episodes`, headers: KYOTO_HEADERS },
      { url: `${ANIDB_BASE}/api/frontend/anime/${pid}/episodes`, headers: ANIDB_HEADERS },
    ]) {
      const data = await getJson(c.url, c.headers, 8000)
      const list = data?.list || data?.episodes || []
      if (Array.isArray(list) && list.length) return list
    }
    return []
  }

  async function getEpisodes(showId) {
    const pid = toPostId(showId)
    const list = await fetchEpList(pid)
    if (!list.length) return null
    return {
      episodes: list.map((ep, i) => String(ep.number ?? i + 1)),
      description: '',
    }
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const pid = toPostId(showId)
    const epNum = String(episodeNumber || '1').trim()
    const lang = mode === 'dub' ? 'eng' : 'jpn'
    const list = await fetchEpList(pid)
    const ep = list.find((e) => String(e.number) === epNum)
    if (!ep?.id) return null

    const srvData = await getJson(`${PLAY_BASE}/episode/${ep.id}/servers`, KYOTO_HEADERS)
    const servers = Array.isArray(srvData?.list) ? srvData.list : []
    const targets = servers.length
      ? servers.slice(0, 4)
      : [{ id: `${ep.id}/${lang}`, name: 'AniLab2', lang: mode }]

    const sources = []
    for (const s of targets) {
      const iframePath = String(s.id).includes('/') ? s.id : `${s.id}/${lang}`
      const iframeData = await getJson(`${PLAY_BASE}/episode/${iframePath}/iframe`, KYOTO_HEADERS)
      const link = iframeData?.link
      if (!link) continue
      const html = await getText(link, {
        'User-Agent': ANIDB_HEADERS['User-Agent'],
        Referer: 'https://play.app/',
      })
      if (!html) continue
      const m =
        html.match(/(https?:\/\/[^\s"'<>]+\.m3u8[^\s"'<>]*)/) ||
        html.match(/file\s*:\s*["']([^"']+\.m3u8[^"']*)["']/)
      if (m) {
        sources.push({
          sourceName: `AniLab2 ${s.name || 'HLS'}`,
          links: [
            {
              resolutionStr: '1080p',
              link: proxyUrl(m[1], 'https://play.app/'),
              hls: true,
              headers: { Referer: 'https://play.app/' },
            },
          ],
          type: 'player',
          actualEpisodeNumber: epNum,
        })
      }
    }
    if (!sources.length) {
      logger.debug({ pid, epNum }, '[AniLab2] play.anidb.app unavailable')
      return null
    }
    return sources
  }

  return {
    name: 'anilab',
    search,
    getEpisodes,
    getStreamUrls,
    isDirectId: (showId) => /^1\d{9}$/.test(String(showId || '').trim()),
    resolveShowId: (title, romaji) =>
      resolveBestShowId(title, romaji, async (variant) => {
        const res = await search({ query: variant })
        return res.map((r) => ({ id: r.id, title: r.name }))
      }),
  }
}
