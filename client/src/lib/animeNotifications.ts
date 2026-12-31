import { trpcClient } from './trpc'
import { loadPreferredProvider } from '../reducers/playerReducer'
import type { VideoSource } from '../types/player'

export type NotifPermissionState = 'granted' | 'denied' | 'default' | 'unsupported'

export interface WatchAlertEntry {
  showId: string
  name: string
  thumbnail?: string
  isAdult?: boolean
  addedAt: number
}

export interface SourceCheckResult {
  available: boolean
  episodeNumber: string
  sourceCount: number
  provider: string
  sourceName: string
}

const ALERTS_ENABLED_KEY = 'dango_source_alerts_enabled'
const WATCH_ALERTS_KEY = 'dango_watch_alerts_v1'
const NOTIFIED_KEYS_STORAGE = 'dango_notified_sources_v1'
export const ALERTS_CHANGED_EVENT = 'dango:alerts-changed'

const DEFAULT_FALLBACK_PROVIDERS = [
  'mirudl',
  'anilab',
  'animeze',
  'anikoto',
  'zenkai',
  'anilab4',
  'anilab5',
]

interface DangoNotifBridge {
  isDangoApp?: () => boolean
  getNotificationPermission?: () => string
  requestNotificationPermission?: () => void
  openNotificationSettings?: () => void
  showAnimeNotification?: (title: string, body: string, openPath: string, tag: string) => void
}

declare global {
  interface Window {
    DangoBridge?: DangoNotifBridge
    __onDangoNotifPermission?: (status: string) => void
  }
}

function getBridge(): DangoNotifBridge | null {
  if (typeof window === 'undefined') return null
  return window.DangoBridge ?? null
}

export function isAndroidApp(): boolean {
  const b = getBridge()
  return Boolean(b?.showAnimeNotification && b?.requestNotificationPermission)
}

function emitChanged() {
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent(ALERTS_CHANGED_EVENT))
  }
}

export function getNotifPermission(): NotifPermissionState {
  const bridge = getBridge()
  if (bridge?.getNotificationPermission) {
    const val = bridge.getNotificationPermission()
    if (val === 'granted' || val === 'denied' || val === 'default') return val
    return 'default'
  }
  if (typeof window === 'undefined' || !('Notification' in window)) {
    return 'unsupported'
  }
  return Notification.permission as NotifPermissionState
}

export function requestNotifPermission(): Promise<NotifPermissionState> {
  const bridge = getBridge()
  if (bridge?.requestNotificationPermission) {
    return new Promise((resolve) => {
      let settled = false
      const done = (status: NotifPermissionState) => {
        if (settled) return
        settled = true
        window.__onDangoNotifPermission = undefined
        if (status === 'granted') setAlertsEnabled(true)
        emitChanged()
        resolve(status)
      }
      window.__onDangoNotifPermission = (status) => {
        done(
          status === 'granted' || status === 'denied' || status === 'default'
            ? status
            : getNotifPermission()
        )
      }
      bridge.requestNotificationPermission?.()
      window.setTimeout(() => done(getNotifPermission()), 30000)
    })
  }
  if (typeof window === 'undefined' || !('Notification' in window)) {
    return Promise.resolve('unsupported')
  }
  return Notification.requestPermission().then((perm) => {
    const next = perm as NotifPermissionState
    if (next === 'granted') setAlertsEnabled(true)
    emitChanged()
    return next
  })
}

export function openDeviceNotificationSettings() {
  getBridge()?.openNotificationSettings?.()
}

export function isAlertsEnabled(): boolean {
  if (typeof localStorage === 'undefined') return true
  const raw = localStorage.getItem(ALERTS_ENABLED_KEY)
  if (raw === null) return getNotifPermission() === 'granted'
  return raw === 'true'
}

export function setAlertsEnabled(enabled: boolean) {
  if (typeof localStorage === 'undefined') return
  localStorage.setItem(ALERTS_ENABLED_KEY, enabled ? 'true' : 'false')
  emitChanged()
}

export function getWatchAlerts(): WatchAlertEntry[] {
  if (typeof localStorage === 'undefined') return []
  try {
    const parsed = JSON.parse(localStorage.getItem(WATCH_ALERTS_KEY) || '[]')
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return []
  }
}

