import { useEffect, useId, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from '@tanstack/react-router'
import { useQueryClient } from '@tanstack/react-query'
import { authApi } from '@/api/client'
import { clearSessionScopedQueries } from '@/features/notification/notification-session'
import { canAccessGlobalReviewCenter } from '@/features/review/review-paths'
import { withBasePath } from '@/shared/lib/base-path'
import { cn } from '@/shared/lib/utils'

interface User {
  displayName: string
  avatarUrl?: string
  platformRoles?: string[]
  oauthProvider?: string
  canChangePassword?: boolean
  skillHandoverEnabled?: boolean
}

interface UserMenuProps {
  user: User
  triggerClassName?: string
}

export function UserMenu({ user, triggerClassName }: UserMenuProps) {
  const { t } = useTranslation()
  const logoutHintId = useId()
  const logoutHint = user.oauthProvider?.startsWith('enterprise-cas:') ? 'organizationCas.logoutHint'
    : user.oauthProvider?.startsWith('enterprise-gateway:') ? 'employeeGateway.logoutHint'
    : user.oauthProvider?.startsWith('enterprise-saml:') ? 'employeeSaml.logoutHint' : undefined
  const queryClient = useQueryClient()
  const rootRef = useRef<HTMLDivElement | null>(null)
  const closeTimerRef = useRef<number | null>(null)
  const [isHovered, setIsHovered] = useState(false)
  const [isClickOpen, setIsClickOpen] = useState(false)

  const hasRole = (role: string) => user.platformRoles?.includes(role) ?? false
  const isUserAdmin = hasRole('USER_ADMIN') || hasRole('SUPER_ADMIN')
  const isAuditor = hasRole('AUDITOR') || hasRole('SUPER_ADMIN')
  const isSuperAdmin = hasRole('SUPER_ADMIN')
  const canReview = canAccessGlobalReviewCenter(user.platformRoles)
  const open = isHovered || isClickOpen

  const clearCloseTimer = () => {
    if (closeTimerRef.current !== null) {
      window.clearTimeout(closeTimerRef.current)
      closeTimerRef.current = null
    }
  }

  useEffect(() => {
    if (!open) {
      return
    }

    const handlePointerDown = (event: MouseEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) {
        setIsHovered(false)
        setIsClickOpen(false)
      }
    }
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return
      event.preventDefault()
      setIsHovered(false)
      setIsClickOpen(false)
      rootRef.current?.querySelector('button')?.focus()
    }

    document.addEventListener('mousedown', handlePointerDown)
    document.addEventListener('keydown', handleKeyDown)
    return () => {
      document.removeEventListener('mousedown', handlePointerDown)
      document.removeEventListener('keydown', handleKeyDown)
    }
  }, [open])

  useEffect(() => {
    return () => {
      clearCloseTimer()
    }
  }, [])

  const handleLogout = async () => {
    try {
      await authApi.logout()
    } catch (error) {
      console.error('Logout failed:', error)
    } finally {
      // Always clear cache and redirect, even if API call fails
      clearSessionScopedQueries(queryClient)
      queryClient.setQueryData(['auth', 'me'], null)
      window.location.href = withBasePath('/')
    }
  }

  const closeMenu = () => {
    clearCloseTimer()
    setIsHovered(false)
    setIsClickOpen(false)
  }

  const handleMouseEnter = () => {
    clearCloseTimer()
    setIsHovered(true)
  }

  const handleMouseLeave = () => {
    clearCloseTimer()
    closeTimerRef.current = window.setTimeout(() => {
      setIsHovered(false)
      closeTimerRef.current = null
    }, 120)
  }

  const menuItemClassName =
    'block w-full rounded-sm px-2 py-1.5 text-sm transition-colors hover:bg-accent hover:text-accent-foreground'

  return (
    <div
      ref={rootRef}
      className="relative"
      onMouseEnter={handleMouseEnter}
      onMouseLeave={handleMouseLeave}
    >
      <button data-analytics-id="navigation.account.toggle"
        type="button"
        aria-expanded={open}
        aria-haspopup="menu"
        aria-label={user.displayName}
        className={cn('flex items-center gap-3 text-foreground hover:opacity-80 transition-opacity focus:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:rounded-md', triggerClassName)}
        onClick={() => setIsClickOpen((current) => !current)}
      >
        {user.avatarUrl ? (
          <img
            src={user.avatarUrl}
            alt={user.displayName}
            loading="lazy"
            className="w-8 h-8 rounded-full border border-border/60"
          />
        ) : (
          <span className="inline-flex items-center justify-center w-8 h-8 rounded-full bg-accent text-sm font-semibold text-accent-foreground flex-shrink-0">
            {user.displayName?.charAt(0) ?? '?'}
          </span>
        )}
        <span className="sr-only">
          {user.displayName}
        </span>
      </button>
      {open ? (
        <div
          className="absolute right-0 top-full z-50 w-48 pt-2"
          onMouseEnter={handleMouseEnter}
          onMouseLeave={handleMouseLeave}
        >
          <div
            role="menu"
            className="overflow-hidden rounded-md border bg-popover p-1 text-popover-foreground shadow-md"
          >
            <Link data-analytics-id="navigation.owned.skills" to="/dashboard/skills" className={menuItemClassName} onClick={closeMenu}>
              {t('user.menu.mySkills')}
            </Link>
            {user.skillHandoverEnabled === true ? (
              <Link data-analytics-id="navigation.handover.open" to="/dashboard/handover" className={menuItemClassName} onClick={closeMenu}>
                {t('handover.requestsTitle')}
              </Link>
            ) : null}
            <Link data-analytics-id="navigation.owned.suites" to="/dashboard/suites" className={menuItemClassName} onClick={closeMenu}>
              {t('user.menu.mySuites')}
            </Link>
            <Link data-analytics-id="navigation.dashboard.open" to="/dashboard" className={menuItemClassName} onClick={closeMenu}>
              {t('user.menu.dashboard')}
            </Link>
            {user.canChangePassword === true ? (
              <Link data-analytics-id="account.security.open" to="/settings/security" className={menuItemClassName} onClick={closeMenu}>
                {t('user.menu.security')}
              </Link>
            ) : null}
            {canReview ? (
              <Link data-analytics-id="review.queue.open" to="/dashboard/reviews" className={menuItemClassName} onClick={closeMenu}>
                {t('reviewCenter.title')}
              </Link>
            ) : null}
            {canReview || isUserAdmin || isAuditor || isSuperAdmin ? <div className="-mx-1 my-1 h-px bg-muted" /> : null}
            {isUserAdmin ? (
              <Link data-analytics-id="admin.users.open" to="/admin/users" className={menuItemClassName} onClick={closeMenu}>
                {t('user.menu.users')}
              </Link>
            ) : null}
            {isSuperAdmin ? (
              <Link data-analytics-id="admin.labels.open" to="/admin/labels" className={menuItemClassName} onClick={closeMenu}>
                {t('user.menu.labels')}
              </Link>
            ) : null}
            {isSuperAdmin ? (
              <Link data-analytics-id="admin.settings.open" to="/admin/system-config" className={menuItemClassName} onClick={closeMenu}>
                {t('user.menu.systemConfig')}
              </Link>
            ) : null}
            {isSuperAdmin ? (
              <Link data-analytics-id="admin.namespaces.open" to="/admin/namespaces" className={menuItemClassName} onClick={closeMenu}>
                {t('user.menu.namespacesAdmin')}
              </Link>
            ) : null}
            {isSuperAdmin ? (
              <Link to="/admin/namespace-enrollment" className={menuItemClassName} onClick={closeMenu}>
                {t('namespaceEnrollment.title')}
              </Link>
            ) : null}
            {isSuperAdmin ? (
              <Link to="/admin/organization-login-policy" className={menuItemClassName} onClick={closeMenu}>
                {t('adminOrganizationLoginPolicy.title')}
              </Link>
            ) : null}
            {isAuditor ? (
              <Link data-analytics-id="admin.audit.open" to="/admin/audit-log" className={menuItemClassName} onClick={closeMenu}>
                {t('user.menu.auditLog')}
              </Link>
            ) : null}
            <div className="-mx-1 my-1 h-px bg-muted" />
            <button data-analytics-id="auth.logout.request"
              type="button"
              onClick={handleLogout}
              aria-describedby={logoutHint ? logoutHintId : undefined}
              className={cn(menuItemClassName, 'text-destructive')}
            >
              {t('user.menu.logout')}
            </button>
            {logoutHint ? (
              <p id={logoutHintId} className="break-words px-2 pb-2 text-xs text-muted-foreground">{t(logoutHint)}</p>
            ) : null}
          </div>
        </div>
      ) : null}
    </div>
  )
}
