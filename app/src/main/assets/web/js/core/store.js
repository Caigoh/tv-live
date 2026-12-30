/* 全局状态仓库：管理频道数据、当前选中、收藏、设置与持久化 */
window.MH = window.MH || {};

(function (MH) {
  var state = {
    view: 'home',
    channels: [],
    groups: ['全部频道'],
    activeGroup: '全部频道',
    selectedIdx: 0,       // 频道列表中高亮位置（相对于 filteredChannels）
    playingIdx: -1,       // 正在播放的频道索引（相对全部 channels）
    lineIdx: 0,
    favorites: [],
    history: [],
    settings: {
      routerBaseUrl: 'http://192.168.2.1:21088',
      bootAutoStart: false,
      autoPlayLast: true,
      decodeMode: 'auto'
    },
    connected: false,
    statusText: '正在连接软路由…',
    lastError: '',
    lastFetchAt: 0,
    boot: {
      root: false,
      supported: false,
      nativeChannelWritable: false,
      bootIptv: false,
      originalLabel: '原设置',
      currentChannel: '原设置',
      hdChannel: '地面数字（高清）',
      message: ''
    }
  };

  function groupsFrom(list) {
    var seen = ['全部频道'];
    list.forEach(function (c) {
      var g = c.group || '其他';
      if (seen.indexOf(g) < 0) seen.push(g);
    });
    if (seen.indexOf('收藏') < 0) seen.push('收藏');
    return seen;
  }

  function filteredChannels() {
    if (state.activeGroup === '全部频道') return state.channels;
    if (state.activeGroup === '收藏') {
      return state.channels.filter(function (c) { return state.favorites.indexOf(c.id) >= 0; });
    }
    return state.channels.filter(function (c) { return (c.group || '其他') === state.activeGroup; });
  }

  function init() {
    return MH.bridge.invoke('getState', {}).then(function (s) {
      if (s && s.settings) {
        for (var k in s.settings) state.settings[k] = s.settings[k];
      }
      if (s && s.favorites) state.favorites = s.favorites;
      if (s && s.history) state.history = s.history;
    }).catch(function () {}).then(function () {
      return loadBootStatus().catch(function () {});
    }).then(function () {
      return refreshChannels();
    });
  }

  function loadBootStatus() {
    return MH.bridge.invoke('bootStatus', {}).then(function (b) {
      if (b && typeof b === 'object') {
        state.boot = b;
        state.settings.bootAutoStart = !!b.bootIptv;
      }
      return b;
    });
  }

  function setBootIptv(enabled) {
    return MH.bridge.invoke('setBootIptv', { enabled: !!enabled, setHdChannel: true }).then(function (b) {
      if (b && typeof b === 'object') {
        state.boot = b;
        state.settings.bootAutoStart = !!b.bootIptv;
      }
      return b;
    });
  }

  function refreshChannels() {
    return MH.bridge.invoke('fetchRouter', {
      routerBaseUrl: state.settings.routerBaseUrl,
      path: '/api/channels'
    }).then(function (raw) {
      var data = typeof raw === 'string' ? JSON.parse(raw) : raw;
      var arr = Array.isArray(data) ? data : (data && data.channels);
      if (arr && arr.length > 0) {
        state.channels = arr;
        state.connected = true;
        state.statusText = '软路由源已连接 · ' + arr.length + ' 个频道';
        state.lastError = '';
        state.lastFetchAt = Date.now();
        state.groups = groupsFrom(arr);
        if (state.selectedIdx >= filteredChannels().length) state.selectedIdx = 0;
        return true;
      }
      throw new Error('软路由返回空频道列表');
    }).catch(function (err) {
      state.channels = MH.mock.channels();
      state.connected = false;
      state.statusText = MH.bridge.isNative ? '未连上软路由 · 显示示例频道' : '本地预览 · 示例频道';
      state.lastError = err && err.message ? err.message : String(err);
      state.groups = groupsFrom(state.channels);
      return false;
    });
  }

  function saveSettings() {
    MH.bridge.saveBrowserLocal('settings', state.settings);
    return MH.bridge.invoke('saveSettings', state.settings);
  }

  function toggleFavorite(chId) {
    var i = state.favorites.indexOf(chId);
    if (i >= 0) state.favorites.splice(i, 1);
    else state.favorites.push(chId);
    MH.bridge.saveBrowserLocal('favorites', state.favorites);
    MH.bridge.invoke('saveLocalData', { key: 'favorites', value: state.favorites });
  }

  function recordHistory(chId) {
    state.history = state.history.filter(function (id) { return id !== chId; });
    state.history.unshift(chId);
    if (state.history.length > 30) state.history.length = 30;
    MH.bridge.saveBrowserLocal('history', state.history);
    MH.bridge.invoke('saveLocalData', { key: 'history', value: state.history });
  }

  MH.store = {
    state: state,
    init: init,
    refreshChannels: refreshChannels,
    loadBootStatus: loadBootStatus,
    setBootIptv: setBootIptv,
    filteredChannels: filteredChannels,
    saveSettings: saveSettings,
    toggleFavorite: toggleFavorite,
    recordHistory: recordHistory
  };
})(window.MH);
