import React from 'react'
import { NavLink, useLocation } from 'react-router'
import Icon, { type IconName } from '../common/Icon'
import styles from './BottomNav.module.css'

interface NavItem {
  to: string
  label: string
  icon: IconName
  isHub?: boolean
  match: (pathname: string) => boolean
}

const NAV_ITEMS: NavItem[] = [
  {
    to: '/',
    label: 'Home',
    icon: 'home',
    match: (p) => p === '/',
  },
  {
    to: '/search',
    label: 'Search',
    icon: 'search',
    match: (p) => p.startsWith('/search') || p === '/tv' || p.startsWith('/tv-search'),
  },
  {
    to: '/watchlist',
    label: 'Hub',
    icon: 'bookmark',
    isHub: true,
    match: (p) =>
      p.startsWith('/watchlist') ||
      p.startsWith('/reading-list') ||
      p.startsWith('/tv-watchlist') ||
      p.startsWith('/listening-list'),
  },
  {
    to: '/trackers',
    label: 'Trackers',
    icon: 'history',
    match: (p) => p.startsWith('/trackers') || p.startsWith('/insights'),
  },
  {
    to: '/settings',
    label: 'Settings',
    icon: 'cog',
    match: (p) => p.startsWith('/settings'),
  },
]

const BottomNav: React.FC = () => {
  const { pathname } = useLocation()

  // Hide during playback and manga reader for maximum screen area
  const isImmersiveRoute =
    pathname.startsWith('/watch/') ||
    pathname.endsWith('/watch') ||
    pathname.endsWith('/read')

  if (isImmersiveRoute) return null

  return (
    <nav className={styles.bottomNav} aria-label="Mobile Navigation">
      <div className={styles.container}>
        {NAV_ITEMS.map((item) => {
          const active = item.match(pathname)
          if (item.isHub) {
            return (
              <NavLink
                key={item.to}
                to={item.to}
                className={`${styles.item} ${styles.hubItem} ${active ? styles.active : ''}`}
                aria-current={active ? 'page' : undefined}
                title="Library Hub"
              >
                <span className={styles.hubGlow} aria-hidden="true" />
                <span className={styles.hubBtn} aria-hidden="true">
                  <Icon name={item.icon} size={19} />
                </span>
                <span className={styles.label}>{item.label}</span>
              </NavLink>
            )
          }
          return (
            <NavLink
              key={item.to}
              to={item.to}
              className={`${styles.item} ${active ? styles.active : ''}`}
              aria-current={active ? 'page' : undefined}
            >
              <span className={styles.iconWrap} aria-hidden="true">
                <Icon name={item.icon} size={19} />
              </span>
              <span className={styles.label}>{item.label}</span>
            </NavLink>
          )
        })}
      </div>
    </nav>
  )
}

export default BottomNav
