import { useState, useEffect, useMemo, useCallback, type ReactNode } from 'react'
import Icon from '../common/Icon'
import FadeImage from '../common/FadeImage'
import { Modal } from '../common/Modal'
import styles from './AnimeCharacters.module.css'

const ANILIST_ENDPOINT = 'https://graphql.anilist.co'
const PER_PAGE = 24
const INITIAL_VISIBLE = 8

interface AniListImage {
  large?: string | null
  medium?: string | null
}

interface AniListName {
  full?: string | null
  native?: string | null
  userPreferred?: string | null
}

interface AniListDate {
  year?: number | null
  month?: number | null
  day?: number | null
}

export interface CharacterVoiceActor {
  id: number
  name: AniListName
  languageV2?: string | null
  image?: AniListImage | null
  siteUrl?: string | null
}

export interface CharacterEdge {
  id: number
  role: 'MAIN' | 'SUPPORTING' | 'BACKGROUND' | string
  node: {
    id: number
    name: AniListName
    image?: AniListImage | null
    description?: string | null
    favourites?: number | null
    gender?: string | null
    age?: string | null
    dateOfBirth?: AniListDate | null
    siteUrl?: string | null
  }
  voiceActors?: CharacterVoiceActor[] | null
}

interface AniListCharactersResponse {
  data?: {
    Media?: {
      id: number
      characters?: {
        pageInfo?: {
          hasNextPage?: boolean
          total?: number
        }
        edges?: CharacterEdge[]
      }
    } | null
  }
  errors?: Array<{ message?: string }>
}

const QUERY_BY_ID = `
query ($id: Int, $page: Int, $perPage: Int) {
  Media(id: $id, type: ANIME) {
    id
    characters(sort: [ROLE, FAVOURITES_DESC, ID], page: $page, perPage: $perPage) {
      pageInfo { hasNextPage total }
      edges {
        id
        role
        node {
          id
          name { full native userPreferred }
          image { large medium }
          description(asHtml: false)
          favourites
          gender
          age
          dateOfBirth { year month day }
          siteUrl
        }
        voiceActors(sort: [RELEVANCE, ID]) {
          id
          name { full native userPreferred }
          languageV2
          image { large medium }
          siteUrl
        }
      }
    }
  }
}
`

const QUERY_BY_SEARCH = `
query ($search: String, $page: Int, $perPage: Int) {
  Media(search: $search, type: ANIME) {
    id
    characters(sort: [ROLE, FAVOURITES_DESC, ID], page: $page, perPage: $perPage) {
      pageInfo { hasNextPage total }
      edges {
        id
        role
        node {
          id
          name { full native userPreferred }
          image { large medium }
          description(asHtml: false)
          favourites
          gender
          age
          dateOfBirth { year month day }
          siteUrl
        }
        voiceActors(sort: [RELEVANCE, ID]) {
          id
          name { full native userPreferred }
          languageV2
          image { large medium }
          siteUrl
        }
      }
    }
  }
}
`

const characterCache = new Map<
  string,
  { mediaId: number; edges: CharacterEdge[]; hasNextPage: boolean; total: number; page: number }
>()

const MONTH_NAMES = [
  'Jan',
  'Feb',
  'Mar',
  'Apr',
  'May',
  'Jun',
  'Jul',
  'Aug',
  'Sep',
  'Oct',
  'Nov',
  'Dec',
]

function formatBirthDate(d?: AniListDate | null): string | null {
  if (!d) return null
  const parts: string[] = []
  if (d.month && d.month >= 1 && d.month <= 12) parts.push(MONTH_NAMES[d.month - 1])
  if (d.day) parts.push(String(d.day))
  if (d.year) parts.push(String(d.year))
  return parts.length > 0 ? parts.join(' ') : null
}

function formatRole(role: string): string {
  if (role === 'MAIN') return 'Main'
  if (role === 'SUPPORTING') return 'Supporting'
  if (role === 'BACKGROUND') return 'Background'
  return role
}

function formatFavourites(n?: number | null): string | null {
  if (typeof n !== 'number' || n <= 0) return null
  if (n >= 1000) return `${(n / 1000).toFixed(n >= 10000 ? 0 : 1)}k`
  return String(n)
}

function SpoilerSpan({ text }: { text: string }) {
  const [revealed, setRevealed] = useState(false)
  return (
    <button
      type="button"
      className={`${styles.spoiler} ${revealed ? styles.spoilerRevealed : ''}`}
      onClick={() => setRevealed((v) => !v)}
      title={revealed ? 'Tap to hide spoiler' : 'Tap to reveal spoiler'}
    >
      {revealed ? text : 'Tap to reveal spoiler'}
    </button>
  )
}

