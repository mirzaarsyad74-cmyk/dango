import nodeCrypto from 'node:crypto'

const ALLANIME_API = 'https://api.mkissa.net/api'
const ALLANIME_LEGACY = 'https://acapi.allanime.day/allanimeapi'
const KEYGEN_URL =
  'https://raw.githubusercontent.com/sdaqo/anipy-cli/refs/heads/key-gen/scripts/keygen/keygen.json'

const SEARCH_QUERY_HASH = 'a24c500a1b765c68ae1d8dd85174931f661c71369c89b92b88b75a725afc471c'
const SHOW_DETAIL_QUERY_HASH = '043448386c7a686bc2aabfbb6b80f6074e795d350df48015023b079527b0848a'
const LIVE_EPISODE_QUERY_HASH =
  'c66a5306b7ab6cf4701e766cb352b25b70198e873c4e917f9388da75db5cdca2'
const STALE_EPISODE_QUERY_HASH =
  '6b48b24cc684033f90a13879521dc64c9527d698baf1bd78232120767d691eb1'

const HEADERS = {
  'User-Agent':
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36',
  Origin: 'https://mkissa.to',
  Referer: 'https://mkissa.to',
}

const HEX_SUB = {
  '79': 'A', '7a': 'B', '7b': 'C', '7c': 'D', '7d': 'E', '7e': 'F', '7f': 'G',
  '70': 'H', '71': 'I', '72': 'J', '73': 'K', '74': 'L', '75': 'M', '76': 'N', '77': 'O',
  '68': 'P', '69': 'Q', '6a': 'R', '6b': 'S', '6c': 'T', '6d': 'U', '6e': 'V', '6f': 'W',
  '60': 'X', '61': 'Y', '62': 'Z',
  '59': 'a', '5a': 'b', '5b': 'c', '5c': 'd', '5d': 'e', '5e': 'f', '5f': 'g',
  '50': 'h', '51': 'i', '52': 'j', '53': 'k', '54': 'l', '55': 'm', '56': 'n', '57': 'o',
  '48': 'p', '49': 'q', '4a': 'r', '4b': 's', '4c': 't', '4d': 'u', '4e': 'v', '4f': 'w',
  '40': 'x', '41': 'y', '42': 'z',
  '08': '0', '09': '1', '0a': '2', '0b': '3', '0c': '4', '0d': '5', '0e': '6', '0f': '7',
  '00': '8', '01': '9',
  '15': '-', '16': '.', '67': '_', '46': '~',
  '02': ':', '17': '/', '07': '?', '1b': '#',
  '63': '[', '65': ']', '78': '@',
  '19': '!', '1c': '$', '1e': '&',
  '10': '(', '11': ')', '12': '*', '13': '+', '14': ',',
  '03': ';', '05': '=', '1d': '%',
}

function decodeAllAnimeUrl(encoded) {
  if (!encoded) return ''
  let s = String(encoded)
  if (!s.startsWith('--')) return s
  s = s.slice(2)
  let out = ''
  for (let i = 0; i + 1 < s.length; i += 2) {
    const pair = s.slice(i, i + 2)
    out += HEX_SUB[pair] ?? pair
  }
  out = out.replace('/clock', '/clock.json')
  if (out.startsWith('/')) out = `https://allanime.day${out}`
  return out
}

function buildAaReq(keygen) {
  const ts = Math.floor(Date.now() / 300000) * 300000
  const payload = JSON.stringify({
    v: 1,
    ts,
    epoch: keygen.epoch,
    buildId: keygen.build_id,
    qh: keygen.query_hash,
    k: keygen.lane,
  })
  const iv = nodeCrypto
    .createHash('sha256')
    .update(`${keygen.epoch}:${keygen.query_hash}:${ts}`)
    .digest()
    .subarray(0, 12)
  const key = Buffer.from(keygen.key, 'hex')
  const cipher = nodeCrypto.createCipheriv('aes-256-gcm', key, iv)
  const enc = Buffer.concat([cipher.update(payload, 'utf8'), cipher.final()])
  const tag = cipher.getAuthTag()
  return Buffer.concat([Buffer.from([1]), iv, enc, tag]).toString('base64')
}

function decodeTobeparsed(keygen, tbpStr) {
  if (!tbpStr || !keygen) return null
  let raw
  try {
    raw = Buffer.from(tbpStr, 'base64')
  } catch {
    return null
  }
  if (raw.length < 30) return null
  const iv = raw.subarray(1, 13)
  const ct = raw.subarray(13, raw.length - 16)
  const tag = raw.subarray(raw.length - 16)
  const candidates = []
  if (keygen.key) candidates.push(Buffer.from(keygen.key, 'hex'))
  if (keygen.static_key) {
    const sk = Buffer.alloc(32)
    Buffer.from(keygen.static_key, 'utf8').copy(sk)
    candidates.push(sk)
  }
  for (const key of candidates) {
    try {
      const dec = nodeCrypto.createDecipheriv('aes-256-gcm', key, iv)
      dec.setAuthTag(tag)
      const out = Buffer.concat([dec.update(ct), dec.final()])
      return JSON.parse(out.toString('utf8'))
    } catch {
      // try next key
    }
  }
  return null
}

