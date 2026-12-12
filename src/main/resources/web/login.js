/* PIN form. ES5 on purpose. */
(function () {
  'use strict';
  var form = document.getElementById('form');
  var pin = document.getElementById('pin');
  var msg = document.getElementById('msg');

  form.onsubmit = function (e) {
    e.preventDefault();
    var xhr = new XMLHttpRequest();
    xhr.open('POST', '/api/login', true);
    xhr.setRequestHeader('X-Dropper', '1');
    xhr.setRequestHeader('Content-Type', 'text/plain');
    xhr.onload = function () {
      if (xhr.status === 204) {
        window.location.replace('/');
      } else if (xhr.status === 403) {
        var left = '?';
        try { left = JSON.parse(xhr.responseText).left; } catch (ignored) { /* unknown */ }
        msg.textContent = 'Неверный PIN. Он одноразовый: после каждого входа выдаётся новый. '
          + 'Посмотрите актуальный на странице ПК. Осталось попыток: ' + left;
        pin.value = '';
      } else if (xhr.status === 423) {
        msg.textContent = 'Вход по PIN заблокирован. Нажмите «Новый PIN» на ПК.';
      } else {
        msg.textContent = 'Ошибка ' + xhr.status;
      }
    };
    xhr.onerror = function () { msg.textContent = 'Нет связи с ПК'; };
    xhr.send(pin.value);
  };
})();
