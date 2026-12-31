const BASE = 'https://donghuastream.org'
const UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'

const SYNONYMS = {
  'dawang raoming': ['Spare Me Great Lord', 'Da Wang Rao Ming'],
  'shrouding the heavens': ['Zhe Tian'],
  'renegade immortal': ['Xian Ni'],
  'swallowed star': ['Tunshi Xingkong'],
  'perfect world': ['Wanmei Shijie'],
  'battle through the heavens': ['Doupo Cangqiong', 'BTTH'],
  'soul land': ['Douluo Dalu'],
  'a will eternal': ['Yi Nian Yong Heng'],
  'martial universe': ['Wu Dong Qian Kun'],
  'stellar transformations': ['Xing Chen Bian'],
  'tales of demons and gods': ['Yao Shen Ji'],
  'against the gods': ['Ni Tian Xie Shen'],
  'lord of the mysteries': ['Gui Mi Zhi Zhu'],
}

const FOREIGN_TOKENS = [
  'indonesian',
  'indo',
  'arabic',
  'thai',
  'myanmar',
  'burmese',
  'vietnamese',
  'espanol',
  'spanish',
  'latino',
  'french',
  'german',
  'portuguese',
  'pt-br',
  'tagalog',
  'filipino',
  'malay',
  'melayu',
]

function isEnglishServer(label) {
  const lbl = String(label || '').toLowerCase()
  if (!lbl) return false
  if (/english|eng|good sub/.test(lbl)) return true
  if (/dailymotion|ok\.ru|ok ru|rumble|doodstream|fembed|streamsb/.test(lbl)) return true
  return !FOREIGN_TOKENS.some((t) => lbl.includes(t))
}

function unescapeHtml(str) {
  return String(str || '')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
}

