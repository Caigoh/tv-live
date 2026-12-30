/* 节目单（EPG）网格视图 */
window.MH = window.MH || {};

(function (MH) {
  function render(root) {
    var s = MH.store.state;
    var rows = '';
    s.channels.slice(0, 30).forEach(function (ch, i) {
      var gi = MH.store.state.channels.indexOf(ch);
      var e0 = (ch.demoEpg && ch.demoEpg[0]) ? (ch.demoEpg[0].time + '　' + ch.demoEpg[0].title) : ('正在播出　' + (ch.epgNow || '直播中'));
      var e1 = (ch.demoEpg && ch.demoEpg[1]) ? (ch.demoEpg[1].time + '　' + ch.demoEpg[1].title) : ('稍后播出　' + (ch.epgNext || ''));
      var e2 = (ch.demoEpg && ch.demoEpg[2]) ? (ch.demoEpg[2].time + '　' + ch.demoEpg[2].title) : '';
      rows += '<div class="epg-row" data-focus data-key="epg_' + i + '" data-ch="' + gi + '" style="border-radius:14px;padding:14px 16px;border-bottom:1px solid transparent">' +
        '<div><div class="ch-name" style="font-size:18px">' + MH.dom.esc(ch.name) + '</div><div class="epg-sub">' + MH.dom.esc(ch.group) + '</div></div>' +
        '<div style="display:flex;flex-direction:column;gap:5px;font-size:15px">' +
          '<span style="color:var(--primary);font-weight:600">' + MH.dom.esc(e0) + '</span>' +
          '<span class="on-background" style="color:var(--on-background)">' + MH.dom.esc(e1) + '</span>' +
          (e2 ? '<span class="dim">' + MH.dom.esc(e2) + '</span>' : '') +
        '</div>' +
      '</div>';
    });

    root.innerHTML = '<div class="page">' +
      '<div class="topbar">' +
        '<div style="display:flex;align-items:center;gap:16px">' +
          '<div class="top-btn" data-focus data-key="epg_back" id="epg-back">← 返回</div>' +
          '<div class="brand-title" style="font-size:26px">节目单</div>' +
        '</div>' +
        '<span class="pill">选中任意行按 OK 直接播放该频道</span>' +
      '</div>' +
      '<div class="epg-grid-wrap scroll-list">' + rows + '</div>' +
    '</div>';

    root.querySelector('#epg-back').addEventListener('click', function () { MH.app.goBack(); });
    var els = root.querySelectorAll('[data-ch]');
    for (var k = 0; k < els.length; k++) {
      els[k].addEventListener('click', function () {
        MH.player.playChannel(parseInt(this.getAttribute('data-ch'), 10), 0);
      });
    }
  }

  MH.views = MH.views || {};
  MH.views.epg = { render: render };
})(window.MH);
