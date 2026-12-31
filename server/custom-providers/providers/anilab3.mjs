const ANIBD_API2 = 'https://epeng.animeapps.top/api2.php?epid='
const ANIBD_APILINK = 'https://epeng.animeapps.top/apilink.php?data='
const ANIBD_PLAY_BASE = 'https://playeng.animeapps.top'
const ANIMEGG_BASE = 'https://www.animegg.org'

const UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'

const HEADERS_ANIBD = {
  'User-Agent': UA,
  Origin: 'https://anibd.app',
  Referer: 'https://anibd.app/',
  Accept: 'application/json, text/html, */*',
}

const HEADERS_EGG = {
  'User-Agent': UA,
  Referer: `${ANIMEGG_BASE}/`,
  Accept: 'text/html,application/xhtml+xml,*/*',
}

export default function createProvider(ctx) {
  const { cache, logger, anilist, cheerio, proxyUrl } = ctx

  async function getText(url, headers, timeout = 9000) {
    try {
      const r = await fetch(url, { headers, signal: AbortSignal.timeout(timeout) })
      if (!r.ok) return null
      return await r.text()
    } catch {
      return null
    }
  }

  async function getJson(url, headers, timeout = 9000) {
    const t = await getText(url, headers, timeout)
    if (!t) return null
    try {
      return JSON.parse(t)
    } catch {
      return null
    }
  }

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
        nativeName: m.title?.native || undefined,
        names: m.title || undefined,
        thumbnail: m.coverImage?.extraLarge || m.coverImage?.large || undefined,
        episodeCount: m.episodes || null,
        year: m.seasonYear || null,
        status: m.status || undefined,
      }))
    } catch {
      return []
    }
  }

  async function getAnimeggEpMap(titleOrSlug) {
    const q = String(titleOrSlug || '').replace(/\/series\//, '').replace(/-/g, ' ').trim()
    if (!q) return {}
    const cacheKey = `anilab3_egg_${q.toLowerCase()}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const searchHtml = await getText(`${ANIMEGG_BASE}/search/?q=${encodeURIComponent(q)}`, HEADERS_EGG)
    if (!searchHtml) return {}
    const m = searchHtml.match(/href=["'](\/series\/[^"']+)["']/)
    if (!m) return {}
    const sHtml = await getText(`${ANIMEGG_BASE}${m[1]}`, HEADERS_EGG)
    if (!sHtml) return {}
    const map = {}
    const re = /href=["'](\/[^"']*-episode-(\d+)[^"']*)["']/g
    let hit
    while ((hit = re.exec(sHtml)) !== null) {
      const n = Number(hit[2])
      if (!map[n]) map[n] = hit[1]
    }
    if (Object.keys(map).length) cache.set(cacheKey, map, 1800)
    return map
  }

  async function getEpisodes(showId) {
    const id = String(showId || '').trim()
    if (!id) return null
    const cacheKey = `anilab3_eps_${id}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    if (/^\d+$/.test(id)) {
      const data = await getJson(`${ANIBD_API2}${id}`, HEADERS_ANIBD)
      if (Array.isArray(data) && data.length) {
        const nums = new Set()
        for (const s of data) {
          for (const ep of s.server_data || []) {
            const n = String(ep.name || ep.slug || '').replace(/[^\d]/g, '')
            if (n) nums.add(Number(n))
          }
        }
        if (nums.size) {
          const sorted = [...nums].sort((a, b) => a - b).map(String)
          const res = { episodes: sorted, description: '' }
          cache.set(cacheKey, res, 1800)
          return res
        }
      }
      try {
        const alResp = await anilist.request(
          'query($id:Int){Media(id:$id,type:ANIME){title{english romaji}}}',
          { id: Number(id) }
        )
        const title =
          alResp?.data?.Media?.title?.english || alResp?.data?.Media?.title?.romaji || ''
        if (title) {
          const eggMap = await getAnimeggEpMap(title)
          const nums = Object.keys(eggMap)
            .map(Number)
            .sort((a, b) => a - b)
            .map(String)
          if (nums.length) {
            const res = { episodes: nums, description: '' }
            cache.set(cacheKey, res, 1800)
            return res
          }
        }
      } catch {
        // ignore
      }
    }
    return null
  }

  async function extractAnimegg(epLink, mode, epNum) {
    const epHtml = await getText(`${ANIMEGG_BASE}${epLink}`, HEADERS_EGG)
    if (!epHtml) return null
    const tag = mode === 'dub' ? 'dubbed' : 'subbed'
    const m =
      epHtml.match(new RegExp(`data-id=['"](\\d+)['"][^>]*data-version=['"]${tag}['"]`)) ||
      epHtml.match(new RegExp(`data-version=['"]${tag}['"][^>]*data-id=['"](\\d+)['"]`)) ||
      epHtml.match(/\/embed\/(\d+)/)
    if (!m) return null
    const embedHtml = await getText(`${ANIMEGG_BASE}/embed/${m[1]}`, HEADERS_EGG)
    if (!embedHtml) return null
    const vs = embedHtml.match(/var videoSources\s*=\s*(\[[^\]]+\])/)
    if (!vs) return null
    const links = []
    const re = /file:\s*["']([^"']+)["'](?:,\s*label:\s*["']([^"']+)["'])?/g
    let hit
    while ((hit = re.exec(vs[1])) !== null) {
      const url = hit[1].startsWith('/') ? `${ANIMEGG_BASE}${hit[1]}` : hit[1]
      links.push({
        resolutionStr: hit[2] || '1080p',
        link: proxyUrl(url, `${ANIMEGG_BASE}/`),
        hls: url.includes('.m3u8'),
        headers: { Referer: `${ANIMEGG_BASE}/` },
      })
    }
    if (!links.length) return null
    return {
      sourceName: `AniLab3 AnimeGG (${mode.toUpperCase()})`,
      links,
      type: 'player',
      actualEpisodeNumber: epNum,
    }
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const id = String(showId || '').trim()
    const epNum = String(episodeNumber || '1').trim()
    const sources = []

    if (/^\d+$/.test(id)) {
      const api2 = await getJson(`${ANIBD_API2}${id}`, HEADERS_ANIBD)
      let linkCode = ''
      if (Array.isArray(api2)) {
        for (const s of api2) {
          for (const ep of s.server_data || []) {
            if (String(ep.name || ep.slug).replace(/[^\d]/g, '') === epNum) {
              linkCode = ep.link || ''
              break
            }
          }
          if (linkCode) break
        }
      }
      if (linkCode) {
        const list = await getJson(`${ANIBD_APILINK}${encodeURIComponent(linkCode)}`, HEADERS_ANIBD)
        if (Array.isArray(list)) {
          for (const entry of list.slice(0, 2)) {
            if (!entry?.link) continue
            const html = await getText(entry.link, { 'User-Agent': UA, Referer: 'https://anibd.app/' })
            if (!html) continue
            const m =
              html.match(/videoUrl:\s*["']([^"']+)["']/) ||
              html.match(/["']([^"']+\.m3u8[^"']*)["']/)
            if (m) {
              const sUrl = m[1].startsWith('/') ? `${ANIBD_PLAY_BASE}${m[1]}` : m[1]
              sources.push({
                sourceName: `AniLab3 AniBD [${entry.server || 'SR'}]`,
                links: [
                  {
                    resolutionStr: '1080p',
                    link: proxyUrl(sUrl, `${ANIBD_PLAY_BASE}/`),
                    hls: true,
                    headers: { Referer: `${ANIBD_PLAY_BASE}/` },
                  },
                ],
                type: 'player',
                actualEpisodeNumber: epNum,
              })
            }
          }
        }
      }

      if (!sources.length) {
        try {
          const alResp = await anilist.request(
            'query($id:Int){Media(id:$id,type:ANIME){title{english romaji}}}',
            { id: Number(id) }
          )
          const title =
            alResp?.data?.Media?.title?.english || alResp?.data?.Media?.title?.romaji || ''
          if (title) {
            const eggMap = await getAnimeggEpMap(title)
            if (eggMap[Number(epNum)]) {
              const eggSrc = await extractAnimegg(eggMap[Number(epNum)], mode, epNum)
              if (eggSrc) sources.push(eggSrc)
            }
          }
        } catch (err) {
          logger.debug({ err: err.message }, '[AniLab3] AnimeGG fallback failed')
        }
      }
    }

    return sources.length ? sources : null
  }

  return {
    name: 'anilab3',
    search,
    getEpisodes,
    getStreamUrls,
    isDirectId: (showId) => /^\d+$/.test(String(showId || '').trim()),
  }
}
