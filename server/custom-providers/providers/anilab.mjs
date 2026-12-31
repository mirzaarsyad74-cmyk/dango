import nodeCrypto from 'node:crypto'

const ANILAB_BASE = 'https://anilab2.amdapi.click/api'
const KYOTO_BASE = 'https://api.kyotoplayer.com'
const KYOTO_APP_ID = 'com.kyotoplayer'
const KYOTO_APP_VERSION = '132'
const KYOTO_CERT = '482a900b2906766b2e8d3cf19fcf6d06d0b6c9569cb6305c9c43200a8e20979e'
const KYOTO_KEY_RAW = 'bcfb0102a27d4623de59016fcd8a511ff459d73f1671c2d2d7f1d2115e043308'
const EMPTY_SHA256 = nodeCrypto.createHash('sha256').update('').digest('hex')

const KYOTO_INNER_KEY = nodeCrypto
  .createHmac(
    'sha256',
    Buffer.from(Buffer.from(KYOTO_KEY_RAW, 'hex').map((b, i) => b ^ ((i * 73 + 41) & 0xff)))
  )
  .update(Buffer.from(KYOTO_CERT, 'hex'))
  .digest()

const ANILAB_HEADERS = {
  'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36',
  Accept: 'application/json',
  'X-Requested-With': 'XMLHttpRequest',
  Referer: `${ANILAB_BASE}/`,
}

