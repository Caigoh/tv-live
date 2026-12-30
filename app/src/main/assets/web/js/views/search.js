/* 搜索页：按频道名 / 分组 / 当前节目过滤，点选直接播放 */
window.MH = window.MH || {};

(function (MH) {
  var query = '';
  var ico = function (name) { return MH.icons.svg(name); };

  function channelNo(ch) {
    var n = MH.store.state.channels.indexOf(ch) + 1;
    return n < 10 ? '0' + n : String(n);
  }

  function matches(ch) {
    if (!query) return true;
    var q = query.toLowerCase();
    return (ch.name || '').toLowerCase().indexOf(q) >= 0 ||
      (ch.group || '').toLowerCase().indexOf(q) >= 0 ||
      (ch.epgNow || '').toLowerCase().indexOf(q) >= 0;
  }

  function resultsHtml() {
    var s = MH.store.state;
    var list = s.channels.filter(matches);
    if (!list.length) {
      return '<div class="sub-empty">' + ico('search') + '<b>没有找到匹配频道</b><span>换个关键词试试，支持频道名、分组和节目名。</span></div>';
    }
    return list.map(function (ch) {
      var gi = s.channels.indexOf(ch);
      return '<div class="search-row" data-focus data-key="sr_' + MH.dom.esc(ch.id) + '" data-play="' + gi + '">' +
        '<div class="dash-thumb"><span>' + channelNo(ch) + '</span></div>' +
        '<div class="search-info">' +
          '<div class="search-name">' + MH.dom.esc(ch.name) + '</div>' +
          '<div class="search-sub">' + MH.dom.esc((ch.group || '未分组') + ' · ' + (ch.epgNow || '暂无节目信息')) + '</div>' +
        '</div>' +
      '</div>';
    }).join('');
  }

  function render(root) {
    root.innerHTML = '<div class="page sub-page">' +
      '<div class="sub-top">' +
        '<div class="top-btn" data-focus data-key="search_back" id="search-back">← 返回</div>' +
        '<div class="search-box">' + ico('search') +
          '<input id="search-input" type="search" placeholder="输入频道名或节目名" value="' + MH.dom.esc(query) + '">' +
        '</div>' +
      '</div>' +
      '<div class="sub-body scroll-list" id="search-results">' + resultsHtml() + '</div>' +
    '</div>';

    root.querySelector('#search-back').addEventListener('click', function () { MH.app.goBack(); });
    var input = root.querySelector('#search-input');
    input.addEventListener('input', function () {
      query = this.value || '';
      var box = document.getElementById('search-results');
      if (box) { box.innerHTML = resultsHtml(); bindResults(root); }
    });
    bindResults(root);
  }

  function bindResults(root) {
    var rows = root.querySelectorAll('#search-results [data-play]');
    for (var i = 0; i < rows.length; i++) {
      rows[i].addEventListener('click', function () {
        MH.player.playChannel(parseInt(this.getAttribute('data-play'), 10), 0);
      });
    }
  }

  MH.views = MH.views || {};
  MH.views.search = { render: render };
})(window.MH);