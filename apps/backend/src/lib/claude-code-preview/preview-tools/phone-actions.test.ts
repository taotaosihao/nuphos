import { expect, test } from 'bun:test'

import { invalidPhoneAction, phoneApproval } from './phone-actions'

test('enhanced phone actions validate arguments before dispatch', () => {
  for (const [tool, params] of [
    ['file_move', { path: 'a', dest: '../other' }],
    ['archive_create', { paths: ['/outside'], output: 'a.zip' }],
    ['archive_extract', { archive: 'x.zip', dest: 'a/../x' }],
    ['file_read_binary', { path: 'a', limit: 49153 }],
    ['file_read', { path: 'a', offset: -1 }],
    ['brightness_set', { value: 0 }],
    ['app_note', { package: 'a', text: 'x'.repeat(4001) }],
    ['share_to_app', { paths: [] }],
    ['media_control', { action: 'seek' }],
    ['browser_open', { url: 'file:///private' }],
    ['browser_click', { javascript: 'alert(1)' }],
    ['screen_key', { key: 'unknown' }],
  ])
    expect(invalidPhoneAction({ tool, arguments: params })).toBeString()
})

test('approved operations and read-only tools use their respective timeout budgets', () => {
  for (const [tool, params] of [
    ['file_write', { path: '笔记.md', create: true, text: '记录' }],
    ['file_move', { path: 'a', dest: 'b' }],
    ['archive_extract', { archive: 'x.zip', dest: 'b' }],
    ['app_note', { package: 'a', text: 'demo' }],
    ['notification_dismiss', { package: 'app', key: 'n' }],
    ['brightness_set', { value: 50 }],
    ['browser_type', { id: 'link', text: 'abc' }],
    ['share_to_app', { text: 'hi' }],
  ]) {
    expect(invalidPhoneAction({ tool, arguments: params })).toBeUndefined()
    expect(phoneApproval(tool)).toBe(true)
  }
  for (const [tool, params] of [
    ['screen_read', { ocr: true }],
    ['app_info', { package: 'a' }],
    ['file_read', { path: 'report.pdf', pages: '1-3' }],
    ['file_search', { query: 'test' }],
    ['browser_read', {}],
    ['device_status', {}],
    ['media_control', { action: 'status' }],
  ]) {
    expect(invalidPhoneAction({ tool, arguments: params })).toBeUndefined()
    expect(phoneApproval(tool)).toBe(false)
  }
})
