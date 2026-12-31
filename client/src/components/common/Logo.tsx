import React from 'react'
import styles from './Logo.module.css'

interface LogoProps {
  className?: string
  collapsed?: boolean
}

const Logo: React.FC<LogoProps> = ({ className }) => (
  <span
    className={className ? `${styles.logo} ${className}` : styles.logo}
    role="img"
    aria-label="dango"
  >
    <span className={styles.word}>
      dan<span className={styles.accent}>go</span>
    </span>
  </span>
)

export default Logo
