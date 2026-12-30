/* 经典三栏频道面板：左分组、中频道卡片、右频道详情/线路/节目单 */
window.MH = window.MH || {};

(function (MH) {
  var query = '';

  function globalIdxOf(ch) {
    return MH.store.state.channels.indexOf(ch);
  }

  function listHtml() {
    var s = MH.store.state;
    var list = MH.store.filteredChannels();
    var html = '';
    list.forEach(function (ch) {
      if (query && ch.name.toLowerCase().indexOf(query.toLowerCase()) < 0) return;
      var gi = globalIdxOf(ch);
      var num = (gi + 1) < 10 ? '0' + (gi + 1) : String(gi + 1);
      var isFav = s.favorites.indexOf(ch.id) >= 0;
      var isPlaying = s.playingIdx === gi;
      html += '<div class="ch-row" data-focus data-key="chrow_' + MH.dom.esc(ch.id) + '" data-ch="' + gi + '">' +
        '<span class="ch-num">' + num + '</span>' +
        '<div class="ch-row-main">' +
          '<div class="ch-row-name">' + MH.dom.esc(ch.name) + '</div>' +
          '<div class="epg-sub">' + (isPlaying ? '● 正在播放 · ' : '') + MH.dom.esc(ch.epgNow || '节目加载中') + '</div>' +
        '</div>' +
        '<span class="pill">' + (isFav ? '★' : ((ch.urls || []).length + '线')) + '</span>' +
      '</div>';
    });
    if (!html) html = '<div class="muted" style="padding:20px">未找到匹配频道</div>';
    return html;
  }

  function detailHtml(ch) {
    if (!ch) return '<div class="muted">请选择左侧频道</div>';
    var gi = globalIdxOf(ch);
    var isFav = MH.store.state.favorites.indexOf(ch.id) >= 0;
    var lines = '';
    for (var i = 0; i < Math.max(1, (ch.urls || []).length); i++) {
      var cls = (MH.store.state.playingIdx === gi && MH.store.state.lineIdx === i) ? 'line-btn is-selected' : 'line-btn';
      lines += '<div class="' + cls + '" data-focus data-key="line_' + i + '" data-line="' + i + '" style="border-color:transparent">线路 ' + (i + 1) + '</div>';
    }
    var epgRows = '';
    if (ch.demoEpg) {
      ch.demoEpg.forEach(function (item, idx) {
        epgRows += '<div class="epg-card">' +
          '<div class="epg-time">' + MH.dom.esc(item.time) + (idx === 0 ? ' · 正在播出' : '') + '</div>' +
          '<div class="epg-name">' + MH.dom.esc(item.title) + '</div>' +
          (idx === 0 ? '<div class="progress-track"><div class="progress-fill"></div></div>' : '') +
        '</div>';
      });
    } else {
      epgRows = '<div class="epg-card"><div class="epg-time">正在播出</div><div class="epg-name">' +
        MH.dom.esc(ch.epgNow || '获取节目单中…') + '</div></div>' +
        '<div class="epg-card"><div class="epg-time">接下来</div><div class="epg-name">' +
        MH.dom.esc(ch.epgNext || '暂无预告') + '</div></div>';
    }

    return '<div style="display:flex;align-items:center;gap:10px">' +
        '<span class="pill" style="background:rgba(255,107,107,0.15);color:#FF9B9B"><span class="dot live"></span> LIVE</span>' +
        '<span class="muted" style="font-size:14px">' + MH.dom.esc(ch.group || '') + '</span>' +
      '</div>' +
      '<div class="detail-title">' + MH.dom.esc(ch.name) + '</div>' +
      '<div style="margin-top:16px;font-size:15px;font-weight:600" class="muted">播放线路（点击指定线路直接开播）</div>' +
      '<div class="pill-group">' + lines + '</div>' +
      '<div style="display:flex;gap:12px;margin-bottom:14px;flex-wrap:wrap">' +
        '<div class="line-btn" data-focus data-key="fav_btn" data-fav="1" style="background:var(--primary-container);color:var(--primary)">' + (isFav ? '★ 取消收藏' : '☆ 收藏频道') + '</div>' +
        '<div class="line-btn" data-focus data-key="close_overlay" data-close="1" style="display:' + (MH.touch.isInOverlay() ? 'block' : 'none') + '">收起面板继续观看</div>' +
      '</div>' +
      '<div style="font-size:15px;font-weight:600" class="muted detail-epg-label">今日节目单</div>' +
      '<div class="detail-epg-list" style="margin-top:4px">' + epgRows + '</div>';
  }

  function render(root, opts) {
    var s = MH.store.state;
    var list = MH.store.filteredChannels();

    var groupsHtml = '<div class="col-title">频道分组</div>';
    s.groups.forEach(function (g) {
      var cnt = g === '全部频道' ? s.channels.length
          : (g === '收藏' ? s.favorites.length
          : s.channels.filter(function (c) { return (c.group || '其他') === g; }).length);
      var sel = s.activeGroup === g ? ' is-selected' : '';
      groupsHtml += '<div class="group-item' + sel + '" data-focus data-key="grp_' + MH.dom.esc(g) + '" data-gname="' + MH.dom.esc(g) + '">' +
        '<span>' + MH.dom.esc(g) + '</span><span class="count">' + cnt + '</span></div>';
    });

    root.innerHTML = '<div class="page' + (opts && opts.overlay ? ' panel-backdrop' : '') + '">' +
      '<div class="topbar channels-topbar">' +
        '<div class="channels-title-wrap">' +
          '<div class="top-btn" data-focus data-key="back_home" id="btn-back">' + ((opts && opts.overlay) ? '← 返回全屏' : '← 返回') + '</div>' +
          '<div class="brand-title channels-title">' + ((opts && opts.overlay) ? '正在直播 · 选择频道' : '全部频道') + '</div>' +
        '</div>' +
        '<div class="channels-tools">' +
          '<input id="ch-search" class="ch-search-input" type="text" placeholder="输入台名搜索…" value="' + MH.dom.esc(query) + '">' +
          '<div class="status-chip net-chip"><span class="dot ' + (s.connected ? '' : 'warn') + '"></span>' + MH.dom.esc(s.connected ? '内网源正常' : '示例预览') + '</div>' +
        '</div>' +
      '</div>' +
      '<div class="panel-body">' +
        '<div class="group-col scroll-list" id="group-col">' + groupsHtml + '</div>' +
        '<div class="ch-list-col">' +
          '<div class="col-title" id="ch-col-title">' + MH.dom.esc(s.activeGroup) + ' · 按 OK 立即开播</div>' +
          '<div class="scroll-list" id="ch-list" style="flex:1;min-height:0">' + listHtml() + '</div>' +
        '</div>' +
        '<div class="detail-col" id="detail-box">' + detailHtml(defaultDetailChannel(list)) + '</div>' +
      '</div>' +
    '</div>';

    bindEvents(root);
  }

  function defaultDetailChannel(list) {
    var s = MH.store.state;
    if (s.playingIdx >= 0 && s.channels[s.playingIdx] && list.indexOf(s.channels[s.playingIdx]) >= 0) {
      return s.channels[s.playingIdx];
    }
    return list[s.selectedIdx] || list[0] || null;
  }

  function refreshDetail(container, ch) {
    var box = container.querySelector('#detail-box');
    if (!box) return;
    box.innerHTML = detailHtml(ch);
    bindDetailButtons(box, ch);
  }

  function bindDetailButtons(box, ch) {
    var favBtn = box.querySelector('[data-fav]');
    if (favBtn) favBtn.addEventListener('click', function (ev) {
      ev.stopPropagation();
      MH.store.toggleFavorite(ch.id);
      refreshDetail(document, ch);
      MH.focus.focusFirst('fav_btn');
    });
    var closeBtn = box.querySelector('[data-close]');
    if (closeBtn) closeBtn.addEventListener('click', function (ev) {
      ev.stopPropagation();
      MH.app.closeOverlayToLive();
    });
    var lineBtns = box.querySelectorAll('[data-line]');
    for (var i = 0; i < lineBtns.length; i++) {
      lineBtns[i].addEventListener('click', function (ev) {
        ev.stopPropagation();
        var gi = globalIdxOf(ch);
        MH.player.playChannel(gi, parseInt(this.getAttribute('data-line'), 10));
      });
    }
  }

  function bindEvents(root) {
    var back = root.querySelector('#btn-back');
    back.addEventListener('click', function () { MH.app.goBack(); });

    var search = root.querySelector('#ch-search');
    search.addEventListener('input', function () {
      query = this.value || '';
      var listEl = root.querySelector('#ch-list');
      listEl.innerHTML = listHtml();
      bindChannelRows(root);
    });

    var grps = root.querySelectorAll('[data-gname]');
    for (var i = 0; i < grps.length; i++) {
      grps[i].addEventListener('click', function () {
        MH.store.state.activeGroup = this.getAttribute('data-gname');
        MH.store.state.selectedIdx = 0;
        MH.app.renderCurrent('grp_' + MH.store.state.activeGroup);
      });
    }
    bindChannelRows(root);
    bindDetailButtons(root, defaultDetailChannel(MH.store.filteredChannels()));
  }

  function bindChannelRows(root) {
    var rows = root.querySelectorAll('#ch-list [data-ch]');
    for (var i = 0; i < rows.length; i++) {
      rows[i].addEventListener('click', function () {
        var gi = parseInt(this.getAttribute('data-ch'), 10);
        var all = MH.store.filteredChannels();
        for (var j = 0; j < all.length; j++) {
          if (all[j].id === MH.store.state.channels[gi].id) { MH.store.state.selectedIdx = j; break; }
        }
        MH.player.playChannel(gi, 0);
      });
    }
  }

  // 焦点切换回调（只注册一次全局）：高亮到频道行即刷新右栏详情，不依赖 div.focus() 的 focusin
  MH.focus.onFocusChange(function (el) {
    if (!el || !document.getElementById('detail-box')) return;
    if (el.classList && el.classList.contains('ch-row') && el.hasAttribute('data-ch')) {
      var gi = parseInt(el.getAttribute('data-ch'), 10);
      if (MH.store.state.channels[gi]) refreshDetail(document, MH.store.state.channels[gi]);
    }
  });

  MH.views = MH.views || {};
  MH.views.channels = { render: render };
})(window.MH);
