// Shows the agent's browser notifications. The message arrives encrypted to this browser; the
// push service that relayed it could not read it. Tapping one opens that holding's detail in the
// console, or the reports when the alert names no holding.
// A new version takes over at once: otherwise it waits behind every open console tab, and a tap
// still runs the old handler.
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()));

self.addEventListener('push', (event) => {
	let message = {};
	try {
		message = event.data ? event.data.json() : {};
	} catch (e) {
		message = {};
	}
	const options = {
		body: message.body || 'Tap to open the console.',
		// The scope itself is a folder with no page; the holdings list opens an ISIN's popup.
		data: {
			url: message.isin
				? self.registration.scope + 'holdings?isin=' + encodeURIComponent(message.isin)
				: self.registration.scope + 'reports'
		}
	};
	if (message.tag) {
		// A newer alert for the same holding replaces the older one rather than stacking.
		options.tag = message.tag;
		options.renotify = true;
	}
	event.waitUntil(self.registration.showNotification(message.title || 'Portfolio agent', options));
});

self.addEventListener('notificationclick', (event) => {
	event.notification.close();
	const url = (event.notification.data && event.notification.data.url) || self.registration.scope;
	event.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((open) => {
		const mine = open.find((client) => client.url.startsWith(self.registration.scope));
		if (!mine) {
			return self.clients.openWindow(url);
		}
		// An open console tab goes to the alert's page too, not just to the front.
		return ('navigate' in mine ? mine.navigate(url) : Promise.resolve(mine)).then((c) => (c || mine).focus());
	}));
});
