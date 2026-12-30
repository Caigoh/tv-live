/* 内置示例频道数据：仅用于开发预览与未连接软路由时的界面预览，
   界面会明确提示“示例频道”，正式播放以软路由返回的真实源为准。 */
window.MH = window.MH || {};

(function (MH) {
  var groups = [
    { name: '央视', items: [
      ['CCTV-1 综合', '新闻联播', '焦点访谈'],
      ['CCTV-2 财经', '经济信息联播', '央视财经评论'],
      ['CCTV-3 综艺', '星光大道', '开门大吉'],
      ['CCTV-4 中文国际', '海峡两岸', '中国新闻'],
      ['CCTV-5 体育', '体育世界', '实况录像：乒乓球'],
      ['CCTV-5+ 体育赛事', '体育赛事直播', '网球公开赛'],
      ['CCTV-6 电影', '光影星播客', '佳片有约'],
      ['CCTV-7 国防军事', '国防军事早报', '军事纪实'],
      ['CCTV-8 电视剧', '黄金强档剧场', '星推荐'],
      ['CCTV-9 纪录', '寰宇视野', '特别呈现'],
      ['CCTV-10 科教', '探索·发现', '百家讲坛'],
      ['CCTV-11 戏曲', '梨园周刊', '名家书场'],
      ['CCTV-13 新闻', '新闻直播间', '共同关注'],
      ['CCTV-14 少儿', '动画大放映', '大风车'],
      ['CCTV-15 音乐', '中国音乐电视', '民歌·中国']
    ]},
    { name: '卫视', items: [
      ['湖南卫视', '金鹰独播剧场', '你好星期六'],
      ['浙江卫视', '奔跑吧', '中国好声音'],
      ['东方卫视', '东方新闻', '梦想改造家'],
      ['江苏卫视', '非诚勿扰', '最强大脑'],
      ['北京卫视', '北京新闻', '档案'],
      ['广东卫视', '广东新闻联播', '财经郎眼'],
      ['深圳卫视', '深视新闻', '直播港澳台'],
      ['四川卫视', '四川新闻', '川味']
    ]},
    { name: '地方', items: [
      ['江西卫视', '江西新闻联播', '金牌调解'],
      ['抚州一套', '抚州新闻联播', '抚州天气预报'],
      ['广州综合', '广州新闻联播', '城市话题'],
      ['上海新闻综合', '新闻报道', '夜线约见']
    ]},
    { name: '4K专区', items: [
      ['CCTV-4K 超高清', '4K 风景纪实', '超高清影院'],
      ['欢笑剧场 4K', '4K 演唱会', '4K 经典电影']
    ]}
  ];

  function channels() {
    var list = [];
    var idx = 0;
    groups.forEach(function (g) {
      g.items.forEach(function (row, i) {
        idx++;
        var id = 'demo_' + idx;
        var now = new Date();
        var t0 = new Date(now.getTime() - 25 * 60000);
        var t1 = new Date(now.getTime() + 35 * 60000);
        var t2 = new Date(now.getTime() + 85 * 60000);
        list.push({
          id: id,
          name: row[0],
          group: g.name,
          logo: '',
          urls: [
            'http://192.168.2.1:21029/demo/' + encodeURIComponent(row[0]) + '?line=1',
            'http://192.168.2.1:21029/demo/' + encodeURIComponent(row[0]) + '?line=2'
          ],
          epgNow: row[1],
          epgNext: row[2],
          demoEpg: [
            { time: pad(t0.getHours()) + ':' + pad(t0.getMinutes()), title: row[1], pct: 46 },
            { time: pad(t1.getHours()) + ':' + pad(t1.getMinutes()), title: row[2], pct: 0 },
            { time: pad(t2.getHours()) + ':' + pad(t2.getMinutes()), title: row[2] + ' · 重播', pct: 0 }
          ]
        });
      });
    });
    return list;
  }

  function pad(n) { return n < 10 ? '0' + n : String(n); }

  MH.mock = { channels: channels };
})(window.MH);
