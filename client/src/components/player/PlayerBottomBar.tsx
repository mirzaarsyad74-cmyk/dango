import React from 'react'
import styles from './PlayerControls.module.css'
import Icon from '../common/Icon'
import PlayerBar from './PlayerBar'
import toast from 'react-hot-toast'
import type { SkipInterval, VideoSource } from '../../types/player'
import type useVideoPlayer from '../../hooks/useVideoPlayer'
import type { useControlHandlers } from '../../hooks/useControlHandlers'

interface PlayerBottomBarProps {
  player: ReturnType<typeof useVideoPlayer>
  handlers: ReturnType<typeof useControlHandlers>
  visible: boolean
  skipIntervals: SkipInterval[]
  showNextEpisodeButton: boolean
  onNextEpisode: () => void
  isTheaterMode: boolean
  onTheaterModeToggle: () => void
  settingsBtnRef: React.RefObject<HTMLButtonElement>
  timeDisplayRef: React.RefObject<HTMLSpanElement>
  streamUrl?: string
  streamHeaders?: Record<string, string | undefined>
  selectedSource?: VideoSource | null
  videoSources?: VideoSource[]
  downloadTitle?: string
}

const PlayerBottomBar: React.FC<PlayerBottomBarProps> = ({
  player,
  handlers,
  visible,
  skipIntervals,
  showNextEpisodeButton,
  onNextEpisode,
  isTheaterMode,
  onTheaterModeToggle,
  settingsBtnRef,
  timeDisplayRef,
  streamUrl,
  streamHeaders,
  selectedSource,
  videoSources,
  downloadTitle,
}) => {
  const { state, actions } = player
  const { showSettings } = state

  const timelineChildren =
    state.duration > 0 ? (
      <>
        {player.state.currentSkipInterval && (
          <div
            className={`${styles.skipSegment} ${styles[player.state.currentSkipInterval.skip_type]} `}
            style={{
              left: `${(player.state.currentSkipInterval.start_time / state.duration) * 100}% `,
              width: `${((player.state.currentSkipInterval.end_time - player.state.currentSkipInterval.start_time) / state.duration) * 100}% `,
            }}
          ></div>
        )}
        {skipIntervals.map((interval) => {
          const startPercent = (interval.start_time / state.duration) * 100
          const widthPercent = ((interval.end_time - interval.start_time) / state.duration) * 100
          return (
            <div
              key={interval.skip_id}
              className={`${styles.skipSegment} ${styles[interval.skip_type]} `}
              style={{ left: `${startPercent}% `, width: `${widthPercent}% ` }}
              title={interval.skip_type.toUpperCase()}
            />
          )
        })}
      </>
    ) : null

  const leftExtra =
    state.currentSkipInterval && !state.isAutoSkipEnabled && !state.playbackLocked ? (
      <button
        className={styles.controlBtn}
        onClick={() => {
          if (state.currentSkipInterval) {
            player.engine.seek(state.currentSkipInterval.end_time)
            actions.setCurrentSkipInterval(null)
          }
        }}
      >
        Skip {state.currentSkipInterval.skip_type === 'op' ? 'Opening' : 'Ending'}
      </button>
    ) : null

  const dangoBridge = (
    window as unknown as {
      DangoBridge?: {
        openExternalPlayer?: (url: string) => void
        downloadWith1DM?: (url: string, title: string, headersJson?: string) => void
      }
    }
  ).DangoBridge

  const isUsableUrl = (raw?: string | null): raw is string => {
    if (!raw) return false
    const trimmed = raw.trim()
    if (!trimmed) return false
    if (trimmed.startsWith('blob:') || trimmed.startsWith('data:')) return false
    return /^https?:\/\//i.test(trimmed) || trimmed.startsWith('/')
  }

  const unwrapProxyCandidate = (raw: string, headers: Record<string, string>) => {
    try {
      const parsed = new URL(raw, window.location.origin)
      const nested =
        parsed.searchParams.get('url') ||
        parsed.searchParams.get('src') ||
        parsed.searchParams.get('target')
      const referer = parsed.searchParams.get('referer') || parsed.searchParams.get('ref')
      if (referer && !headers.Referer) {
        headers.Referer = referer
      }
      if (nested && /^https?:\/\//i.test(nested)) {
        return nested
      }
      return parsed.href
    } catch {
      return raw
    }
  }

  const getDownloadCandidate = (): { url: string; headers: Record<string, string> } | null => {
    const headers: Record<string, string> = {}
    if (streamHeaders) {
      Object.entries(streamHeaders).forEach(([k, v]) => {
        if (v && v.trim()) headers[k] = v.trim()
      })
    }

    const candidates: { url: string; h?: Record<string, string | undefined> }[] = []

    // 1. Selected link
    if (isUsableUrl(streamUrl)) {
      candidates.push({ url: streamUrl, h: streamHeaders })
    }

    // 2. Other links from the active source (prefer direct MP4 over HLS if available)
    if (selectedSource?.links?.length) {
      const sorted = [...selectedSource.links].sort((a, b) => Number(a.hls) - Number(b.hls))
      for (const link of sorted) {
        if (isUsableUrl(link.link)) {
          candidates.push({ url: link.link, h: link.headers })
        }
      }
    }

    // 3. Fallback across all other loaded video sources (skip pure iframes)
    if (videoSources?.length) {
      for (const src of videoSources) {
        if (src.type === 'iframe') continue
        for (const link of src.links || []) {
          if (isUsableUrl(link.link)) {
            candidates.push({ url: link.link, h: link.headers })
          }
        }
      }
    }

    // 4. Fallback to active <video> element or <source> tag
    const videoEl = player.engine.mediaRef.current
    if (videoEl) {
      if (isUsableUrl(videoEl.currentSrc)) candidates.push({ url: videoEl.currentSrc })
      if (isUsableUrl(videoEl.src)) candidates.push({ url: videoEl.src })
      const sourceEl = videoEl.querySelector?.('source[src]') as HTMLSourceElement | null
      if (isUsableUrl(sourceEl?.src)) candidates.push({ url: sourceEl!.src })
    }

    if (!candidates.length) return null

    const best = candidates[0]
    if (best.h) {
      Object.entries(best.h).forEach(([k, v]) => {
        if (v && v.trim() && !headers[k]) headers[k] = v.trim()
      })
    }
    const finalUrl = unwrapProxyCandidate(best.url, headers)
    return { url: finalUrl, headers }
  }

  const handleDownload1DM = (e: React.MouseEvent<HTMLButtonElement>) => {
    e.stopPropagation()
    const candidate = getDownloadCandidate()
    if (!candidate) {
      toast.error('No direct stream URL found for this source. Try switching servers.')
      return
    }
    const { url, headers } = candidate
    const rawName = (downloadTitle || document.title || 'anime.mp4')
      .replace(/[<>:"/\\|?*\u0000-\u001f]/g, '')
      .trim()
      .replace(/\s+/g, '_')
      .replace(/_+/g, '_')
    const fileName = rawName.toLowerCase().endsWith('.mp4') ? rawName : `${rawName}.mp4`
    if (dangoBridge?.downloadWith1DM) {
      dangoBridge.downloadWith1DM(url, fileName, JSON.stringify(headers))
      return
    }
    const isAndroid = /android/i.test(navigator.userAgent)
    if (isAndroid) {
      try {
        const stripped = url.replace(/^https?:\/\//i, '')
        const scheme = url.startsWith('http://') ? 'http' : 'https'
        window.location.href = `intent://${stripped}#Intent;scheme=${scheme};package=idm.internet.download.manager.plus;S.title=${encodeURIComponent(fileName)};S.extra_filename=${encodeURIComponent(fileName)};B.secure_uri=true;S.browser_fallback_url=${encodeURIComponent(url)};end`
      } catch {
        window.open(url, '_blank', 'noopener,noreferrer')
      }
      return
    }
    navigator.clipboard?.writeText(url).catch(() => {})
    const isHls = /\.m3u8(\?|$|#)/i.test(url)
    if (isHls) {
      toast.success(`HLS link copied (${fileName}). Opening stream URL…`)
      window.open(url, '_blank', 'noopener,noreferrer')
      return
    }
    // Use same-origin /api/proxy with Content-Disposition filename so Chrome saves as animename_epnumber.mp4
    const params = new URLSearchParams({ url, filename: fileName })
    if (headers.Referer) params.set('referer', headers.Referer)
    const downloadUrl = `/api/proxy?${params.toString()}`
    toast.success(`Downloading ${fileName}…`)
    const a = document.createElement('a')
    a.href = downloadUrl
    a.download = fileName
    a.rel = 'noopener noreferrer'
    document.body.appendChild(a)
    a.click()
    a.remove()
  }

  const rightExtra = (
    <>
      {showNextEpisodeButton && (
        <button className={styles.nextEpisodeBtn} onClick={onNextEpisode} title="Play next episode">
          Next EP
        </button>
      )}

      <button
        className={styles.controlBtn}
        onClick={handleDownload1DM}
        title="Download with 1DM+ / 1DM"
        aria-label="Download with 1DM+ or 1DM"
      >
        <Icon name="download" size={18} />
      </button>

      {dangoBridge?.openExternalPlayer && (
        <button
          className={styles.controlBtn}
          onClick={(e) => {
            e.stopPropagation()
            const candidate = getDownloadCandidate()
            if (!candidate) {
              toast.error('No direct stream URL found for this source.')
              return
            }
            dangoBridge.openExternalPlayer?.(candidate.url)
          }}
          title="Open in External Player"
          aria-label="Open in External Player"
        >
          <Icon name="external-link-alt" size={18} />
        </button>
      )}

      <button
        className={`${styles.controlBtn} ${handlers.isSubtitleActive ? styles.active : ''}`}
        onClick={handlers.handleCCToggle}
        title={handlers.isSubtitleActive ? 'Disable Subtitles' : 'Enable Subtitles'}
        aria-label="Toggle Subtitles"
      >
        <Icon name="closed-captioning" size={22} />
      </button>

      <button
        ref={settingsBtnRef}
        className={`${styles.controlBtn} ${showSettings ? styles.active : ''} `}
        onClick={() => actions.setShowSettings(!showSettings)}
        aria-label="Settings"
      >
        <Icon name="cog" />
      </button>

      <button
        className={`${styles.controlBtn} ${styles.theaterBtn} ${isTheaterMode ? styles.active : ''} `}
        onClick={(e) => {
          e.stopPropagation()
          onTheaterModeToggle()
        }}
        title={isTheaterMode ? 'Exit Theater Mode' : 'Theater Mode'}
        aria-label={isTheaterMode ? 'Exit Theater Mode' : 'Theater Mode'}
      >
        <Icon name="tv" />
      </button>
    </>
  )

  return (
    <PlayerBar
      visible={visible}
      timeLabelRef={timeDisplayRef}
      timelineChildren={timelineChildren}
      leftExtra={leftExtra}
      rightExtra={rightExtra}
      onVolumeExpandedChange={actions.setShowVolumeSlider}
    />
  )
}

export default PlayerBottomBar