function renderFormattedLine(line: string, keyPrefix: string): ReactNode[] {
  const tokens: ReactNode[] = []
  const pattern = /(~!([\s\S]*?)!~|\*\*([^*]+)\*\*|__([^_]+)__|\[([^\]]+)\]\((https?:\/\/[^)\s]+)\))/g
  let lastIndex = 0
  let match: RegExpExecArray | null
  let idx = 0

  while ((match = pattern.exec(line)) !== null) {
    if (match.index > lastIndex) {
      tokens.push(line.slice(lastIndex, match.index))
    }
    if (match[2] !== undefined) {
      tokens.push(<SpoilerSpan key={`${keyPrefix}-sp-${idx++}`} text={match[2].trim()} />)
    } else if (match[3] !== undefined || match[4] !== undefined) {
      tokens.push(
        <strong key={`${keyPrefix}-b-${idx++}`} className={styles.bioBold}>
          {match[3] ?? match[4]}
        </strong>
      )
    } else if (match[5] !== undefined && match[6] !== undefined) {
      tokens.push(
        <a
          key={`${keyPrefix}-a-${idx++}`}
          href={match[6]}
          target="_blank"
          rel="noopener noreferrer"
          className={styles.bioLink}
        >
          {match[5]}
        </a>
      )
    }
    lastIndex = match.index + match[0].length
  }

  if (lastIndex < line.length) {
    tokens.push(line.slice(lastIndex))
  }
  return tokens
}

function renderParagraphs(raw: string, keyPrefix: string): ReactNode[] {
  return raw.split(/\n{2,}/).map((para, pIdx) => {
    const trimmed = para.trim()
    if (!trimmed) return null
    const lines = trimmed.split('\n')
    return (
      <p key={`${keyPrefix}-p-${pIdx}`} className={styles.bioParagraph}>
        {lines.map((line, lIdx) => (
          <span key={`${keyPrefix}-l-${pIdx}-${lIdx}`}>
            {lIdx > 0 && <br />}
            {renderFormattedLine(line, `${keyPrefix}p${pIdx}l${lIdx}`)}
          </span>
        ))}
      </p>
    )
  })
}

function renderCharacterBio(raw: string): ReactNode[] {
  const cleaned = raw
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<\/?(i|em|b|strong|p)[^>]*>/gi, '')
    .replace(/\*\*~!/g, '~!')
    .replace(/!~\*\*/g, '!~')
    .replace(/__~!/g, '~!')
    .replace(/!~__/g, '!~')
    .trim()

  // Parse multiline AniList spoilers (~! ... !~) BEFORE splitting by newlines
  const parts: Array<{ type: 'text' | 'spoiler'; content: string }> = []
  const spoilerRe = /~!([\s\S]*?)!~/g
  let lastIndex = 0
  let match: RegExpExecArray | null
  while ((match = spoilerRe.exec(cleaned)) !== null) {
    if (match.index > lastIndex) {
      parts.push({ type: 'text', content: cleaned.slice(lastIndex, match.index) })
    }
    parts.push({ type: 'spoiler', content: match[1].trim() })
    lastIndex = match.index + match[0].length
  }
  if (lastIndex < cleaned.length) {
    parts.push({ type: 'text', content: cleaned.slice(lastIndex) })
  }

  return parts.map((part, idx) => {
    if (part.type === 'spoiler') {
      return (
        <div key={`spblock-${idx}`} className={styles.spoilerBlock}>
          <SpoilerSpan text={part.content.replace(/\*\*([^*]+)\*\*/g, '$1').replace(/__([^_]+)__/g, '$1')} />
        </div>
      )
    }
    return <span key={`txt-${idx}`}>{renderParagraphs(part.content, `t${idx}`)}</span>
  })
}