function isDeadCdn(url) {
  const u = String(url || '').toLowerCase()
  return u.includes('vmnow.online') || u.includes('gate-1-an')
}

export default function createProvider(ctx) {
  const { cache, logger, proxyUrl, resolveBestShowId } = ctx
  let keygenCache = null
  let keygenAt = 0

  async function getKeygen() {
    if (keygenCache && Date.now() - keygenAt < 600000) return keygenCache
    try {
      const r = await fetch(KEYGEN_URL, {
        headers: { 'User-Agent': HEADERS['User-Agent'] },
        signal: AbortSignal.timeout(8000),
      })
      if (r.ok) {
        const d = await r.json()
        if (!d.query_hash || d.query_hash === STALE_EPISODE_QUERY_HASH) {
          d.query_hash = LIVE_EPISODE_QUERY_HASH
        }
        keygenCache = d
        keygenAt = Date.now()
        return d
      }
    } catch {
      // fallback below
    }
    return (
      keygenCache || {
        build_id: '81',
        epoch: 6889,
        lane: 'k7',
        key: 'f7bd37902f0d7fc067d82c7a4f9c52dff5f1539561773d38e20012d2b91f442e',
        query_hash: LIVE_EPISODE_QUERY_HASH,
        static_key: 'Xot36i3lK3:v1',
      }
    )
  }

  async function search({ query, page = 1 }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `anilab4_search_${q.toLowerCase()}_${page}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const variables = {
      search: { query: q },
      limit: 25,
      page,
      translationType: 'sub',
      countryOrigin: 'ALL',
    }
    let edges = []
    try {
      const r = await fetch(ALLANIME_API, {
        method: 'POST',
        headers: { ...HEADERS, 'Content-Type': 'application/json' },
        body: JSON.stringify({
          variables,
          extensions: JSON.stringify({
            persistedQuery: { version: 1, sha256Hash: SEARCH_QUERY_HASH },
          }),
        }),
        signal: AbortSignal.timeout(10000),
      })
      if (r.ok) {
        const json = await r.json()
        edges = json?.data?.shows?.edges || []
      }
    } catch (err) {
      logger.debug({ err: err.message }, '[AniLab4] primary search failed')
    }

    const shows = edges
      .filter((e) => e?._id)
      .map((e) => {
        let thumb = e.thumbnail || ''
        if (thumb && !thumb.startsWith('http')) {
          thumb = `https://cover.anime-chicken.com/${thumb.replace(/^\/+/, '')}`
        }
        const epDetail = e.availableEpisodesDetail || {}
        const subEps = Array.isArray(epDetail.sub) ? epDetail.sub : []
        const dubEps = Array.isArray(epDetail.dub) ? epDetail.dub : []
        const name = e.englishName || e.name || e.nativeName || String(e._id)
        return {
          _id: String(e._id),
          id: String(e._id),
          name,
          englishName: e.englishName || name,
          nativeName: e.nativeName || undefined,
          thumbnail: thumb || undefined,
          availableEpisodesDetail: { sub: subEps.map(String), dub: dubEps.map(String) },
          episodeCount: subEps.length || dubEps.length || null,
        }
      })
    if (shows.length) cache.set(cacheKey, shows, 1800)
    return shows
  }

  async function getEpisodes(showId, mode = 'sub') {
    const id = String(showId || '').trim()
    if (!id) return null
    const cacheKey = `anilab4_eps_${id}_${mode}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    try {
      const r = await fetch(ALLANIME_API, {
        method: 'POST',
        headers: { ...HEADERS, 'Content-Type': 'application/json' },
        body: JSON.stringify({
          variables: { _id: id },
          extensions: JSON.stringify({
            persistedQuery: { version: 1, sha256Hash: SHOW_DETAIL_QUERY_HASH },
          }),
        }),
        signal: AbortSignal.timeout(10000),
      })
      if (r.ok) {
        const json = await r.json()
        const show = json?.data?.show
        const detail = show?.availableEpisodesDetail || {}
        const eps =
          mode === 'dub'
            ? Array.isArray(detail.dub) ? detail.dub : []
            : Array.isArray(detail.sub) ? detail.sub : []
        if (eps.length) {
          const sorted = eps.map(String).sort((a, b) => Number(a) - Number(b))
          const result = { episodes: sorted, description: show?.description || '' }
          cache.set(cacheKey, result, 1800)
          return result
        }
      }
    } catch (err) {
      logger.debug({ err: err.message, id }, '[AniLab4] show detail failed')
    }
    return null
  }

  async function fetchSourceUrls(showId, epStr, transType) {
    const keygen = await getKeygen()
    const aaReq = buildAaReq(keygen)
    const variables = JSON.stringify({
      showId,
      translationType: transType,
      episodeString: epStr,
    })
    const extensions = JSON.stringify({
      persistedQuery: {
        version: 1,
        sha256Hash: keygen.query_hash || LIVE_EPISODE_QUERY_HASH,
      },
      aaReq,
      k: keygen.lane || 'k7',
    })
    const qs = new URLSearchParams({ variables, extensions })
    try {
      const r = await fetch(`${ALLANIME_API}?${qs}`, {
        headers: { ...HEADERS, 'x-build-id': String(keygen.build_id || '') },
        signal: AbortSignal.timeout(12000),
      })
      if (r.ok) {
        const raw = await r.json()
        const data = raw?.data || {}
        if (data.tobeparsed) {
          const dec = decodeTobeparsed(keygen, data.tobeparsed)
          if (dec?.episode?.sourceUrls) return dec.episode.sourceUrls
        }
        if (data.episode?.sourceUrls) return data.episode.sourceUrls
      }
    } catch {
      // fall through to legacy
    }

    const legacyQuery = `query ($showId: String!, $translationType: VaildTranslationTypeEnumType!, $episodeString: String!) {
      episode(showId: $showId, translationType: $translationType, episodeString: $episodeString) {
        episodeString
        sourceUrls
      }
    }`
    const lqs = new URLSearchParams({ variables, query: legacyQuery })
    try {
      const r = await fetch(`${ALLANIME_LEGACY}?${lqs}`, {
        headers: HEADERS,
        signal: AbortSignal.timeout(10000),
      })
      if (r.ok) {
        const d = await r.json()
        return d?.data?.episode?.sourceUrls || []
      }
    } catch {
      // ignore
    }
    return []
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const id = String(showId || '').trim()
    const epStr = String(episodeNumber || '1').trim().replace(/^0+/, '') || '1'
    const transType = mode === 'dub' ? 'dub' : 'sub'
    const cacheKey = `anilab4_stream_${id}_${epStr}_${transType}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const rawSources = await fetchSourceUrls(id, epStr, transType)
    const sources = []
    for (const s of rawSources) {
      const name = s.sourceName || 'AllAnime'
      const url = decodeAllAnimeUrl(s.sourceUrl)
      if (!url || isDeadCdn(url)) continue

      if (/\.(m3u8|mp4)|playlist\.m3u8/i.test(url)) {
        sources.push({
          sourceName: `AniLab4 ${name}`,
          links: [
            {
              resolutionStr: '1080p',
              link: proxyUrl(url, 'https://allanime.day/'),
              hls: url.includes('.m3u8'),
              headers: { Referer: 'https://allanime.day/' },
            },
          ],
          type: 'player',
          actualEpisodeNumber: epStr,
        })
      } else if (url.includes('/clock.json')) {
        try {
          const r = await fetch(url, {
            headers: { 'User-Agent': HEADERS['User-Agent'], Referer: 'https://allanime.day/' },
            signal: AbortSignal.timeout(7000),
          })
          if (r.ok) {
            const clk = await r.json()
            for (const lk of clk?.links || []) {
              if (!lk?.link || isDeadCdn(lk.link)) continue
              sources.push({
                sourceName: `AniLab4 ${name}`,
                links: [
                  {
                    resolutionStr: lk.resolutionStr || 'Auto',
                    link: proxyUrl(lk.link, 'https://allanime.day/'),
                    hls: Boolean(lk.hls || lk.link.includes('.m3u8')),
                    headers: { Referer: 'https://allanime.day/' },
                  },
                ],
                type: 'player',
                actualEpisodeNumber: epStr,
              })
            }
          }
        } catch {
          // ignore
        }
      } else if (url.includes('mp4upload.com')) {
        try {
          const r = await fetch(url, {
            headers: { 'User-Agent': HEADERS['User-Agent'], Referer: 'https://allanime.day/' },
            signal: AbortSignal.timeout(7000),
          })
          if (r.ok) {
            const body = await r.text()
            const m = body.match(/src:\s*"([^"]+)"/)
            if (m) {
              sources.push({
                sourceName: 'AniLab4 Mp4Upload',
                links: [
                  {
                    resolutionStr: '1080p',
                    link: proxyUrl(m[1], 'https://www.mp4upload.com/'),
                    hls: false,
                    headers: { Referer: 'https://www.mp4upload.com/' },
                  },
                ],
                type: 'player',
                actualEpisodeNumber: epStr,
              })
            }
          }
        } catch {
          // ignore
        }
      }
    }

    if (!sources.length) return null
    cache.set(cacheKey, sources, 900)
    return sources
  }

  return {
    name: 'anilab4',
    search,
    getEpisodes,
    getStreamUrls,
    isDirectId: (showId) => String(showId || '').trim().length >= 8,
    resolveShowId: (title, romaji) =>
      resolveBestShowId(title, romaji, async (variant) => {
        const res = await search({ query: variant })
        return res.map((r) => ({ id: r.id, title: r.name }))
      }),
  }
}
