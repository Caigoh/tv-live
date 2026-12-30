/* 首页：对齐原版 mytv-android Dashboard
   - 电视横屏：源胶囊 + 日期时钟；左侧收藏 Hero 16:9 卡（无收藏时“从直播开始”引导）+ 右侧导航 3×3 + 最近观看小横卡
   - 手机竖屏：顶栏源名/搜索/设置 + 继续观看卡 + 4 列功能格 + 收藏列表 + 最近观看列表 */
window.MH = window.MH || {};

(function (MH) {
  var heroIdx = 0;
  var clockTimer = null;

  var MODULES = [
    { id: 'live', icon: 'live', label: '直播' },
    { id: 'channels', icon: 'channels', label: '全部频道' },
    { id: 'favorites', icon: 'star', label: '收藏' },
    { id: 'epg', icon: 'epg', label: '节目单', badge: 'BETA' },
    { id: 'search', icon: 'search', label: '搜索' },
    { id: 'settings', icon: 'settings', label: '设置' },
    { id: 'multiview', icon: 'multi', label: '多屏同播' },
    { id: 'push', icon: 'push', label: '推送' },
    { id: 'about', icon: 'info', label: '关于' }
  ];

  var PORTRAIT_MODULES = MODULES.filter(function (m) {
    return m.id !== 'search' && m.id !== 'settings';
  });

  function ico(name) { return MH.icons.svg(name); }

  function channelNo(ch) {
    var idx = MH.store.state.channels.indexOf(ch);
    var n = idx + 1;
    return n < 10 ? '0' + n : String(n);
  }

  function findChannel(id) {
    var list = MH.store.state.channels;
    for (var i = 0; i < list.length; i++) if (list[i].id === id) return list[i];
    return null;
  }

  function favoriteChannels() {
    var out = [];
    MH.store.state.favorites.forEach(function (id) {
      var ch = findChannel(id);
      if (ch) out.push(ch);
    });
    return out;
  }

  function historyChannels() {
    var out = [];
    MH.store.state.history.forEach(function (id) {
      var ch = findChannel(id);
      if (ch) out.push(ch);
    });
    return out;
  }

  function program(ch) {
    var epg = ch.demoEpg && ch.demoEpg.length ? ch.demoEpg : null;
    var title = epg ? epg[0].title : (ch.epgNow || '');
    var timeText = '';
    if (epg) timeText = epg[0].time + (epg[1] ? '–' + epg[1].time : '');
    var next = epg && epg[1] ? epg[1].title : (ch.epgNext || '');
    var pct = 0;
    if (epg && typeof epg[0].pct === 'number' && epg[0].pct > 0) pct = Math.min(100, epg[0].pct);
    return { title: title, timeText: timeText, next: next, pct: pct };
  }

  function sourceLabel() {
    var s = MH.store.state;
    if (s.connected) return '软路由源';
    return MH.bridge.isNative ? '示例源' : '本地预览源';
  }

  /* ---------- 电视横屏 Hero ---------- */

  function heroHtml() {
    var favs = favoriteChannels();
    if (!favs.length) {
      return '<div class="dash-hero is-empty" id="dash-hero" data-focus data-key="hero_continue" data-hero-nav="1">' +
        '<div class="dash-hero-main">' +
          '<div class="dash-empty-icon">' + ico('live') + '</div>' +
          '<div class="dash-hero-name">从直播开始</div>' +
          '<div class="dash-hero-desc">收藏的频道会出现在这里。</div>' +
          '<div class="dash-hero-spacer"></div>' +
          '<div class="dash-cta">' + ico('play') + '<span>进入直播</span></div>' +
        '</div>' +
      '</div>';
    }
    if (heroIdx >= favs.length) heroIdx = 0;
    var ch = favs[heroIdx];
    var pr = program(ch);
    var dots = '';
    if (favs.length > 1) {
      dots = '<div class="dash-hero-dots">';
      for (var i = 0; i < favs.length; i++) {
        dots += '<span class="dash-dot' + (i === heroIdx ? ' is-on' : '') + '" data-dot="' + i + '"></span>';
      }
      dots += '</div>';
    }
    return '<div class="dash-hero" id="dash-hero" data-focus data-key="hero_continue" data-hero-nav="1">' +
      '<div class="dash-hero-main">' +
        '<div class="dash-hero-meta">收藏 ' + (heroIdx + 1) + '/' + favs.length + (ch.group ? ' · ' + MH.dom.esc(ch.group) : '') + '</div>' +
        '<div class="dash-hero-name">' + MH.dom.esc(ch.name) + '</div>' +
        (pr.title
          ? '<div class="dash-hero-now">' + (pr.timeText ? '<span class="dash-hero-time">' + MH.dom.esc(pr.timeText) + '</span>' : '') +
              '<span class="dash-hero-program">' + MH.dom.esc(pr.title) + '</span></div>'
          : '<div class="dash-hero-desc">暂无节目信息</div>') +
        (pr.pct > 0 ? '<div class="dash-progress"><i style="width:' + pr.pct + '%"></i></div>' : '') +
        (pr.next ? '<div class="dash-hero-next">接下来：' + MH.dom.esc(pr.next) + '</div>' : '') +
        '<div class="dash-hero-spacer"></div>' +
        '<div class="dash-cta">' + ico('play') + '<span>立即观看</span></div>' +
      '</div>' +
      '<div class="dash-hero-logo"><span>' + channelNo(ch) + '</span></div>' +
      dots +
    '</div>';
  }

  /* ---------- 电视：导航磁贴 / 最近观看 ---------- */

  function tilesHtml() {
    var html = '';
    MODULES.forEach(function (m) {
      html += '<div class="dash-tile" data-focus data-key="tile_' + m.id + '" data-tile="' + m.id + '">' +
        (m.badge ? '<span class="dash-tile-badge">' + m.badge + '</span>' : '') +
        '<span class="dash-tile-icon">' + ico(m.icon) + '</span>' +
        '<span class="dash-tile-label">' + m.label + '</span>' +
      '</div>';
    });
    return html;
  }

  function recentCardHtml(ch) {
    var pr = program(ch);
    return '<div class="dash-recent-card" data-focus data-key="hist_' + MH.dom.esc(ch.id) + '" data-ch-id="' + MH.dom.esc(ch.id) + '">' +
      '<div class="dash-thumb"><span>' + channelNo(ch) + '</span></div>' +
      '<div class="dash-recent-info">' +
        '<div class="dash-recent-name">' + MH.dom.esc(ch.name) + '</div>' +
        '<div class="dash-recent-epg">' + MH.dom.esc(pr.title || '暂无节目信息') + '</div>' +
        (pr.pct > 0 ? '<div class="dash-progress is-thin"><i style="width:' + pr.pct + '%"></i></div>' : '') +
      '</div>' +
    '</div>';
  }

  function tvHtml() {
    var hist = historyChannels();
    var recent = hist.length
      ? '<div class="dash-recent-row">' + hist.map(recentCardHtml).join('') + '</div>'
      : '<div class="dash-recent-empty">还没有观看记录，开始观看频道后会出现在这里。</div>';
    return '<div class="dash-tv">' +
      '<header class="dash-head">' +
        '<div class="dash-source" data-focus data-key="dash_source" data-go="settings">' +
          ico('swap') + '<span>' + sourceLabel() + '</span>' +
        '</div>' +
        '<div class="dash-clock"><span class="dash-clock-date js-date"></span><span class="dash-clock-time js-time"></span></div>' +
      '</header>' +
      '<div class="dash-main">' +
        '<div class="dash-feature">' +
          heroHtml() +
          '<div class="dash-nav">' +
            '<div class="dash-sec-title">导航</div>' +
            '<div class="dash-tiles">' + tilesHtml() + '</div>' +
          '</div>' +
        '</div>' +
        '<section class="dash-recent">' +
          '<div class="dash-sec-title">最近观看</div>' +
          recent +
        '</section>' +
      '</div>' +
    '</div>';
  }

  /* ---------- 手机竖屏 ---------- */

  function mobileRowHtml(ch) {
    var pr = program(ch);
    return '<div class="dash-m-row" data-focus data-key="mrow_' + MH.dom.esc(ch.id) + '" data-ch-id="' + MH.dom.esc(ch.id) + '">' +
      '<div class="dash-thumb"><span>' + channelNo(ch) + '</span></div>' +
      '<div class="dash-m-row-info">' +
        '<div class="dash-m-row-name">' + MH.dom.esc(ch.name) + '</div>' +
        '<div class="dash-m-row-sub">' + MH.dom.esc(pr.title || '暂无节目信息') + '</div>' +
      '</div>' +
    '</div>';
  }

  function continueHtml(ch) {
    var pr = program(ch);
    return '<div class="dash-m-continue" data-focus data-key="m_continue" data-ch-id="' + MH.dom.esc(ch.id) + '">' +
      '<div class="dash-m-continue-top">' +
        '<div class="dash-thumb"><span>' + channelNo(ch) + '</span></div>' +
        '<div class="dash-m-row-info">' +
          '<div class="dash-m-kicker">继续观看' + (ch.group ? ' · ' + MH.dom.esc(ch.group) : '') + '</div>' +
          '<div class="dash-m-row-name">' + MH.dom.esc(ch.name) + '</div>' +
          '<div class="dash-m-row-sub">' + MH.dom.esc(pr.title || '暂无节目信息') + '</div>' +
          (pr.pct > 0 ? '<div class="dash-progress is-thin"><i style="width:' + pr.pct + '%"></i></div>' : '') +
        '</div>' +
      '</div>' +
      '<div class="dash-m-play">' + ico('play') + '<span>继续播放</span></div>' +
    '</div>';
  }

  function mobileHtml() {
    var favs = favoriteChannels();
    var hist = historyChannels();
    var favHtml = favs.length
      ? favs.slice(0, 6).map(mobileRowHtml).join('')
      : '<div class="dash-m-empty">还没有收藏的频道，长按任意频道即可收藏</div>';
    var recentHtml = hist.length
      ? hist.slice(0, 10).map(mobileRowHtml).join('')
      : '<div class="dash-m-empty">还没有观看记录</div>';
    var modules = '';
    PORTRAIT_MODULES.forEach(function (m) {
      modules += '<div class="dash-m-module" data-focus data-key="mtile_' + m.id + '" data-tile="' + m.id + '">' +
        '<span class="dash-m-module-icon">' + ico(m.icon) + '</span>' +
        '<span class="dash-m-module-label">' + m.label + '</span>' +
      '</div>';
    });
    return '<div class="dash-m">' +
      '<header class="dash-m-head">' +
        '<div class="dash-m-source" data-focus data-key="m_source" data-go="settings">' +
          '<span>' + sourceLabel() + '</span>' + ico('chevronDown') +
        '</div>' +
        '<div class="dash-m-head-icons">' +
          '<div class="dash-m-icon-btn" data-focus data-key="m_search" data-go="search">' + ico('search') + '</div>' +
          '<div class="dash-m-icon-btn" data-focus data-key="m_settings" data-go="settings">' + ico('settings') + '</div>' +
        '</div>' +
      '</header>' +
      '<div class="dash-m-scroll scroll-list">' +
        (hist.length ? continueHtml(hist[0]) : '') +
        '<div class="dash-m-modules">' + modules + '</div>' +
        '<section class="dash-m-sec-row"><span class="dash-m-sec-title">收藏</span>' +
          '<span class="dash-m-more" data-focus data-key="m_fav_all" data-go="favorites">全部</span></section>' +
        '<div class="dash-m-list">' + favHtml + '</div>' +
        '<section class="dash-m-sec-row"><span class="dash-m-sec-title">最近观看</span></section>' +
        '<div class="dash-m-list">' + recentHtml + '</div>' +
        '<div class="dash-m-footer">' + sourceLabel() + ' · ' + MH.store.state.channels.length + ' 个频道</div>' +
      '</div>' +
    '</div>';
  }

  /* ---------- 交互 ---------- */

  function playById(id) {
    var list = MH.store.state.channels;
    for (var i = 0; i < list.length; i++) {
      if (list[i].id === id) { MH.player.playChannel(i, 0); return; }
    }
  }

  function enterLive() {
    var hist = historyChannels();
    if (hist.length) { playById(hist[0].id); return; }
    if (MH.store.state.channels.length) MH.player.playChannel(0, 0);
    else MH.dom.toast('还没有可用频道');
  }

  function goTile(id) {
    var s = MH.store.state;
    if (id === 'live') { enterLive(); return; }
    if (id === 'channels') { s.activeGroup = '全部频道'; MH.app.showView('channels'); return; }
    if (id === 'favorites') { MH.app.showView('favorites'); return; }
    if (id === 'epg') { MH.app.showView('epg'); return; }
    if (id === 'search') { MH.app.showView('search'); return; }
    if (id === 'settings') { MH.app.showView('settings'); return; }
    if (id === 'about') { MH.app.showView('about'); return; }
    if (id === 'multiview') { MH.dom.toast('多屏同播还没迁移，当前版本暂不支持'); return; }
    if (id === 'push') { MH.dom.toast('推送还没迁移，当前版本暂不支持'); return; }
  }

  function bind(root) {
    var goEls = root.querySelectorAll('[data-go]');
    for (var j = 0; j < goEls.length; j++) {
      (function (el) {
        var go = el.getAttribute('data-go');
        el.addEventListener('click', function () {
          if (go === 'settings') MH.app.showView('settings');
          else if (go === 'favorites') MH.app.showView('favorites');
          else if (go === 'search') MH.app.showView('search');
          else if (go === 'channels') { MH.store.state.activeGroup = '全部频道'; MH.app.showView('channels'); }
          else if (go === 'epg') MH.app.showView('epg');
          else if (go === 'about') MH.app.showView('about');
        });
      })(goEls[j]);
    }
    var tiles = root.querySelectorAll('[data-tile]');
    for (var k = 0; k < tiles.length; k++) {
      (function (el) {
        el.addEventListener('click', function () { goTile(el.getAttribute('data-tile')); });
      })(tiles[k]);
    }
    var hero = root.querySelector('#dash-hero');
    if (hero) {
      hero.addEventListener('click', function (ev) {
        var dot = ev.target && ev.target.getAttribute ? ev.target.getAttribute('data-dot') : null;
        if (dot !== null && dot !== undefined) {
          heroIdx = parseInt(dot, 10) || 0;
          MH.app.renderCurrent('hero_continue');
          return;
        }
        var favs = favoriteChannels();
        if (favs.length) playById(favs[Math.min(heroIdx, favs.length - 1)].id);
        else enterLive();
      });
    }
    var rows = root.querySelectorAll('[data-ch-id]');
    for (var r = 0; r < rows.length; r++) {
      (function (el) {
        el.addEventListener('click', function () { playById(el.getAttribute('data-ch-id')); });
      })(rows[r]);
    }
  }

  function updateClock() {
    var now = new Date();
    var pad = function (n) { return n < 10 ? '0' + n : String(n); };
    var dEls = document.querySelectorAll('.js-date');
    var tEls = document.querySelectorAll('.js-time');
    var dText = MH.dom.fmtDate(now);
    var tText = pad(now.getHours()) + ':' + pad(now.getMinutes()) + ':' + pad(now.getSeconds());
    for (var i = 0; i < dEls.length; i++) dEls[i].textContent = dText;
    for (var j = 0; j < tEls.length; j++) tEls[j].textContent = tText;
  }

  function startClock() {
    if (clockTimer) clearInterval(clockTimer);
    updateClock();
    clockTimer = setInterval(updateClock, 1000);
  }

  function render(root) {
    root.innerHTML = '<div class="page dash-page">' + tvHtml() + mobileHtml() + '</div>';
    bind(root);
    startClock();
  }

  function cycleHero(delta) {
    var favs = favoriteChannels();
    if (favs.length < 2) return false;
    heroIdx = (heroIdx + delta + favs.length) % favs.length;
    MH.app.renderCurrent('hero_continue');
    return true;
  }

  MH.views = MH.views || {};
  MH.views.home = { render: render, cycleHero: cycleHero };
})(window.MH);