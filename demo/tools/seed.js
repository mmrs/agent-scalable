// What a fixture run cannot make: a sign-in on record, two subscribed browsers and a day of activity.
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
print('seeded');
