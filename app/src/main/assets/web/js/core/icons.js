/* 线性图标集合（24x24 视图框，currentColor 继承文字颜色） */
window.MH = window.MH || {};

(function (MH) {
  var PATHS = {
    live: '<rect x="2.5" y="4.5" width="19" height="13" rx="2"/><path d="M8 21h8M12 17.5V21"/><path d="M10 8.2v5.1l4.6-2.55z" fill="currentColor" stroke="none"/>',
    channels: '<rect x="3" y="3" width="7.5" height="7.5" rx="1.6"/><rect x="13.5" y="3" width="7.5" height="7.5" rx="1.6"/><rect x="3" y="13.5" width="7.5" height="7.5" rx="1.6"/><rect x="13.5" y="13.5" width="7.5" height="7.5" rx="1.6"/>',
    star: '<path d="M12 3l2.7 5.5 6 .9-4.35 4.25 1.03 6L12 16.8l-5.38 2.85 1.03-6L3.3 9.4l6-.9z"/>',
    epg: '<rect x="3" y="4.5" width="18" height="16" rx="2"/><path d="M8 2.5v4M16 2.5v4M3 10h18"/><path d="M8 14h3M8 17.2h6"/>',
    search: '<circle cx="11" cy="11" r="7"/><path d="M20.5 20.5L16.2 16.2"/>',
    settings: '<circle cx="12" cy="12" r="3.2"/><path d="M19.1 14.6a1.6 1.6 0 00.32 1.77l.06.06a1.95 1.95 0 11-2.76 2.76l-.06-.06a1.6 1.6 0 00-1.77-.32 1.6 1.6 0 00-.97 1.47V21a1.95 1.95 0 11-3.9 0v-.1a1.6 1.6 0 00-1.04-1.46 1.6 1.6 0 00-1.77.32l-.06.06a1.95 1.95 0 11-2.76-2.76l.06-.06a1.6 1.6 0 00.32-1.77 1.6 1.6 0 00-1.47-.97H3a1.95 1.95 0 110-3.9h.1a1.6 1.6 0 001.46-1.04 1.6 1.6 0 00-.32-1.77l-.06-.06a1.95 1.95 0 112.76-2.76l.06.06a1.6 1.6 0 001.77.32h.08a1.6 1.6 0 00.96-1.47V3a1.95 1.95 0 113.9 0v.1a1.6 1.6 0 00.97 1.47 1.6 1.6 0 001.77-.32l.06-.06a1.95 1.95 0 112.76 2.76l-.06.06a1.6 1.6 0 00-.32 1.77v.08a1.6 1.6 0 001.47.96H21a1.95 1.95 0 110 3.9h-.1a1.6 1.6 0 00-1.47.97z"/>',
    multi: '<rect x="2.5" y="4" width="10" height="7.5" rx="1.4"/><rect x="14" y="4" width="7.5" height="7.5" rx="1.4"/><rect x="2.5" y="13.5" width="10" height="7.5" rx="1.4"/><rect x="14" y="13.5" width="7.5" height="7.5" rx="1.4"/>',
    push: '<path d="M12 15.5V3.5M7.5 8L12 3.5 16.5 8"/><path d="M4 14.5v4A2 2 0 006 20.5h12a2 2 0 002-2v-4"/>',
    info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5.5M12 7.7h.01"/>',
    play: '<path d="M7.5 4.8v14.4L19.5 12z" fill="currentColor" stroke="none"/>',
    swap: '<path d="M4 8h15M15.5 4.5L19 8l-3.5 3.5"/><path d="M20 16H5M8.5 12.5L5 16l3.5 3.5"/>',
    chevronDown: '<path d="M6 9l6 6 6-6"/>',
    chevronLeft: '<path d="M15 5l-7 7 7 7"/>',
    chevronRight: '<path d="M9 5l7 7-7 7"/>',
    refresh: '<path d="M20 11a8 8 0 10-2.34 5.66"/><path d="M20 4.5V11h-6.5"/>',
    tv: '<rect x="2.5" y="4.5" width="19" height="13" rx="2"/><path d="M8 21h8M12 17.5V21"/>'
  };

  function svg(name, cls) {
    var body = PATHS[name] || '';
    return '<svg class="ic' + (cls ? ' ' + cls : '') + '" viewBox="0 0 24 24" fill="none" stroke="currentColor" ' +
      'stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + body + '</svg>';
  }

  MH.icons = { svg: svg };
})(window.MH);