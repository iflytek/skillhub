import type React from 'react'
import { ArrowLeft, Building2, Globe2, LockKeyhole, Users } from 'lucide-react'
import { useTranslation } from 'react-i18next'
import { useSitePresentation } from '@/shared/hooks/use-site-presentation'
import { BrandMark } from '@/shared/components/brand-mark'
import { withBasePath } from '@/shared/lib/base-path'
import { cn } from '@/shared/lib/utils'

export interface AuthShellOrganization {
  displayName?: string
  slug?: string
}

interface AuthShellProps {
  children: React.ReactNode
  className?: string
  organizationMode?: boolean
  organization?: AuthShellOrganization
}

/** Shared theme-aware product introduction and form layout for login and registration. */
export function AuthShell({ children, className, organizationMode = false, organization }: AuthShellProps) {
  const { t } = useTranslation()
  const { settings } = useSitePresentation()
  const siteName = settings.siteName ?? 'SkillHub'

  if (organizationMode) {
    const organizationName = organization?.displayName || organization?.slug || t('authShell.organizationSignIn')
    const initial = Array.from(organizationName.trim())[0]?.toUpperCase() || '企'
    return (
      <section className={cn('relative w-full', className)}>
        <a data-analytics-id="navigation.home.open"
          href={withBasePath('/')}
          className="absolute left-5 top-5 z-20 inline-flex items-center gap-2 text-sm font-medium text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-sky-500 xl:hidden"
        >
          <ArrowLeft aria-hidden="true" className="h-4 w-4" />
          {t('authShell.backHome')}
        </a>
        <div className="grid min-h-svh w-full bg-background xl:grid-cols-[46fr_54fr]">
          <aside className="sticky top-0 hidden h-svh overflow-hidden bg-zinc-950 text-zinc-50 xl:block">
            <a data-analytics-id="navigation.home.open"
              href={withBasePath('/')}
              className="absolute left-12 top-10 z-20 inline-flex items-center gap-2 text-sm font-medium text-zinc-300 transition-colors hover:text-white focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-current 2xl:left-16"
            >
              <ArrowLeft aria-hidden="true" className="h-4 w-4" />
              {t('authShell.backHome')}
            </a>
            <div className="relative z-10 px-12 pt-28 2xl:px-16">
              <div className="flex items-center gap-3">
                <BrandMark className="h-8 w-8" alt="" />
                <span className="min-w-0 break-words text-lg font-semibold tracking-tight">{siteName}</span>
              </div>
              <span className="mt-8 inline-flex items-center gap-2 rounded-full border border-white/15 px-3 py-1 text-xs font-medium text-zinc-300">
                <Building2 className="size-3.5" aria-hidden="true" />
                {t('authShell.organizationBadge')}
              </span>
              <div className="mt-5 grid size-16 place-items-center rounded-2xl bg-zinc-50 text-2xl font-semibold text-zinc-950" aria-hidden="true">
                {initial}
              </div>
              <h2 className="mt-5 break-words text-4xl font-semibold leading-tight tracking-tight [overflow-wrap:anywhere]">{organizationName}</h2>
              {organization?.slug ? (
                <p className="mt-2 text-sm text-zinc-400">
                  {t('authShell.organizationIdentifier')}: <span className="font-mono">{organization.slug}</span>
                </p>
              ) : null}
              <p className="mt-4 max-w-[380px] text-sm leading-6 text-zinc-400">{t('authShell.organizationDescription')}</p>
              <ul className="mt-8 space-y-3 text-sm text-zinc-300">
                <li className="flex items-center gap-2.5">
                  <Users className="size-4 shrink-0 text-zinc-500" aria-hidden="true" />
                  {t('authShell.memberOnly')}
                </li>
                <li className="flex items-center gap-2.5">
                  <LockKeyhole className="size-4 shrink-0 text-zinc-500" aria-hidden="true" />
                  {t('authShell.adminManaged')}
                </li>
                <li className="flex items-center gap-2.5">
                  <Globe2 className="size-4 shrink-0 text-zinc-500" aria-hidden="true" />
                  {t('authShell.organizationWorkspace')}
                </li>
              </ul>
            </div>
            <p className="absolute bottom-9 left-12 z-10 max-w-[420px] whitespace-pre-line text-xs leading-5 text-zinc-500 2xl:left-16">{t('authShell.help')}</p>
          </aside>

          <div className="flex min-h-svh min-w-0 items-start justify-center px-5 pb-8 pt-16 sm:px-10 xl:px-12 xl:py-24">
            <div className="w-full max-w-[500px]">
              <div className="mb-6 flex items-center gap-3 xl:hidden">
                <span className="grid size-11 shrink-0 place-items-center rounded-xl bg-primary text-base font-semibold text-primary-foreground" aria-hidden="true">
                  {initial}
                </span>
                <div className="min-w-0">
                  <p className="text-xs text-muted-foreground">{t('authShell.organizationBadge')}</p>
                  <h2 className="break-words text-lg font-semibold [overflow-wrap:anywhere]">{organizationName}</h2>
                  {organization?.slug ? <p className="text-xs text-muted-foreground">{organization.slug}</p> : null}
                </div>
              </div>
              {children}
            </div>
          </div>
        </div>
      </section>
    )
  }

  return (
    <section className={cn('relative w-full', className)}>
      <a data-analytics-id="navigation.home.open"
        href={withBasePath('/')}
        className="absolute left-5 top-5 z-20 inline-flex items-center gap-2 text-sm font-medium text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-sky-500 xl:hidden"
      >
        <ArrowLeft aria-hidden="true" className="h-4 w-4" />
        {t('authShell.backHome')}
      </a>
      <div className="grid min-h-svh w-full bg-background xl:grid-cols-[53fr_47fr]">
        <aside className="sticky top-0 hidden h-svh overflow-hidden border-r border-slate-200 bg-slate-50/60 text-zinc-950 dark:border-slate-800 dark:bg-slate-950 dark:text-zinc-50 xl:block">
          <a data-analytics-id="navigation.home.open"
            href={withBasePath('/')}
            className="absolute left-12 top-10 z-20 inline-flex items-center gap-2 text-sm font-medium text-zinc-700 transition-colors hover:text-zinc-950 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-current dark:text-zinc-300 dark:hover:text-white 2xl:left-16"
          >
            <ArrowLeft aria-hidden="true" className="h-4 w-4" />
            {t('authShell.backHome')}
          </a>

          <div className="relative z-10 px-12 pt-28 2xl:px-16">
            <div className="flex items-center gap-3">
              <BrandMark className="h-8 w-8" alt="" />
              <span className="min-w-0 break-words text-lg font-semibold tracking-tight">{siteName}</span>
            </div>
            <h2 className="mt-7 break-words text-[clamp(4.5rem,6.5vw,6rem)] font-black leading-none tracking-[-0.04em]">{siteName}</h2>
            <p className="mt-5 max-w-[420px] whitespace-pre-line text-2xl font-semibold leading-snug tracking-tight">{t('authShell.heroTitle')}</p>
            <p className="mt-4 max-w-[350px] whitespace-pre-line text-sm leading-6 text-zinc-600 dark:text-zinc-400">{t('authShell.heroSubtitle')}</p>
          </div>

          <div className="pointer-events-none absolute bottom-[3%] -right-[3%] h-[60%] w-[78%]" aria-hidden="true">
            <img src={withBasePath('/login-skill-art-light.png')} alt="" width="1484" height="1060" className="h-full w-full object-contain dark:hidden" />
            <img src={withBasePath('/login-skill-art-dark.png')} alt="" width="1484" height="1060" className="hidden h-full w-full object-contain dark:block" />
          </div>

          <p className="absolute bottom-9 left-12 z-10 whitespace-pre-line text-[10px] font-medium uppercase leading-4 tracking-[0.28em] text-slate-500 dark:text-slate-400 2xl:left-16">{t('authShell.shortTagline')}</p>
        </aside>

        <div className="flex min-h-svh min-w-0 items-start justify-center px-5 pb-8 pt-20 sm:px-10 xl:px-12 xl:py-24">
          <div className="w-full max-w-[500px]">
            {children}
          </div>
        </div>
      </div>
    </section>
  )
}
