import { expect, test } from 'bun:test'
import { ObjectId } from 'mongodb'
import { z } from 'zod'

import { phoneEvent, phoneEventConditions } from './phone-event-types'
import { phoneEventRuleSelector, phoneEventSelectors } from './phone-rule-events'

import type { PhoneEventCondition } from './phone-event-types'

const geofence = {
  type: 'geofence',
  latitude: 31.2,
  longitude: 121.5,
  radiusMeters: 150,
  entering: true,
} as const
const ruleId = new ObjectId('0123456789abcdef01234567')

test('phone rule input validates new selectors with the existing notification defaults', () => {
  const condition = z.discriminatedUnion('type', phoneEventConditions)

  expect(condition.parse({ type: 'notification', packageName: 'test.app' })).toEqual({
    type: 'notification', packageName: 'test.app', cooldownSeconds: 60,
  })
  expect(condition.safeParse({ type: 'battery', percent: 100, direction: 'below' }).success).toBe(false)
  expect(condition.safeParse({ ...geofence, latitude: -91 }).success).toBe(false)
  expect(condition.safeParse({ ...geofence, radiusMeters: 49 }).success).toBe(false)
  expect(condition.safeParse({ type: 'display', state: 'locked' }).success).toBe(false)
  expect(condition.safeParse({ type: 'app_open', packageName: 'not a package' }).success).toBe(false)
})

test('phone subscriptions deduplicate selectors and bind geofences to a rule revision', () => {
  const rule = (event: PhoneEventCondition) => ({
    _id: ruleId, configRevision: 3, phone: { deviceId: 'phone', event },
  })
  const wifi = { type: 'wifi', connected: true, ssid: 'Home' } as const

  expect(phoneEventSelectors([
    rule({ type: 'notification', packageName: 'test.app', cooldownSeconds: 30 }),
    rule({ type: 'charging', charging: true }),
    rule(wifi),
    rule(wifi),
    rule(geofence),
  ])).toEqual({
    notificationPackages: ['test.app'],
    charging: [true],
    events: [wifi, { ...geofence, ruleId: ruleId.toHexString(), revision: 3 }],
  })
  expect(phoneEventSelectors([])).toEqual({ notificationPackages: [], charging: [] })
})

test('phone event selectors match both direction and the rule’s selected target', () => {
  expect(phoneEventRuleSelector({ id: 'test', type: 'wifi', connected: true, ssid: 'Home' })).toEqual({
    'phone.event.type': 'wifi',
    'phone.event.connected': true,
    $or: [{ 'phone.event.ssid': { $exists: false } }, { 'phone.event.ssid': 'Home' }],
  })
  expect(phoneEventRuleSelector({ id: 'test', type: 'bluetooth', connected: false })).toEqual({
    'phone.event.type': 'bluetooth',
    'phone.event.connected': false,
    'phone.event.deviceName': { $exists: false },
  })
  expect(phoneEventRuleSelector({ id: 'test', type: 'headset', plugged: false })).toEqual({
    'phone.event.type': 'headset',
    'phone.event.plugged': false,
  })
  expect(phoneEventRuleSelector({ id: 'test', type: 'battery', percent: 20, direction: 'below' })).toEqual({
    'phone.event.type': 'battery',
    'phone.event.percent': 20,
    'phone.event.direction': 'below',
  })
  expect(phoneEventRuleSelector({ id: 'test', type: 'display', state: 'unlock' })).toEqual({
    'phone.event.type': 'display',
    'phone.event.state': 'unlock',
  })
  expect(phoneEventRuleSelector({ id: 'test', type: 'app_open', packageName: 'test.app' })).toEqual({
    'phone.event.type': 'app_open',
    'phone.event.packageName': 'test.app',
  })
  expect(phoneEventRuleSelector({ id: 'test', type: 'geofence', ruleId: ruleId.toHexString(), revision: 3, entering: false })).toEqual({
    'phone.event.type': 'geofence',
    _id: ruleId,
    configRevision: 3,
    'phone.event.entering': false,
  })
})

test('live event frames accept a geofence transition without coordinates', () => {
  const valid = {
    id: 'sample', type: 'geofence', ruleId: ruleId.toHexString(), revision: 3, entering: true,
  } as const

  expect(phoneEvent.parse(valid)).toEqual(valid)
  expect(phoneEvent.safeParse({ ...valid, latitude: 31.2, longitude: 121.5 }).success).toBe(false)
  expect(phoneEvent.safeParse({ ...valid, ruleId: 'broken' }).success).toBe(false)
  expect(phoneEvent.safeParse({ id: 'sample', type: 'app_open', packageName: 'test.app', title: 'private' }).success).toBe(false)
})
