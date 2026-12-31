import { useEffect, useRef } from 'react'
import { useNavigate } from 'react-router'
import toast from 'react-hot-toast'
import { useNotifications } from './useAnimeData'
import {
  ALERTS_CHANGED_EVENT,
  getNotifPermission,
  getWatchAlerts,
  hasBeenNotified,
  isAlertsEnabled,
  markNotified,
  sendAnimeAlert,
  verifySourceAvailable,
} from '../lib/animeNotifications'

const CHECK_INTERVAL_MS = 3 * 60 * 1000
const MAX_CHECKS_PER_CYCLE = 3

/**
 * Watches newly aired episodes and user-subscribed anime shows.
 * Only sends a notification once BOTH the episode is available AND
 * at least one playable streaming source has been verified.
 */
export function useAnimeAlerts() {
  const navigate = useNavigate()
  const { data: discoveredNotifications = [] } = useNotifications(true)
  const discoveredRef = useRef(discoveredNotifications)
  const busyRef = useRef(false)
  const failedRetryAtRef = useRef(new Map<string, number>())

  discoveredRef.current = discoveredNotifications

  useEffect(() => {
    let cancelled = false

    const runCheck = async () => {
      if (cancelled || busyRef.current) return
      if (getNotifPermission() !== 'granted' || !isAlertsEnabled()) return

      busyRef.current = true
      try {
        const now = Date.now()
        const candidates: Array<{
          showId: string
          name: string
          episodeNumber?: string
          thumbnail?: string
          isAdult?: boolean
          tagPrefix: string
        }> = []

        for (const n of discoveredRef.current) {
          const ep = n.latestEpisodeNumber || n.episodeNumber
          const tag = `source:${n.showId}:${ep}`
          if (hasBeenNotified(tag)) continue
          const retryAt = failedRetryAtRef.current.get(tag) ?? 0
          if (now < retryAt) continue
          candidates.push({
            showId: n.showId,
            name: n.name,
            episodeNumber: ep,
            thumbnail: n.thumbnail,
            tagPrefix: tag,
          })
        }

        for (const watch of getWatchAlerts()) {
          if (candidates.some((c) => c.showId === watch.showId)) continue
          const baseTag = `watch-ready:${watch.showId}`
          const retryAt = failedRetryAtRef.current.get(baseTag) ?? 0
          if (now < retryAt) continue
          candidates.push({
            showId: watch.showId,
            name: watch.name,
            thumbnail: watch.thumbnail,
            isAdult: watch.isAdult,
            tagPrefix: baseTag,
          })
        }

        for (const item of candidates.slice(0, MAX_CHECKS_PER_CYCLE)) {
          if (cancelled) break
          const result = await verifySourceAvailable(
            item.showId,
            item.episodeNumber,
            Boolean(item.isAdult)
          )
          if (!result.available) {
            failedRetryAtRef.current.set(item.tagPrefix, Date.now() + 10 * 60 * 1000)
            continue
          }

          const finalTag = `source:${item.showId}:${result.episodeNumber}`
          if (hasBeenNotified(finalTag)) continue

          markNotified(finalTag)
          const openPath = `/watch/${item.showId}/${result.episodeNumber}`
          const title = `Ready to Watch: ${item.name}`
          const body = `Episode ${result.episodeNumber} is available with ${result.sourceCount} ${
            result.sourceCount === 1 ? 'source' : 'sources'
          } (${result.sourceName}).`

          sendAnimeAlert({
            title,
            body,
            openPath,
            tag: finalTag,
            icon: item.thumbnail,
            onNavigate: (path) => navigate(path),
          })

          toast.success(`${item.name} Ep ${result.episodeNumber} is ready to watch!`, {
            duration: 6000,
          })
        }
      } finally {
        busyRef.current = false
      }
    }

    const timer = window.setTimeout(() => void runCheck(), 4000)
    const interval = window.setInterval(() => void runCheck(), CHECK_INTERVAL_MS)
    const onChanged = () => void runCheck()
    window.addEventListener(ALERTS_CHANGED_EVENT, onChanged)

    return () => {
      cancelled = true
      window.clearTimeout(timer)
      window.clearInterval(interval)
      window.removeEventListener(ALERTS_CHANGED_EVENT, onChanged)
    }
  }, [navigate, discoveredNotifications.length])
}
