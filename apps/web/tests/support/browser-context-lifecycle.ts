import type { BrowserContext } from '@playwright/test'

export type ClosableBrowserContext = Pick<BrowserContext, 'close' | 'browser' | 'isClosed' | 'pages'>

export async function closeVerifiedContext(context: ClosableBrowserContext): Promise<{ lateReceipt: boolean }> {
  const browser = context.browser()
  const pages = context.pages()
  const completed = () => Boolean(browser?.isConnected()
    && context.isClosed()
    && !browser.contexts().includes(context as BrowserContext)
    && pages.every(page => page.isClosed()))
  let lateReceipt = false
  try {
    await context.close()
  } catch (error) {
    // A closed-target receipt is conclusive only with independently observed
    // closure. A crash, leaked context/page or unrelated tracing error still fails.
    if (!(error instanceof Error)
      || !/^(?:browserContext\.close: )?Target page, context or browser has been closed(?:\n|$)/.test(error.message)
      || !completed()) throw error
    lateReceipt = true
  }
  if (!completed()) throw new Error('Browser context teardown not completed: browser, context and page postconditions failed')
  return { lateReceipt }
}
