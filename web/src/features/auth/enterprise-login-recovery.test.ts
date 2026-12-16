/** @vitest-environment jsdom */
import { afterEach, describe, expect, it, vi } from 'vitest'
import { getEnterpriseLoginRecovery, parseEnterpriseRequestId, rememberEnterpriseLogin, validateEnterpriseReturnTo } from './enterprise-login-recovery'

const returnTo = '/space/team/skill?version=1.2.3&tab=files#install%20guide'

afterEach(() => {
  window.sessionStorage.clear()
  vi.restoreAllMocks()
})

describe('enterprise login recovery', () => {
  it('keeps the exact destination in this tab and expires it without sliding the expiry on reads', () => {
    const time = vi.spyOn(Date, 'now').mockReturnValue(1000)
    rememberEnterpriseLogin('employee-team', returnTo)

    expect(window.sessionStorage.length).toBe(1)
    expect(JSON.parse(window.sessionStorage.getItem(window.sessionStorage.key(0)!)!)).toEqual({
      organization: 'employee-team', returnTo, startedAt: 1000,
    })
    time.mockReturnValue(1000 + 15 * 60 * 1000 - 1)
    expect(getEnterpriseLoginRecovery()).toEqual({ organization: 'employee-team', returnTo })
    time.mockReturnValue(1000 + 15 * 60 * 1000)
    expect(getEnterpriseLoginRecovery()).toBeUndefined()
    expect(window.sessionStorage.length).toBe(0)
  })

  it.each([
    'https://other.example/space/team/skill', '//other.example', '/%2Fother.example', '/\\other.example',
    '/login?organization=work', '/%6cogin/organization-confirmation', '/space/../login', '/register',
    '/space/team/skill?%61ttempt=forged', '/space/team/skill#ticket=forged',
    '/space/team/skill ',
  ])('rejects and avoids persisting the unsafe destination %s', (unsafe) => {
    expect(validateEnterpriseReturnTo(unsafe)).toBeUndefined()
    rememberEnterpriseLogin('work', unsafe)
    expect(getEnterpriseLoginRecovery()).toEqual({ organization: 'work', returnTo: '/' })
  })

  it('accepts safe correlation request identifiers and rejects unsafe values', () => {
    expect(parseEnterpriseRequestId('req-1.2:3')).toBe('req-1.2:3')
    expect(parseEnterpriseRequestId(12345)).toBe('12345')
    expect(parseEnterpriseRequestId(1.5)).toBeUndefined()
    expect(parseEnterpriseRequestId('../private')).toBeUndefined()
    expect(parseEnterpriseRequestId('a'.repeat(129))).toBeUndefined()
  })

  it('discards invalid or damaged recovery records', () => {
    rememberEnterpriseLogin('work', returnTo)
    const key = window.sessionStorage.key(0)!
    window.sessionStorage.setItem(key, JSON.stringify({ organization: 'invalid org', returnTo, startedAt: Date.now() }))
    expect(getEnterpriseLoginRecovery()).toBeUndefined()
    expect(window.sessionStorage.length).toBe(0)

    window.sessionStorage.setItem(key, '{')
    expect(getEnterpriseLoginRecovery()).toBeUndefined()
    expect(window.sessionStorage.length).toBe(0)
  })
})
