/* 设置页：开机开关（开机通道 + 自启）、软路由播放源、本地配置读写 */
window.MH = window.MH || {};

(function (MH) {
  var bootBusy = false;

  function boolText(v) { return v ? '已开启' : '已关闭'; }

  function bootDesc(st, b) {
    var native = MH.bridge.isNative;
    var orig = b.originalLabel || '原开机通道';
    var hd = b.hdChannel || '地面数字（高清）';
    if (st.bootAutoStart) {
      return '已开启：开机通道「' + hd + '」+ 自动启动本应用（下次开机生效）';
    }
    var base = '开启后：原生开机通道改为「' + hd + '」并自动进入本应用；关闭即恢复「' + orig + '」（下次开机生效）';
    if (native && b && b.root === false) {
      return base + ' · 未检测到 root，仅控制开机自启';
    }
    return base;
  }

  function render(root) {
    var s = MH.store.state;
    var st = s.settings;
    var b = s.boot || {};
    var decodeLabel = st.decodeMode === 'router' ? '软路由转流优先（适合高码率源）' : '本机硬解优先（默认推荐）';
    var bootValue = bootBusy ? (st.bootAutoStart ? '正在开启…' : '正在恢复…') : boolText(st.bootAutoStart);
    var sourceState = s.connected
      ? ('已连接 · ' + s.channels.length + ' 个频道')
      : (MH.bridge.isNative ? '未连上软路由（显示示例）' : '本地预览');

    root.innerHTML = '<div class="page">' +
      '<div class="topbar">' +
        '<div style="display:flex;align-items:center;gap:16px">' +
          '<div class="top-btn" data-focus data-key="set_back" id="set-back">← 返回</div>' +
          '<div class="brand-title" style="font-size:26px">设置</div>' +
        '</div>' +
        '<span class="pill">数据保存在本机 · 播放源来自软路由</span>' +
      '</div>' +
      '<div class="epg-grid-wrap scroll-list" style="max-width:1100px;width:calc(100% - 80px);align-self:center">' +

        '<div class="setting-row" data-focus data-key="sw_boot" data-sw="bootAutoStart" id="sw-boot-iptv">' +
          '<div><div class="setting-label">开机直接进 IPTV（高清）</div>' +
          '<div class="setting-desc">' + MH.dom.esc(bootDesc(st, b)) + '</div></div>' +
          '<div class="setting-value" id="boot-switch-val">' + bootValue + '</div>' +
        '</div>' +

        '<div class="setting-row" style="display:block">' +
          '<div class="setting-label">播放源 · 软路由每天自动更新</div>' +
          '<div class="setting-desc">播放单从软路由拉取；软路由每天 06:00 / 18:00 自动更新，本应用启动时与每 30 分钟自动同步。当前：' + MH.dom.esc(sourceState) + '</div>' +
        '</div>' +

        '<div class="setting-row" style="display:block">' +
          '<div class="setting-label">软路由辅助服务地址</div>' +
          '<div class="setting-desc">填写软路由上 mytv-router-agent 的访问地址（用于聚合频道、EPG 与脚本源执行）</div>' +
          '<div style="display:flex;gap:12px;margin-top:12px;flex-wrap:wrap">' +
            '<input id="router-url-input" type="text" value="' + MH.dom.esc(st.routerBaseUrl) + '" style="flex:1;min-width:220px;background:rgba(10,13,15,0.42);color:var(--on-background);border:1px solid rgba(255,255,255,0.14);border-radius:12px;padding:12px 16px;font-size:16px">' +
            '<div class="line-btn" data-focus data-key="save_router" id="btn-save-router" style="padding:12px 22px">保存并重连</div>' +
          '</div>' +
        '</div>' +

        '<div class="setting-row" data-focus data-key="btn_refresh" id="btn-refresh-src">' +
          '<div><div class="setting-label">立即刷新频道源</div><div class="setting-desc">当前状态：' + MH.dom.esc(s.statusText) + '</div></div>' +
          '<div class="setting-value">点击刷新</div>' +
        '</div>' +

        '<div class="setting-row" data-focus data-key="sw_autoplay" data-sw="autoPlayLast">' +
          '<div><div class="setting-label">启动后自动播放上次频道</div><div class="setting-desc">打开应用直接恢复上一次观看的频道</div></div>' +
          '<div class="setting-value">' + boolText(st.autoPlayLast) + '</div>' +
        '</div>' +

        '<div class="setting-row" data-focus data-key="sw_decode" data-sw="decodeMode">' +
          '<div><div class="setting-label">解码策略</div><div class="setting-desc">本机支持硬解时直接用电视解码，特殊编码可走软路由 ffmpeg 转流</div></div>' +
          '<div class="setting-value">' + decodeLabel + '</div>' +
        '</div>' +

        '<div style="padding:18px 8px 32px 8px" class="dim">' +
          '<div style="font-size:15px;color:var(--on-surface-variant);margin-bottom:6px">关于电视直播 Hybrid</div>' +
          '<div style="font-size:13px;line-height:1.7">版本 0.1.4 · 独立内核 GeckoView 69 (MPL-2.0) · 开源许可 AGPL-3.0<br>' +
          '非官方第三方衍生适配项目。视觉参数参考 mytv-android (Dark 主题)，<br>支持遥控器、键盘与触屏手势多端操控。</div>' +
        '</div>' +
      '</div>' +
    '</div>';

    root.querySelector('#set-back').addEventListener('click', function () { MH.app.goBack(); });

    root.querySelector('#btn-save-router').addEventListener('click', function () {
      var val = root.querySelector('#router-url-input').value.trim().replace(/\/+$/, '');
      if (val && val.indexOf('http://') !== 0 && val.indexOf('https://') !== 0) {
        val = 'http://' + val;
      }
      st.routerBaseUrl = val || st.routerBaseUrl;
      MH.store.saveSettings().then(function () {
        return MH.store.refreshChannels();
      }).then(function () {
        MH.dom.toast('已保存 · ' + MH.store.state.statusText);
        MH.app.renderCurrent('save_router');
      });
    });

    var bootRow = root.querySelector('#sw-boot-iptv');
    if (bootRow) {
      bootRow.addEventListener('click', function () {
        if (bootBusy) return;
        bootBusy = true;
        var target = !st.bootAutoStart;
        var valEl = root.querySelector('#boot-switch-val');
        if (valEl) valEl.textContent = target ? '正在开启…' : '正在恢复…';
        MH.store.setBootIptv(target).then(function (res) {
          bootBusy = false;
          var label = target ? '已开启：下次开机直进 IPTV（高清）' : ('已关闭：已恢复「' + ((res && res.originalLabel) || '原开机通道') + '」');
          MH.dom.toast(label);
          MH.app.renderCurrent('sw_boot');
        }).catch(function (err) {
          bootBusy = false;
          MH.dom.toast('切换失败：' + (err && err.message ? err.message : err));
          MH.store.loadBootStatus().catch(function () {}).then(function () {
            MH.app.renderCurrent('sw_boot');
          });
        });
      });
    }

    var sws = root.querySelectorAll('[data-sw]');
    for (var i = 0; i < sws.length; i++) {
      var swKey = sws[i].getAttribute('data-sw');
      if (swKey === 'bootAutoStart') continue;
      sws[i].addEventListener('click', function () {
        var key = this.getAttribute('data-sw');
        if (key === 'decodeMode') st.decodeMode = (st.decodeMode === 'router' ? 'auto' : 'router');
        else st[key] = !st[key];
        MH.store.saveSettings();
        MH.app.renderCurrent(this.getAttribute('data-key'));
      });
    }
    root.querySelector('#btn-refresh-src').addEventListener('click', function () {
      MH.dom.toast('正在从软路由拉取频道…');
      MH.store.refreshChannels().then(function () {
        MH.dom.toast(MH.store.state.statusText);
        MH.app.renderCurrent('btn_refresh');
      });
    });
  }

  MH.views = MH.views || {};
  MH.views.settings = { render: render };
})(window.MH);
