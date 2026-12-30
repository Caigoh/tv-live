/* 触屏手势映射：严格对齐原版官方说明
   上下滑动：切换频道；左右滑动：切换线路
   单击：频道选择；双击或长按：进入设置；手机顶部另加可见返回/菜单按钮 */
window.MH = window.MH || {};

(function (MH) {
  var x0 = 0, y0 = 0, t0 = 0;
  var lastTap = 0;
  var longPressed = false;
  var longTimer = null;
  var inOverlay = false;

  document.addEventListener('touchstart', function (e) {
    if (!e.touches || e.touches.length !== 1) return;
    var t = e.touches[0];
    x0 = t.clientX; y0 = t.clientY; t0 = Date.now();
    longPressed = false;
    if (longTimer) clearTimeout(longTimer);
    if (MH.player.isLiveMode() && !inOverlay) {
      longTimer = setTimeout(function () {
        longPressed = true;
        MH.player.showLiveInfo();
        MH.app.openChannelOverlay();
      }, 600);
    }
  }, { passive: true });

  document.addEventListener('touchend', function (e) {
    if (longTimer) clearTimeout(longTimer);
    if (longPressed || !e.changedTouches || !e.changedTouches.length) return;
    var t = e.changedTouches[0];
    var dx = t.clientX - x0;
    var dy = t.clientY - y0;
    var ax = Math.abs(dx), ay = Math.abs(dy);

    // 只在非输入控件区域处理滑动手势
    var target = e.target;
    if (target && target.tagName === 'INPUT') return;

    if (MH.player.isLiveMode() && !inOverlay) {
      if (ay > 60 && ay > ax * 1.4) {
        MH.player.nextChannel(dy < 0 ? 1 : -1);
        return;
      }
      if (ax > 60 && ax > ay * 1.4) {
        MH.player.nextLine(dx < 0 ? 1 : -1);
        return;
      }
    }

    if (ax < 20 && ay < 20 && (Date.now() - t0) < 320) {
      // 点在可聚焦按钮上的交给 click；点在背景空白处才触发“单击选台 / 双击进设置”
      var clickable = target && target.closest ? target.closest('[data-focus]') : null;
      if (MH.player.isLiveMode() && !inOverlay) {
        var now = Date.now();
        if (now - lastTap < 320) {
          lastTap = 0;
          MH.app.showView('settings');
          return;
        }
        lastTap = now;
        if (!clickable) {
          setTimeout(function () {
            if (lastTap !== 0 && MH.player.isLiveMode() && !inOverlay) {
              lastTap = 0;
              MH.app.openChannelOverlay();
            }
          }, 330);
        }
      }
    }
  }, { passive: true });

  MH.touch = {
    setOverlay: function (flag) { inOverlay = flag; },
    isInOverlay: function () { return inOverlay; }
  };
})(window.MH);
