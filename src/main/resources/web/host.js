/* PC page: shows the QR code and what arrived. Works only on 127.0.0.1. */
(function () {
  'use strict';

  var key = (/[?&]k=([^&]+)/.exec(window.location.search) || [])[1] || '';
  var $ = function (id) { return document.getElementById(id); };
  var shownUrl = null;
  var shownIps = null;
  var timer = null;

  function request(method, path, body, onDone) {
    var xhr = new XMLHttpRequest();
    xhr.open(method, path, true);
    xhr.setRequestHeader('X-Host-Key', decodeURIComponent(key));
    xhr.onload = function () { if (onDone) onDone(xhr); };
    xhr.onerror = function () { stopped(); };
    xhr.send(body || null);
  }

  function fmtSize(n) {
    var units = ['Б', 'КБ', 'МБ', 'ГБ'];
    var i = 0;
    while (n >= 1024 && i < units.length - 1) { n = n / 1024; i++; }
    return (i === 0 ? n : n.toFixed(1)) + ' ' + units[i];
  }

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined) e.appendChild(document.createTextNode(text));
    return e;
  }

  function render(s) {
    if (s.url !== shownUrl) {
      shownUrl = s.url;
      // the SVG comes from our own server and contains only <rect> and <path>
      request('GET', '/host/api/qr', null, function (x) { if (x.status === 200) $('qr').innerHTML = x.responseText; });
    }
    var ipsKey = JSON.stringify(s.ips) + s.ip;
    if (ipsKey !== shownIps) {
      shownIps = ipsKey;
      var sel = $('ip');
      sel.innerHTML = '';
      if (s.ips.length === 0) sel.appendChild(el('option', '', 'нет сети: включите Wi-Fi или мобильный хот-спот'));
      for (var i = 0; i < s.ips.length; i++) {
        var o = el('option', '', s.ips[i].ip + ' (' + s.ips[i].adapter + ')');
        o.value = s.ips[i].ip;
        o.selected = s.ips[i].ip === s.ip;
        sel.appendChild(o);
      }
    }
    $('plain').textContent = s.plainUrl;
    $('pin').textContent = s.pinLocked ? '••••••' : s.pin;
    $('pinState').textContent = s.pinLocked
      ? 'Заблокирован после 5 неверных попыток. Если это были не вы, кто-то в сети подбирает PIN.'
      : 'Одноразовый: после входа будет выдан новый.';

    var out = $('outList');
    out.innerHTML = '';
    if (s.outboxFiles.length === 0) out.appendChild(el('li', 'empty', 'Пусто'));
    for (var k = 0; k < s.outboxFiles.length; k++) {
      var f = s.outboxFiles[k];
      var row = el('li', 'item');
      row.appendChild(el('div', 'name', f.name));
      row.appendChild(el('div', 'meta', fmtSize(f.size)));
      out.appendChild(row);
    }

    var list = $('received');
    list.innerHTML = '';
    if (s.received.length === 0) list.appendChild(el('li', 'empty', 'Пока ничего'));
    for (var j = 0; j < s.received.length; j++) {
      var r = s.received[j];
      var li = el('li', 'item ok');
      li.appendChild(el('div', 'name', r.name));
      li.appendChild(el('div', 'meta', r.time + ' · ' + fmtSize(r.size)));
      list.appendChild(li);
    }
    $('timer').textContent = s.remainingSec < 0 ? '' :
      'Автоостановка без активности через ' + Math.ceil(s.remainingSec / 60) + ' мин. Папка: ' + s.inbox;
  }

  function poll() {
    request('GET', '/host/api/state', null, function (x) {
      if (x.status === 200) render(JSON.parse(x.responseText));
      else stopped();
    });
  }

  function stopped() {
    if (timer) window.clearInterval(timer);
    timer = null;
    $('status').textContent = 'остановлен';
    $('status').className = 'status off';
    $('qr').innerHTML = '';
  }

  // ---------- PC -> outbox: file picker or drag & drop anywhere in the window

  var queue = [];
  var busy = false;
  var drop = $('drop');
  var outPick = $('outPick');

  function addFiles(files) {
    for (var i = 0; i < files.length; i++) {
      var file = files[i];
      var row = el('li', 'item');
      var meta = el('div', 'meta', fmtSize(file.size) + ' · в очереди');
      var bar = el('div', 'bar');
      var fill = el('div', 'fill');
      bar.appendChild(fill);
      row.appendChild(el('div', 'name', file.name));
      row.appendChild(meta);
      row.appendChild(bar);
      $('outUploads').insertBefore(row, $('outUploads').firstChild);
      queue.push({ file: file, row: row, meta: meta, fill: fill });
    }
    nextUpload();
  }

  function nextUpload() {
    if (busy || queue.length === 0) return;
    busy = true;
    var job = queue.shift();
    var xhr = new XMLHttpRequest();
    xhr.open('POST', '/host/api/upload', true);
    xhr.setRequestHeader('X-Host-Key', decodeURIComponent(key));
    xhr.setRequestHeader('X-File-Name', encodeURIComponent(job.file.name));
    xhr.setRequestHeader('Content-Type', 'application/octet-stream');
    xhr.upload.onprogress = function (e) {
      if (!e.lengthComputable) return;
      var p = Math.floor(e.loaded * 100 / e.total);
      job.fill.style.width = p + '%';
      job.meta.textContent = fmtSize(job.file.size) + ' · ' + p + '%';
    };
    xhr.onload = function () {
      if (xhr.status === 201) {
        var saved = job.file.name;
        try { saved = JSON.parse(xhr.responseText).name; } catch (ignored) { /* keep original */ }
        uploadDone(job, true, saved === job.file.name ? 'в outbox' : 'в outbox как ' + saved);
      } else {
        uploadDone(job, false, 'ошибка ' + xhr.status);
      }
    };
    xhr.onerror = function () { uploadDone(job, false, 'не удалось: папку перетаскивать нельзя, только файлы'); };
    xhr.send(job.file);
  }

  function uploadDone(job, ok, text) {
    job.meta.textContent = fmtSize(job.file.size) + ' · ' + text;
    job.row.className = 'item ' + (ok ? 'ok' : 'fail');
    if (ok) job.fill.style.width = '100%';
    busy = false;
    poll();
    nextUpload();
  }

  outPick.onchange = function () {
    addFiles(outPick.files);
    outPick.value = '';
  };
  // the whole window accepts files; otherwise the browser would open a dropped file itself
  document.addEventListener('dragover', function (e) {
    e.preventDefault();
    drop.className = 'drop over';
  });
  document.addEventListener('dragleave', function (e) {
    if (!e.relatedTarget) drop.className = 'drop';
  });
  document.addEventListener('drop', function (e) {
    e.preventDefault();
    drop.className = 'drop';
    if (timer && e.dataTransfer && e.dataTransfer.files.length) addFiles(e.dataTransfer.files);
  });

  $('ip').onchange = function () { request('POST', '/host/api/ip', $('ip').value, poll); };
  $('newpin').onclick = function () { request('POST', '/host/api/newpin', null, poll); };
  $('openIn').onclick = function () { request('POST', '/host/api/open', 'inbox'); };
  $('openOut').onclick = function () { request('POST', '/host/api/open', 'outbox'); };
  $('stop').onclick = function () { request('POST', '/host/api/stop', null, stopped); };

  poll();
  timer = window.setInterval(poll, 2000);
})();
