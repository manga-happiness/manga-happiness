/* global document -- evaluated only inside the test browser. */

/** Hosts whose scripts the test machine itself injects into pages (an antivirus), never the application. */
const injectedHosts = new Set(['gc.kis.v2.scr.kaspersky-labs.com']);

/** Whether [text] reports a blocked resource of an environment-injected host. */
function injected(text) {
  return [...text.matchAll(/https?:\/\/[^\s'"`]+/g)].some(([address]) => injectedHosts.has(URL.parse(address)?.hostname));
}

/**
 * Collects the content security policy violations of every page of every context [browser] opens
 * from now on: the browser's own console report ("Refused to … because it violates the following
 * Content Security Policy directive") and each `securitypolicyviolation` event of the page. A UI
 * script asserts the returned list stays empty, so a screen that needs a directive the server does
 * not send fails the script instead of breaking silently. Scripts the test machine injects (see
 * [injectedHosts]) are blocked by the policy as they should be and are not reported.
 */
export function watchContentSecurity(browser) {
  const violations = [];
  const newContext = browser.newContext.bind(browser);

  browser.newContext = async (...options) => {
    const context = await newContext(...options);

    await context.addInitScript(() => {
      document.addEventListener('securitypolicyviolation', (event) => {
        console.error(
          `CSP violation: ${event.effectiveDirective} refused ${event.blockedURI || 'inline'} at ${event.sourceFile || 'document'}:${event.lineNumber}`,
        );
      });
    });
    const observe = (page) =>
      page.on('console', (message) => {
        if (message.type() === 'error' && /Content Security Policy|CSP violation/.test(message.text()) && !injected(message.text())) {
          violations.push(`${page.url()}: ${message.text()}`);
        }
      });

    context.pages().forEach(observe);
    context.on('page', observe);

    return context;
  };

  return violations;
}
