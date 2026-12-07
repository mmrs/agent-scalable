// Captures one report file full length at 1280 px and at 390 px, both at 2x.
// Usage: node shoot_report.mjs <outDir> <name> <file.html>   ->  <outDir>/<name>-desktop.png, <name>-phone.png
import { spawn } from 'node:child_process';
import { writeFileSync, mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

const [outDir, name, file] = process.argv.slice(2);
mkdirSync(outDir, { recursive: true });
const port = 9334;
const chrome = spawn('google-chrome', ['--headless=new', `--remote-debugging-port=${port}`, '--hide-scrollbars',
	`--user-data-dir=${outDir}/.profile`, '--no-first-run', 'about:blank'], { stdio: 'ignore' });
const sleep = ms => new Promise(r => setTimeout(r, ms));
for (let i = 0; i < 50; i++) { try { await fetch(`http://127.0.0.1:${port}/json/version`); break; } catch { await sleep(200); } }
const page = (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find(t => t.type === 'page');
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise(r => ws.addEventListener('open', r));
let id = 0; const waiting = new Map();
ws.addEventListener('message', e => { const m = JSON.parse(e.data); if (m.id && waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); } });
const send = (method, params = {}) => new Promise(r => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });

for (const [label, width] of [['desktop', 1280], ['phone', 390]]) {
	await send('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 2, mobile: width < 600 });
	await send('Page.navigate', { url: 'file://' + resolve(file) });
	await sleep(2500);
	const h = (await send('Runtime.evaluate', { expression: 'Math.ceil(Math.max(document.documentElement.scrollHeight, document.body.scrollHeight, ...[...document.querySelectorAll("body *")].map(e => e.getBoundingClientRect().bottom + scrollY)))', returnByValue: true })).result.result.value;
	await send('Emulation.setDeviceMetricsOverride', { width, height: h, deviceScaleFactor: 2, mobile: width < 600 });
	await sleep(800);
	const shot = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
	writeFileSync(`${outDir}/${name}-${label}.png`, Buffer.from(shot.result.data, 'base64'));
	console.log(name, label, width, h);
}
ws.close(); chrome.kill();