function toPostId(id) {
  const n = Number(String(id || '').trim())
  if (!Number.isFinite(n) || n <= 0) return String(id || '').trim()
  return n < 500000000 ? String(n + 1000000000) : String(n)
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
  const { cache, logger, scraping, proxyUrl, resolveBestShowId } = ctx
  let kyotoLastAt = 0

  async function paceKyoto() {
    const wait = kyotoLastAt + 1500 - Date.now()
    if (wait > 0) await new Promise((r) => setTimeout(r, wait))
    kyotoLastAt = Date.now()
  }

  async function kyotoPost(pathStr) {
    const pathOnly = pathStr.split('?')[0]
    const delays = [0, 2000, 4500]
    for (let attempt = 0; attempt < delays.length; attempt++) {
      if (delays[attempt] > 0) await new Promise((r) => setTimeout(r, delays[attempt]))
      await paceKyoto()
      const ts = String(Math.floor(Date.now() / 1000))
      const nonce = nodeCrypto.randomBytes(16).toString('base64url')
      const sig = nodeCrypto
        .createHmac('sha256', KYOTO_INNER_KEY)
        .update(`POST\n${pathOnly}\n${EMPTY_SHA256}\n${ts}\n${nonce}\n${KYOTO_APP_VERSION}`)
        .digest('hex')
      const headers = {
        'User-Agent': 'okhttp/4.12.0',
        Accept: 'application/json',
        'os-version': '34',
        'app-id': KYOTO_APP_ID,
        'app-version': KYOTO_APP_VERSION,
        'device-model': 'Pixel 7',
        'X-Kyoto-Ts': ts,
        'X-Kyoto-Nonce': nonce,
        'X-Kyoto-Sig': sig,
        'X-Kyoto-Cert': KYOTO_CERT,
      }
      try {
        const res = await scraping.fetch({
          url: KYOTO_BASE + pathStr,
          method: 'POST',
          headers,
          timeout: { request: 15000 },
        })
        if (res.statusCode === 401 || res.statusCode === 429) continue
        if (res.statusCode >= 200 && res.statusCode < 300) {
          return JSON.parse(res.body)
        }
        logger.debug({ pathStr, status: res.statusCode }, '[AniLab2] Kyoto HTTP error')
        return null
      } catch (err) {
        logger.debug({ pathStr, err: err.message }, '[AniLab2] Kyoto request failed')
      }
    }
    return null
  }

  async function getJson(url, timeout = 10000) {
    try {
      const r = await fetch(url, { headers: ANILAB_HEADERS, signal: AbortSignal.timeout(timeout) })
      if (r.ok) return await r.json()
    } catch {
      // ignore
    }
    try {
      const r = await scraping.fetch({ url, headers: ANILAB_HEADERS, timeout: { request: timeout } })
      if (r.statusCode === 200) return JSON.parse(r.body)
    } catch {
      // ignore
    }
    return null
  }

  async function fetchPost(id) {
    const pid = toPostId(id)
    const cacheKey = `anilab_post_${pid}`
    const cached = cache.get(cacheKey)
    if (cached) return cached
    const data = await getJson(`${ANILAB_BASE}/post?id=${encodeURIComponent(pid)}`)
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
        `${ANILAB_BASE}/search?query=${encodeURIComponent(term)}&page=1`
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

  async function fetchEpisodeList(showId) {
    const pid = toPostId(showId)
    const cacheKey = `anilab_epraw_${pid}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const data = await kyotoPost(`/episodes?id=${encodeURIComponent(pid)}&token=`)
    const list = Array.isArray(data?.list) ? data.list : []
    if (list.length) cache.set(cacheKey, list, 1800)
    return list
  }

  async function getEpisodes(showId) {
    const list = await fetchEpisodeList(showId)
    if (!list.length) return null
    const details = list.map((ep, i) => ({
      number: String(ep.number ?? i + 1),
      title: ep.name && !/^episode\s+\d+$/i.test(ep.name) ? ep.name : undefined,
    }))
    return {
      episodes: details.map((d) => d.number),
      availableEpisodesDetail: details,
      description: '',
    }
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const epNum = String(episodeNumber || '1').trim()
    const isDub = mode === 'dub'
    const cacheKey = `anilab_stream_${toPostId(showId)}_${epNum}_${mode}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const list = await fetchEpisodeList(showId)
    const ep = list.find((e) => String(e.number) === epNum)
    if (!ep?.id) return null

    let servers = Array.isArray(ep.servers) ? ep.servers : []
    if (!servers.length) {
      const srvData = await kyotoPost(
        `/servers?id=${encodeURIComponent(ep.id)}&episode=${encodeURIComponent(ep.id)}`
      )
      servers = Array.isArray(srvData?.list) ? srvData.list : []
    }

    const filtered = servers.filter((s) => {
      const id = String(s.id || '').toLowerCase()
      const lang = String(s.lang || '').toLowerCase()
      return isDub
        ? id.endsWith('/eng') || lang === 'dub' || lang === 'eng'
        : id.endsWith('/jpn') || lang === 'sub' || lang === 'jpn'
    })
    const targets = filtered.length ? filtered : servers
    if (!targets.length) {
      targets.push({ id: `${ep.id}/${isDub ? 'eng' : 'jpn'}`, name: 'AniLab2 HLS' })
    }

    const sources = []
    for (const s of targets.slice(0, 3)) {
      const srvId = String(s.id || '')
      const lang = srvId.includes('/') ? srvId.split('/').pop() : isDub ? 'eng' : 'jpn'
      const fullSrv = `${ep.id}/${lang}`
      const res = await kyotoPost(
        `/stream?id=${encodeURIComponent(ep.id)}&server=${encodeURIComponent(fullSrv)}`
      )
      const link = res?.link
      if (!link) continue
      sources.push({
        sourceName: `AniLab2 ${s.name || (isDub ? 'DUB' : 'SUB')}`,
        links: [
          {
            resolutionStr: '1080p',
            link: proxyUrl(link, 'https://play.app/'),
            hls: link.includes('.m3u8'),
            headers: { Referer: 'https://play.app/' },
          },
          {
            resolutionStr: 'Direct HLS',
            link,
            hls: link.includes('.m3u8'),
            headers: { Referer: 'https://play.app/' },
          },
        ],
        subtitles: normalizeSubs(res?.subtitles),
        type: 'player',
        actualEpisodeNumber: epNum,
      })
    }

    if (!sources.length) return null
    cache.set(cacheKey, sources, 900)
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
