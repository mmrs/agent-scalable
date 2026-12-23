import { NavigationEnd, Router } from '@angular/router';

/** How often an open page asks which version is served, and how long what was typed holds a reload off. */
const EVERY = 20_000, TYPED = 5 * 60_000;

/** The version of a page: the names of its bundles, which change with their content. */
function version(page: string): string { return [...new Set(page.match(/(?:main|styles)-[\w-]+\.(?:js|css)/g))].sort().join(' '); }

function scrolled(): number | null {
  try { const at = sessionStorage.getItem('fresh.scroll'); sessionStorage.removeItem('fresh.scroll'); return at === null ? null : Number(at); } catch { return null; }
}

/**
 * Takes up a new version by itself: an open page lives on through any number of deploys. It asks every
 * few seconds while in sight, so a deploy still starting is simply asked again. An open dialog, a code
 * being waited for or a form just typed in holds it off until later.
 */
export function keepFresh(router: Router): void {
  const mine = version([...document.querySelectorAll<HTMLElement>('script[src], link[href]')].map((e) => e.getAttribute('src') ?? e.getAttribute('href')).join(' '));
  if (!mine.includes('main-')) { return; }
  let asking = false, typed = 0;
  const held = () => Date.now() - typed < TYPED || !!document.querySelector('dialog[open], app-code');
  const look = async () => {
    if (asking || document.visibilityState !== 'visible' || held()) { return; }
    asking = true;
    try {
      const r = await fetch(new URL('holdings', document.baseURI), { credentials: 'same-origin', cache: 'no-store', signal: AbortSignal.timeout?.(15000) });
      const served = r.ok && !r.redirected ? version(await r.text()) : '';
      if (served.includes('main-') && served !== mine && !held()) {
        try { sessionStorage.setItem('fresh.scroll', String(scrollY)); } catch { /* it opens at the top */ }
        location.reload();
      }
    } catch { /* offline, or the server is starting: asked again shortly */ } finally { asking = false; }
  };
  document.addEventListener('input', () => { typed = Date.now(); }, true);
  document.addEventListener('visibilitychange', () => void look());
  window.addEventListener('focus', () => void look());
  router.events.subscribe((e) => { if (e instanceof NavigationEnd) { typed = 0; void look(); } });
  setInterval(() => void look(), EVERY);

  // Back to where the reader was, once the page is long enough again.
  const at = scrolled();
  if (at) {
    let left = 30;
    const back = setInterval(() => {
      if (document.documentElement.scrollHeight - innerHeight >= at) { scrollTo(0, at); left = 0; }
      if (--left <= 0) { clearInterval(back); }
    }, 100);
  }
}