async function fetchCharactersPage(opts: {
  mediaId?: number
  searchTitle?: string
  page: number
  signal?: AbortSignal
}): Promise<{ mediaId: number; edges: CharacterEdge[]; hasNextPage: boolean; total: number }> {
  const useId = typeof opts.mediaId === 'number' && Number.isFinite(opts.mediaId) && opts.mediaId > 0
  const body = useId
    ? { query: QUERY_BY_ID, variables: { id: opts.mediaId, page: opts.page, perPage: PER_PAGE } }
    : {
        query: QUERY_BY_SEARCH,
        variables: { search: opts.searchTitle, page: opts.page, perPage: PER_PAGE },
      }

  const res = await fetch(ANILIST_ENDPOINT, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify(body),
    signal: opts.signal,
  })

  if (!res.ok) {
    throw new Error(`AniList returned HTTP ${res.status}`)
  }

  const json = (await res.json()) as AniListCharactersResponse
  if (json.errors?.length && !json.data?.Media) {
    throw new Error(json.errors[0].message || 'AniList query failed')
  }

  const media = json.data?.Media
  if (!media && useId && opts.searchTitle) {
    return fetchCharactersPage({
      searchTitle: opts.searchTitle,
      page: opts.page,
      signal: opts.signal,
    })
  }
  if (!media) {
    return { mediaId: 0, edges: [], hasNextPage: false, total: 0 }
  }

  return {
    mediaId: media.id,
    edges: media.characters?.edges ?? [],
    hasNextPage: Boolean(media.characters?.pageInfo?.hasNextPage),
    total: media.characters?.pageInfo?.total ?? (media.characters?.edges?.length ?? 0),
  }
}

function pickVoiceActor(
  vas: CharacterVoiceActor[] | null | undefined,
  lang: 'Japanese' | 'English'
): CharacterVoiceActor | null {
  if (!vas?.length) return null
  const exact = vas.find((v) => v.languageV2?.toLowerCase() === lang.toLowerCase())
  if (exact) return exact
  return null
}

interface AnimeCharactersProps {
  anilistId?: number
  showId?: string
  title?: string
  romajiTitle?: string
  englishTitle?: string
}

