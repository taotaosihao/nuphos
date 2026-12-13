import assert from 'node:assert/strict'
import { test } from 'node:test'

import { joinCommand, phonePairingLink } from './joinCommand.ts'

test('the command to run on the machine, naming only a non-default API', () => {
  const join = { token: 'tok', expiresAt: '', apiUrl: 'https://api.nuphos.ai' }

  assert.equal(joinCommand(join), 'curl -fsSL https://nuphos.ai/install | sh -s -- --join tok')
  assert.match(joinCommand({ ...join, apiUrl: 'https://api.dev' }), / --api-url https:\/\/api.dev$/)
})

test('phone pairing carries the original endpoint and one-time token without a CLI command', () => {
  const link = new URL(phonePairingLink('https://example.org:8443', 'nbj_test'))

  assert.equal(link.protocol, 'nuphos-phone:')
  assert.equal(link.host, 'pair')
  assert.equal(link.searchParams.get('server'), 'https://example.org:8443')
  assert.equal(link.hash, '#nbj_test')
})
