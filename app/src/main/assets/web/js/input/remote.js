/* 遥控器按键分发：兼容浏览器 DOM keyCode 与 Android KeyEvent 码 */
window.MH = window.MH || {};

(function (MH) {
  function dirOf(e) {
    var k = e.key;
    var c = e.keyCode || e.which;
    if (k === 'ArrowUp' || c === 38 || c === 19) return 'up';
    if (k === 'ArrowDown' || c === 40 || c === 20) return 'down';
    if (k === 'ArrowLeft' || c === 37 || c === 21) return 'left';
    if (k === 'ArrowRight' || c === 39 || c === 22) return 'right';
    return null;
  }

  function isBack(e) {
    var k = e.key, c = e.keyCode || e.which;
    return k === 'Escape' || k === 'Backspace' || c === 27 || c === 8 || c === 4;
  }

  function isOk(e) {
    var k = e.key, c = e.keyCode || e.which;
    return k === 'Enter' || c === 13 || c === 23 || c === 66;
  }

  function isMenu(e) {
    var k = e.key, c = e.keyCode || e.which;
    return k === 'ContextMenu' || k === 'm' || k === 'M' || c === 82 || c === 131 || c === 112;
  }

  function handleKey(e) {
    var active = document.activeElement;
    var inInput = active && active.tagName === 'INPUT' && active.type !== 'button';
    var dir = dirOf(e);
    var s = MH.store.state;

    // 文本输入框内：左右键与退格交给输入法，上下键/回车退出输入并恢复遥控
    if (inInput) {
      if (dir === 'left' || dir === 'right' || e.key === 'Backspace' || e.keyCode === 8) return;
      if (isOk(e) || dir === 'up' || dir === 'down') {
        active.blur();
      } else {
        return;
      }
    }

    // 全屏纯画面播放模式：上下换台、左右切线路、OK 开选台、返回回首页/频道列表
    if (MH.player.isLiveMode()) {
      e.preventDefault();
      if (dir === 'up') { MH.player.nextChannel(-1); return; }
      if (dir === 'down') { MH.player.nextChannel(1); return; }
      if (dir === 'left') { MH.player.nextLine(-1); return; }
      if (dir === 'right') { MH.player.nextLine(1); return; }
      if (isOk(e)) { MH.player.showLiveInfo(); MH.app.openChannelOverlay(); return; }
      if (isMenu(e)) { MH.app.openChannelOverlay(); return; }
      if (isBack(e)) { MH.player.exitToHome(); return; }
      var c0 = e.keyCode || e.which;
      var digit0 = (c0 >= 48 && c0 <= 57) ? (c0 - 48) : ((c0 >= 7 && c0 <= 16) ? (c0 - 7) : -1);
      if (digit0 >= 0) { MH.player.inputDigit(digit0); return; }
      return;
    }

    e.preventDefault();
    if (dir) {
      var cur = MH.focus.currentEl ? MH.focus.currentEl() : null;
      if ((dir === 'left' || dir === 'right') && cur && cur.hasAttribute && cur.hasAttribute('data-hero-nav')) {
        if (MH.views.home && MH.views.home.cycleHero && MH.views.home.cycleHero(dir === 'left' ? -1 : 1)) return;
      }
      MH.focus.move(dir);
      return;
    }
    if (isOk(e)) { MH.focus.activate(); return; }
    if (isBack(e)) { MH.app.goBack(); return; }
    if (isMenu(e)) {
      if (s.view === 'settings') MH.app.goBack();
      else MH.app.showView('settings');
      return;
    }
    var code = e.keyCode || e.which;
    var d = (code >= 48 && code <= 57) ? (code - 48) : ((code >= 7 && code <= 16) ? (code - 7) : -1);
    if (d >= 0) MH.player.inputDigit(d);
  }

  document.addEventListener('keydown', function (e) {
    handleKey(e);
  }, true);

  // 原生桥主动唤醒面板（全屏隐藏 WebView 后按键唤醒）
  MH.bridge.on('wakeOverlay', function (keyCode) {
    MH.app.openChannelOverlay();
  });
  MH.bridge.on('back', function () {
    if (MH.player.isLiveMode()) MH.player.exitToHome();
    else MH.app.goBack();
  });
  MH.bridge.on('menu', function () {
    MH.app.showView('settings');
  });
})(window.MH);