export default function createProvider(ctx) {
  const { cache, logger, cheerio, scraping, proxyUrl, resolveBestShowId } = ctx

  async function fetchHtml(url, referer = `${BASE}/`) {
    try {
      const res = await fetch(url, {
        headers: { 'User-Agent': UA, Referer: referer, Accept: 'text/html,*/*' },
        signal: AbortSignal.timeout(12000),
      })
      if (res.ok) return await res.text()
    } catch {
      // fall through to gotScraping
    }
    try {
      const res = await scraping.fetch({
        url,
        headers: { 'User-Agent': UA, Referer: referer },
        timeout: { request: 12000 },
      })
      if (res.statusCode === 200) return res.body
    } catch {
      // ignore
    }
    return null
  }

  async function resolveDailymotion(videoUrl) {
    const m = String(videoUrl).match(/(?:video=|\/video\/)([a-zA-Z0-9]+)/)
    const id = m ? m[1] : String(videoUrl).trim()
    if (!id) return null
    try {
      const r = await fetch(`https://www.dailymotion.com/player/metadata/video/${id}`, {
        headers: { 'User-Agent': UA, Referer: 'https://www.dailymotion.com/' },
        signal: AbortSignal.timeout(10000),
      })
      if (!r.ok) return null
      const data = await r.json()
      const masterUrl = data?.qualities?.auto?.[0]?.url
      if (!masterUrl) return null
      return {
        url: masterUrl,
        referer: 'https://www.dailymotion.com/',
        quality: 'Auto HD',
        hls: true,
        label: 'Dailymotion',
      }
    } catch {
      return null
    }
  }

  async function resolveOkRu(videoUrl) {
    const m = String(videoUrl).match(/(?:videoembed\/|\/video\/|^)(\d+)/)
    if (!m) return null
    try {
      const r = await fetch(`https://ok.ru/videoembed/${m[1]}`, {
        headers: { 'User-Agent': UA, Referer: 'https://ok.ru/' },
        signal: AbortSignal.timeout(12000),
      })
      if (!r.ok) return null
      const body = await r.text()
      const opt = body.match(/data-options=["']({.+?})["']/)
      if (!opt) return null
      const data = JSON.parse(unescapeHtml(opt[1]))
      const metaRaw = data?.flashvars?.metadata
      const meta = typeof metaRaw === 'string' ? JSON.parse(metaRaw) : metaRaw || {}
      const hlsUrl = meta.hlsManifestUrl || meta.hlsMasterPlaylistUrl
      const videos = Array.isArray(meta.videos) ? meta.videos : []
      const pick =
        videos.find((v) => v.name === 'full') ||
        videos.find((v) => v.name === 'hd') ||
        videos.find((v) => v.name === 'sd')
      const url = pick?.url || hlsUrl
      if (!url) return null
      return {
        url,
        referer: 'https://ok.ru/',
        quality: pick?.name === 'full' ? '1080p' : pick?.name === 'hd' ? '720p' : 'Auto',
        hls: !pick || /\.m3u8|manifest/i.test(url),
        label: 'OK.ru',
      }
    } catch {
      return null
    }
  }

  async function resolveRumble(videoUrl) {
    const m = String(videoUrl).match(/(?:embed\/|^)([a-zA-Z0-9_-]+)/)
    if (!m) return null
    const embedUrl = String(videoUrl).startsWith('http')
      ? videoUrl
      : `https://rumble.com/embed/${m[1]}/`
    try {
      const r = await fetch(embedUrl, {
        headers: { 'User-Agent': UA, Referer: 'https://rumble.com/' },
        signal: AbortSignal.timeout(12000),
      })
      if (!r.ok) return null
      const body = await r.text()
      const playMatch = body.match(/Rumble\(\s*["']play["'],\s*({.+?})\s*\)/)
      if (playMatch) {
        try {
          const d = JSON.parse(playMatch[1])
          const mp4 = d?.u?.mp4 || {}
          for (const q of ['1080', '720', '480', '360']) {
            if (mp4[q]?.url) {
              return {
                url: mp4[q].url,
                referer: 'https://rumble.com/',
                quality: `${q}p`,
                hls: false,
                label: 'Rumble',
              }
            }
          }
          if (d?.u?.hls?.url) {
            return {
              url: d.u.hls.url,
              referer: 'https://rumble.com/',
              quality: 'Auto',
              hls: true,
              label: 'Rumble',
            }
          }
        } catch {
          // ignore
        }
      }
      const fallback = body.match(/https?:\/\/[^\s"'<>]+\.(?:mp4|m3u8)[^\s"'<>]*/)
      if (fallback) {
        return {
          url: fallback[0],
          referer: 'https://rumble.com/',
          quality: 'HD',
          hls: fallback[0].includes('.m3u8'),
          label: 'Rumble',
        }
      }
    } catch {
      // ignore
    }
    return null
  }

  async function search({ query, page = 1 }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `donghua_search_${q.toLowerCase()}_${page}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const queries = [q]
    const low = q.toLowerCase()
    for (const [k, syns] of Object.entries(SYNONYMS)) {
      if (low.includes(k) || syns.some((s) => low.includes(s.toLowerCase()))) {
        for (const s of [k, ...syns]) {
          if (!queries.some((x) => x.toLowerCase() === s.toLowerCase())) queries.push(s)
        }
      }
    }

    const results = []
    const seen = new Set()
    for (const curQ of queries.slice(0, 3)) {
      const url =
        page > 1
          ? `${BASE}/page/${page}/?s=${encodeURIComponent(curQ)}`
          : `${BASE}/?s=${encodeURIComponent(curQ)}`
      const html = await fetchHtml(url)
      if (!html) continue
      const $ = cheerio.load(html)
      $('article').each((_, el) => {
        const art = $(el)
        const a = art.find('a[href*="/anime/"]').first()
        const href = a.attr('href') || ''
        if (!href.includes('/anime/')) return
        const slug = href.split('/anime/')[1].replace(/^\/+|\/+$/g, '')
        if (!slug || seen.has(slug)) return
        seen.add(slug)
        const title = (
          art.find('.tt, h2, .entry-title').first().text() ||
          a.attr('title') ||
          slug.replace(/-/g, ' ')
        )
          .replace(/\s+/g, ' ')
          .trim()
        const img = art.find('img').first()
        const src = img.attr('data-src') || img.attr('data-lazy-src') || img.attr('src') || ''
        results.push({
          _id: slug,
          id: slug,
          name: title,
          englishName: title,
          thumbnail: src && !src.startsWith('data:') ? src : undefined,
        })
      })
      if (results.length) break
    }
    if (results.length) cache.set(cacheKey, results, 1800)
    return results
  }

  async function fetchEpisodeMap(slug) {
    const clean = String(slug || '').replace(/^\/+|\/+$/g, '').replace(/^anime\//, '')
    if (!clean || /^\d+$/.test(clean)) return []
    const cacheKey = `donghua_epmap_${clean}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const html = await fetchHtml(`${BASE}/anime/${clean}/`)
    if (!html) return []
    const $ = cheerio.load(html)
    const map = new Map()
    const links = $('.eplister a[href], .episodelist a[href], .episodes a[href]')
    const pool = links.length ? links : $('a[href*="-episode-"]')
    pool.each((_, el) => {
      const a = $(el)
      let href = (a.attr('href') || '').trim()
      if (!href) return
      if (!href.startsWith('http')) href = `${BASE}${href.startsWith('/') ? '' : '/'}${href}`
      const text = a.text().replace(/\s+/g, ' ').trim()
      const m =
        href.match(/episode[^\d]*(\d+(?:\.\d+)?)/i) ||
        text.match(/(?:Ep|Episode|Eps)\s*(\d+(?:\.\d+)?)/i)
      if (m) {
        const n = Number(m[1])
        if (Number.isFinite(n) && !map.has(n)) {
          map.set(n, { number: String(Number.isInteger(n) ? n : n), url: href })
        }
      } else if (/full-movie|movie/i.test(href) && !map.has(1)) {
        map.set(1, { number: '1', url: href })
      }
    })
    const list = [...map.entries()].sort((a, b) => a[0] - b[0]).map(([, v]) => v)
    if (list.length) cache.set(cacheKey, list, 1800)
    return list
  }

  async function getEpisodes(showId) {
    const list = await fetchEpisodeMap(showId)
    if (!list.length) return null
    return { episodes: list.map((e) => e.number), description: '' }
  }

  async function getStreamUrls(showId, episodeNumber) {
    const list = await fetchEpisodeMap(showId)
    const epNum = String(episodeNumber || '1').trim()
    const ep = list.find((e) => e.number === epNum)
    if (!ep) return null

    const cacheKey = `donghua_stream_${showId}_${epNum}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const html = await fetchHtml(ep.url, `${BASE}/anime/${showId}/`)
    if (!html) return null
    const $ = cheerio.load(html)
    const servers = []

    $('select.mirror option, select option').each((_, el) => {
      const v = $(el).attr('value') || ''
      const t = $(el).text().trim()
      if (!v || !t || /select/i.test(t) || !isEnglishServer(t)) return
      let decoded = v
      try {
        decoded = Buffer.from(v, 'base64').toString('utf8')
      } catch {
        // leave raw
      }
      const m = decoded.match(/src=["']([^"']+)["']/i)
      let src = m ? m[1] : decoded.trim()
      if (src.startsWith('//')) src = `https:${src}`
      if (src.startsWith('http')) servers.push({ label: t, src })
    })

    if (!servers.length) {
      $('iframe').each((_, el) => {
        let src = $(el).attr('src') || $(el).attr('data-src') || ''
        if (src.startsWith('//')) src = `https:${src}`
        if (src.startsWith('http') && !/ads|about:blank/i.test(src)) {
          servers.push({ label: 'Default Player', src })
        }
      })
    }

    const sources = []
    for (const s of servers.slice(0, 6)) {
      try {
        let resolved = null
        if (/dailymotion\.com/i.test(s.src)) resolved = await resolveDailymotion(s.src)
        else if (/ok\.ru/i.test(s.src)) resolved = await resolveOkRu(s.src)
        else if (/rumble\.com/i.test(s.src)) resolved = await resolveRumble(s.src)
        else if (/\.(mp4|m3u8|mkv)|mime=video/i.test(s.src)) {
          resolved = {
            url: s.src,
            referer: `${BASE}/`,
            quality: 'HD',
            hls: s.src.includes('.m3u8'),
            label: s.label,
          }
        }
        if (resolved) {
          sources.push({
            sourceName: `Donghua ${resolved.label}`,
            links: [
              {
                resolutionStr: resolved.quality,
                link: proxyUrl(resolved.url, resolved.referer),
                hls: resolved.hls,
                headers: { Referer: resolved.referer },
              },
            ],
            type: 'player',
            actualEpisodeNumber: epNum,
          })
        } else {
          sources.push({
            sourceName: `Donghua ${s.label} (Embed)`,
            links: [{ resolutionStr: 'Embed', link: s.src, hls: false }],
            type: 'iframe',
            actualEpisodeNumber: epNum,
          })
        }
      } catch (err) {
        logger.debug({ err: err.message, src: s.src }, '[Donghua] resolve failed')
      }
    }

    if (!sources.length) return null
    cache.set(cacheKey, sources, 900)
    return sources
  }

  return {
    name: 'donghua',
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
