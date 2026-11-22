// Shows the agent's browser notifications. The message arrives encrypted to this browser; the
// push service that relayed it could not read it. Tapping one opens the console.
self.addEventListener('push', (event) => {
	let message = {};
	try {
		message = event.data ? event.data.json() : {};
	} catch (e) {
		message = {};
	}
	const options = {
		body: message.body || 'Tap to open the console.',
		data: { url: self.registration.scope }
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
		return mine ? mine.focus() : self.clients.openWindow(url);
	}));
});
