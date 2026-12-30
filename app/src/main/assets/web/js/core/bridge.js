/* JS <-> Android 原生桥封装。
   原生环境（GeckoView 内通过本机回环 HTTP 加载）直接 fetch('/api/invoke') 与轮询 /api/events；
   纯浏览器预览时自动走内置 Mock，不报错。 */
window.MH = window.MH || {};

(function (MH) {
  var isNative = /[?&]platform=native/.test(location.search) ||
      window.navigator.userAgent.indexOf('Gecko/') >= 0;
  var useHttpBridge = isNative && location.protocol === 'http:';
  var listeners = {};
  var lastEventId = 0;

  function emit(event, detail) {
    var list = listeners[event] || [];
    list.forEach(function (fn) {
      try { fn(detail); } catch (e) {}
    });
  }

  function on(event, fn) {
    if (!listeners[event]) listeners[event] = [];
    listeners[event].push(fn);
  }

  function httpInvoke(action, payloadObj) {
    return fetch('/api/invoke', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ action: action, payload: payloadObj || {} })
    }).then(function (resp) {
      return resp.json();
    }).then(function (data) {
      if (!data || !data.ok) {
        throw new Error((data && data.error) || ('原生调用失败: ' + action));
      }
      return data.result;
    });
  }

  function invoke(action, payloadObj) {
    if (!isNative) {
      return mockInvoke(action, payloadObj || {});
    }
    if (useHttpBridge) {
      return httpInvoke(action, payloadObj || {});
    }
    // 兜底：旧版虚拟主机通道（仅当页面不是由回环 HTTP 提供时使用）
    return legacyInvoke(action, payloadObj || {});
  }

  function legacyInvoke(action, payloadObj) {
    var payload = JSON.stringify(payloadObj || {});
    return new Promise(function (res, rej) {
      var id = 'r' + Date.now() + '_' + Math.floor(Math.random() * 10000);
      window.MHBridge._pending = window.MHBridge._pending || {};
      window.MHBridge._pending[id] = { resolve: res, reject: rej };
      var iframe = document.createElement('iframe');
      iframe.style.display = 'none';
      iframe.src = 'http://mytvhybrid.local/invoke?reqId=' + encodeURIComponent(id) +
          '&action=' + encodeURIComponent(action) +
          '&payload=' + encodeURIComponent(payload);
      document.body.appendChild(iframe);
      setTimeout(function () { if (iframe.parentNode) iframe.parentNode.removeChild(iframe); }, 1000);
      setTimeout(function () {
        var p = window.MHBridge._pending[id];
        if (p) { delete window.MHBridge._pending[id]; rej(new Error('原生桥调用超时: ' + action)); }
      }, 8000);
    });
  }

  function pollEvents() {
    fetch('/api/events?since=' + lastEventId).then(function (r) { return r.json(); }).then(function (data) {
      if (!data || !data.ok) return;
      if (typeof data.next === 'number' && data.next >= lastEventId) lastEventId = data.next;
      var list = data.events || [];
      for (var i = 0; i < list.length; i++) {
        emit(list[i].event, list[i].detail);
      }
    }).catch(function () {});
  }

  function mockStatus(settings) {
    return {
      root: true,
      supported: true,
      nativeChannelWritable: true,
      bootIptv: !!settings.bootAutoStart,
      originalLabel: '模拟电视',
      currentChannel: settings.bootAutoStart ? '地面数字' : '模拟电视',
      hdChannel: '地面数字（高清）',
      message: '预览模式：开启后开机通道改为「地面数字（高清）」并自动进入本应用；关闭恢复为「模拟电视」'
    };
  }

  function mockInvoke(action, payload) {
    if (action === 'getState') {
      var raw = {};
      try { raw = JSON.parse(localStorage.getItem('mh_store') || '{}'); } catch (e) {}
      var settings = raw.settings || {
        routerBaseUrl: 'http://192.168.2.1:21088',
        bootAutoStart: false,
        autoPlayLast: true,
        decodeMode: 'auto'
      };
      return Promise.resolve({
        settings: settings,
        favorites: raw.favorites || ['demo_1', 'demo_5', 'demo_16'],
        history: raw.history || ['demo_1', 'demo_5', 'demo_16', 'demo_7']
      });
    }
    if (action === 'fetchRouter') {
      return Promise.reject(new Error('当前为浏览器预览模式（未连接软路由）'));
    }
    if (action === 'bootStatus') {
      var raw2 = {};
      try { raw2 = JSON.parse(localStorage.getItem('mh_store') || '{}'); } catch (e) {}
      return Promise.resolve(mockStatus(raw2.settings || {}));
    }
    if (action === 'setBootIptv') {
      var st = { bootAutoStart: !!payload.enabled };
      var status = mockStatus(st);
      status.applied = true;
      return Promise.resolve(status);
    }
    if (action === 'play' || action === 'stopPlayer' || action === 'showWebUi') {
      return Promise.resolve({ ok: true, mock: true });
    }
    return Promise.resolve({ ok: true });
  }

  function saveBrowserLocal(key, value) {
    if (isNative) return;
    try {
      var raw = JSON.parse(localStorage.getItem('mh_store') || '{}');
      raw[key] = value;
      localStorage.setItem('mh_store', JSON.stringify(raw));
    } catch (e) {}
  }

  window.MHBridge = {
    _pending: {},
    resolve: function (reqId, result, error) {
      var p = window.MHBridge._pending && window.MHBridge._pending[reqId];
      if (!p) return;
      delete window.MHBridge._pending[reqId];
      if (error) p.reject(new Error(error));
      else p.resolve(result);
    },
    emit: emit
  };
  MH.bridge = { isNative: isNative, invoke: invoke, on: on, saveBrowserLocal: saveBrowserLocal };

  if (useHttpBridge) {
    setInterval(pollEvents, 350);
  }
})(window.MH);
