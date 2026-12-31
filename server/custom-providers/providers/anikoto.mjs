const SITE_HOSTS = ['https://anikototv.to', 'https://anikoto.cz']
const MEGAPLAY_BASE = 'https://megaplay.buzz'
const UA =
  'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Mobile Safari/537.36'

const DEFAULT_MEGA_KEY = 'i?LMTAx0Q6,:}50U'
const DEFAULT_MEGA_IV = "W0;27ToaUpl_P%'c"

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
    out.push({ language: /english/i.test(label) ? 'en' : label, label, url: t.file })
  }
  return out.length ? out : undefined
}

export default function createProvider(ctx) {
  const { cache, logger, cheerio, proxyUrl, crypto: dangoCrypto, resolveBestShowId } = ctx
  let activeHost = SITE_HOSTS[0]

  async function fetchSite(pathStr, extraHeaders = {}, timeout = 15000) {
    const hosts = [activeHost, ...SITE_HOSTS.filter((h) => h !== activeHost)]
    for (const host of hosts) {
      try {
        const res = await fetch(`${host}${pathStr}`, {
          headers: {
            'User-Agent': UA,
            Accept: 'text/html,application/xhtml+xml,application/json,*/*',
            'Accept-Language': 'en-US,en;q=0.9',
            Referer: `${host}/`,
            ...extraHeaders,
          },
          signal: AbortSignal.timeout(timeout),
        })
        if (res.ok) {
          activeHost = host
          return { text: await res.text(), host }
        }
      } catch {
        // try mirror
      }
    }
    return null
  }

  async function fetchMegaKeys() {
    try {
      const res = await fetch(`${MEGAPLAY_BASE}/lib/app.main.js`, {
        headers: { 'User-Agent': UA, Referer: `${MEGAPLAY_BASE}/` },
        signal: AbortSignal.timeout(8000),
      })
      if (!res.ok) return null
      const js = await res.text()
      const km = js.match(/DOMAINS_ENC_KEY\s*=\s*["']([^"']+)["']/)
      const im = js.match(/DOMAINS_ENC_IV\s*=\s*["']([^"']+)["']/)
      if (km && im) return { key: km[1], iv: im[1] }
    } catch {
      // ignore
    }
    return null
  }

  async function search({ query, page = 1 }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `anikoto_search_${q.toLowerCase()}_${page}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const hit = await fetchSite(
      `/search?keyword=${encodeURIComponent(q)}` + (page > 1 ? `&page=${page}` : '')
    )
    if (!hit?.text) return []
    const { text: html, host } = hit

    const $ = cheerio.load(html)
    const results = []
    const seen = new Set()

    $('.item, .flw-item').each((_, el) => {
      const card = $(el)
      let aTag = card.find('a.name, a.d-title').first()
      if (!aTag.length) aTag = card.find('a[href*="/watch/"]').first()
      if (!aTag.length) return
      const slug = cleanSlug(aTag.attr('href') || '')
      if (!slug || seen.has(slug)) return
      seen.add(slug)

      const title = (aTag.text() || aTag.attr('title') || slug).trim()
      const img = card.find('img').first()
      let poster = img.attr('src') || img.attr('data-src') || ''
      if (poster && !poster.startsWith('http')) poster = new URL(poster, host).href
      results.push({
        _id: slug,
        id: slug,
        name: title,
        englishName: title,
        names: { english: title, romaji: aTag.attr('data-jp') || title },
        thumbnail: poster || undefined,
      })
    })

    const qNorm = q.toLowerCase()
    results.sort((a, b) => {
      const rank = (t) => (t.toLowerCase() === qNorm ? 0 : t.toLowerCase().includes(qNorm) ? 1 : 2)
      return rank(a.name) - rank(b.name)
    })

    if (results.length) cache.set(cacheKey, results, 1800)
    return results
  }

  async function fetchEpisodeMap(slug) {
    const cacheKey = `anikoto_epmap_${slug}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    let realId = /^\d+$/.test(slug) ? slug : ''
    if (!realId) {
      const watchHit = await fetchSite(`/watch/${encodeURIComponent(slug)}/ep-1`)
      if (!watchHit?.text) return []
      const m = watchHit.text.match(/mangaId\s*=\s*(\d+)/) || watchHit.text.match(/data-id="(\d+)"/)
      realId = m ? m[1] : ''
    }
    if (!realId) return []

    const listHit = await fetchSite(`/ajax/episode/list/${realId}`, {
      'X-Requested-With': 'XMLHttpRequest',
      Referer: `${activeHost}/watch/${encodeURIComponent(slug)}/ep-1`,
    })
    if (!listHit?.text) return []

    let data
    try {
      data = JSON.parse(listHit.text)
    } catch {
      return []
    }
    const htmlContent = typeof data?.result === 'string' ? data.result : data?.result?.html || ''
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

  async function resolveMegaPlay(embedUrl, mode = 'sub') {
    const normalized =
      mode === 'dub' && embedUrl.endsWith('/sub')
        ? embedUrl.slice(0, -4) + '/dub'
        : mode !== 'dub' && embedUrl.endsWith('/dub')
          ? embedUrl.slice(0, -4) + '/sub'
          : embedUrl

    const resHtml = await fetch(normalized, {
      headers: { 'User-Agent': UA, Referer: `${activeHost}/` },
      signal: AbortSignal.timeout(12000),
    })
    const html = resHtml.ok ? await resHtml.text() : ''
    let playerId = (html.match(/data-id="(\d+)"/) || html.match(/data-realid="(\d+)"/))?.[1] || ''
    if (!playerId) playerId = normalized.match(/\/(\d+)(?:\/|\?|$)/)?.[1] || ''
    if (!playerId) return null

    const srcRes = await fetch(
      `${MEGAPLAY_BASE}/stream/getSourcesNew?id=${playerId}&type=${mode === 'dub' ? 'dub' : 'sub'}`,
      {
        headers: {
          'User-Agent': UA,
          Accept: 'application/json, text/plain, */*',
          Referer: normalized,
          Origin: MEGAPLAY_BASE,
          'X-Requested-With': 'XMLHttpRequest',
        },
        signal: AbortSignal.timeout(12000),
      }
    )
    if (!srcRes.ok) return null
    const json = await srcRes.json()

    let m3u8 = ''
    if (typeof json.enc === 'string' && json.enc) {
      let dec = dangoCrypto.aes256CbcDecryptJson(json.enc, DEFAULT_MEGA_KEY, DEFAULT_MEGA_IV)
      if (!dec) {
        const dynamic = await fetchMegaKeys()
        if (dynamic) dec = dangoCrypto.aes256CbcDecryptJson(json.enc, dynamic.key, dynamic.iv)
      }
      if (dec && typeof dec === 'object') m3u8 = dec.file || dec.url || ''
      else if (typeof dec === 'string' && dec.startsWith('http')) m3u8 = dec
    }
    if (!m3u8) {
      m3u8 =
        json.file ||
        (Array.isArray(json.sources) ? json.sources[0]?.file || json.sources[0]?.url : '') ||
        json.sources?.file ||
        json.sources?.url ||
        ''
    }
    if (!m3u8) return null
    return { m3u8, referer: `${MEGAPLAY_BASE}/`, subtitles: normalizeSubs(json.tracks) }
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

    const watchReferer = `${activeHost}/watch/${encodeURIComponent(slug)}/ep-${epNum}`
    const srvHit = await fetchSite(`/ajax/server/list?servers=${encodeURIComponent(ep.dataIds)}`, {
      'X-Requested-With': 'XMLHttpRequest',
      Referer: watchReferer,
    })
    if (!srvHit?.text) return null

    let srvData
    try {
      srvData = JSON.parse(srvHit.text)
    } catch {
      return null
    }
    const srvHtml = typeof srvData?.result === 'string' ? srvData.result : srvData?.result?.html || ''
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
        const gHit = await fetchSite(`/ajax/server?get=${encodeURIComponent(s.linkId)}`, {
          'X-Requested-With': 'XMLHttpRequest',
          Referer: watchReferer,
        })
        if (!gHit?.text) continue
        const gJson = JSON.parse(gHit.text)
        const embedUrl =
          typeof gJson?.result === 'string' ? gJson.result : gJson?.result?.url || ''
        if (!embedUrl) continue

        if (/megaplay|vidstream/i.test(embedUrl)) {
          const resolved = await resolveMegaPlay(embedUrl, mode)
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
