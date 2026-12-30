/* 关于页：版本与开源信息 */
window.MH = window.MH || {};

(function (MH) {
  function render(root) {
    var rows = [
      ['应用', '电视直播 Hybrid'],
      ['版本', '0.1.4'],
      ['浏览器内核', 'GeckoView 69（独立内核，不依赖系统 WebView）'],
      ['界面参考', 'mytv-android 原版首页与交互'],
      ['开源许可', 'AGPL-3.0；GeckoView 为 MPL-2.0'],
      ['软路由服务', 'mytv-router-agent（频道与节目单接口）'],
      ['项目仓库', '<a href="https://github.com/Caigoh/tv-live" target="_blank" rel="noopener">github.com/Caigoh/tv-live</a>'],
      ['本机数据', '设置、收藏、观看记录保存在电视应用目录，不上传、不写软路由']
    ];
    var html = rows.map(function (r) {
      return '<div class="info-row"><div class="info-k">' + r[0] + '</div><div class="info-v">' + r[1] + '</div></div>';
    }).join('');

    root.innerHTML = '<div class="page sub-page">' +
      '<div class="sub-top">' +
        '<div class="top-btn" data-focus data-key="about_back" id="about-back">← 返回</div>' +
        '<div class="sub-title">关于</div>' +
      '</div>' +
      '<div class="sub-body scroll-list">' +
        '<div class="info-card">' + html + '</div>' +
      '</div>' +
    '</div>';

    root.querySelector('#about-back').addEventListener('click', function () { MH.app.goBack(); });
  }

  MH.views = MH.views || {};
  MH.views.about = { render: render };
})(window.MH);