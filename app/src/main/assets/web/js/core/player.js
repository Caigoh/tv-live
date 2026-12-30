/* 播放控制：封装频道播放、换台、切线路、原生全屏与预览模拟画面 */
window.MH = window.MH || {};

(function (MH) {
  var liveMode = false;      // 是否处于纯画面播放模式（无面板遮挡）
  var infoTimer = null;
  var digitBuf = '';
  var digitTimer = null;
  var simEl = null;

  function currentChannel() {
    var list = MH.store.state.channels;
    return (liveMode && MH.store.state.playingIdx >= 0 && MH.store.state.playingIdx < list.length)
        ? list[MH.store.state.playingIdx] : null;
  }

  function hideSim() {
    if (simEl && simEl.parentNode) simEl.parentNode.removeChild(simEl);
    simEl = null;
    var info = document.getElementById('live-info');
    if (info) info.className = 'live-info hidden';
  }

  function showSim(ch, idx) {
    if (MH.bridge.isNative) return;
    hideSim();
    simEl = document.createElement('div');
    simEl.className = 'sim-video-bg';
    simEl.textContent = ch.name.split(' ')[0];
    document.body.insertBefore(simEl, document.getElementById('app'));
    showLiveInfo(ch, idx);
  }

  function showLiveInfo(ch, idx) {
    var info = document.getElementById('live-info');
    if (!info || !ch) return;
    var lineCount = (ch.urls || []).length;
    info.innerHTML =
      '<div style="display:flex;align-items:center;gap:18px;flex-wrap:wrap">' +
        '<span class="pill" style="font-size:15px;padding:6px 14px">正在直播 · ' + MH.dom.esc(ch.group || '') + '</span>' +
        '<span style="font-size:28px;font-weight:800">' + MH.dom.esc(ch.name) + '</span>' +
        '<span class="muted" style="font-size:16px">线路 ' + (MH.store.state.lineIdx + 1) + '/' + Math.max(1, lineCount) + '</span>' +
      '</div>' +
      '<div style="margin-top:12px;display:flex;gap:26px;flex-wrap:wrap;font-size:16px">' +
        '<span><span class="dim">正在播出</span>　' + MH.dom.esc(ch.epgNow || '精彩节目直播中') + '</span>' +
        '<span><span class="dim">稍后播出</span>　' + MH.dom.esc(ch.epgNext || '') + '</span>' +
      '</div>';
    info.className = 'live-info';
    if (infoTimer) clearTimeout(infoTimer);
    infoTimer = setTimeout(function () { info.className = 'live-info hidden'; }, 4200);
  }

  function playChannel(chIndex, lineIdx) {
    var list = MH.store.state.channels;
    if (!list.length) return;
    if (chIndex < 0) chIndex = (chIndex % list.length + list.length) % list.length;
    if (chIndex >= list.length) chIndex = 0;
    var ch = list[chIndex];
    var s = MH.store.state;
    s.playingIdx = chIndex;
    s.lineIdx = lineIdx || 0;
    if (s.lineIdx >= (ch.urls || []).length) s.lineIdx = 0;
    liveMode = true;
    MH.store.recordHistory(ch.id);

    var urls = ch.urls && ch.urls.length ? ch.urls : [''];
    MH.bridge.invoke('play', { urls: urls, index: s.lineIdx }).catch(function (e) {
      MH.dom.toast('播放调用失败: ' + e.message);
    });
    if (!MH.bridge.isNative) {
      showSim(ch, chIndex);
      MH.dom.toast('正在播放（预览模拟）: ' + ch.name + ' · 按返回键退出');
    }
  }

  function exitToHome() {
    liveMode = false;
    hideSim();
    MH.bridge.invoke('stopPlayer', {}).catch(function () {});
    MH.app.showView('home');
  }

  function nextChannel(delta) {
    var s = MH.store.state;
    if (s.playingIdx < 0) s.playingIdx = 0;
    playChannel(s.playingIdx + delta, 0);
  }

  function nextLine(delta) {
    var s = MH.store.state;
    if (s.playingIdx < 0) return;
    var ch = s.channels[s.playingIdx];
    if (!ch) return;
    var count = Math.max(1, (ch.urls || []).length);
    var next = ((s.lineIdx + delta) % count + count) % count;
    MH.dom.toast('切换到线路 ' + (next + 1));
    playChannel(s.playingIdx, next);
  }

  function inputDigit(d) {
    if (digitTimer) clearTimeout(digitTimer);
    digitBuf += String(d);
    MH.dom.toast('频道号: ' + digitBuf);
    var commit = function () {
      var num = parseInt(digitBuf, 10);
      digitBuf = '';
      if (num >= 1 && num <= MH.store.state.channels.length) {
        playChannel(num - 1, 0);
      } else {
        MH.dom.toast('频道号超出范围');
      }
    };
    if (digitBuf.length >= 2) commit();
    else digitTimer = setTimeout(commit, 1400);
  }

  MH.player = {
    playChannel: playChannel,
    exitToHome: exitToHome,
    nextChannel: nextChannel,
    nextLine: nextLine,
    inputDigit: inputDigit,
    currentChannel: currentChannel,
    isLiveMode: function () { return liveMode; },
    showLiveInfo: function () { var c = currentChannel(); if (c) showLiveInfo(c, 0); },
    closeOverlayToLive: function () {
      // 关闭选台浮层回到纯画面（原生会重新隐藏 WebView）
      document.getElementById('app').innerHTML = '';
      if (MH.bridge.isNative) {
        MH.bridge.invoke('play', {
          urls: (currentChannel() && currentChannel().urls) || [],
          index: MH.store.state.lineIdx
        });
      } else {
        MH.player.showLiveInfo();
      }
    }
  };
})(window.MH);
