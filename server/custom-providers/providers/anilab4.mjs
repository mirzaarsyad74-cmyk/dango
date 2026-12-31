import nodeCrypto from 'node:crypto'

const MKISSA_BASE = 'https://mkissa.to'
const MKISSA_API = 'https://api.mkissa.net'
const MKISSA_BUILD = '192'
const MKISSA_MASK = Buffer.from([
  67, 73, 142, 125, 102, 65, 181, 202, 172, 251, 96, 70, 50, 170, 192, 3, 138, 159, 207, 240,
  69, 43, 203, 15, 129, 181, 152, 164, 37, 191, 8, 168,
])

const HEADERS = {
  'User-Agent':
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36',
  Origin: MKISSA_BASE,
  Referer: `${MKISSA_BASE}/`,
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

function gcmEncrypt(key, iv, plaintext) {
  const cipher = nodeCrypto.createCipheriv('aes-256-gcm', key, iv)
  const enc = Buffer.concat([cipher.update(plaintext), cipher.final()])
  return Buffer.concat([enc, cipher.getAuthTag()])
}

function gcmDecrypt(key, iv, bodyWithTag) {
  const ct = bodyWithTag.subarray(0, bodyWithTag.length - 16)
  const tag = bodyWithTag.subarray(bodyWithTag.length - 16)
  const decipher = nodeCrypto.createDecipheriv('aes-256-gcm', key, iv)
  decipher.setAuthTag(tag)
  return Buffer.concat([decipher.update(ct), decipher.final()])
}

function isDeadCdn(url) {
  const u = String(url || '').toLowerCase()
  return u.includes('vmnow.online') || u.includes('gate-1-an')
}

export default function createProvider(ctx) {
  const { cache, logger, proxyUrl, resolveBestShowId } = ctx

  async function bootstrap() {
    const period = 315360000000
    const now = Date.now()
    const current = Math.floor(now / period)
    const epochs =
      now - current * period < 86400000 ? [current - 1, current] : [current, current - 1]
    const intermediate = nodeCrypto
      .createHmac('sha256', MKISSA_MASK)
      .update(`nJ8T1biU:${MKISSA_BUILD}`)
      .digest()

    for (const epoch of epochs) {
      try {
        const sig = nodeCrypto
          .createHmac('sha256', intermediate)
          .update(`k7:mkissa.to:mkissa:${epoch}:${MKISSA_BUILD}`)
          .digest('hex')
        const r = await fetch(
          `${MKISSA_API}/client-crypto/v1/bootstrap?buildId=${MKISSA_BUILD}&k=k7`,
          {
            headers: { ...HEADERS, 'x-build-id': MKISSA_BUILD, 'x-aa-boot': sig },
            signal: AbortSignal.timeout(10000),
          }
        )
        if (!r.ok) continue
        const data = await r.json()
        const part = Buffer.from(data.partB || '', 'base64')
        if (data.k === 'k7' && Number.isInteger(data.epoch) && part.length === 32) {
          const key = Buffer.from(part.map((b, i) => b ^ MKISSA_MASK[i]))
          return { epoch: data.epoch, key }
        }
      } catch {
        // try next epoch
      }
    }
    return null
  }

  async function graphql(query, variables, secured = false) {
    for (let attempt = 0; attempt < (secured ? 2 : 1); attempt++) {
      const body = { query, variables: variables || {} }
      const headers = { ...HEADERS, 'Content-Type': 'application/json' }
      let session = null
      if (secured) {
        session = await bootstrap()
        if (!session) return null
        const qh = nodeCrypto.createHash('sha256').update(query).digest('hex')
        const ts = Math.floor(Date.now() / 300000) * 300000
        const iv = nodeCrypto
          .createHash('sha256')
          .update(`${session.epoch}:${MKISSA_BUILD}:${qh}:${ts}:k7`)
          .digest()
          .subarray(0, 12)
        const msg = Buffer.from(
          JSON.stringify({ v: 1, ts, epoch: session.epoch, buildId: MKISSA_BUILD, qh, k: 'k7' })
        )
        const aaReq = Buffer.concat([Buffer.from([1]), iv, gcmEncrypt(session.key, iv, msg)]).toString(
          'base64'
        )
        body.extensions = { persistedQuery: { version: 1, sha256Hash: qh }, k: 'k7', aaReq }
        headers['x-build-id'] = MKISSA_BUILD
      }
      const r = await fetch(`${MKISSA_API}/api`, {
        method: 'POST',
        headers,
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(12000),
      })
      if (!r.ok) return null
      const json = await r.json()
      if (json?.errors?.length) {
        const msg = json.errors.map((e) => e.message).join('; ')
        if (secured && attempt === 0 && /AA_CRYPTO_(?:STALE|EXPIRED|BUILD_MISMATCH)/.test(msg)) {
          continue
        }
        logger.debug({ msg }, '[AniLab4] GraphQL error')
        return null
      }
      const data = json?.data
      if (!data) return null
      if (typeof data.tobeparsed === 'string' && session) {
        const env = Buffer.from(data.tobeparsed, 'base64')
        if (env.length >= 29 && env[0] === 1) {
          const dec = gcmDecrypt(session.key, env.subarray(1, 13), env.subarray(13))
          return JSON.parse(dec.toString('utf8'))
        }
      }
      return data
    }
    return null
  }

  async function search({ query, page = 1 }) {
    const q = String(query || '').trim()
    if (!q) return []
    const cacheKey = `anilab4_search_${q.toLowerCase()}_${page}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const gql =
      'query($search:SearchInput,$limit:Int,$page:Int,$translationType:VaildTranslationTypeEnumType){shows(search:$search,limit:$limit,page:$page,translationType:$translationType){edges{_id name englishName nativeName thumbnail availableEpisodesDetail}}}'
    const data = await graphql(gql, {
      search: { query: q, allowAdult: false, allowUnknown: false },
      limit: 25,
      page,
      translationType: 'sub',
    })
    const edges = data?.shows?.edges || []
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

    const data = await graphql(
      'query($_id:String!){show(_id:$_id){_id availableEpisodesDetail description}}',
      { _id: id }
    )
    const detail = data?.show?.availableEpisodesDetail || {}
    const eps =
      mode === 'dub'
        ? Array.isArray(detail.dub) ? detail.dub : []
        : Array.isArray(detail.sub) ? detail.sub : []
    if (!eps.length) return null
    const sorted = eps.map(String).sort((a, b) => Number(a) - Number(b))
    const result = { episodes: sorted, description: data?.show?.description || '' }
    cache.set(cacheKey, result, 1800)
    return result
  }

  async function getStreamUrls(showId, episodeNumber, mode = 'sub') {
    const id = String(showId || '').trim()
    const epStr = String(episodeNumber || '1').trim().replace(/^0+/, '') || '1'
    const transType = mode === 'dub' ? 'dub' : 'sub'
    const cacheKey = `anilab4_stream_${id}_${epStr}_${transType}`
    const cached = cache.get(cacheKey)
    if (cached) return cached

    const gql =
      'query($showId:String!,$translationType:VaildTranslationTypeEnumType!,$episodeString:String!){episode(showId:$showId,translationType:$translationType,episodeString:$episodeString){episodeString sourceUrls show{_id name countryOfOrigin}}}'
    const data = await graphql(
      gql,
      { showId: id, translationType: transType, episodeString: epStr },
      true
    )
    const rawSources = data?.episode?.sourceUrls || []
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
            signal: AbortSignal.timeout(8000),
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
            signal: AbortSignal.timeout(8000),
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
      } else if (name.toLowerCase() === 'ok' && /^--[a-f0-9]+$/i.test(String(s.sourceUrl))) {
        const hex = String(s.sourceUrl).slice(2)
        const okUrl = (hex.match(/../g) || [])
          .map((v) => String.fromCharCode(parseInt(v, 16) ^ 56))
          .join('')
        if (okUrl.startsWith('http')) {
          sources.push({
            sourceName: 'AniLab4 OK.ru (Embed)',
            links: [{ resolutionStr: 'Embed', link: okUrl, hls: false }],
            type: 'iframe',
            actualEpisodeNumber: epStr,
          })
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
