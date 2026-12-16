import { expect, test } from '@playwright/test'
import { setEnglishLocale } from './helpers/auth-fixtures'
import { registerSession } from './helpers/session'

test.describe('Settings Routing (Real API)', () => {
  test.beforeEach(async ({ page }, testInfo) => {
    await setEnglishLocale(page)
    await registerSession(page, testInfo, { allowMockSession: false })
  })

  test('opens the authenticated account page from a saved URL', async ({ page }) => {
    await page.goto('/settings/accounts')
    await expect(page).toHaveURL('/settings/accounts')
    await expect(page.getByRole('heading', { name: 'Account Merge', exact: true })).toBeVisible()
    const sidebar = page.getByRole('complementary')
    const toggle = sidebar.getByRole('button', { name: /Account Merge/ })
    if (await toggle.isVisible()) await toggle.click()
    await expect(sidebar.getByRole('link', { name: 'Account Merge' })).toHaveAttribute('href', '/settings/accounts')
    const methods = page.getByRole('region', { name: 'Sign-in methods' })
    await expect(methods.getByRole('link', { name: 'My organizations' })).toHaveAttribute('href', '/dashboard/organizations')
  })
})
