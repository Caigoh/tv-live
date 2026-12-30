/* 遥控器空间焦点导航：基于元素屏幕坐标找最近邻，自动滚动可见 */
window.MH = window.MH || {};

(function (MH) {
  var current = null;
  var changeListeners = [];

  function isVisible(el) {
    return el && el.getClientRects().length > 0;
  }

  function items() {
    var all = document.querySelectorAll('[data-focus]');
    var list = [];
    for (var i = 0; i < all.length; i++) {
      if (isVisible(all[i])) list.push(all[i]);
    }
    return list;
  }

  function ensureVisible(el) {
    var p = el.parentElement;
    while (p) {
      var style = window.getComputedStyle(p);
      var oy = style.overflowY;
      var ox = style.overflowX;
      if (oy === 'auto' || oy === 'scroll') {
        var r = el.getBoundingClientRect();
        var pr = p.getBoundingClientRect();
        if (r.bottom > pr.bottom - 10) p.scrollTop += (r.bottom - pr.bottom + 16);
        else if (r.top < pr.top + 10) p.scrollTop -= (pr.top - r.top + 16);
      }
      if (ox === 'auto' || ox === 'scroll') {
        var rx = el.getBoundingClientRect();
        var px = p.getBoundingClientRect();
        if (rx.right > px.right - 10) p.scrollLeft += (rx.right - px.right + 24);
        else if (rx.left < px.left + 10) p.scrollLeft -= (px.left - rx.left + 24);
      }
      p = p.parentElement;
    }
  }

  function set(el, doScroll) {
    if (!el || !isVisible(el)) return false;
    if (el.getAttribute('tabindex') === null) el.setAttribute('tabindex', '-1');
    if (current) current.classList.remove('is-focused');
    current = el;
    current.classList.add('is-focused');
    try { el.focus({ preventScroll: true }); } catch (e) {}
    if (doScroll !== false) ensureVisible(el);
    for (var i = 0; i < changeListeners.length; i++) {
      try { changeListeners[i](current); } catch (e) {}
    }
    return true;
  }

  function onFocusChange(fn) {
    changeListeners.push(fn);
  }

  function focusFirst(selectorOrFirst) {
    var list = items();
    if (!list.length) return;
    var target = null;
    if (selectorOrFirst) {
      for (var i = 0; i < list.length; i++) {
        if (list[i].getAttribute('data-key') === selectorOrFirst) { target = list[i]; break; }
      }
    }
    if (!target) target = list[0];
    set(target);
  }

  function move(dir) {
    var list = items();
    if (!list.length) return;
    if (!current || list.indexOf(current) < 0) {
      set(list[0]);
      return;
    }
    var r = current.getBoundingClientRect();
    var cx = r.left + r.width / 2;
    var cy = r.top + r.height / 2;
    var best = null;
    var bestScore = Infinity;

    for (var i = 0; i < list.length; i++) {
      var el = list[i];
      if (el === current) continue;
      var b = el.getBoundingClientRect();
      var dx = (b.left + b.width / 2) - cx;
      var dy = (b.top + b.height / 2) - cy;
      var score = -1;
      if (dir === 'left' && dx < -12) score = -dx + Math.abs(dy) * 2.4;
      else if (dir === 'right' && dx > 12) score = dx + Math.abs(dy) * 2.4;
      else if (dir === 'up' && dy < -12) score = -dy + Math.abs(dx) * 2.4;
      else if (dir === 'down' && dy > 12) score = dy + Math.abs(dx) * 2.4;
      if (score >= 0 && score < bestScore) {
        bestScore = score;
        best = el;
      }
    }
    if (best) set(best);
  }

  function activate() {
    if (current && isVisible(current)) {
      current.click();
      return true;
    }
    return false;
  }

  document.addEventListener('focusin', function (e) {
    var t = e.target;
    if (t && t.hasAttribute && t.hasAttribute('data-focus')) {
      if (current && current !== t) current.classList.remove('is-focused');
      current = t;
      current.classList.add('is-focused');
    }
  });

  MH.focus = {
    set: set, move: move, activate: activate, focusFirst: focusFirst, onFocusChange: onFocusChange,
    currentEl: function () { return current; }
  };
})(window.MH);
