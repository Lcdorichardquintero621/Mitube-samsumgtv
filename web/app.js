(function () {
  'use strict';

  var HIST_KEY = 'mitube.history';
  var HIST_MAX = 30;

  var state = {
    sections: null,
    loadingHome: false,
    results: null,
    history: [],
    trendingFirst: false,
    related: [],
    played: {},
    autoplay: true,
    playerOpen: false,
    lastFocus: null,
    current: null,
    fallbackTried: false,
    preferMp4: false,
    mode: '',
    dirty: false,
    infoTimer: null
  };

  function $(id) { return document.getElementById(id); }

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) { e.className = cls; }
    if (text !== undefined && text !== null) { e.textContent = text; }
    return e;
  }

  // ------------------------------------------------------------ servidor
  function api(path, cb) {
    var done = false;
    function finish(err, data) {
      if (done) { return; }
      done = true;
      cb(err, data);
    }
    var x = new XMLHttpRequest();
    x.open('GET', path, true);
    x.timeout = 90000;
    x.onreadystatechange = function () {
      if (x.readyState !== 4) { return; }
      if (x.status === 200) {
        var data = null;
        try { data = JSON.parse(x.responseText); } catch (err) { finish('respuesta no válida'); return; }
        finish(null, data);
      } else if (x.status === 0) {
        finish('sin conexión con el servidor');
      } else {
        var msg = 'HTTP ' + x.status;
        try { var j = JSON.parse(x.responseText); if (j.error) { msg = j.error; } } catch (err2) {}
        finish(msg);
      }
    };
    x.ontimeout = function () { finish('tiempo agotado'); };
    x.onerror = function () { finish('sin conexión con el servidor'); };
    x.send();
  }

  function setStatus(t) { $('status').textContent = t || ''; }

  // ------------------------------------------------------------ historial
  function loadHistory() {
    try {
      var h = JSON.parse(localStorage.getItem(HIST_KEY) || '[]');
      state.history = (h && h.length !== undefined) ? h : [];
    } catch (e) { state.history = []; }
  }

  function saveHistory() {
    try { localStorage.setItem(HIST_KEY, JSON.stringify(state.history)); } catch (e) {}
  }

  function addHistory(item) {
    var list = [{ url: item.url, title: item.title, uploader: item.uploader || '', thumb: item.thumb || '' }];
    for (var i = 0; i < state.history.length; i++) {
      if (state.history[i].url !== item.url) { list.push(state.history[i]); }
    }
    state.history = list.slice(0, HIST_MAX);
    saveHistory();
    state.dirty = true;
  }

  // ------------------------------------------------------------ pintar
  function fmtViews(n) {
    if (n >= 1e9) { return (n / 1e9).toFixed(1) + ' mil M vistas'; }
    if (n >= 1e6) { return (n / 1e6).toFixed(1) + ' M vistas'; }
    if (n >= 1e3) { return Math.round(n / 1e3) + ' K vistas'; }
    return n + ' vistas';
  }

  function makeCard(item) {
    var d = el('div', 'card focusable');
    d.setAttribute('tabindex', '0');
    var img = document.createElement('img');
    img.className = 'thumb';
    img.src = item.thumb || '';
    d.appendChild(img);
    d.appendChild(el('div', 'ctitle', item.title));
    var sub = item.uploader || '';
    if (item.views >= 0) { sub += (sub ? ' · ' : '') + fmtViews(item.views); }
    d.appendChild(el('div', 'csub', sub));
    d.onclick = function () { playItem(item); };
    return d;
  }

  function appendCards(container, items) {
    var wrap = el('div', 'cards');
    for (var i = 0; i < items.length; i++) { wrap.appendChild(makeCard(items[i])); }
    container.appendChild(wrap);
  }

  function renderTrending(c) {
    c.appendChild(el('h2', null, state.loadingHome ? 'Tendencias (cargando…)' : 'Tendencias'));
    if (!state.loadingHome && (!state.sections || state.sections.length === 0)) {
      c.appendChild(el('div', 'empty', 'No se pudieron cargar las tendencias. Pulsa el logo para reintentar.'));
      return;
    }
    var secs = state.sections || [];
    for (var i = 0; i < secs.length; i++) {
      c.appendChild(el('h3', null, secs[i].title));
      appendCards(c, secs[i].items);
    }
  }

  function renderHistory(c) {
    if (state.history.length === 0) { return; }
    var row = el('div', 'row');
    row.appendChild(el('h2', null, 'Visto recientemente'));
    var clear = el('button', 'focusable', 'Borrar');
    clear.onclick = function () {
      state.history = [];
      saveHistory();
      render();
      focusFirst();
    };
    row.appendChild(clear);
    c.appendChild(row);
    appendCards(c, state.history);
  }

  function render() {
    var c = $('content');
    c.innerHTML = '';
    if (state.results) {
      c.appendChild(el('h2', null, 'Resultados'));
      if (state.results.length === 0) { c.appendChild(el('div', 'empty', 'Sin resultados')); }
      appendCards(c, state.results);
      return;
    }
    var trendingFirst = state.trendingFirst || state.history.length === 0;
    if (trendingFirst) { renderTrending(c); renderHistory(c); }
    else { renderHistory(c); renderTrending(c); }
  }

  function focusFirst() {
    var f = document.querySelector('#content .focusable');
    if (f) { f.focus(); } else { $('logo').focus(); }
  }

  // ------------------------------------------------------------ acciones
  function loadHome(force) {
    state.loadingHome = true;
    if (!state.results && !state.playerOpen) { render(); }
    api('/api/home' + (force ? '?refresh=1' : ''), function (err, data) {
      state.loadingHome = false;
      if (!err && data && data.sections) { state.sections = data.sections; }
      if (err) { setStatus('Tendencias: ' + err); }
      if (!state.results && !state.playerOpen) { render(); }
    });
  }

  function goHome() {
    state.results = null;
    $('q').value = '';
    state.trendingFirst = true;
    setStatus('');
    render();
    loadHome(true);
    $('logo').focus();
  }

  function doSearch() {
    var q = $('q').value;
    if (q.replace(/\s+/g, '') === '') { return; }
    setStatus('Buscando…');
    api('/api/search?q=' + encodeURIComponent(q), function (err, data) {
      if (err) { setStatus('Error: ' + err); return; }
      setStatus('');
      state.results = data.items || [];
      render();
      focusFirst();
    });
  }

  // ------------------------------------------------------------ reproductor
  function fmtTime(s) {
    if (!isFinite(s)) { return '0:00'; }
    s = Math.floor(s);
    var m = Math.floor(s / 60), r = s % 60;
    return m + ':' + (r < 10 ? '0' : '') + r;
  }

  function qualityText() {
    var v = $('v');
    var base = state.mode === 'hls' ? 'Auto' : 'MP4';
    return v.videoHeight ? (v.videoHeight + 'p · ' + base) : base;
  }

  function timeText() {
    var v = $('v');
    return fmtTime(v.currentTime) + ' / ' + fmtTime(v.duration) + ' · ' + qualityText() + (v.paused ? ' (en pausa)' : '');
  }

  function showInfo() {
    var v = $('v');
    $('ptime').textContent = timeText();
    $('pinfo').className = '';
    if (state.infoTimer) { clearTimeout(state.infoTimer); }
    state.infoTimer = setTimeout(function () { $('pinfo').className = 'hidden'; }, 4000);
  }

  var hlsInstance = null;

  function destroyHls() {
    if (hlsInstance) {
      try { hlsInstance.destroy(); } catch (e) {}
      hlsInstance = null;
    }
  }

  function videoPath(url, preferMp4) {
    return '/api/video?url=' + encodeURIComponent(url) + (preferMp4 ? '&prefer=mp4' : '');
  }

  function failPlayback(msg) {
    var mode = state.mode || '?';
    if (mode === 'hls' && !state.fallbackTried && state.current && state.playerOpen) {
      // La calidad automática falló: se prueba una vez con MP4
      state.fallbackTried = true;
      destroyHls();
      setStatus('La calidad automática falló, probando MP4…');
      api(videoPath(state.current.url, true), function (err, data) {
        if (err) { closePlayer(); setStatus('Error: ' + err); return; }
        setStatus('');
        startPlayback(data.stream, data.mode);
      });
      return;
    }
    closePlayer();
    setStatus('No se pudo reproducir (' + mode + '): ' + msg);
  }

  function startPlayback(src, mode) {
    var v = $('v');
    destroyHls();
    state.mode = mode;
    if (mode === 'hls') {
      if (v.canPlayType && v.canPlayType('application/vnd.apple.mpegurl')) {
        v.src = src;
      } else if (window.Hls && window.Hls.isSupported()) {
        hlsInstance = new window.Hls();
        hlsInstance.on(window.Hls.Events.ERROR, function (evt, d) {
          if (d && d.fatal) { failPlayback('HLS ' + (d.details || '')); }
        });
        hlsInstance.loadSource(src);
        hlsInstance.attachMedia(v);
      } else {
        failPlayback('este navegador no reproduce HLS y no cargó hls.js');
        return false;
      }
    } else {
      v.src = src;
    }
    var p = v.play();
    if (p && p.catch) { p.catch(function () {}); }
    return true;
  }

  function openPlayer(title, src, mode) {
    state.lastFocus = document.activeElement;
    state.playerOpen = true;
    $('player').className = '';
    $('ptitle').textContent = title;
    showInfo();
    startPlayback(src, mode);
  }

  function closePlayer() {
    var v = $('v');
    destroyHls();
    try { v.pause(); } catch (e) {}
    v.removeAttribute('src');
    try { v.load(); } catch (e2) {}
    $('player').className = 'hidden';
    state.playerOpen = false;
    if (state.dirty) { state.dirty = false; if (!state.results) { render(); } focusFirst(); return; }
    var f = state.lastFocus;
    if (f && document.body.contains(f)) { f.focus(); } else { focusFirst(); }
  }

  function playItem(item) {
    setStatus('Cargando vídeo…');
    state.current = item;
    state.fallbackTried = false;
    api(videoPath(item.url, state.preferMp4), function (err, data) {
      if (err) { setStatus('Error: ' + err); return; }
      setStatus('');
      state.related = data.related || [];
      state.played[item.url] = true;
      addHistory(item);
      openPlayer(data.title || item.title, data.stream, data.mode);
    });
  }

  function playNext() {
    var next = null;
    for (var i = 0; i < state.related.length; i++) {
      var r = state.related[i];
      if (!state.played[r.url] && r.duration > 0) { next = r; break; }
    }
    if (!next) { setStatus('No hay más vídeos relacionados'); closePlayer(); return; }
    setStatus('Cargando siguiente…');
    state.current = next;
    state.fallbackTried = false;
    api(videoPath(next.url, state.preferMp4), function (err, data) {
      if (err) { setStatus('Error: ' + err); closePlayer(); return; }
      setStatus('');
      state.related = data.related || [];
      state.played[next.url] = true;
      addHistory(next);
      $('ptitle').textContent = data.title || next.title;
      showInfo();
      startPlayback(data.stream, data.mode);
    });
  }

  // ------------------------------------------------------------ mando
  function move(dir) {
    var cur = document.activeElement;
    var list = document.querySelectorAll('.focusable');
    var els = [];
    for (var i = 0; i < list.length; i++) { els.push(list[i]); }
    if (!cur || els.indexOf(cur) < 0) { if (els.length) { els[0].focus(); } return; }
    var r = cur.getBoundingClientRect();
    var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
    var best = null, bestScore = 1e12;
    for (var j = 0; j < els.length; j++) {
      var e = els[j];
      if (e === cur) { continue; }
      var b = e.getBoundingClientRect();
      if (b.width === 0 && b.height === 0) { continue; }
      var dx = (b.left + b.width / 2) - cx;
      var dy = (b.top + b.height / 2) - cy;
      var primary, secondary, ok = false;
      if (dir === 'left') { ok = dx < -5; primary = -dx; secondary = Math.abs(dy); }
      else if (dir === 'right') { ok = dx > 5; primary = dx; secondary = Math.abs(dy); }
      else if (dir === 'up') { ok = dy < -5; primary = -dy; secondary = Math.abs(dx); }
      else { ok = dy > 5; primary = dy; secondary = Math.abs(dx); }
      if (!ok) { continue; }
      var score = primary + secondary * 3;
      if (score < bestScore) { bestScore = score; best = e; }
    }
    if (best) { best.focus(); }
  }

  function goBack() {
    if (state.results) {
      state.results = null;
      $('q').value = '';
      render();
      focusFirst();
      return;
    }
    try {
      if (window.tizen && window.tizen.application) {
        window.tizen.application.getCurrentApplication().exit();
        return;
      }
    } catch (e) {}
    if (window.history.length > 1) { window.history.back(); }
  }

  function playerKey(e) {
    var k = e.keyCode, v = $('v');
    if (k === 10009 || k === 27 || k === 413 || k === 8) { closePlayer(); e.preventDefault(); return; }
    if (k === 13 || k === 415 || k === 19 || k === 10252) {
      if (v.paused) { var p = v.play(); if (p && p.catch) { p.catch(function () {}); } } else { v.pause(); }
      showInfo(); e.preventDefault(); return;
    }
    if (k === 37 || k === 412) { v.currentTime = Math.max(0, v.currentTime - 10); showInfo(); e.preventDefault(); return; }
    if (k === 39 || k === 417) { v.currentTime = v.currentTime + 10; showInfo(); e.preventDefault(); return; }
    if (k === 40) { playNext(); e.preventDefault(); return; }
    if (k === 38) { showInfo(); e.preventDefault(); return; }
  }

  document.addEventListener('keydown', function (e) {
    if (state.playerOpen) { playerKey(e); return; }
    var k = e.keyCode;
    var active = document.activeElement;
    var inInput = active && active.tagName === 'INPUT';
    if (k === 37 || k === 39) {
      if (inInput) { return; }
      move(k === 37 ? 'left' : 'right'); e.preventDefault(); return;
    }
    if (k === 38 || k === 40) { move(k === 38 ? 'up' : 'down'); e.preventDefault(); return; }
    if (k === 13) {
      if (inInput) { if ($('q').value.replace(/\s+/g, '') !== '') { doSearch(); } return; }
      if (active && active.className && active.className.indexOf('focusable') >= 0) {
        active.click(); e.preventDefault();
      }
      return;
    }
    if (k === 10009 || k === 27) { goBack(); e.preventDefault(); }
  });

  // ------------------------------------------------------------ inicio
  function init() {
    loadHistory();
    $('logo').onclick = goHome;
    $('go').onclick = doSearch;
    $('auto').onclick = function () {
      state.autoplay = !state.autoplay;
      $('auto').textContent = 'Auto: ' + (state.autoplay ? 'Sí' : 'No');
    };
    $('quality').onclick = function () {
      state.preferMp4 = !state.preferMp4;
      $('quality').textContent = 'Calidad: ' + (state.preferMp4 ? 'MP4' : 'Auto');
    };
    var v = $('v');
    v.addEventListener('ended', function () {
      if (state.autoplay) { playNext(); } else { closePlayer(); }
    });
    v.addEventListener('error', function () {
      if (!state.playerOpen) { return; }
      var code = v.error ? v.error.code : '?';
      failPlayback('error del reproductor ' + code);
    });
    v.addEventListener('timeupdate', function () {
      if ($('pinfo').className === '') { $('ptime').textContent = timeText(); }
    });
    v.addEventListener('loadedmetadata', function () { showInfo(); });
    v.addEventListener('resize', function () {
      if ($('pinfo').className === '') { $('ptime').textContent = timeText(); }
    });
    api('/api/ping', function (err, data) {
      if (!err && data) { $('ver').textContent = 'servidor v' + data.version; }
    });
    render();
    loadHome(false);
    $('logo').focus();
  }

  init();
})();
