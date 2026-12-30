/* 收藏页：独立展示已收藏频道，可播放或取消收藏 */
window.MH = window.MH || {};

(function (MH) {
  var ico = function (name) { return MH.icons.svg(name); };

  function channelNo(ch) {
    var n = MH.store.state.channels.indexOf(ch) + 1;
    return n < 10 ? '0' + n : String(n);
  }

  function listHtml() {
    var s = MH.store.state;
    var list = s.channels.filter(function (c) { return s.favorites.indexOf(c.id) >= 0; });
    if (!list.length) {
      return '<div class="sub-empty">' + ico('star') +
        '<b>还没有收藏的频道</b>' +
        '<span>到「全部频道」选中频道，点右侧「收藏频道」即可加入这里。</span>' +
      '</div>';
    }
    return list.map(function (ch) {
      var gi = s.channels.indexOf(ch);
      return '<div class="fav-card" data-focus data-key="fav_card_' + MH.dom.esc(ch.id) + '" data-play="' + gi + '">' +
        '<div class="dash-thumb"><span>' + channelNo(ch) + '</span></div>' +
        '<div class="fav-info">' +
          '<div class="fav-name">' + MH.dom.esc(ch.name) + '</div>' +
          '<div class="fav-sub">' + MH.dom.esc((ch.group || '未分组') + ' · ' + (ch.epgNow || '暂无节目信息')) + '</div>' +
        '</div>' +
        '<div class="fav-op" data-focus data-key="fav_remove_' + MH.dom.esc(ch.id) + '" data-remove="' + MH.dom.esc(ch.id) + '">取消收藏</div>' +
      '</div>';
    }).join('');
  }

  function render(root) {
    var s = MH.store.state;
    var count = s.channels.filter(function (c) { return s.favorites.indexOf(c.id) >= 0; }).length;
    root.innerHTML = '<div class="page sub-page">' +
      '<div class="sub-top">' +
        '<div class="top-btn" data-focus data-key="fav_back" id="fav-back">← 返回</div>' +
        '<div class="sub-title">收藏</div>' +
        '<div class="sub-count">共 ' + count + ' 个频道 · 按 OK 播放</div>' +
      '</div>' +
      '<div class="sub-body scroll-list" id="fav-list">' + listHtml() + '</div>' +
    '</div>';

    root.querySelector('#fav-back').addEventListener('click', function () { MH.app.goBack(); });
    bindList(root);
  }

  function bindList(root) {
    var plays = root.querySelectorAll('[data-play]');
    for (var i = 0; i < plays.length; i++) {
      plays[i].addEventListener('click', function () {
        MH.player.playChannel(parseInt(this.getAttribute('data-play'), 10), 0);
      });
    }
    var removes = root.querySelectorAll('[data-remove]');
    for (var j = 0; j < removes.length; j++) {
      removes[j].addEventListener('click', function (ev) {
        ev.stopPropagation();
        var id = this.getAttribute('data-remove');
        MH.store.toggleFavorite(id);
        var box = document.getElementById('fav-list');
        if (box) { box.innerHTML = listHtml(); bindList(document); }
        MH.dom.toast('已取消收藏');
        MH.focus.focusFirst('fav_back');
      });
    }
  }

  MH.views = MH.views || {};
  MH.views.favorites = { render: render };
})(window.MH);