export default function AnimeCharacters({
  anilistId,
  showId,
  title,
  romajiTitle,
  englishTitle,
}: AnimeCharactersProps) {
  const numericShowId = useMemo(() => {
    if (typeof anilistId === 'number' && anilistId > 0) return anilistId
    if (showId && /^\d+$/.test(showId)) {
      const parsed = Number(showId)
      if (Number.isInteger(parsed) && parsed > 0) return parsed
    }
    return undefined
  }, [anilistId, showId])

  const searchTitle = romajiTitle || englishTitle || title || ''
  const cacheKey = numericShowId ? `id:${numericShowId}` : `search:${searchTitle.toLowerCase()}`

  const [edges, setEdges] = useState<CharacterEdge[]>(() => characterCache.get(cacheKey)?.edges ?? [])
  const [resolvedMediaId, setResolvedMediaId] = useState<number>(
    () => characterCache.get(cacheKey)?.mediaId ?? numericShowId ?? 0
  )
  const [page, setPage] = useState<number>(() => characterCache.get(cacheKey)?.page ?? 1)
  const [hasNextPage, setHasNextPage] = useState<boolean>(
    () => characterCache.get(cacheKey)?.hasNextPage ?? false
  )
  const [total, setTotal] = useState<number>(() => characterCache.get(cacheKey)?.total ?? 0)
  const [loading, setLoading] = useState<boolean>(() => !characterCache.has(cacheKey))
  const [loadingMore, setLoadingMore] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [retryToken, setRetryToken] = useState(0)

  const [roleFilter, setRoleFilter] = useState<'ALL' | 'MAIN' | 'SUPPORTING'>('ALL')
  const [vaLang, setVaLang] = useState<'Japanese' | 'English'>('Japanese')
  const [visibleCount, setVisibleCount] = useState(INITIAL_VISIBLE)
  const [selected, setSelected] = useState<CharacterEdge | null>(null)

  useEffect(() => {
    if (!numericShowId && !searchTitle) {
      setLoading(false)
      return
    }

    const cached = characterCache.get(cacheKey)
    if (cached && retryToken === 0) {
      setEdges(cached.edges)
      setResolvedMediaId(cached.mediaId)
      setPage(cached.page)
      setHasNextPage(cached.hasNextPage)
      setTotal(cached.total)
      setLoading(false)
      setError(null)
      return
    }

    const controller = new AbortController()
    setLoading(true)
    setError(null)

    fetchCharactersPage({
      mediaId: numericShowId,
      searchTitle,
      page: 1,
      signal: controller.signal,
    })
      .then((result) => {
        if (controller.signal.aborted) return
        setEdges(result.edges)
        setResolvedMediaId(result.mediaId)
        setPage(1)
        setHasNextPage(result.hasNextPage)
        setTotal(result.total || result.edges.length)
        setVisibleCount(INITIAL_VISIBLE)
        characterCache.set(cacheKey, { ...result, page: 1 })
      })
      .catch((err) => {
        if (controller.signal.aborted) return
        setError(err instanceof Error ? err.message : 'Failed to load characters')
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false)
      })

    return () => controller.abort()
  }, [cacheKey, numericShowId, searchTitle, retryToken])

  const hasEnglishVa = useMemo(
    () => edges.some((e) => e.voiceActors?.some((v) => v.languageV2?.toLowerCase() === 'english')),
    [edges]
  )

  const mainCount = useMemo(() => edges.filter((e) => e.role === 'MAIN').length, [edges])
  const supportingCount = useMemo(
    () => edges.filter((e) => e.role === 'SUPPORTING').length,
    [edges]
  )

  const filteredEdges = useMemo(() => {
    if (roleFilter === 'ALL') return edges
    return edges.filter((e) => e.role === roleFilter)
  }, [edges, roleFilter])

  const displayedEdges = filteredEdges.slice(0, visibleCount)

  const handleLoadMore = useCallback(async () => {
    if (visibleCount < filteredEdges.length) {
      setVisibleCount((c) => c + 12)
      return
    }
    if (!hasNextPage || loadingMore) return

    setLoadingMore(true)
    try {
      const nextPage = page + 1
      const result = await fetchCharactersPage({
        mediaId: resolvedMediaId || numericShowId,
        searchTitle,
        page: nextPage,
      })
      const existingIds = new Set(edges.map((e) => e.node.id))
      const merged = [...edges, ...result.edges.filter((e) => !existingIds.has(e.node.id))]
      setEdges(merged)
      setPage(nextPage)
      setHasNextPage(result.hasNextPage)
      setTotal(result.total || merged.length)
      setVisibleCount((c) => c + 12)
      characterCache.set(cacheKey, {
        mediaId: result.mediaId || resolvedMediaId,
        edges: merged,
        hasNextPage: result.hasNextPage,
        total: result.total || merged.length,
        page: nextPage,
      })
    } catch {
      // Keep already-loaded characters visible
    } finally {
      setLoadingMore(false)
    }
  }, [
    visibleCount,
    filteredEdges.length,
    hasNextPage,
    loadingMore,
    page,
    resolvedMediaId,
    numericShowId,
    searchTitle,
    edges,
    cacheKey,
  ])

  if (!numericShowId && !searchTitle) return null
  if (!loading && !error && edges.length === 0) return null

  const canShowMore = visibleCount < filteredEdges.length || hasNextPage
  const selectedBirth = formatBirthDate(selected?.node.dateOfBirth)
  const selectedFav = formatFavourites(selected?.node.favourites)

  return (
    <section className={styles.section} aria-label="AniList characters and voice actors">
      <div className={styles.panel}>
        <div className={styles.headerRow}>
          <div className={styles.titleGroup}>
            <h2 className={styles.heading}>Characters & Cast</h2>
            {!loading && edges.length > 0 && (
              <span className={styles.countBadge}>{total > edges.length ? total : edges.length}</span>
            )}
          </div>

          {hasEnglishVa && (
            <div className={styles.langToggle} role="group" aria-label="Voice actor language">
              <button
                type="button"
                className={`${styles.langBtn} ${vaLang === 'Japanese' ? styles.langBtnActive : ''}`}
                onClick={() => setVaLang('Japanese')}
              >
                JP
              </button>
              <button
                type="button"
                className={`${styles.langBtn} ${vaLang === 'English' ? styles.langBtnActive : ''}`}
                onClick={() => setVaLang('English')}
              >
                EN
              </button>
            </div>
          )}
        </div>

        {!loading && edges.length > 0 && (mainCount > 0 || supportingCount > 0) && (
          <div className={styles.filterRow} role="tablist" aria-label="Filter characters by role">
            <button
              type="button"
              role="tab"
              aria-selected={roleFilter === 'ALL'}
              className={`${styles.filterPill} ${roleFilter === 'ALL' ? styles.filterPillActive : ''}`}
              onClick={() => {
                setRoleFilter('ALL')
                setVisibleCount(INITIAL_VISIBLE)
              }}
            >
              All ({edges.length})
            </button>
            {mainCount > 0 && (
              <button
                type="button"
                role="tab"
                aria-selected={roleFilter === 'MAIN'}
                className={`${styles.filterPill} ${roleFilter === 'MAIN' ? styles.filterPillActive : ''}`}
                onClick={() => {
                  setRoleFilter('MAIN')
                  setVisibleCount(INITIAL_VISIBLE)
                }}
              >
                Main ({mainCount})
              </button>
            )}
            {supportingCount > 0 && (
              <button
                type="button"
                role="tab"
                aria-selected={roleFilter === 'SUPPORTING'}
                className={`${styles.filterPill} ${roleFilter === 'SUPPORTING' ? styles.filterPillActive : ''}`}
                onClick={() => {
                  setRoleFilter('SUPPORTING')
                  setVisibleCount(INITIAL_VISIBLE)
                }}
              >
                Supporting ({supportingCount})
              </button>
            )}
          </div>
        )}

        {loading && (
          <div className={styles.grid} aria-busy="true" aria-label="Loading characters">
            {Array.from({ length: 6 }).map((_, i) => (
              <div key={i} className={styles.skeletonCard}>
                <div className={styles.skeletonPortrait} />
                <div className={styles.skeletonText}>
                  <div className={styles.skeletonLineLg} />
                  <div className={styles.skeletonLineSm} />
                  <div className={styles.skeletonVaRow} />
                </div>
              </div>
            ))}
          </div>
        )}

        {!loading && error && (
          <div className={styles.errorBox}>
            <Icon name="info-circle" size={16} />
            <span>Could not load AniList characters: {error}</span>
            <button
              type="button"
              className={styles.retryBtn}
              onClick={() => setRetryToken((t) => t + 1)}
            >
              <Icon name="sync-alt" size={12} />
              Retry
            </button>
          </div>
        )}

        {!loading && !error && displayedEdges.length > 0 && (
          <>
            <div className={styles.grid}>
              {displayedEdges.map((edge, idx) => {
                const char = edge.node
                const charImg = char.image?.large || char.image?.medium || ''
                const va =
                  pickVoiceActor(edge.voiceActors, vaLang) ||
                  pickVoiceActor(edge.voiceActors, vaLang === 'Japanese' ? 'English' : 'Japanese')
                const vaImg = va?.image?.medium || va?.image?.large || ''
                const isMain = edge.role === 'MAIN'

                return (
                  <button
                    key={`${edge.id}-${char.id}`}
                    type="button"
                    className={`${styles.card} ${isMain ? styles.cardMain : ''}`}
                    style={{ animationDelay: `${Math.min(idx % 12, 8) * 35}ms` }}
                    onClick={() => setSelected(edge)}
                    aria-label={`${char.name.full || char.name.userPreferred || 'Character'} details`}
                  >
                    <div className={styles.charTop}>
                      <div className={styles.portraitWrap}>
                        {charImg ? (
                          <FadeImage
                            src={charImg}
                            alt={char.name.full || 'Character portrait'}
                            className={styles.portrait}
                            loading="lazy"
                            decoding="async"
                          />
                        ) : (
                          <div className={styles.portraitFallback}>
                            <Icon name="users" size={16} />
                          </div>
                        )}
                      </div>

                      <div className={styles.charMeta}>
                        <span
                          className={`${styles.roleTag} ${isMain ? styles.roleMain : styles.roleSupporting}`}
                        >
                          {formatRole(edge.role)}
                        </span>
                        <span className={styles.charName}>
                          {char.name.full || char.name.userPreferred}
                        </span>
                        {char.name.native && (
                          <span className={styles.charNative}>{char.name.native}</span>
                        )}
                      </div>
                    </div>

                    {va && (
                      <div className={styles.vaStrip}>
                        <div className={styles.vaAvatarWrap}>
                          {vaImg ? (
                            <FadeImage
                              src={vaImg}
                              alt={va.name.full || 'Voice actor'}
                              className={styles.vaAvatar}
                              loading="lazy"
                              decoding="async"
                            />
                          ) : (
                            <Icon name="microphone" size={11} />
                          )}
                        </div>
                        <div className={styles.vaText}>
                          <span className={styles.vaName}>{va.name.full || va.name.userPreferred}</span>
                          <span className={styles.vaLang}>
                            {va.languageV2 || 'Voice Actor'}
                          </span>
                        </div>
                      </div>
                    )}
                  </button>
                )
              })}
            </div>

            {canShowMore && (
              <button
                type="button"
                className={styles.moreBtn}
                onClick={handleLoadMore}
                disabled={loadingMore}
              >
                {loadingMore ? (
                  <>
                    <Icon name="spinner" size={13} className={styles.spinIcon} />
                    Loading more…
                  </>
                ) : (
                  <>
                    <Icon name="chevron-down" size={13} />
                    {visibleCount < filteredEdges.length
                      ? `Show More Characters (${filteredEdges.length - visibleCount}${hasNextPage ? '+' : ''} left)`
                      : 'Load More from AniList'}
                  </>
                )}
              </button>
            )}
          </>
        )}
      </div>

      <Modal
        isOpen={Boolean(selected)}
        onClose={() => setSelected(null)}
        title={selected?.node.name.full || selected?.node.name.userPreferred || 'Character'}
        width="sm"
      >
        {selected && (
          <div className={styles.modalBody}>
            <div className={styles.modalHero}>
              <div className={styles.modalPortraitWrap}>
                {selected.node.image?.large || selected.node.image?.medium ? (
                  <FadeImage
                    src={selected.node.image.large || selected.node.image.medium || ''}
                    alt={selected.node.name.full || 'Character portrait'}
                    className={styles.modalPortrait}
                  />
                ) : (
                  <div className={styles.portraitFallback}>
                    <Icon name="users" size={28} />
                  </div>
                )}
              </div>

              <div className={styles.modalIdentity}>
                {selected.node.name.native && (
                  <span className={styles.modalNative}>{selected.node.name.native}</span>
                )}
                <div className={styles.modalBadges}>
                  <span
                    className={`${styles.roleTag} ${
                      selected.role === 'MAIN' ? styles.roleMain : styles.roleSupporting
                    }`}
                  >
                    {formatRole(selected.role)}
                  </span>
                  {selectedFav && (
                    <span className={styles.favBadge}>
                      <Icon name="heart" size={11} />
                      {selectedFav}
                    </span>
                  )}
                </div>

                <div className={styles.factGrid}>
                  {selected.node.age && (
                    <div className={styles.factChip}>
                      <span className={styles.factLabel}>Age</span>
                      <span className={styles.factValue}>{selected.node.age}</span>
                    </div>
                  )}
                  {selected.node.gender && (
                    <div className={styles.factChip}>
                      <span className={styles.factLabel}>Gender</span>
                      <span className={styles.factValue}>{selected.node.gender}</span>
                    </div>
                  )}
                  {selectedBirth && (
                    <div className={styles.factChip}>
                      <span className={styles.factLabel}>Birthday</span>
                      <span className={styles.factValue}>{selectedBirth}</span>
                    </div>
                  )}
                </div>
              </div>
            </div>

            {selected.node.description && (
              <div className={styles.bioSection}>
                <h3 className={styles.subHeading}>About</h3>
                <div className={styles.bioContent}>
                  {renderCharacterBio(selected.node.description)}
                </div>
              </div>
            )}

            {selected.voiceActors && selected.voiceActors.length > 0 && (
              <div className={styles.vaSection}>
                <h3 className={styles.subHeading}>Voice Actors</h3>
                <div className={styles.vaList}>
                  {selected.voiceActors.map((va) => {
                    const img = va.image?.large || va.image?.medium || ''
                    return (
                      <a
                        key={`${va.id}-${va.languageV2 ?? ''}`}
                        href={va.siteUrl || undefined}
                        target={va.siteUrl ? '_blank' : undefined}
                        rel={va.siteUrl ? 'noopener noreferrer' : undefined}
                        className={styles.vaListItem}
                      >
                        <div className={styles.vaListAvatarWrap}>
                          {img ? (
                            <FadeImage
                              src={img}
                              alt={va.name.full || 'Voice actor'}
                              className={styles.vaListAvatar}
                              loading="lazy"
                            />
                          ) : (
                            <Icon name="microphone" size={14} />
                          )}
                        </div>
                        <div className={styles.vaListMeta}>
                          <span className={styles.vaListName}>
                            {va.name.full || va.name.userPreferred}
                          </span>
                          <span className={styles.vaListLang}>
                            {va.languageV2 || 'Voice Actor'}
                            {va.name.native ? ` · ${va.name.native}` : ''}
                          </span>
                        </div>
                        {va.siteUrl && <Icon name="external-link-alt" size={11} className={styles.extIcon} />}
                      </a>
                    )
                  })}
                </div>
              </div>
            )}

            {selected.node.siteUrl && (
              <a
                href={selected.node.siteUrl}
                target="_blank"
                rel="noopener noreferrer"
                className={styles.anilistBtn}
              >
                <Icon name="anilist" size={14} />
                View Portrait & Bio on AniList
                <Icon name="external-link-alt" size={11} />
              </a>
            )}
          </div>
        )}
      </Modal>
    </section>
  )
}
