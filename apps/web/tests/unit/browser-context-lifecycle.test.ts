import type { Browser, BrowserContext, Page } from '@playwright/test'
import { describe, expect, it, vi } from 'vitest'
import { closeVerifiedContext } from '../support/browser-context-lifecycle'

function fixture() {
  const state = { closed: false, present: true, pageClosed: false, connected: true }
  const page = { isClosed: () => state.pageClosed } as Page
  const commitClose = () => {
    state.closed = true
    state.present = false
    state.pageClosed = true
  }
  const close = vi.fn(async () => { commitClose() })
  const browser = {
    isConnected: () => state.connected,
    contexts: () => state.present ? [context as unknown as BrowserContext] : [],
  } as Browser
  const context = {
    close, browser: () => browser, isClosed: () => state.closed,
    pages: () => state.present ? [page] : [],
  }
  return { state, close, context, commitClose }
}

const targetClosed = () => new Error('browserContext.close: Target page, context or browser has been closed')

describe('verified browser context teardown', () => {
  it('requires confirmed removal and closed pages after a successful receipt', async () => {
    const f = fixture()
    expect(await closeVerifiedContext(f.context)).toEqual({ lateReceipt: false })
    expect(f.close).toHaveBeenCalledTimes(1)
  })

  it('recognizes a late closed-target receipt only after the context and pages actually closed', async () => {
    const f = fixture()
    f.close.mockImplementationOnce(async () => { f.commitClose(); throw targetClosed() })
    expect(await closeVerifiedContext(f.context)).toEqual({ lateReceipt: true })
    expect(f.close).toHaveBeenCalledTimes(1)
  })

  it('propagates a target error while the context remains registered', async () => {
    const f = fixture(), error = targetClosed()
    f.close.mockImplementationOnce(async () => { throw error })
    await expect(closeVerifiedContext(f.context)).rejects.toBe(error)
  })

  it('does not mistake the framework closing flag for completed removal', async () => {
    const f = fixture(), error = targetClosed()
    f.close.mockImplementationOnce(async () => { f.state.closed = true; throw error })
    await expect(closeVerifiedContext(f.context)).rejects.toBe(error)
  })

  it('does not accept a closed context that left a captured page open', async () => {
    const f = fixture(), error = targetClosed()
    f.close.mockImplementationOnce(async () => {
      f.commitClose(); f.state.pageClosed = false; throw error
    })
    await expect(closeVerifiedContext(f.context)).rejects.toBe(error)
  })

  it('never turns a browser crash or disconnect into a successful teardown', async () => {
    const f = fixture(), error = targetClosed()
    f.close.mockImplementationOnce(async () => {
      f.commitClose(); f.state.connected = false; throw error
    })
    await expect(closeVerifiedContext(f.context)).rejects.toBe(error)
  })

  it('preserves an unrelated teardown error even when closure completed', async () => {
    const f = fixture(), error = new Error('Trace export failed')
    f.close.mockImplementationOnce(async () => { f.commitClose(); throw error })
    await expect(closeVerifiedContext(f.context)).rejects.toBe(error)
  })

  it('fails a successful receipt that did not actually close the context', async () => {
    const f = fixture()
    f.close.mockImplementationOnce(async () => {})
    await expect(closeVerifiedContext(f.context)).rejects.toThrow('not completed')
  })
})
