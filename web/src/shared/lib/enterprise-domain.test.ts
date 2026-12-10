import { describe, expect, it } from 'vitest'
import { normalizeEnterpriseDomain } from './enterprise-domain'

describe('enterprise DNS names', () => {
  it.each([
    [' EXAMPLE.Com. ', 'example.com'],
    ['ＢÜCHER。Example', 'xn--bcher-kva.example'],
    ['faß.de', 'xn--fa-hia.de'],
    ['Team.Branch.Example', 'team.branch.example'],
    ['a--b.example', 'a--b.example'],
    [['a'.repeat(63), 'b'.repeat(63), 'c'.repeat(63), 'd'.repeat(61)].join('.'), ['a'.repeat(63), 'b'.repeat(63), 'c'.repeat(63), 'd'.repeat(61)].join('.')],
  ])('canonicalizes %s as an exact DNS name', (input, expected) => {
    expect(normalizeEnterpriseDomain(input)).toBe(expected)
  })

  it.each(['localhost', '192.0.2.1', '127.1', '0x7f.1', '[::1]', '*.example.com', 'https://example.com',
    'name@example.com', 'example.com:80', 'example.com/path', 'example.com?test', 'example.com#test',
    'example%2ecom', 'exa\nmple.com', 'example.com..', 'a..example', '-a.example', 'a_.example',
    'team.15', 'example.0xff', `${'a'.repeat(64)}.example`, Array(4).fill('x'.repeat(63)).join('.')])(
    'rejects %s as a domain', (input) => expect(normalizeEnterpriseDomain(input)).toBeUndefined(),
  )
})