function saveWatchAlerts(entries: WatchAlertEntry[]) {
  if (typeof localStorage === 'undefined') return
  localStorage.setItem(WATCH_ALERTS_KEY, JSON.stringify(entries.slice(0, 50)))
  emitChanged()
}

export function hasWatchAlert(showId: string | undefined): boolean {
  if (!showId) return false
  return getWatchAlerts().some((e) => e.showId === showId)
}

export function addWatchAlert(entry: Omit<WatchAlertEntry, 'addedAt'>): boolean {
  const existing = getWatchAlerts()
  if (existing.some((e) => e.showId === entry.showId)) return false
  saveWatchAlerts([{ ...entry, addedAt: Date.now() }, ...existing])
  return true
}

export function removeWatchAlert(showId: string) {
  saveWatchAlerts(getWatchAlerts().filter((e) => e.showId !== showId))
}

function loadNotifiedMap(): Record<string, number> {
  if (typeof localStorage === 'undefined') return {}
  try {
    const parsed = JSON.parse(localStorage.getItem(NOTIFIED_KEYS_STORAGE) || '{}')
    return parsed && typeof parsed === 'object' ? parsed : {}
  } catch {
    return {}
  }
}

export function hasBeenNotified(tag: string): boolean {
  return Boolean(loadNotifiedMap()[tag])
}

export function markNotified(tag: string) {
  if (typeof localStorage === 'undefined') return
  const map = loadNotifiedMap()
  map[tag] = Date.now()
  // Prune older entries to keep storage tiny
  const entries = Object.entries(map).sort((a, b) => b[1] - a[1]).slice(0, 300)
  localStorage.setItem(NOTIFIED_KEYS_STORAGE, JSON.stringify(Object.fromEntries(entries)))
}

export function sendAnimeAlert(opts: {
  title: string
  body: string
  openPath: string
  tag: string
  icon?: string
  onNavigate?: (path: string) => void
}): boolean {
  const perm = getNotifPermission()
  if (perm !== 'granted') return false

  const bridge = getBridge()
  if (bridge?.showAnimeNotification) {
    bridge.showAnimeNotification(opts.title, opts.body, opts.openPath, opts.tag)
    return true
  }

  if (typeof window !== 'undefined' && 'Notification' in window) {
    try {
      const notif = new Notification(opts.title, {
        body: opts.body,
        tag: opts.tag,
        icon: opts.icon,
      })
      notif.onclick = () => {
        window.focus()
        if (opts.onNavigate) {
          opts.onNavigate(opts.openPath)
        } else {
          window.location.href = opts.openPath
        }
        notif.close()
      }
      return true
    } catch {
      return false
    }
  }
  return false
}

export async function verifySourceAvailable(
  showId: string,
  targetEpisode?: string,
  isAdult = false
): Promise<SourceCheckResult> {
  const empty: SourceCheckResult = {
    available: false,
    episodeNumber: targetEpisode || '',
    sourceCount: 0,
    provider: '',
    sourceName: '',
  }

  let episodeNumber = targetEpisode || ''
  try {
    const epData = (await trpcClient.data.episodes.query({
      showId,
      mode: 'sub',
    })) as { episodes?: string[] } | null
    const list = epData?.episodes ?? []
    if (!episodeNumber) {
      if (list.length === 0) return empty
      // Pick the latest episode for availability alerts
      episodeNumber = list[list.length - 1]
    } else if (list.length > 0 && !list.includes(episodeNumber)) {
      return empty
    }
  } catch {
    if (!episodeNumber) return empty
  }

  const preferred = loadPreferredProvider(isAdult)
  const providersToTry = Array.from(
    new Set([preferred, ...DEFAULT_FALLBACK_PROVIDERS].filter(Boolean) as string[])
  ).slice(0, 4)

  for (const provider of providersToTry) {
    for (const mode of ['sub', 'dub'] as const) {
      try {
        const sources = (await trpcClient.data.video.query({
          showId,
          episodeNumber,
          mode,
          provider,
        })) as VideoSource[] | null
        const playable = (sources ?? []).filter(
          (s) => Array.isArray(s.links) && s.links.some((l) => Boolean(l?.link))
        )
        if (playable.length > 0) {
          return {
            available: true,
            episodeNumber,
            sourceCount: playable.length,
            provider,
            sourceName: playable[0].sourceName || provider,
          }
        }
      } catch {
        // try next mode / provider
      }
    }
  }

  return { ...empty, episodeNumber }
}
