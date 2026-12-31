import React, { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { Button } from './Button'
import Icon, { type IconName } from './Icon'
import styles from './OptionTabs.module.css'

export interface TabOption<T extends string> {
  value: T
  label: string
  icon?: IconName
}

interface OptionTabsProps<T extends string> {
  options: TabOption<T>[]
  value: T
  onChange: (value: T) => void
  ariaLabel?: string
  variant?: 'pill' | 'underline' | 'dango'
  className?: string
}

function OptionTabsInner<T extends string>(
  { options, value, onChange, ariaLabel, variant = 'pill', className }: OptionTabsProps<T>,
  ref?: React.Ref<HTMLDivElement>
) {
  // Replace legacy dango-blob tabs with clean pill tabs
  const effectiveVariant = variant === 'dango' ? 'pill' : variant
  const barRef = useRef<HTMLDivElement | null>(null)
  const btnRefs = useRef(new Map<string, HTMLButtonElement>())
  const prevValueRef = useRef<T | null>(null)
  const [indicator, setIndicator] = useState({ left: 0, width: 0 })

  const updateIndicator = useCallback((activeKey: string, scroll: boolean, dir = 0) => {
    const el = btnRefs.current.get(activeKey)
    const bar = barRef.current
    if (el && bar) {
      const barRect = bar.getBoundingClientRect()
      const elRect = el.getBoundingClientRect()
      setIndicator({
        left: elRect.left - barRect.left + bar.scrollLeft,
        width: elRect.width,
      })
      if (scroll) {
        const margin = 12
        const target =
          dir < 0
            ? el.offsetLeft + el.offsetWidth + margin - bar.clientWidth
            : el.offsetLeft - margin
        const left = Math.max(0, Math.min(target, bar.scrollWidth - bar.clientWidth))
        bar.scrollTo({ left, behavior: 'smooth' })
      }
    }
  }, [])

  useLayoutEffect(() => {
    const prev = prevValueRef.current
    const changed = prev !== null && prev !== value
    const prevIdx = prev !== null ? options.findIndex((o) => o.value === prev) : -1
    const nextIdx = options.findIndex((o) => o.value === value)
    const dir = prevIdx === -1 || nextIdx === -1 ? 0 : Math.sign(nextIdx - prevIdx)
    prevValueRef.current = value
    updateIndicator(value, changed, dir)
  }, [value, options, updateIndicator])

  useEffect(() => {
    updateIndicator(value, false)
    if (typeof ResizeObserver === 'undefined') return
    let raf = 0
    const bar = barRef.current
    if (!bar) return
    const ro = new ResizeObserver(() => {
      cancelAnimationFrame(raf)
      raf = requestAnimationFrame(() => updateIndicator(value, false))
    })
    ro.observe(bar)
    let cancelled = false
    if (document.fonts?.ready) {
      document.fonts.ready.then(() => {
        if (!cancelled) updateIndicator(value, false)
      })
    }
    return () => {
      cancelled = true
      cancelAnimationFrame(raf)
      ro.disconnect()
    }
  }, [value, options.length, updateIndicator])

  const barClass = effectiveVariant === 'underline' ? styles.underlineBar : styles.tabBar

  return (
    <div
      className={className ? `${barClass} ${className}` : barClass}
      ref={(el) => {
        barRef.current = el
        if (typeof ref === 'function') ref(el)
        else if (ref) (ref as React.MutableRefObject<HTMLDivElement | null>).current = el
      }}
      aria-label={ariaLabel}
      role={effectiveVariant === 'pill' ? undefined : 'group'}
    >
      <div
        className={effectiveVariant === 'underline' ? styles.underlineIndicator : styles.tabIndicator}
        style={{ left: indicator.left, width: indicator.width }}
        aria-hidden="true"
      />
      {options.map((opt) => (
        <Button
          key={opt.value}
          ref={(el: HTMLButtonElement | null) => {
            if (el) btnRefs.current.set(opt.value, el)
          }}
          variant={effectiveVariant === 'underline' ? 'ghost' : 'secondary'}
          size="sm"
          type="button"
          className={
            effectiveVariant === 'underline'
              ? `${styles.underlineButton} ${value === opt.value ? styles.underlineActive : ''}`
              : `${styles.tabButton} ${value === opt.value ? styles.tabActive : ''}`
          }
          aria-pressed={effectiveVariant === 'underline' ? value === opt.value : undefined}
          onClick={() => onChange(opt.value)}
        >
          {opt.icon && <Icon name={opt.icon} size={18} />}
          <span>{opt.label}</span>
        </Button>
      ))}
    </div>
  )
}

const OptionTabs = React.forwardRef(OptionTabsInner) as <T extends string>(
  props: OptionTabsProps<T> & { ref?: React.Ref<HTMLDivElement> }
) => React.ReactElement

export default OptionTabs
