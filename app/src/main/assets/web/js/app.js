/* 应用入口与视图路由（维护返回栈，支持 URL 参数直接打开指定视图用于预览） */
window.MH = window.MH || {};

(function (MH) {
  var navStack = [];
  var currentView = 'home';
  var lastOverlayFlag = false;

  function getParam(name) {
    var m = new RegExp('[?&]' + name + '=([^&]*)').exec(location.search);
    return m ? decodeURIComponent(m[1]) : '';
  }

  function renderCurrent(focusKey) {
    var root = document.getElementById('app');
    var opts = { overlay: lastOverlayFlag };
    if (MH.views[currentView] && MH.views[currentView].render) {
      MH.views[currentView].render(root, opts);
    }
    var s = MH.store.state;
    if (currentView === 'home' && !focusKey) {
      focusKey = 'hero_continue';
    }
    if (currentView === 'channels' && !focusKey) {
      // 优先聚焦当前播放台，否则第一个频道行
      var playing = s.channels[s.playingIdx];
      if (playing) focusKey = 'chrow_' + playing.id;
    }
    MH.focus.focusFirst(focusKey);
  }

  function showView(name, opts) {
    opts = opts || {};
    if (name !== currentView && !opts.replace) {
      navStack.push(currentView);
    }
    if (name !== 'channels') lastOverlayFlag = false;
    MH.touch.setOverlay(false);
    currentView = name;
    MH.store.state.view = name;
    renderCurrent(opts.focusKey);
  }

  function openChannelOverlay() {
    if (currentView === 'channels' && lastOverlayFlag) return;
    navStack.push(currentView);
    currentView = 'channels';
    MH.store.state.view = 'channels';
    lastOverlayFlag = true;
    MH.touch.setOverlay(true);
    // 全屏被隐藏过的 WebView 在原生唤醒时已经重新 VISIBLE；确保露出面板
    MH.bridge.invoke('showWebUi', {});
    renderCurrent();
  }

  function closeOverlayToLive() {
    navStack = [];
    lastOverlayFlag = false;
    currentView = 'home';
    MH.store.state.view = 'home';
    MH.touch.setOverlay(false);
    MH.player.closeOverlayToLive();
  }

  function goBack() {
    if (lastOverlayFlag) {
      closeOverlayToLive();
      return;
    }
    if (currentView !== 'home') {
      var prev = navStack.pop() || 'home';
      currentView = prev;
      MH.store.state.view = prev;
      renderCurrent();
      return;
    }
    if (MH.bridge.isNative) {
      MH.bridge.invoke('exitApp', {});
    } else {
      MH.dom.toast('已经是首页');
    }
  }

  MH.app = {
    showView: showView,
    renderCurrent: renderCurrent,
    goBack: goBack,
    openChannelOverlay: openChannelOverlay,
    closeOverlayToLive: closeOverlayToLive
  };

  function autoRefresh(force) {
    var st = MH.store.state;
    if (!force && Date.now() - (st.lastFetchAt || 0) < 10 * 60 * 1000) return;
    MH.store.refreshChannels().then(function () {
      if (currentView === 'home' && !lastOverlayFlag && !MH.player.isLiveMode()) {
        renderCurrent();
      }
    });
  }

  document.addEventListener('DOMContentLoaded', function () {
    MH.store.init().then(function () {
      var v = getParam('view');
      if (['channels', 'epg', 'settings', 'favorites', 'search', 'about'].indexOf(v) >= 0) {
        currentView = v;
        MH.store.state.view = v;
      }
      renderCurrent();
      // 播放源自动同步：软路由每天 06:00 / 18:00 更新播放单，本应用每 30 分钟拉取一次
      setInterval(function () { autoRefresh(true); }, 30 * 60 * 1000);
      document.addEventListener('visibilitychange', function () {
        if (!document.hidden) autoRefresh(false);
      });
    });
  });
})(window.MH);
