#!/usr/bin/env node
/**
 * 多端界面预览截图工具（零第三方 npm 依赖，需 Node >= 22 与 Chromium）。
 * 通过 Chrome DevTools Protocol 的 Emulation.setDeviceMetricsOverride 精确设置手机尺寸，
 * 避免桌面 Chromium 最小窗口宽度 500px 造成的假溢出。
 *
 * 用法：
 *   node scripts/capture-screenshots.mjs [输出目录]
 */
import { spawn } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = fileURLToPath(new URL('.', import.meta.url));
const root = resolve(__dirname, '..');
const webDir = join(root, 'app/src/main/assets/web');
const outDir = resolve(process.argv[2] || join(root, 'docs/screenshots'));
const chromeBin = process.env.CHROMIUM_BIN || 'chromium';
const port = 9333;

mkdirSync(outDir, { recursive: true });

const shots = [
  { name: 'tv-home', width: 1920, height: 1080, mobile: false, query: '' },
  { name: 'tv-channels', width: 1920, height: 1080, mobile: false, query: '?view=channels' },
  { name: 'phone-portrait-home', width: 390, height: 844, mobile: true, query: '' },
  { name: 'phone-portrait-channels', width: 390, height: 844, mobile: true, query: '?view=channels' },
  { name: 'phone-landscape-home', width: 844, height: 390, mobile: true, query: '' },
  { name: 'phone-landscape-channels', width: 844, height: 390, mobile: true, query: '?view=channels' },
];

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function main() {
  const proc = spawn(chromeBin, [
    '--headless', '--no-sandbox', '--disable-gpu', '--hide-scrollbars',
    `--remote-debugging-port=${port}`, '--window-size=1920,1080', 'about:blank',
  ], { stdio: 'ignore' });

  try {
    let targets = null;
    for (let i = 0; i < 40; i++) {
      try {
        const r = await fetch(`http://127.0.0.1:${port}/json/list`);
        targets = await r.json();
        if (targets.length) break;
      } catch {}
      await sleep(200);
    }
    if (!targets || !targets.length) throw new Error('无法连接 Chromium 调试端口');

    const ws = new WebSocket(targets[0].webSocketDebuggerUrl);
    await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });

    let msgId = 1;
    const pending = new Map();
    ws.onmessage = (ev) => {
      const data = JSON.parse(ev.data);
      if (data.id && pending.has(data.id)) {
        const { resolve: res, reject: rej } = pending.get(data.id);
        pending.delete(data.id);
        if (data.error) rej(new Error(JSON.stringify(data.error)));
        else res(data.result);
      }
    };
    const send = (method, params = {}) => new Promise((resolve, reject) => {
      const id = msgId++;
      pending.set(id, { resolve, reject });
      ws.send(JSON.stringify({ id, method, params }));
    });

    await send('Page.enable');
    await send('Runtime.enable');

    for (const shot of shots) {
      await send('Emulation.setDeviceMetricsOverride', {
        width: shot.width, height: shot.height,
        deviceScaleFactor: 1, mobile: shot.mobile,
      });
      const url = `file://${join(webDir, 'index.html')}${shot.query}`;
      await send('Page.navigate', { url });
      await sleep(1800);

      // 校验无水平溢出：文档滚动宽度不应超过视口宽度
      const check = await send('Runtime.evaluate', {
        expression: `JSON.stringify({iw: window.innerWidth, sw: document.documentElement.scrollWidth})`,
        returnByValue: true,
      });
      const info = JSON.parse(check.result.value);
      console.log(`[${shot.name}] innerWidth=${info.iw} scrollWidth=${info.sw} ${info.sw <= info.iw ? 'OK' : 'OVERFLOW!'}`);

      const pic = await send('Page.captureScreenshot', { format: 'png' });
      writeFileSync(join(outDir, `${shot.name}.png`), Buffer.from(pic.data, 'base64'));
    }

    ws.close();
  } finally {
    proc.kill('SIGKILL');
  }
}

main().catch((e) => { console.error(e); process.exit(1); });
