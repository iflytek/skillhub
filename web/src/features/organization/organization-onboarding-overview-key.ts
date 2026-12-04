export function onboardingOverviewKey(viewerId: string, organizationId: string) {
  return ['organizations', viewerId, 'detail', organizationId, 'onboarding-overview'] as const
}
