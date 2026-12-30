#!/usr/bin/env node
/**
 * Web 前端交互冒烟测试（零 npm 依赖，通过 CDP 模拟真实按键与 DOM 点击）。
 * 不只看截图：断言焦点移动、右栏联动、选台开播、返回栈、设置开关持久化翻转。
 */
import { spawn } from 'node:child_process';
import { resolve, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = fileURLToPath(new URL('.', import.meta.url));
const webDir = resolve(__dirname, '../app/src/main/assets/web');
const port = 9345;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function main() {
  const proc = spawn(process.env.CHROMIUM_BIN || 'chromium', [
    '--headless', '--no-sandbox', '--disable-gpu',
    `--remote-debugging-port=${port}`, '--window-size=1920,1080', 'about:blank',
  ], { stdio: 'ignore' });

  try {
    let targets = [];
    for (let i = 0; i < 40; i++) {
      try { targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json(); if (targets.length) break; } catch {}
      await sleep(200);
    }
    const ws = new WebSocket(targets[0].webSocketDebuggerUrl);
    await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
    let msgId = 1;
    const pending = new Map();
    ws.onmessage = (ev) => {
      const d = JSON.parse(ev.data);
      if (d.id && pending.has(d.id)) {
        pending.get(d.id)(d.result);
        pending.delete(d.id);
      }
    };
    const send = (method, params = {}) => new Promise((res) => {
      const id = msgId++;
      pending.set(id, res);
      ws.send(JSON.stringify({ id, method, params }));
    });
    const evaluate = async (expr) => {
      const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true });
      if (r.exceptionDetails) throw new Error(JSON.stringify(r.exceptionDetails));
      return r.result.value;
    };
    const key = (k, code) => evaluate(`document.dispatchEvent(new KeyboardEvent('keydown',{key:'${k}',keyCode:${code},which:${code},bubbles:true,cancelable:true})); true`);
    const assert = (cond, msg) => { if (!cond) throw new Error('ASSERT FAIL: ' + msg); console.log('PASS:', msg); };

    await send('Page.enable');
    await send('Runtime.enable');
    await send('Emulation.setDeviceMetricsOverride', { width: 1920, height: 1080, deviceScaleFactor: 1, mobile: false });
    await send('Page.navigate', { url: `file://${join(webDir, 'index.html')}` });
    await sleep(1500);

    const tileCount = await evaluate(`document.querySelectorAll('.dash-tile').length`);
    assert(tileCount === 9, `首页渲染原版导航 3×3 磁贴 (实际 ${tileCount})`);
    const hasHero = await evaluate(`!!document.querySelector('#dash-hero')`);
    assert(hasHero, '首页渲染收藏 Hero 卡');
    const clockText = await evaluate(`document.querySelector('.dash-clock-time')?.textContent || ''`);
    assert(/^\d{2}:\d{2}:\d{2}$/.test(clockText), `顶栏时钟走秒 (${clockText})`);
    const recentCount = await evaluate(`document.querySelectorAll('.dash-recent-card').length`);
    assert(recentCount === 4, `最近观看渲染 4 张原版小横卡 (实际 ${recentCount})`);

    const focusBefore = await evaluate(`document.querySelector('.is-focused')?.getAttribute('data-key')`);
    await key('ArrowDown', 40);
    await sleep(120);
    const focusAfter = await evaluate(`document.querySelector('.is-focused')?.getAttribute('data-key')`);
    assert(focusBefore !== focusAfter && !!focusAfter, `按 ↓ 后焦点移动: ${focusBefore} -> ${focusAfter}`);

    await evaluate(`MH.store.state.activeGroup='全部频道'; MH.app.showView('channels'); true`);
    await sleep(200);
    const rowCount = await evaluate(`document.querySelectorAll('#ch-list .ch-row').length`);
    assert(rowCount >= 25, `频道面板渲染频道行 (实际 ${rowCount})`);

    await evaluate(`MH.focus.focusFirst('chrow_demo_1'); true`);
    await sleep(80);
    const detail1 = await evaluate(`document.querySelector('#detail-box .detail-title')?.textContent`);
    await key('ArrowDown', 40);
    await sleep(120);
    const detail2 = await evaluate(`document.querySelector('#detail-box .detail-title')?.textContent`);
    assert(detail1 && detail2 && detail1 !== detail2, `方向键切换频道时右栏详情实时联动: ${detail1} -> ${detail2}`);

    await evaluate(`document.querySelector('#ch-list .ch-row').click(); true`);
    await sleep(200);
    const isLive = await evaluate(`MH.player.isLiveMode()`);
    assert(isLive === true, '点击频道行进入播放态 (isLiveMode=true)');

    await key('Escape', 27);
    await sleep(200);
    const afterBackLive = await evaluate(`MH.player.isLiveMode()`);
    const viewAfterBack = await evaluate(`MH.store.state.view`);
    assert(afterBackLive === false && viewAfterBack === 'home', `全屏按返回键退出全屏并回首页 (view=${viewAfterBack})`);

    await evaluate(`MH.app.showView('settings'); true`);
    await sleep(150);
    const beforeSw = await evaluate(`MH.store.state.settings.bootAutoStart`);
    await evaluate(`document.querySelector('[data-sw="bootAutoStart"]').click(); true`);
    await sleep(150);
    const afterSw = await evaluate(`MH.store.state.settings.bootAutoStart`);
    assert(beforeSw !== afterSw, `设置页点击开关翻转持久化状态: ${beforeSw} -> ${afterSw}`);

    ws.close();
    console.log('ALL_SMOKE_TESTS_PASSED');
  } finally {
    proc.kill('SIGKILL');
  }
}

main().catch((e) => { console.error(e); process.exit(1); });
