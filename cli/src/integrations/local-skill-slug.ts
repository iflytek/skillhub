/** Matches the Registry slug rule plus local Windows device-name constraints. */
const localSkillSlug = /^[\p{L}\p{N}\p{So}][\p{L}\p{N}\p{So}-]*[\p{L}\p{N}\p{So}]$/u
const windowsDeviceNames = new Set(['con', 'prn', 'aux', 'nul',
  ...Array.from({ length: 9 }, (_, index) => `com${index + 1}`),
  ...Array.from({ length: 9 }, (_, index) => `lpt${index + 1}`),
  'com¹', 'com²', 'com³', 'lpt¹', 'lpt²', 'lpt³'])

export function isWindowsDeviceName(value: string): boolean {
  return windowsDeviceNames.has(value.toLowerCase())
}

export function isLocalSkillSlug(value: string, platform: NodeJS.Platform = process.platform): boolean {
  return value.length >= 2 && value.length <= 64
    && localSkillSlug.test(value) && !/[A-Z]|--/.test(value)
    && (platform !== 'win32' || !isWindowsDeviceName(value))
}
