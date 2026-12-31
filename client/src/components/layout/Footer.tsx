import React from 'react'
import Icon from '../common/Icon'
import styles from './Footer.module.css'

const Footer: React.FC = () => {
  const scrollToTop = () => {
    window.scrollTo({ top: 0, behavior: 'smooth' })
  }

  return (
    <footer className={styles.footer}>
      <div className={styles.bottomBar}>
        <button className={styles.backToTop} onClick={scrollToTop} aria-label="Back to top">
          <Icon name="chevron-up" size={14} />
          <span>Top</span>
        </button>
      </div>
    </footer>
  )
}

export default Footer
