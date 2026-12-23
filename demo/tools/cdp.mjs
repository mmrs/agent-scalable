// Drives headless Chrome over CDP: sets the demo sign-in cookie and captures console pages.
// Usage: node cdp.mjs <outDir> <cookie> <dark:0|1> 'name|path|width|height or full|expression to run first' ...
import { spawn } from 'node:child_process';
import { writeFileSync, mkdirSync } from 'node:fs';

const [outDir, cookie, dark, ...pages] = process.argv.slice(2);
mkdirSync(outDir, { recursive: true });
const port = 9300 + Math.floor(Math.random() * 600);   // its own, never a browser an earlier run left
const chrome = spawn('google-chrome', ['--headless=new', `--remote-debugging-port=${port}`, '--hide-scrollbars',
	`--user-data-dir=${outDir}/.profile`, '--no-first-run', 'about:blank'], { stdio: 'ignore' });
const sleep = ms => new Promise(r => setTimeout(r, ms));
let version;
for (let i = 0; i < 50 && !version; i++) {
	try { version = await (await fetch(`http://127.0.0.1:${port}/json/version`)).json(); } catch { await sleep(200); }
}
const targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
const page = targets.find(t => t.type === 'page');
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise(r => ws.addEventListener('open', r));
let id = 0; const waiting = new Map();
ws.addEventListener('message', e => { const m = JSON.parse(e.data); if (m.id && waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); } });
const send = (method, params = {}) => new Promise(r => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });

await send('Network.enable');
if (cookie !== '-') {
	await send('Network.setCookie', { name: '__Host-console-remember', value: cookie, url: 'http://127.0.0.1:7180/',
		path: '/', secure: true, httpOnly: true, sameSite: 'Lax' });
}
await send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark === '1' ? 'dark' : 'light' }] });
for (const spec of pages) {
	const [name, path, w, h, scrollTo] = spec.split('|');
	const mobile = Number(w) < 600;
	const size = height => send('Emulation.setDeviceMetricsOverride', { width: Number(w), height, deviceScaleFactor: 2, mobile });
	await size(h === 'full' ? 900 : Number(h));
	await send('Page.navigate', { url: path.startsWith('file:') ? path : 'http://127.0.0.1:7180/agent-scalable' + path });
	await sleep(3500);
	if (scrollTo) { const ran = await send('Runtime.evaluate', { expression: scrollTo, returnByValue: true });
		if (ran.result.exceptionDetails) { console.log('expression failed:', ran.result.exceptionDetails.exception?.description); }
		await sleep(2500); }
	if (h === 'full') {
		const tall = await send('Runtime.evaluate', { expression: 'document.documentElement.scrollHeight', returnByValue: true });
		await size(Math.min(tall.result.result.value, 2600));
		await sleep(1200);
	}
	const shot = await send('Page.captureScreenshot', { format: 'png' });
	writeFileSync(`${outDir}/${name}.png`, Buffer.from(shot.result.data, 'base64'));
	console.log('captured', name);
}
await Promise.race([send('Browser.close'), sleep(2000)]);
ws.close(); chrome.kill();
