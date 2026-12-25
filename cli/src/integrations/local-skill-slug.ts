/** Matches the Registry's Unicode slug rule for one local installation directory. */
const localSkillSlug = /^[\p{L}\p{N}\p{So}][\p{L}\p{N}\p{So}-]*[\p{L}\p{N}\p{So}]$/u

export function isLocalSkillSlug(value: string): boolean {
  return value.length >= 2 && value.length <= 64
    && localSkillSlug.test(value) && !/[A-Z]|--/.test(value)
}
