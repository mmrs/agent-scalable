// What a fixture run cannot make: a sign-in on record, two subscribed browsers, a day of activity,
// and the prices between two closes that the 24h, 1W and 1M charts draw.
// Usage: docker exec -i agent-dev-mongo mongosh --quiet agent-scalable-fixtures < demo/tools/seed.js
if (db.getName() !== 'agent-scalable-fixtures') { throw new Error('the fixtures database only'); }
const ago = minutes => new Date(Date.now() - minutes * 60000);
const push = 'capital.scalable.agent.push.entity.PushSubscriptionEntity';
db.session_sightings.deleteMany({});
db.session_sightings.insertOne({ _id: 'demo-fp', firstSeenAt: ago(112), mode: 'local_read_only', readOnly: true, _class: 'capital.scalable.agent.broker.entity.SessionSightingEntity' });
const kept = db.push_subscriptions.find().toArray();
kept.forEach((row, i) => db.push_subscriptions.updateOne({ _id: row._id }, { $set: { createdAt: ago(4320 + i * 2880), lastDeliveredAt: ago(60) } }));
db.push_subscriptions.updateMany({ pausedUntil: { $exists: true } }, { $set: { pausedUntil: new Date(Date.now() + 8 * 3600000) } });
if (!kept.length) {
	db.push_subscriptions.insertMany([
		{ _id: 'a1', endpoint: 'https://web.push.apple.com/demo', p256dh: 'demo', auth: 'demo', device: 'iPhone · Safari · app', createdAt: ago(7200), lastDeliveredAt: ago(60), kinds: ['SELL', 'BUY'], _class: push },
		{ _id: 'a2', endpoint: 'https://fcm.googleapis.com/demo', p256dh: 'demo', auth: 'demo', device: 'Mac · Chrome', createdAt: ago(4320), lastDeliveredAt: ago(60), pausedUntil: new Date(Date.now() + 8 * 3600000), _class: push }]);
}
db.activity_events.deleteMany({});
db.activity_events.insertMany([
	[4, 'NOTIFICATIONS_ON', 'Browser notifications turned on in Mac · Chrome', 'you'],
	[9, 'SIGNED_IN', 'Signed in on Mac · Chrome', 'you'],
	[35, 'RESTARTED', 'Restarted from the console to apply 2 waiting settings', 'you'],
	[112, 'BROKER_SIGN_IN_ENDED', '✅ Signed in, mode checked: READ-ONLY', 'agent'],
	[118, 'BROKER_SIGN_IN', 'Started a read-only broker sign-in from the console', 'you'],
	[200, 'OVERRIDE_CHANGED', 'NVIDIA: sell line set to +25%', 'agent'],
	[360, 'REMINDER_SET', 'Remind me before Apple reports earnings', 'agent'],
	[660, 'SIGNED_IN', 'Signed in on iPhone · Safari', 'you'],
	[1500, 'STARTED', 'Agent started', 'system'],
].map(([minutes, kind, summary, by]) => ({ at: ago(minutes), kind, summary, by, _class: 'capital.scalable.agent.activity.entity.ActivityEventEntity' })));

// Each session walks from the close before to its own, so the short charts agree with the daily ones.
let state = 20261221;
const random = () => { state = (state * 1103515245 + 12345) % 2147483648; return state / 2147483648 - 0.5; };
const closes = {};
db.price_history.find({ date: { $gt: ago(45 * 1440) } }).sort({ date: 1 }).forEach(row =>
	(closes[row.isin] ??= []).push([row.date.toISOString().slice(0, 10), Number(row.close.toString())]));
const ticks = [], hours = new Map(), OPEN = 5, CLOSE = 22, STEP = 5;   // the market hours, in UTC
for (let back = 33; back >= 0; back--) {
	const day = ago(back * 1440).toISOString().slice(0, 10), start = new Date(day + 'T00:00:00Z');
	if (start.getUTCDay() % 6 === 0) { continue; }
	const end = Math.min(CLOSE * 60, (Date.now() - start) / 60000);   // today's walk is home by now
	const walks = Object.entries(closes).map(([isin, bars]) => {
		const upTo = bars.filter(([date]) => date <= day), to = upTo.at(-1)?.[1], from = upTo.at(-2)?.[1] ?? to;
		return { isin, from, to, off: 0 };
	}).filter(walk => walk.to);
	for (let minute = OPEN * 60; minute <= end; minute += STEP) {
		const at = new Date(start.getTime() + minute * 60000), done = Math.min(1, (minute + STEP - OPEN * 60) / (end - OPEN * 60));
		const prices = Object.fromEntries(walks.map(walk => {
			walk.off = walk.off * 0.985 + random() * 0.003;
			const price = (walk.from + (walk.to - walk.from) * done) * (1 + walk.off * Math.min(1, (1 - done) * 6));
			return [walk.isin, NumberDecimal(price.toFixed(2))];
		}));
		if (back < 9) { ticks.push({ _id: at.toISOString(), at, prices, _class: 'capital.scalable.agent.portfolio.entity.PriceTickEntity' }); }
		const hour = new Date(Math.floor(at / 3600000) * 3600000);
		hours.set(hour.toISOString(), { _id: hour.toISOString(), at: hour, prices, _class: 'capital.scalable.agent.portfolio.entity.PriceHourEntity' });
	}
}
for (const [name, rows] of [['price_ticks', ticks], ['price_hours', [...hours.values()]]]) {
	db[name].deleteMany({});
	if (rows.length) { db[name].insertMany(rows); }
}
print('seeded', ticks.length, 'ticks,', hours.size, 'hours');
