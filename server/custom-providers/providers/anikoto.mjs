const BASE = 'https://anikototv.to'
const MEGAPLAY_BASE = 'https://megaplay.buzz'
const UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36'

const MEGAPLAY_KEY = 'i?LMTAx0Q6,:}50U'
const MEGAPLAY_IV = "W0;27ToaUpl_P%'c"

const HEADERS = {
  'User-Agent': UA,
  Accept:
    'text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8',
  'Accept-Language': 'en-US,en;q=0.9',
  Referer: `${BASE}/`,
}

function cleanSlug(input) {
  let s = String(input || '').trim()
  const m = s.match(/\/watch\/([^/]+)/)
  if (m) s = m[1]
  return s.replace(/\/ep-\d+.*$/, '').replace(/^\/+|\/+$/g, '')
}

function normalizeSubs(tracks) {
  if (!Array.isArray(tracks)) return undefined
  const out = []
  const seen = new Set()
  for (const t of tracks) {
    if (!t?.file || seen.has(t.file)) continue
    if (t.kind && t.kind !== 'captions' && t.kind !== 'subtitles') continue
    seen.add(t.file)
    const label = t.label || 'English'
    const lang = /english/i.test(label) ? 'en' : label
    out.push({ language: lang, label, url: t.file })
  }
  return out.length ? out : undefined
}

