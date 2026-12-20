(function () {
  // Reads the arc/episode list from https://onepace.net/en/watch.
  // Returns a JSON string, or null if the page has not rendered its list yet.
  var clean = function (s) { return (s || '').replace(/\s+/g, ' ').trim(); };
  var img = function (el) {
    var i = el && el.querySelector('img');
    if (!i) return null;
    var u = i.getAttribute('src') || '';
    var m = u.match(/[?&]url=([^&]+)/);
    if (m) u = decodeURIComponent(m[1]);
    try { return new URL(u, location.href).href; } catch (e) { return null; }
  };
  var meta = function (root, owned) {
    var out = {};
    Array.prototype.forEach.call(root.querySelectorAll('.uppercase > span'), function (s) {
      if (!owned(s)) return;
      var sr = s.querySelector('.sr-only');
      if (!sr) return;
      var k = clean(sr.textContent).replace(/:$/, '');
      var v = clean(s.textContent.replace(sr.textContent, ''));
      if (k && v) out[k] = v;
    });
    return out;
  };
  // Language of a URL path such as /es-419/watch or /es-419/go/..., if it has one.
  var pathLang = function (path) {
    var seg = (path || '').split('/')[1] || '';
    return /^[a-z]{2,3}([-_][A-Za-z0-9]{2,8})*$/.test(seg) && seg !== 'go' ? seg : null;
  };
  var pageLang = pathLang(location.pathname) || 'en';
  var links = function (root, owned) {
    var out = {};
    Array.prototype.forEach.call(root.querySelectorAll('a[href*="/go/"]'), function (a) {
      if (!owned(a)) return;
      var u = new URL(a.href);
      var t = u.searchParams.get('type'), r = u.searchParams.get('res');
      if (!t || !r) return;
      // A link with no lang= is in the page's own language, not always English.
      var lang = u.searchParams.get('lang') || u.searchParams.get('language') || pathLang(u.pathname) || pageLang;
      t = lang + '/' + t;
      out[t] = out[t] || [];
      if (out[t].indexOf(r) < 0) out[t].push(r);
    });
    return out;
  };

  var tops = Array.prototype.filter.call(document.querySelectorAll('li[id]'), function (li) {
    return !li.parentElement.closest('li[id]') && li.querySelector('h2');
  });
  if (!tops.length) return null;

  var arcs = tops.map(function (li) {
    var ownedByArc = function (el) { return el.closest('li[id]') === li; };
    var h2 = li.querySelector('h2');
    var arcImg = null;
    Array.prototype.some.call(li.querySelectorAll('img'), function (i) {
      if (ownedByArc(i)) { arcImg = img({ querySelector: function () { return i; } }); return true; }
      return false;
    });
    var desc = Array.prototype.filter.call(li.querySelectorAll('p'), ownedByArc)
      .map(function (p) { return p.textContent.trim(); }).filter(Boolean).join('\n\n');

    var eps = Array.prototype.filter.call(li.querySelectorAll('li[id]'), function (e) {
      return e.id.indexOf('download-') !== 0 && e.querySelector('h3');
    }).map(function (e) {
      var own = function () { return true; };
      var t = clean(e.querySelector('h3').textContent), n = null;
      var m = t.match(/^(\d+):?\s*(.*)$/);
      if (m) { n = +m[1]; t = m[2]; }
      return {
        s: e.id, n: n, t: t,
        d: Array.prototype.map.call(e.querySelectorAll('p'), function (p) { return p.textContent.trim(); }).filter(Boolean).join('\n\n'),
        i: img(e), m: meta(e, own), l: links(e, own)
      };
    });
    return { s: li.id, t: clean(h2.textContent), d: desc, i: arcImg, m: meta(li, ownedByArc), l: links(li, ownedByArc), e: eps };
  }).filter(function (a) { return a.e.length || Object.keys(a.l).length; });

  if (!arcs.length) return null;
  return JSON.stringify(arcs);
})();
