/* Phone page. ES5 on purpose: works in Chrome/WebView of old Android versions. */
(function () {
  'use strict';

  var pick = document.getElementById('pick');
  var uploads = document.getElementById('uploads');
  var filesList = document.getElementById('files');
  var queue = [];
  var busy = false;

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined && text !== null) e.appendChild(document.createTextNode(text));
    return e;
  }

  function fmtSize(n) {
    var units = ['Б', 'КБ', 'МБ', 'ГБ'];
    var i = 0;
    while (n >= 1024 && i < units.length - 1) { n = n / 1024; i++; }
    return (i === 0 ? n : n.toFixed(1)) + ' ' + units[i];
  }

  function clear(node) {
    while (node.firstChild) node.removeChild(node.firstChild);
  }

  // ---------- phone -> PC

  pick.onchange = function () {
    for (var i = 0; i < pick.files.length; i++) enqueue(pick.files[i]);
    pick.value = '';
    next();
  };

  function enqueue(file) {
    var row = el('li', 'item');
    var meta = el('div', 'meta', fmtSize(file.size) + ' · в очереди');
    var bar = el('div', 'bar');
    var fill = el('div', 'fill');
    bar.appendChild(fill);
    row.appendChild(el('div', 'name', file.name));
    row.appendChild(meta);
    row.appendChild(bar);
    uploads.insertBefore(row, uploads.firstChild);
    queue.push({ file: file, row: row, meta: meta, fill: fill });
  }

  function next() {
    if (busy || queue.length === 0) return;
    busy = true;
    var job = queue.shift();
    var xhr = new XMLHttpRequest();
    xhr.open('POST', '/api/upload', true);
    xhr.setRequestHeader('X-Dropper', '1');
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
        finish(job, true, saved === job.file.name ? 'готово' : 'готово, сохранён как ' + saved);
      } else if (xhr.status === 401) {
        finish(job, false, 'сессия истекла: отсканируйте QR-код заново');
      } else if (xhr.status === 413) {
        finish(job, false, 'файл больше разрешённого размера');
      } else {
        finish(job, false, 'ошибка ' + xhr.status);
      }
    };
    xhr.onerror = function () { finish(job, false, 'соединение прервано'); };
    xhr.send(job.file);
  }

  function finish(job, ok, text) {
    job.meta.textContent = fmtSize(job.file.size) + ' · ' + text;
    job.row.className = 'item ' + (ok ? 'ok' : 'fail');
    if (ok) job.fill.style.width = '100%';
    busy = false;
    next();
  }

  // ---------- PC -> phone

  function loadFiles() {
    var xhr = new XMLHttpRequest();
    xhr.open('GET', '/api/files', true);
    xhr.setRequestHeader('X-Dropper', '1');
    xhr.onload = function () {
      clear(filesList);
      if (xhr.status !== 200) {
        filesList.appendChild(el('li', 'empty', xhr.status === 401 ? 'Сессия истекла: отсканируйте QR-код заново' : 'Ошибка ' + xhr.status));
        return;
      }
      var items = JSON.parse(xhr.responseText);
      if (items.length === 0) {
        filesList.appendChild(el('li', 'empty', 'Папка outbox пуста'));
        return;
      }
      for (var i = 0; i < items.length; i++) {
        var li = el('li', 'item');
        var a = el('a', 'name', items[i].name);
        a.href = '/api/download?name=' + encodeURIComponent(items[i].name);
        a.setAttribute('download', items[i].name);
        li.appendChild(a);
        li.appendChild(el('div', 'meta', fmtSize(items[i].size)));
        filesList.appendChild(li);
      }
    };
    xhr.onerror = function () {
      clear(filesList);
      filesList.appendChild(el('li', 'empty', 'Нет связи с ПК'));
    };
    xhr.send();
  }

  document.getElementById('refresh').onclick = loadFiles;
  loadFiles();
})();