export default function createProvider(ctx) {
  const { cache, logger, cheerio, proxyUrl, crypto: dangoCrypto, resolveBestShowId } = ctx

  async function fetchText(url, extraHeaders = {}, timeout = 15000) {
    const res = await fetch(url, {
      headers: { ...HEADERS, ...extraHeaders },
      signal: AbortSignal.timeout(timeout),
    })
    if (!res.ok) return null
    return await res.text()
  }

  async function search({ query, page = 1 }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `anikoto_search_${q.toLowerCase()}_${page}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const url =
      `${BASE}/search?keyword=${encodeURIComponent(q)}` + (page > 1 ? `&page=${page}` : '')
    const html = await fetchText(url)
    if (!html) return []

    const $ = cheerio.load(html)
    const results = []
    const seen = new Set()

    $('.item, .flw-item').each((_, el) => {
      const card = $(el)
      let aTag = card.find('a.name, a.d-title').first()
      if (!aTag.length) aTag = card.find('a[href*="/watch/"]').first()
      if (!aTag.length) return
      const href = aTag.attr('href') || ''
      const slug = cleanSlug(href)
      if (!slug || seen.has(slug)) return
      seen.add(slug)

      const title = (aTag.text() || aTag.attr('title') || slug).trim()
      const img = card.find('img').first()
      let poster = img.attr('src') || img.attr('data-src') || ''
      if (poster && !poster.startsWith('http')) {
        poster = new URL(poster, BASE).href
      }
      results.push({
        _id: slug,
        id: slug,
        name: title,
        englishName: title,
        names: { english: title, romaji: aTag.attr('data-jp') || title },
        thumbnail: poster || undefined,
      })
    })

    if (!results.length) {
      const re = /<a\s+class="name\s+d-title"\s+href="([^"]+)"[^>]*>([^<]+)<\/a>/g
      let m
      while ((m = re.exec(html)) !== null) {
        const slug = cleanSlug(m[1])
        if (!slug || seen.has(slug)) continue
        seen.add(slug)
        const title = m[2].trim()
        results.push({ _id: slug, id: slug, name: title, englishName: title })
      }
    }

    const qNorm = q.toLowerCase()
    results.sort((a, b) => {
      const rank = (t) => {
        const s = t.toLowerCase()
        if (s === qNorm) return 0
        if (s.includes(qNorm)) return 1
        return 2
      }
      return rank(a.name) - rank(b.name)
    })

    if (results.length) cache.set(cacheKey, results, 1800)
    return results
  }

  async function fetchEpisodeMap(slug) {
    const cacheKey = `anikoto_epmap_${slug}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const watchUrl = `${BASE}/watch/${encodeURIComponent(slug)}/ep-1`
    let realId = /^\d+$/.test(slug) ? slug : ''
    if (!realId) {
      const watchHtml = await fetchText(watchUrl)
      if (!watchHtml) return []
      const m = watchHtml.match(/mangaId\s*=\s*(\d+)/) || watchHtml.match(/data-id="(\d+)"/)
      realId = m ? m[1] : ''
    }
    if (!realId) return []

    const listText = await fetchText(`${BASE}/ajax/episode/list/${realId}`, {
      'X-Requested-With': 'XMLHttpRequest',
      Referer: watchUrl,
    })
    if (!listText) return []

    let data
    try {
      data = JSON.parse(listText)
    } catch {
      return []
    }
    const htmlContent =
      typeof data?.result === 'string' ? data.result : data?.result?.html || ''
    if (!htmlContent) return []

    const $ = cheerio.load(htmlContent)
    const eps = []
    $('a[href="#"]').each((_, el) => {
      const a = $(el)
      const num = a.attr('data-num')
      const dataIds = a.attr('data-ids')
      if (!num || !dataIds) return
      eps.push({
        number: String(num),
        dataIds,
        sub: a.attr('data-sub') !== '0',
        dub: a.attr('data-dub') === '1',
      })
    })
    if (eps.length) cache.set(cacheKey, eps, 1800)
    return eps
  }

  async function getEpisodes(showId, mode = 'sub') {
    const slug = cleanSlug(showId)
    if (!slug) return null
    const eps = await fetchEpisodeMap(slug)
    const filtered = mode === 'dub' ? eps.filter((e) => e.dub) : eps.filter((e) => e.sub)
    if (!filtered.length) return null
    return {
      episodes: filtered.map((e) => e.number),
      description: '',
      availableEpisodesDetail: filtered.map((e) => ({ number: e.number })),
    }
  }

  async function resolveMegaPlay(embedUrl) {
    const html = await fetchText(embedUrl, { Referer: `${BASE}/` })
    let playerId = ''
    if (html) {
      const m = html.match(/data-id="(\d+)"/) || html.match(/data-realid="(\d+)"/)
      if (m) playerId = m[1]
    }
    if (!playerId) {
      const mUrl = embedUrl.match(/\/(\d+)(?:\/|\?|$)/)
      if (mUrl) playerId = mUrl[1]
    }
    if (!playerId) return null

    const srcText = await fetchText(`${MEGAPLAY_BASE}/stream/getSourcesNew?id=${playerId}`, {
      'X-Requested-With': 'XMLHttpRequest',
      Referer: embedUrl,
    })
    if (!srcText) return null
    let json
    try {
      json = JSON.parse(srcText)
    } catch {
      return null
    }

    let m3u8 = ''
    if (typeof json.enc === 'string' && json.enc) {
      const dec = dangoCrypto.aes256CbcDecryptJson(json.enc, MEGAPLAY_KEY, MEGAPLAY_IV)
      if (dec && typeof dec === 'object') m3u8 = dec.file || dec.url || ''
      else if (typeof dec === 'string' && dec.startsWith('http')) m3u8 = dec
    }
    if (!m3u8) {
      if (Array.isArray(json.sources) && json.sources[0]) {
        m3u8 = json.sources[0].file || json.sources[0].url || ''
      } else if (json.sources && typeof json.sources === 'object') {
        m3u8 = json.sources.file || json.sources.url || ''
      }
    }
    if (!m3u8) return null
    return {
      m3u8,
      referer: `${MEGAPLAY_BASE}/`,
      subtitles: normalizeSubs(json.tracks),
    }
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const slug = cleanSlug(showId)
    const epNum = String(episodeNumber || '1').trim()
    if (!slug) return null

    const cacheKey = `anikoto_stream_${slug}_${epNum}_${mode}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const eps = await fetchEpisodeMap(slug)
    const ep = eps.find((e) => e.number === epNum)
    if (!ep?.dataIds) return null

    const watchReferer = `${BASE}/watch/${encodeURIComponent(slug)}/ep-${epNum}`
    const srvText = await fetchText(
      `${BASE}/ajax/server/list?servers=${encodeURIComponent(ep.dataIds)}`,
      { 'X-Requested-With': 'XMLHttpRequest', Referer: watchReferer }
    )
    if (!srvText) return null

    let srvData
    try {
      srvData = JSON.parse(srvText)
    } catch {
      return null
    }
    const srvHtml =
      typeof srvData?.result === 'string' ? srvData.result : srvData?.result?.html || ''
    const $ = cheerio.load(srvHtml)
    const servers = []
    $('li[data-link-id]').each((_, el) => {
      const li = $(el)
      const linkId = li.attr('data-link-id')
      const name = li.text().trim() || 'Server'
      const type = li.closest('div.type').attr('data-type') || 'sub'
      if (linkId) servers.push({ name, linkId, type: type.toLowerCase() })
    })
    if (!servers.length) return null

    const preferred = servers.filter((s) => s.type === (mode === 'dub' ? 'dub' : 'sub'))
    const ordered = preferred.length ? preferred : servers

    const sources = []
    for (const s of ordered.slice(0, 4)) {
      try {
        const getText = await fetchText(
          `${BASE}/ajax/server?get=${encodeURIComponent(s.linkId)}`,
          { 'X-Requested-With': 'XMLHttpRequest', Referer: watchReferer }
        )
        if (!getText) continue
        const gJson = JSON.parse(getText)
        const embedUrl =
          typeof gJson?.result === 'string' ? gJson.result : gJson?.result?.url || ''
        if (!embedUrl) continue

        if (/megaplay|vidstream/i.test(embedUrl)) {
          const resolved = await resolveMegaPlay(embedUrl)
          if (resolved?.m3u8) {
            sources.push({
              sourceName: `Anikoto ${s.name}`,
              links: [
                {
                  resolutionStr: 'Auto',
                  link: proxyUrl(resolved.m3u8, resolved.referer),
                  hls: true,
                  headers: { Referer: resolved.referer },
                },
              ],
              subtitles: resolved.subtitles,
              type: 'player',
              actualEpisodeNumber: epNum,
            })
            continue
          }
        }
        sources.push({
          sourceName: `Anikoto ${s.name} (Embed)`,
          links: [{ resolutionStr: 'Embed', link: embedUrl, hls: false }],
          type: 'iframe',
          actualEpisodeNumber: epNum,
        })
      } catch (err) {
        logger.debug({ err: err.message, server: s.name }, '[Anikoto] server extract failed')
      }
    }

    if (!sources.length) return null
    cache.set(cacheKey, sources, 900)
    return sources
  }

  return {
    name: 'anikoto',
    search,
    getEpisodes,
    getStreamUrls,
    isDirectId: (showId) => {
      const s = String(showId || '').trim()
      return s.length >= 2 && !/^\d+$/.test(s)
    },
    resolveShowId: (title, romaji) =>
      resolveBestShowId(title, romaji, async (variant) => {
        const res = await search({ query: variant })
        return res.map((r) => ({ id: r.id, title: r.name }))
      }),
  }
}
