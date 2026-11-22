/**
 * Оболочка управления жизненным циклом потока (flow-admin-ui). Ванильный
 * JavaScript, без сборки и без фреймворка (Р1, Р12): вся логика — в этом
 * файле, а единственная внешняя зависимость — редактор Monaco, отданный
 * webjar'ом (Р2).
 *
 * Оболочка не несёт собственных фактов о потоке (Р3): она не переупорядочивает
 * ключи документа, не проверяет его сама и не хранит черновиков — каждое
 * действие идёт на поверхность (`flow-admin-api`) и показывает её ответ.
 */
(function () {
  'use strict';

  /**
   * Префикс, под которым это развёртывание отдаётся снаружи.
   *
   * Оболочка живёт за обратным прокси (это записанный факт платформы), а
   * прокси обычно монтирует сервис под путём: за `https://ops.example.com/tasksync/`
   * страница открывается как `/tasksync/ui/index.html`, и всякий абсолютный от
   * корня адрес — `/ui/app.css`, `/webjars/...`, `/api/admin/flows` — уходит
   * мимо префикса в 404. Поэтому адреса выводятся из того, откуда загрузился
   * сам этот файл: он лежит по `<префикс>/ui/app.js`, и всё, что левее `/ui/`,
   * и есть префикс. Разметка по той же причине ссылается на соседние ресурсы
   * относительными путями.
   */
  function deploymentBase() {
    var self = document.currentScript && document.currentScript.src
        ? document.currentScript.src
        : window.location.href;
    var shell = self.indexOf('/ui/');
    return shell >= 0 ? self.slice(0, shell) : '';
  }

  var BASE = deploymentBase();
  var ADMIN_BASE = BASE + '/api/admin';
  var API_BASE = ADMIN_BASE + '/flows';
  /**
   * Пути разбора. Тот же адрес, выведенный тем же способом: за обратным прокси
   * развёртывание смонтировано под префиксом, и абсолютный от корня адрес ушёл
   * бы мимо него (Р13).
   */
  var CONSOLE_BASE = BASE + '/api/console';
  // Без номера версии: путь разрешает webjars-locator-lite, поэтому версия
  // записана единственный раз — в каталоге версий Gradle.
  var MONACO_VS_PATH = BASE + '/webjars/monaco-editor/min/vs';

  // ------------------------------------------------------------- состояние

  /**
   * Учётные данные, которыми подписан каждый запрос. Принятые поверхностью
   * запоминаются ещё и в `sessionStorage` вкладки — и больше нигде (UI-3.3),
   * см. «вход» ниже.
   */
  var credentials = null;

  var editor = null;
  var diffEditor = null;
  /** Редакторы ответа сторон при живом чтении, по идентификатору места (INSP-8). */
  var livePayloadEditors = {};
  var monacoReadyPromise = null;

  var currentFlowId = null;
  var currentFlowSummary = null;
  /**
   * Сохранённый документ открытого потока, каким его отдала поверхность, — то,
   * из чего заголовок собирает ярлык, когда имя не задано (UI-22).
   *
   * Здесь лежит ДОКУМЕНТ, а не ярлык, и разница ровно в том, ради чего ярлык
   * заведён вычисляемым: документ есть то, чему ярлык обязан быть равен.
   * Заменить это поле готовой строкой — вернуть дефект, из-за которого от
   * проставляемого по умолчанию имени отказались.
   */
  var currentFlowDocument = null;
  var currentTab = 'document';

  /** Текст документа, каким его вернула поверхность в последний раз, — база для проверки «есть несохранённые правки». */
  var loadedDocumentText = '';

  /**
   * Версия того документа, который лежит в редакторе базой, или null.
   *
   * Отдельно от подписи на экране: подпись читает человек, а по числу вкладка
   * покрытия решает, про этот ли документ её указатели (UI-23.2).
   */
  var loadedDocumentVersion = null;

  /**
   * Описание конфигурационного документа, полученное с поверхности (FAPI-15),
   * или null, если получить его не удалось. Собственного перечня ключей и
   * значений оболочка не содержит (UI-11): он был бы вторым описанием
   * документа, отстающим от первого молча.
   */
  var documentDescription = null;
  var documentDescriptionRequested = false;

  /** Ответы поверхности про каталоги полей, по имени коннектора (FLD-1, UI-12). */
  var fieldCatalogs = {};

  /**
   * Разбор ТЕКСТА, СТОЯЩЕГО В РЕДАКТОРЕ, — карта мест и строковые значения.
   *
   * Ключуется самим текстом, а не перестраивается по таймеру: подсказка,
   * посчитанная по устаревшей карте, показывает поля не той системы (UI-12) —
   * молча, потому что предложенное имя выглядит как подсказка платформы и
   * отвергается внешней системой лишь на первой записи. Разбор по требованию с
   * запоминанием последнего результата случается реже, чем случался бы по
   * таймеру, и устареть не может по построению.
   */
  var editorIndex = {text: null, positions: new Map(), values: new Map()};

  var diffResubmitHandler = null;

  // --------------------------------------------------------------- утилиты

  function byId(id) {
    return document.getElementById(id);
  }

  function show(id) {
    byId(id).classList.remove('hidden');
  }

  function hide(id) {
    byId(id).classList.add('hidden');
  }

  function setText(id, text) {
    byId(id).textContent = text;
  }

  function on(id, event, handler) {
    byId(id).addEventListener(event, handler);
  }

  function escapePointerSegment(segment) {
    return String(segment).replace(/~/g, '~0').replace(/\//g, '~1');
  }

  // ---------------------------------------------- переформатирование JSON
  //
  // Перекладывает исходный текст документа с отступами, ни разу не собирая
  // его в объект JavaScript: перечисление свойств объекта в JS выносит вперёд
  // ключи, похожие на целые числа (а именно такие бывают в enumTables — коды
  // значений источника), нарушая порядок, который UI-9 запрещает трогать.
  // Заодно строит карту «JSON Pointer значения → его положение в тексте»,
  // которой отмечаются нарушения на своих местах (UI-5).

  function reformatPreservingOrder(text) {
    var i = 0;
    var n = text.length;
    var out = [];
    var positions = new Map();
    // Строковые значения документа, по их указателям. Нужны затем, чтобы
    // прочитать `sides/A/connector` и `sides/B/connector`, не собирая документ
    // в объект JavaScript: сборка вынесла бы вперёд ключи, похожие на целые
    // числа, — то самое, из-за чего этот разборщик и написан руками (UI-9).
    var values = new Map();

    // Начала строк ВХОДНОГО текста: места нарушений считаются по входу, а не по
    // тому, что переформатирование выдало. Вход — это ровно то, что стоит в
    // редакторе, и маркер обязан встать там, куда оператор смотрит; выход же
    // отличается от входа отступами, а значит и номерами строк, всякий раз,
    // когда оператор написал документ по-своему.
    var lineStarts = [0];
    for (var k = 0; k < n; k++) {
      if (text[k] === '\n') {
        lineStarts.push(k + 1);
      }
    }

    function emit(str) {
      out.push(str);
    }

    /** Место входного смещения — строка и колонка, как их считает Monaco (с единицы). */
    function at(offset) {
      var low = 0;
      var high = lineStarts.length - 1;
      while (low < high) {
        var middle = (low + high + 1) >> 1;
        if (lineStarts[middle] <= offset) {
          low = middle;
        } else {
          high = middle - 1;
        }
      }
      return {lineNumber: low + 1, column: offset - lineStarts[low] + 1};
    }

    function fail(message) {
      throw new Error('Документ не разобрать как JSON (позиция ' + i + '): ' + message);
    }

    function skipWs() {
      while (i < n && /\s/.test(text[i])) {
        i++;
      }
    }

    function parseString() {
      if (text[i] !== '"') {
        fail('ожидалась строка');
      }
      var start = i;
      i++;
      var closed = false;
      while (i < n) {
        if (text[i] === '\\') {
          i += 2;
          continue;
        }
        if (text[i] === '"') {
          i++;
          closed = true;
          break;
        }
        i++;
      }
      // Строка, убежавшая за конец входа, оставляет i === n и без этой проверки
      // вернулась бы незакрытым срезом как ни в чём не бывало.
      if (!closed || i > n) {
        fail('незакрытая строка');
      }
      var raw = text.slice(start, i);
      emit(raw);
      return raw;
    }

    var NUMBER = /^-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?$/;

    function parseNumber() {
      var start = i;
      if (text[i] === '-') {
        i++;
      }
      while (i < n && /[0-9.eE+-]/.test(text[i])) {
        i++;
      }
      var raw = text.slice(start, i);
      if (!NUMBER.test(raw)) {
        fail("не число: '" + raw + "'");
      }
      emit(raw);
      return raw;
    }

    function parseKeyword() {
      var rest = text.slice(i, i + 5);
      var kw = null;
      if (rest.indexOf('true') === 0) {
        kw = 'true';
      } else if (rest.indexOf('false') === 0) {
        kw = 'false';
      } else if (rest.indexOf('null') === 0) {
        kw = 'null';
      } else {
        fail('неизвестный литерал');
      }
      i += kw.length;
      emit(kw);
      return kw;
    }

    function parseValue(pointer, indent) {
      skipWs();
      var start = at(i);
      var ch = text[i];
      if (ch === '{') {
        parseObject(pointer, indent);
      } else if (ch === '[') {
        parseArray(pointer, indent);
      } else if (ch === '"') {
        var raw = parseString();
        try {
          // Разбор ОДНОГО строкового литерала: ключей в нём нет, поэтому
          // переставлять нечего, и запрет на сборку документа в объект сюда не
          // распространяется. Негодная escape-последовательность оставляет
          // значение непрочитанным, но места не теряет: показ и разметка
          // документа от неё не зависят.
          values.set(pointer, JSON.parse(raw));
        } catch (e) {
          values.delete(pointer);
        }
      } else if (ch === 't' || ch === 'f' || ch === 'n') {
        parseKeyword();
      } else if (ch === '-' || (ch >= '0' && ch <= '9')) {
        parseNumber();
      } else {
        fail("неожиданный символ '" + ch + "'");
      }
      var end = at(i);
      positions.set(pointer, {
        startLineNumber: start.lineNumber, startColumn: start.column,
        endLineNumber: end.lineNumber, endColumn: end.column
      });
    }

    function parseObject(pointer, indent) {
      i++; // {
      skipWs();
      var childIndent = indent + '  ';
      if (text[i] === '}') {
        i++;
        emit('{}');
        return;
      }
      emit('{\n');
      for (;;) {
        skipWs();
        emit(childIndent);
        var keyRaw = parseString();
        var key = JSON.parse(keyRaw);
        skipWs();
        if (text[i] !== ':') {
          fail("ожидалось ':'");
        }
        i++;
        emit(': ');
        parseValue(pointer + '/' + escapePointerSegment(key), childIndent);
        skipWs();
        if (text[i] === ',') {
          i++;
          emit(',\n');
        } else if (text[i] === '}') {
          i++;
          emit('\n' + indent + '}');
          break;
        } else {
          fail("ожидалась ',' или '}'");
        }
      }
    }

    function parseArray(pointer, indent) {
      i++; // [
      skipWs();
      var childIndent = indent + '  ';
      if (text[i] === ']') {
        i++;
        emit('[]');
        return;
      }
      emit('[\n');
      var index = 0;
      for (;;) {
        skipWs();
        emit(childIndent);
        parseValue(pointer + '/' + index, childIndent);
        index++;
        skipWs();
        if (text[i] === ',') {
          i++;
          emit(',\n');
        } else if (text[i] === ']') {
          i++;
          emit('\n' + indent + ']');
          break;
        } else {
          fail("ожидалась ',' или ']'");
        }
      }
    }

    parseValue('', '');
    skipWs();
    // Без этой проверки `{"a":1} {"b":2}` вернулся бы первым объектом и никаким
    // отказом, а усечённый текст стал бы и содержимым редактора, и базой для
    // «есть несохранённые правки» — то есть следующее «Сохранить» отправило бы
    // усечённый документ, и расхождения было бы не видно.
    if (i !== n) {
      fail('после документа во входе есть ещё текст');
    }
    return {text: out.join(''), positions: positions, values: values};
  }

  /**
   * Тот же переразбор, но для показа: отступы — удобство, и документ, который
   * ручной разборщик отверг, показывается как есть, а не прячется за ошибкой
   * оболочки. Единственный способ, которым переформатирование вызывается из
   * обработчиков, — иначе отказ разбора превращался бы в необработанное
   * отклонение промиса, то есть в полное отсутствие реакции на нажатие.
   */
  function formatForDisplay(text) {
    try {
      return reformatPreservingOrder(text).text;
    } catch (e) {
      return text;
    }
  }

  /**
   * Разбор ЭТОГО текста: карта «JSON Pointer → положение в тексте» и строковые
   * значения по тем же указателям.
   *
   * Считается по тому тексту, про который спрашивают, а не по тому, который
   * когда-то был загружен: нарушения приходят про отправленное, и карта,
   * снятая до правок, ставила бы маркеры мимо, а нарушение на только что
   * дописанном ключе оставляла бы вовсе без места. Подсказке при наборе этого
   * мало вдвойне — она считается по тому, что стоит в редакторе прямо сейчас.
   *
   * Последний результат запоминается: один и тот же текст разбирается один
   * раз, а разошедшимся с редактором запомненный оказаться не может — ключ
   * запоминания и есть сам текст.
   */
  function indexOf(text) {
    if (editorIndex.text === text) {
      return editorIndex;
    }
    var parsed;
    try {
      parsed = reformatPreservingOrder(text);
    } catch (e) {
      parsed = {positions: new Map(), values: new Map()};
    }
    editorIndex = {text: text, positions: parsed.positions, values: parsed.values};
    return editorIndex;
  }

  function positionsOf(text) {
    return indexOf(text).positions;
  }

  // ------------------------------------------------------------ клиент API

  function authHeader() {
    if (!credentials) {
      return {};
    }
    var raw = credentials.username + ':' + credentials.password;
    var token = btoa(unescape(encodeURIComponent(raw)));
    return {Authorization: 'Basic ' + token};
  }

  /** @return промис {status, headers, text, json} — json равен null, если тело не разобрать */
  function call(method, path, bodyText, extraHeaders) {
    var headers = Object.assign({}, authHeader(), extraHeaders || {});
    return fetch(path, {method: method, headers: headers, body: bodyText})
        .then(function (response) {
          return response.text().then(function (text) {
            var json = null;
            if (text) {
              try {
                json = JSON.parse(text);
              } catch (e) {
                json = null;
              }
            }
            return {status: response.status, headers: response.headers, text: text, json: json};
          });
        });
  }

  function get(path) {
    return call('GET', path);
  }

  function del(path) {
    return call('DELETE', path);
  }

  function postJson(path, bodyText) {
    return call('POST', path, bodyText, {'Content-Type': 'application/json'});
  }

  function putJson(path, bodyText) {
    return call('PUT', path, bodyText, {'Content-Type': 'application/json'});
  }

  // -------------------------------------------------------------- отказы

  var REASON_TEXT = {
    UNKNOWN_FLOW: 'Такого потока нет',
    FLOW_IS_ACTIVE: 'Поток активен — прежде чем менять документ, остановите его',
    FLOW_NOT_CONFIGURED: 'У потока нет сохранённой конфигурации',
    DOCUMENT_REJECTED: 'Документ не прошёл проверку',
    CONCURRENT_SAVE: 'Документ потока сохранил кто-то другой, пока вы его редактировали',
    FLOW_CARRIES_SYNC_FACTS: 'За потоком есть факты синхронизации; удаление не выполняется',
    FLOW_STILL_REFERENCED: 'На поток ссылаются данные, оставшиеся от его работы; удаление не выполняется',
    CONCURRENT_STATE_CHANGE: 'Состояние потока изменил кто-то другой; перечитайте поток и повторите',
    UNSERVED_CONNECTOR: 'Сторона называет коннектор, которого это развёртывание не обслуживает',
    SYSTEM_UNAVAILABLE: 'Внешняя система не ответила или не приняла учётные данные коннектора',
    // Три исхода чтения записи разведены поверхностью намеренно (DRY-11): они
    // отправляют оператора в три разных места — к идентификатору, к учётным
    // данным, к самой системе, — и общее «Запрос отклонён» это разведение теряет.
    RECORD_NOT_FOUND: 'Записи с таким идентификатором в системе нет',
    ACCESS_DENIED: 'Система отказала в доступе к записи; это не отсутствие записи',
    UNKNOWN_SELECTION: 'Документ не объявляет выборки с таким именем',
    // Два самых вероятных отказа переименования, и они отправляют оператора в
    // разные места: «занято» — искать поток, который так уже назван,
    // «нечитаемо» — править то, что он набрал. Общее «Запрос отклонён» это
    // разведение теряет ровно так же, как на паре выше (DRY-11).
    FLOW_NAME_TAKEN: 'Такое имя уже носит другой поток развёртывания (сравнение не различает регистр и краевые пробелы)',
    FLOW_NAME_UNUSABLE: 'Такое имя именем быть не может — пустое, из одних пробелов или слишком длинное',
    // Отказ D146 — тот, у которого есть выход, и выход обязан быть назван:
    // общее «Запрос отклонён» превращает его в тупик, ради выхода из которого
    // поверхность и пишет своё тело (FAPI-3.5, COV-13).
    COVERAGE_ENUMERATION_IN_PROGRESS: 'Идёт перечисление покрытия — документ не сохраняется, пока оно идёт; отмените его на вкладке «Покрытие» или дождитесь конца',
    NO_ENUMERATION_IN_PROGRESS: 'По этой выборке и стороне перечисление не идёт',
    NO_COVERAGE_RESULT: 'По этой выборке и стороне перечисление ещё не выполнялось',
    MALFORMED_REQUEST: 'Тело запроса не удалось разобрать как JSON',
    ILLEGAL_STATE_TRANSITION: 'Такой переход состояния не поддерживается',
    INTERNAL_ERROR: 'Внутренняя ошибка сервиса; подробности — в журнале сервиса',
    // Отказы решений по одной паре (DEC-2 … DEC-5): каждый отправляет оператора
    // в своё место, и общее «Запрос отклонён» это разведение теряет.
    NOT_THIS_CAUSE: 'Эта форма решения к такой причине неприменима',
    INCIDENT_CLOSED: 'Инцидент уже закрыт: пара прошла, и показанного больше нет',
    DIRECTION_SUPPRESSED: 'Направление закрыто: запись туда объявила бы направление вне его секции',
    MASTER_WINS_BY_ABSENCE: 'Побеждает отсутствие значения: этим путём платформа ничего не очищает',
    DELETIONS_NOT_DECLARED: 'Поток не объявляет перенос удалений',
    DELETION_NOT_SUPPORTED: 'Система принимающей стороны удаление не поддерживает',
    NO_SUCH_PAIR: 'Такой пары нет',
    PAIR_PENDING: 'Пара в PENDING — это дело двери создания, а не перечитывания',
    PAIR_SKIPPED: 'Пара подавлена правилом и выходит по нему',
    PAIR_DELETED: 'Пара — надгробие; оно принадлежит сверке',
    NO_DOCUMENT: 'У потока нет документа',
    INCOMPLETE_RESOLUTION: 'Решению не хватает того, что требует его форма'
  };

  /** UI-10.1: русское пояснение, и рядом с ним — код причины и место в документе как есть. */
  function describeError(json, fallbackText) {
    if (!json || !json.reason) {
      return fallbackText || 'Запрос не выполнен';
    }
    var text = REASON_TEXT[json.reason] || 'Запрос отклонён';
    return text + ' [' + json.reason + ']';
  }

  /**
   * Обработчик отклонённого промиса, показывающий отказ там же, где показаны
   * остальные. Цепочка без него оставляет оператора вообще без реакции на
   * нажатие — хуже любого сообщения об ошибке.
   */
  function reportFailure(elementId) {
    return function (e) {
      setText(elementId, 'Запрос не выполнен: ' + (e && e.message ? e.message : String(e)));
      show(elementId);
    };
  }

  // ------------------------------------------------------------- экраны

  /** Экран, показанный сейчас, — то, куда возвращает «Назад» с поиска (UI-15.3). */
  var currentView = 'login';

  function showView(name) {
    currentView = name;
    if (name !== 'flow' && name !== 'diff') {
      stopProgressRefresh();
      currentFlowId = null;
    }
    if (name === 'health') {
      healthRefresh.want();
    } else {
      healthRefresh.forget();
    }
    ['login', 'health', 'search', 'flow', 'diff', 'pair'].forEach(function (v) {
      if (v === name) {
        show('view-' + v);
      } else {
        hide('view-' + v);
      }
    });
    if (name === 'login') {
      hide('topbar');
    } else {
      show('topbar');
    }
  }

  // --------------------------------------------------------------- вход

  /*
   * Принятые учётные данные переживают перезагрузку страницы, потому что лежат
   * в `sessionStorage` вкладки (UI-3.3). Три свойства выбора, и каждое несущее:
   *
   * - браузер НЕ прикладывает содержимое хранилища к запросам сам — его
   *   читает только этот файл. Окружающих учётных данных, на отсутствии
   *   которых стоит отключённая защита от подделки межсайтовых запросов (Р5,
   *   FAPI-11.3), не возникает, как не возникало при хранении в памяти;
   * - хранилище вкладки, а не `localStorage`: закрытая вкладка уносит вход с
   *   собой, и пароль не остаётся в профиле браузера на диске;
   * - ключ несёт префикс развёртывания: хранилище делится по origin, а не по
   *   пути, и два развёртывания под одним хостом за обратным прокси (Р13)
   *   иначе подменяли бы друг другу вход.
   *
   * Цена названа в docs/deployment.md: пароль в хранилище читаем всяким
   * скриптом того же origin, открытым в этой вкладке.
   */
  var CREDENTIALS_KEY = 'tasksyncronizer.credentials ' + BASE;

  /*
   * Доступ к хранилищу может бросить — так браузер отвечает на закрытое
   * хранилище (приватный режим, запрет сайта). Вход от этого не ломается: он
   * просто не переживает перезагрузку.
   */
  function rememberCredentials(accepted) {
    try {
      window.sessionStorage.setItem(CREDENTIALS_KEY, JSON.stringify(accepted));
    } catch (e) {
      // хранилище закрыто — вход живёт до перезагрузки
    }
  }

  function rememberedCredentials() {
    try {
      var stored = JSON.parse(window.sessionStorage.getItem(CREDENTIALS_KEY));
      return stored && typeof stored.username === 'string' && typeof stored.password === 'string'
          ? {username: stored.username, password: stored.password}
          : null;
    } catch (e) {
      return null;
    }
  }

  function forgetCredentials() {
    credentials = null;
    try {
      window.sessionStorage.removeItem(CREDENTIALS_KEY);
    } catch (e) {
      // хранилище закрыто — в нём и нечего забывать
    }
  }

  /**
   * Предъявить учётные данные поверхности; принятые — запомнить и открыть
   * стартовый экран.
   *
   * Отказом считается только 401. Ответ 502 от обратного прокси, пока сервис
   * перезапускается, об учётных данных не говорит ничего — а перезагружают
   * страницу как раз тогда, — поэтому запомненное он не стирает и назван как
   * недоступность, а не как неверный пароль.
   *
   * @param refusalText что сказать, если поверхность учётные данные не приняла
   */
  function signIn(attempted, refusalText) {
    credentials = attempted;
    return get(API_BASE).then(function (r) {
      if (r.status === 200) {
        rememberCredentials(attempted);
        setText('topbar-user', attempted.username);
        openStartScreen();
        return;
      }
      if (r.status === 401) {
        // UI-3.2: отказ и возврат к форме, ни одного факта о потоке не показано.
        forgetCredentials();
        showLoginError(refusalText);
        return;
      }
      credentials = null;
      showLoginError('Не удалось обратиться к поверхности (HTTP ' + r.status + ')');
    }).catch(function () {
      credentials = null;
      showLoginError('Не удалось обратиться к поверхности');
    });
  }

  function showLoginError(text) {
    showView('login');
    setText('login-error', text);
    show('login-error');
  }

  /**
   * Загрузка страницы: вход, запомненный вкладкой, проверяется поверхностью
   * заново, а не принимается на веру — пароль могли сменить, пока вкладка
   * была открыта (UI-3.5). Пока ответа нет, форма не показывается: её мелькание
   * читалось бы как «вход потерян».
   */
  function restoreSignIn() {
    var remembered = rememberedCredentials();
    showView('login');
    if (!remembered) {
      return;
    }
    hide('view-login');
    signIn(remembered, 'Запомненные вкладкой учётные данные больше не принимаются — войдите заново');
  }

  function initLogin() {
    on('login-form', 'submit', function (event) {
      event.preventDefault();
      hide('login-error');
      signIn({username: byId('login-username').value, password: byId('login-password').value},
          'Неверные имя пользователя или пароль');
    });

    on('logout-button', 'click', function () {
      forgetCredentials();
      currentFlowId = null;
      currentFlowSummary = null;
      showView('login');
    });
  }

  // ------------------------------------------------- таймеры оболочки (UI-19)

  /**
   * Периодическое обновление панели — и ОДНО правило на все такие панели.
   *
   * Таймер работает, только когда выполнено оба: экран, которому панель
   * принадлежит, открыт, И вкладка видна. Второе условие — не оптимизация:
   * иначе цена платится за экран, на который никто не смотрит, и растёт с
   * числом забытых открытых вкладок, а не с числом операторов, — а чтение
   * здоровья развёртывания (OPS-20) есть самый дорогой запрос, который
   * платформа выполняет по таймеру, а не по действию человека.
   *
   * Один тип на все таймеры, а не признак видимости, дописанный в каждый:
   * два таймера с разными правилами про одно и то же через полгода читаются
   * как недосмотр в одном из них.
   */
  function Refresher(periodMs, run) {
    this.periodMs = periodMs;
    this.run = run;
    this.wanted = false;
    this.timer = null;
    refreshers.push(this);
  }

  var refreshers = [];

  Refresher.prototype.want = function () {
    this.wanted = true;
    this.sync();
  };

  Refresher.prototype.forget = function () {
    this.wanted = false;
    this.sync();
  };

  Refresher.prototype.sync = function () {
    var shouldRun = this.wanted && tabIsVisible();
    if (shouldRun && this.timer === null) {
      this.timer = window.setInterval(this.run, this.periodMs);
    } else if (!shouldRun && this.timer !== null) {
      window.clearInterval(this.timer);
      this.timer = null;
    }
  };

  /**
   * Отсутствие признака читается как «видна»: так ведёт себя окружение, в
   * котором видимость не объявлена вовсе, и панель, замолчавшая там навсегда,
   * была бы хуже панели, опрашивающей лишнее.
   */
  function tabIsVisible() {
    return document.visibilityState !== 'hidden';
  }

  /**
   * Вкладка сменила видимость. Вернувшаяся не ждёт следующего интервала:
   * ожидание значит показывать устаревшее ровно в тот момент, когда на экран
   * снова смотрят (UI-19.2).
   */
  function visibilityChanged() {
    var visible = tabIsVisible();
    refreshers.forEach(function (refresher) {
      var wasRunning = refresher.timer !== null;
      refresher.sync();
      if (visible && refresher.wanted && !wasRunning) {
        refresher.run();
      }
    });
  }

  // ------------------------------------- стартовый экран: здоровье потоков

  /**
   * Период самообновления дашборда — КОНСТАНТА ОБОЛОЧКИ (UI-19).
   *
   * Не свойство развёртывания и не число, присылаемое поверхностью: доставить
   * его в браузер нечем — `ui/` не несёт ни одного бина, — а отдельное чтение
   * настроек было бы поверхностью, чьё содержимое одно число, и вторым местом,
   * которое надо держать в согласии. Довод против настройки как таковой — тот
   * же, которым UI-1 отказал оболочке во второй настройке развёртывания: ручка,
   * которую никто не станет крутить, устаревает не будучи ни разу повёрнутой.
   */
  var HEALTH_REFRESH_MS = 5000;

  /**
   * Строки последнего ответа здоровья, по идентификатору потока.
   *
   * Здесь лежит ОТВЕТ ПОВЕРХНОСТИ, а не то, что из него собрано: ярлык
   * безымянного потока вычисляется при каждой отрисовке из составных этой
   * строки и не хранится нигде (UI-22). Материализовать его «для удобства» —
   * правка в одну строку, которая компилируется и возвращает ровно тот дефект,
   * из-за которого от проставляемого по умолчанию имени отказались.
   */
  var healthRows = {};
  var healthRead = false;

  /** Последний ответ перечня потоков — из него берётся расписание (UI-2.2). */
  var flowSummaries = {};

  /**
   * Отпечаток того, из чего собран ПОКАЗАННЫЙ сейчас перечень потоков.
   *
   * Перечень несёт действия над потоком — «Удалить» в том числе, — поэтому по
   * таймеру он не перерисовывается (UI-8): строка, уехавшая из-под курсора,
   * приводит к действию не по тому потоку, а нажатие, попавшее на перерисовку,
   * проглатывается вовсе. Раздел здоровья над ним перерисовывается — действий
   * над потоком на нём нет.
   *
   * Отсюда обязанность: две таблицы одного экрана, одна из которых свежа, а
   * другая нет, обязаны сказать об этом вслух. Молчание читается как согласие —
   * поток, остановленный платформой между двумя обновлениями, выше назван
   * «остановлен порогом», а ниже по-прежнему «активен», и ни одна строка не
   * говорит, которой верить. Признак «устарело» — тот самый механизм, которым
   * UI-8 обязывает называть появление новых строк в необновляемом списке.
   */
  var flowsShownFingerprint = null;

  /**
   * Тик стартового экрана — ДВА чтения и одна отрисовка.
   *
   * Расписание из здоровья не приходит и прийти не может: `v_flow_health` его
   * не несёт, оно живёт в таблице планировщика и спрашивается через его же API
   * (перечнем потоков). Строка здоровья при этом обязана показать расхождение
   * «активен, а расписание пусто» (UI-2.2) — то есть собирается из ДВУХ
   * ответов. Обновлять на тике только один значит показывать расхождение там,
   * где его нет: поток, запущенный из соседней вкладки, свеж по здоровью и пуст
   * по расписанию, снятому при последнем ручном обновлении, — и так навсегда.
   */
  var healthRefresh = new Refresher(HEALTH_REFRESH_MS, function () {
    refreshStartScreen(false);
  });

  /** Открыть стартовый экран: здоровье развёртывания и перечень потоков как его раздел. */
  function openStartScreen() {
    showView('health');
    refreshStartScreen(true);
  }

  /**
   * Оба чтения стартового экрана, и отрисовка — после обоих.
   *
   * `renderList` разделяет действие оператора и тик таймера: по действию
   * перечень перерисовывается, по тику — только помечается устаревшим.
   */
  function refreshStartScreen(renderList) {
    return Promise.all([readHealth(), readFlows()]).then(function () {
      if (healthRead) {
        renderHealth(healthList());
      }
      if (renderList) {
        renderFlows(flowList());
      } else {
        markFlowsStaleIfChanged();
      }
    });
  }

  /**
   * Здоровье всех потоков развёртывания — ОДНИМ чтением (OPS-20).
   *
   * Обход потоков по одному был бы вторым определением того, что считать
   * открытым (OPS-1), и разошёлся бы с представлением при первой правке любого
   * из них; кроме того, два поля строки по одному потоку недостижимы вовсе —
   * объявленный порог живёт в конфигурационном документе, который отдаётся
   * целиком, а непринятых решений не отдаёт ни один адрес.
   */
  function readHealth() {
    return get(CONSOLE_BASE + '/health').then(function (r) {
      if (r.status !== 200) {
        setText('health-error', describeError(r.json));
        show('health-error');
        return;
      }
      hide('health-error');
      healthRead = true;
      healthRows = {};
      (r.json || []).forEach(function (row) {
        healthRows[row.flowId] = row;
      });
    }).catch(reportFailure('health-error'));
  }

  function flowList() {
    return Object.keys(flowSummaries).map(function (flowId) {
      return flowSummaries[flowId];
    });
  }

  function renderHealth(rows) {
    var tbody = byId('health-tbody');
    tbody.textContent = '';
    rows.forEach(function (row) {
      var tr = document.createElement('tr');
      tr.appendChild(flowLabelCell(row.flowId, row.name, row.sideConnectors, row.selectionKeys,
          'health-error'));
      tr.appendChild(healthStateCell(row));
      tr.appendChild(cellOf(String(row.incidentsOpen)
          + (row.incidentsOpenFlowLevel ? ', из них уровня потока ' + row.incidentsOpenFlowLevel : '')));
      tr.appendChild(thresholdCell(row));
      tr.appendChild(masterCell(row));
      tr.appendChild(cellOf(String(row.decisionsPending)));
      tr.appendChild(attentionCell(row));
      tr.appendChild(cellOf(row.sidesWithProgress
          ? 'сторон прочитано ' + row.sidesDrained + ' из ' + row.sidesWithProgress
              + '; прочитано ' + row.recordsRead + ', записано ' + row.recordsWritten
          : 'не начиналась'));
      // Самый давний опрос опрашиваемой стороны, а не самый свежий: максимум
      // по сторонам прячет сторону, которая встала, за той, что идёт (#90).
      tr.appendChild(cellOf(row.oldestWatermark
          ? row.oldestWatermark + ' (давнее всех опрошена сторона — '
              + (row.leastRecentlyPolledAt || '—') + ')'
          : 'не опрашивался'));

      var actions = document.createElement('td');
      var open = document.createElement('button');
      open.type = 'button';
      open.textContent = 'Открыть';
      open.addEventListener('click', function () {
        openFlow(row.flowId);
      });
      actions.appendChild(open);
      tr.appendChild(actions);
      tbody.appendChild(tr);
    });
    byId('health-empty').classList.toggle('hidden', rows.length > 0);
    byId('health-table').classList.toggle('hidden', rows.length === 0);
    renderThresholdCaveat(rows);
  }

  /**
   * Желаемое состояние — и ДВА расхождения, каждое из которых само по себе
   * молчит.
   *
   * «Остановлен порогом» приходит строкой здоровья, а не выводится сравнением
   * худшей причины с порогом: сравнение соврало бы на потоке, который оператор
   * остановил сам в момент, когда порог заодно достигнут. Оператор, не
   * различивший «я остановил» и «платформа остановила», нажмёт «запустить» и
   * получит остановку снова (OPS-12.1).
   *
   * «Активен, а расписание пусто» читается из перечня потоков — оттуда же,
   * откуда его читает UI-2.2: расписание живёт в таблице планировщика и
   * спрашивается через его же API, а не запросом по внутренней таблице.
   */
  function healthStateCell(row) {
    var cell = document.createElement('td');
    if (row.desiredState === 'ACTIVE') {
      cell.textContent = 'активен';
      var summary = flowSummaries[row.flowId];
      if (summary && (!summary.schedule || summary.schedule.length === 0)) {
        cell.appendChild(document.createTextNode(' '));
        cell.appendChild(badge('расхождение',
            'Желаемое состояние — активен, но в расписании ничего не стоит'));
      }
      var failing = pollTickFailures(summary);
      if (failing) {
        cell.appendChild(document.createTextNode(' '));
        cell.appendChild(badge('такт опроса падает ' + failing.failuresInARow + ' раз подряд',
            'Последний раз — ' + (failing.lastFailureAt || '—') + '. Падающий такт не двигает'
                + ' watermark, как и источник, которому нечего нести, — и другого различия'
                + ' между ними на экране нет. Причина — в строке WARN лога узла.'));
      }
      return cell;
    }
    cell.textContent = row.stoppedByPlatform ? 'остановлен порогом' : 'остановлен';
    if (row.stoppedByPlatform) {
      cell.appendChild(document.createTextNode(' '));
      cell.appendChild(badge('порог',
          'Поток остановила платформа по достижении порога инцидентов (OPS-11.3),'
              + ' а не оператор'));
    }
    return cell;
  }

  /**
   * Худшая причина против порога — и «порог не объявлен» СЛОВАМИ.
   *
   * Пустое место в колонке читается как «порог большой», тогда как поток, не
   * объявивший порога, не останавливается платформой ни при каком числе
   * инцидентов (D131) — и это норма развёртывания, а не отказ.
   */
  /**
   * Окрашивается и превышение порога, а не только сумма «требует человека».
   *
   * Достигнутый порог — это и есть «требует человека»: платформа останавливает
   * поток (OPS-11.3), и дальше он не идёт никуда, пока за него не возьмутся.
   * Снять с него цвет значило бы уравнять его с числом, которое ни к чему не
   * ведёт.
   */
  function thresholdCell(row) {
    var cell = cellOf(thresholdText(row));
    if (reachesThreshold(row.worstCausePairs, row.thresholdPairsPerCause)) {
      cell.className = 'signal-attention';
    }
    return cell;
  }

  /**
   * Частота master-разрешений и число восстановлений — числа строки здоровья,
   * как они приехали (OCC-2, OCC-6). Оболочка их не пересчитывает и флаг
   * превышения не выводит сравнением: флаг — ответ представления (D135).
   *
   * Окрашено превышение и только оно (UI-21): это разногласие людей двух
   * систем о поле, которое кто-то должен уладить, — то есть «требует
   * человека». Не объявленный порог сказан словами: пустое место читалось бы
   * как «порог большой» (D131).
   */
  function masterCell(row) {
    var events = row.masterEvents || 0;
    var text = 'master: ' + events + ' событий';
    if (row.worstMasterField) {
      text += '; худшее поле ' + row.worstMasterField + ' — ' + row.worstMasterFieldEvents;
      if (thresholdDeclared(row.masterAlertEventsPerField)) {
        text += ' из ' + row.masterAlertEventsPerField;
      }
    }
    text += thresholdDeclared(row.masterAlertEventsPerField)
        ? ' (окно ' + row.masterAlertWindow + ')'
        : '; порог master не объявлен, счёт за всё время';
    text += '; восстановлений: ' + (row.restores || 0);
    var cell = cellOf(text);
    if (row.masterAlertExceeded) {
      cell.className = 'signal-attention';
    }
    return cell;
  }

  /**
   * Объявлен ли порог: пустое значение — «не объявлен», а не «большой» (D131).
   */
  function thresholdDeclared(threshold) {
    return threshold !== null && threshold !== undefined;
  }

  /**
   * Дошло ли число пар причины до объявленного порога — ОДНО выражение правила
   * окраски на всю оболочку: им красят и строку здоровья, и сводку по причинам
   * (UI-21, UI-25). Два выражения одного правила разошлись бы при первой правке
   * одного из них, как разошлись бы две склейки ярлыка (UI-22).
   *
   * Нестрогое сравнение при остановке по строгому (`OpenCauseThreshold`) —
   * сознательно: цвет предупреждает о пороге, до которого дошли, а не только о
   * пройденном.
   */
  function reachesThreshold(pairs, threshold) {
    return thresholdDeclared(threshold) && pairs >= threshold;
  }

  function thresholdText(row) {
    if (!thresholdDeclared(row.thresholdPairsPerCause)) {
      return row.worstCausePairs + ' пар; порог не объявлен';
    }
    return row.worstCausePairs + ' из ' + row.thresholdPairsPerCause;
  }

  /**
   * Единственное окрашенное число на экране (UI-21): то, что ждёт человека.
   *
   * Семь цветов на одной колонке — это семь вещей, которые надо помнить, чтобы
   * прочитать таблицу, тогда как вопрос, с которым на неё смотрят, один.
   */
  function attentionCell(row) {
    var byState = row.pairsByState || {};
    var waiting = (byState.NEEDS_ATTENTION || 0) + (byState.ERROR || 0);
    var cell = cellOf(String(waiting));
    if (waiting > 0) {
      cell.className = 'signal-attention';
    }
    return cell;
  }

  function renderThresholdCaveat(rows) {
    var declared = rows.filter(function (row) {
      return thresholdDeclared(row.thresholdPairsPerCause);
    }).length;
    setText('health-caveat-threshold', rows.length > 0 && declared === 0
        ? 'Порога инцидентов не объявляет ни один поток этого развёртывания: платформа не'
            + ' остановит ни один из них ни при каком числе инцидентов (D131). Это норма'
            + ' развёртывания, а не отказ.'
        : 'Поток, не объявивший порога, не будет остановлен платформой ни при каком числе'
            + ' инцидентов (D131). Это норма развёртывания, а не отказ.');
  }

  function cellOf(text) {
    var cell = document.createElement('td');
    cell.textContent = text;
    return cell;
  }

  /**
   * Задание такта опроса из расписания потока, если оно падает подряд (#90).
   *
   * Счёт — планировщика и приходит строкой расписания, как и само расписание
   * (UI-2.2): оболочка его не выводит, а только называет.
   */
  function pollTickFailures(summary) {
    var jobs = (summary && summary.schedule) || [];
    for (var i = 0; i < jobs.length; i++) {
      if (jobs[i].kind === 'POLL_MERGE_TICK' && jobs[i].failuresInARow > 0) {
        return jobs[i];
      }
    }
    return null;
  }

  function badge(text, title) {
    var element = document.createElement('span');
    element.className = 'badge badge-warning';
    element.textContent = text;
    element.title = title;
    return element;
  }

  // ----------------------------------------------------------- список потоков

  var JOB_KIND_LABEL = {
    POLL_MERGE_TICK: 'опрос/слияние',
    INITIAL_LOAD_BATCH: 'первичная загрузка'
  };

  /**
   * Ярлык, выведенный из документа потока: связка коннекторов обеих сторон и
   * ключи выборок — `sferaTasks ↔ msTfs · products` (UI-22).
   *
   * ЭТО ВЫЧИСЛЕНИЕ, А НЕ ЗНАЧЕНИЕ. Ярлык не хранится нигде — ни колонкой, ни
   * кэшем, ни полем состояния оболочки, пережившим перерисовку: сохранённый, он
   * перестаёт быть равным документу в момент, когда в документе переименовали
   * сторону или добавили выборку, и молчит об этом. Вычисляемый — равен
   * документу всегда, потому что он и есть документ. Материализовать его «для
   * удобства» — правка в одну строку, которая компилируется и не ломает ничего,
   * кроме `ShellFlowNamingTest`; тот и стоит здесь ровно за этим.
   *
   * Разбор документа тут читает только имена ключей и никогда не возвращается в
   * документ, поэтому переупорядочивание целочисленных ключей (Р8) ничего не
   * портит: сохранять этот объект обратно некуда.
   */
  /**
   * Разбор документа для ярлыка — и `null` там, где разобрать не удалось.
   *
   * Поверхность уже приняла этот текст, так что отказ разбора здесь означает
   * дефект, а не документ оператора; заголовок при этом обязан сказать «ярлык
   * выводить не из чего», а не уронить обработчик успешного сохранения.
   */
  function parsedOrNull(text) {
    try {
      return JSON.parse(text);
    } catch (e) {
      return null;
    }
  }

  function derivedLabelOf(doc) {
    if (!doc || typeof doc !== 'object') {
      return null;
    }
    var sides = doc.sides && typeof doc.sides === 'object' ? doc.sides : {};
    var connectors = Object.keys(sides).sort().map(function (side) {
      return sides[side] && sides[side].connector;
    }).filter(function (connector) {
      return typeof connector === 'string' && connector !== '';
    });
    var selections = doc.selections && typeof doc.selections === 'object'
      ? Object.keys(doc.selections)
      : [];
    return labelFrom(connectors, selections);
  }

  /**
   * Склейка ярлыка из его составных — ОДНА на оба источника.
   *
   * Составные приходят двумя путями: с открытого документа (экран потока) и
   * строкой здоровья (дашборд и перечень потоков, OPS-20). Склейка при этом
   * одна: две склейки — это два ответа на вопрос «как называется этот поток»,
   * и первая же правка одной из них назвала бы поток на двух экранах
   * по-разному, молча.
   */
  function labelFrom(connectors, selections) {
    var sides = (connectors || []).filter(function (connector) {
      return typeof connector === 'string' && connector !== '';
    });
    var keys = selections || [];
    if (sides.length === 0 && keys.length === 0) {
      return null;
    }
    var sidesLabel = sides.join(' ↔ ');
    if (keys.length === 0) {
      return sidesLabel;
    }
    return sidesLabel ? sidesLabel + ' · ' + keys.join(', ') : keys.join(', ');
  }

  /**
   * Ячейка с именем потока и его идентификатором — одна на дашборд и на
   * перечень потоков (UI-22).
   *
   * Имя, заданное человеком, показывается как есть; где имени нет — ярлык,
   * собранный из составных ТУТ ЖЕ, при отрисовке, и оговорка о том, что имя не
   * задано. Без оговорки два потока, выводящие одинаковый ярлык, читаются как
   * дефект: уникальность объявлена только для имён, заданных человеком.
   *
   * Идентификатор стоит рядом ВСЕГДА и копируется: представления PostgreSQL
   * (OPS-13) и runbook имени не знают, так что оператор, уходящий в psql,
   * переходит между двумя путями разбора по идентификатору и ни по чему
   * другому, — а идентификаторы руками не переписывают.
   */
  function flowLabelCell(flowId, name, connectors, selections, errorElementId) {
    var cell = document.createElement('td');
    cell.className = 'flow-cell';
    var label = document.createElement('span');
    if (name) {
      label.textContent = name;
      cell.appendChild(label);
    } else {
      var derived = healthRead ? labelFrom(connectors, selections) : null;
      // Ярлык набирается моноширинным, а имя, данное человеком, — нет: он
      // склеен из имён коннекторов и ключей выборок, то есть из машинных
      // значений документа, и UI-22 требует, чтобы эти два не читались как одно
      // и то же. Оговорка рядом говорит то же словами; шрифт говорит это до
      // того, как её прочитали.
      //
      // Шрифт достаётся ЯРЛЫКУ, а не ветке: «…» до ответа поверхности и
      // «документ ничего не называет» — текст для человека, и машинными они
      // набирались бы ровно тем разъездом «по значениям», о котором
      // предупреждает докстрока `appendRow`.
      label.textContent = derived || (healthRead ? 'документ ничего не называет' : '…');
      if (derived) {
        label.className = 'mono';
      }
      cell.appendChild(label);
      var note = document.createElement('span');
      note.className = 'derived-note';
      note.textContent = ' (имя не задано — выведено из документа)';
      cell.appendChild(note);
    }
    var value = document.createElement('code');
    value.className = 'flow-id';
    value.textContent = flowId;
    cell.appendChild(value);
    var copy = document.createElement('button');
    copy.type = 'button';
    copy.className = 'button-link';
    copy.textContent = 'Копировать';
    copy.addEventListener('click', function () {
      copyToClipboard(flowId, value, errorElementId);
    });
    cell.appendChild(copy);
    return cell;
  }

  /**
   * Копирование идентификатора — и ТРИ пути, потому что первого в этом
   * развёртывании чаще всего нет (UI-22).
   *
   * `navigator.clipboard` существует только в защищённом контексте — https либо
   * localhost. Развёртывание стоит за обратным прокси, а платформа TLS не
   * терминирует, так что обычный http — не исключение, а норма: там этого
   * объекта попросту нет. Молчащая кнопка в этом случае стоит ровно того, ради
   * чего кнопка заведена, — оператор перенабирает UUID руками и узнаёт об этом,
   * вставив в psql не то.
   *
   * Поэтому: выделить текст (клавиатурное копирование остаётся возможным при
   * любом исходе), попробовать современный путь, при его отсутствии или отказе
   * — `document.execCommand('copy')` поверх выделения. Он устарел, но в
   * незащищённом контексте работает, а замены ему там нет. Если не сработало и
   * это — сказать вслух, там же, где показаны остальные отказы.
   */
  function copyToClipboard(text, element, errorElementId) {
    var selected = selectText(element);
    var report = function (copied) {
      if (!errorElementId) {
        return;
      }
      if (copied) {
        hide(errorElementId);
        return;
      }
      setText(errorElementId, selected
        ? 'Скопировать не удалось: браузер не дал доступа к буферу обмена. Идентификатор выделен —'
            + ' скопируйте его клавиатурой.'
        : 'Скопировать не удалось: браузер не дал доступа к буферу обмена.');
      show(errorElementId);
    };
    if (typeof navigator !== 'undefined' && navigator && navigator.clipboard
        && navigator.clipboard.writeText) {
      // Промис отклоняется, когда окно не в фокусе или разрешение не выдано, —
      // необработанный, он оставляет нажатие вообще без реакции.
      navigator.clipboard.writeText(text).then(function () {
        report(true);
      }, function () {
        report(copyBySelection(selected));
      });
      return;
    }
    report(copyBySelection(selected));
  }

  /** Выделяет текст элемента; false — если браузер выделять не дал. */
  function selectText(element) {
    if (!element || typeof window === 'undefined' || !window.getSelection
        || !document.createRange) {
      return false;
    }
    try {
      var range = document.createRange();
      range.selectNodeContents(element);
      var selection = window.getSelection();
      selection.removeAllRanges();
      selection.addRange(range);
      return true;
    } catch (e) {
      return false;
    }
  }

  /** Копирование выделенного устаревшим путём — единственным, что есть по http. */
  function copyBySelection(selected) {
    if (!selected || !document.execCommand) {
      return false;
    }
    try {
      return document.execCommand('copy') === true;
    } catch (e) {
      return false;
    }
  }

  function formatSchedule(schedule) {
    if (!schedule || schedule.length === 0) {
      return '—';
    }
    return schedule.map(function (job) {
      var label = JOB_KIND_LABEL[job.kind] || job.kind;
      var when = job.nextExecution ? new Date(job.nextExecution).toLocaleString('ru-RU') : '—';
      return label + ': ' + when;
    }).join('; ');
  }

  /**
   * Перечень потоков читается и на тике, и по действию — а показывается
   * по-разному.
   *
   * Читается он на тике потому, что расписание приходит ТОЛЬКО отсюда, а
   * расхождение «активен, а расписание пусто» показывает и строка здоровья
   * (UI-2.2): свежая половина плюс устаревшая дают расхождение там, где его
   * нет. Показывается — только по действию оператора, потому что по строкам
   * перечня выполняются действия (UI-8).
   */
  function readFlows() {
    hide('flows-error');
    return get(API_BASE).then(function (r) {
      if (r.status !== 200) {
        setText('flows-error', describeError(r.json));
        show('flows-error');
        return;
      }
      flowSummaries = {};
      (r.json || []).forEach(function (flow) {
        flowSummaries[flow.flowId] = flow;
      });
    }).catch(reportFailure('flows-error'));
  }

  /**
   * Перечень разошёлся с тем, что ответила поверхность, — сказать об этом.
   *
   * Сравнивается не ответ целиком, а всё, из чего строка перечня собрана:
   * сводка потока и составные его ярлыка из строки здоровья (UI-22).
   * Переименованный из соседней вкладки поток меняет только вторую половину, и
   * перечень, молчащий о ней, называет поток прежним именем прямо под свежим
   * именем в таблице выше.
   */
  function markFlowsStaleIfChanged() {
    if (flowsShownFingerprint === null) {
      // Показывать ещё нечего: первый показ — не «обновление», и признака он не
      // требует.
      renderFlows(flowList());
      return;
    }
    byId('flows-stale').classList.toggle(
        'hidden', fingerprintOf(flowList()) === flowsShownFingerprint);
  }

  /**
   * Из чего собрана строка перечня — ровно то, что оператор на ней читает.
   *
   * Не глубокое сравнение ответов: поверхность вправе менять поля, которых
   * перечень не показывает, и признак «устарело», зажигающийся от них, оператор
   * научится не замечать за неделю.
   */
  function fingerprintOf(list) {
    return JSON.stringify((list || []).map(function (flow) {
      var health = healthRows[flow.flowId] || {};
      return [flow.flowId, flow.name, flow.desiredState, flow.configured, flow.configVersion,
        formatSchedule(flow.schedule), health.name,
        (health.sideConnectors || []).join('|'), (health.selectionKeys || []).join('|')];
    }));
  }

  function healthList() {
    return Object.keys(healthRows).map(function (flowId) {
      return healthRows[flowId];
    });
  }

  function renderFlows(list) {
    var tbody = byId('flows-tbody');
    tbody.textContent = '';
    list.forEach(function (flow) {
      var row = document.createElement('tr');

      var health = healthRows[flow.flowId];
      row.appendChild(flowLabelCell(flow.flowId, flow.name,
          health && health.sideConnectors, health && health.selectionKeys, 'flows-error'));

      var stateCell = document.createElement('td');
      stateCell.textContent = flow.desiredState === 'ACTIVE' ? 'активен' : 'остановлен';
      var diverged = flow.desiredState === 'ACTIVE' && (!flow.schedule || flow.schedule.length === 0);
      if (diverged) {
        var badge = document.createElement('span');
        badge.className = 'badge badge-warning';
        badge.textContent = 'расхождение';
        badge.title = 'Желаемое состояние — активен, но в расписании ничего не стоит';
        stateCell.appendChild(document.createTextNode(' '));
        stateCell.appendChild(badge);
      }
      row.appendChild(stateCell);

      var configuredCell = document.createElement('td');
      configuredCell.textContent = flow.configured ? 'да' : 'нет';
      row.appendChild(configuredCell);

      var versionCell = document.createElement('td');
      versionCell.textContent = flow.configVersion;
      row.appendChild(versionCell);

      var scheduleCell = document.createElement('td');
      scheduleCell.textContent = formatSchedule(flow.schedule);
      row.appendChild(scheduleCell);

      var actionsCell = document.createElement('td');
      var openButton = document.createElement('button');
      openButton.type = 'button';
      openButton.textContent = 'Открыть';
      openButton.addEventListener('click', function () {
        openFlow(flow.flowId);
      });
      actionsCell.appendChild(openButton);

      var deleteButton = document.createElement('button');
      deleteButton.type = 'button';
      deleteButton.className = 'button-danger';
      deleteButton.textContent = 'Удалить';
      deleteButton.addEventListener('click', function () {
        deleteFlow(flow.flowId);
      });
      actionsCell.appendChild(deleteButton);

      row.appendChild(actionsCell);
      tbody.appendChild(row);
    });
    // Показанное сравнялось с прочитанным: признак снимается здесь и только
    // здесь — иначе он гаснет от нажатия, ничего не обновившего.
    flowsShownFingerprint = fingerprintOf(list);
    hide('flows-stale');
  }

  function createFlow() {
    hide('flows-error');
    postJson(API_BASE, undefined).then(function (r) {
      if (r.status !== 201) {
        setText('flows-error', describeError(r.json));
        show('flows-error');
        return;
      }
      openFlow(r.json.flowId);
    }).catch(reportFailure('flows-error'));
  }

  function deleteFlow(flowId) {
    if (!window.confirm('Удалить поток ' + flowId + '? Это необратимо.')) {
      return;
    }
    hide('flows-error');
    del(API_BASE + '/' + flowId).then(function (r) {
      if (r.status !== 204) {
        // UI-5.5: причина названа, а не общее сообщение.
        setText('flows-error', describeError(r.json, 'Удаление отклонено'));
        show('flows-error');
        return;
      }
      // Оба чтения: удалённый поток уходит и из перечня, и из здоровья, а
      // строка здоровья, пережившая своё удаление, ведёт в поток, которого нет.
      refreshStartScreen(true);
    }).catch(reportFailure('flows-error'));
  }

  // ------------------------------------------------------------ поток: общее

  /**
   * Открывает поток, предварительно забыв предыдущий.
   *
   * Сброс не косметика. Без него неуспешное чтение сводки или документа
   * (401 после смены учётных данных, 500 на сбое базы) оставляет в редакторе
   * документ прошлого потока, `loadedDocumentText` равен ему же — значит
   * «есть несохранённые правки» отвечает «нет» и не предупреждает, — а
   * «Сохранить» отправляет документ потока A под идентификатором потока B.
   * Поверхность такое примет: она не знает, что документ не от этого потока.
   */
  function openFlow(flowId) {
    currentFlowId = flowId;
    currentFlowSummary = null;
    currentTab = 'document';
    incidentsShown = 0;
    hide('flow-action-error');
    currentFlowDocument = null;
    hide('incidents-decision-note');
    byId('incidents-new-badge').classList.add('hidden');
    forgetDocument();
    byId('revisions-tbody').textContent = '';
    byId('incidents-tbody').textContent = '';
    // Список принадлежит потоку: оставленный, он доставался бы фильтру и
    // переходам из сводки этого потока, пока его собственный список не прочитан.
    incidentsLoaded = null;
    setText('incidents-shown', '');
    // Причина принадлежит потоку: условие, пережившее смену потока, сузило бы
    // список другого потока до отпечатка, которого у него нет.
    forgetCauses();
    // Перечень пар состояния принадлежит потоку, а не экрану: раскрытым он
    // пережил бы смену потока и показал бы чужие пары под именем этого.
    collapsePairsInState();
    renderFlowStateBar();
    // Панели без действий тянутся по интервалу, пока открыт поток, и
    // останавливаются вместе с ним: таймер, переживший уход с экрана, опрашивает
    // поток, на который никто не смотрит (UI-8.3).
    startProgressRefresh();
    switchTab('document');
    showView('flow');
    renderFlowHeading();
    renderThresholdNote();
    forgetCoverage();
    refreshRunningCoverage();
    refreshFlowSummary();
    // Открытие потока — единственное место, где документ загружается без
    // проверки на несохранённые правки: они уже отброшены сбросом выше, и
    // предупреждать о правках потока, который оператор закрыл, поздно.
    loadDocument();
  }

  /**
   * Ответ пришёл на тот поток, который открыт сейчас?
   *
   * Два открытия подряд дают два запроса, и ответ первого может прийти
   * вторым — с документом и состоянием чужого потока под именем текущего.
   */
  function stillOpen(flowId) {
    return flowId === currentFlowId;
  }

  /**
   * Желаемое состояние и расписание — без документа. «Обновить» на панели
   * потока умышленно не трогает редактор (UI-6.2): документ обновляет
   * отдельная кнопка «Перечитать», которая проверяет несохранённые правки.
   */
  function refreshFlowSummary() {
    var flowId = currentFlowId;
    get(API_BASE + '/' + flowId).then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      if (r.status !== 200) {
        // Состояние потока не прочитано — бар состояния не должен продолжать
        // описывать то, что было прочитано в прошлый раз (тем более о другом
        // потоке): он гасится, а «Запустить»/«Остановить»/«Сохранить» с ним.
        currentFlowSummary = null;
        renderFlowStateBar();
        setText('flow-action-error', describeError(r.json));
        show('flow-action-error');
        return;
      }
      currentFlowSummary = r.json;
      renderFlowStateBar();
      renderFlowHeading();
      if (currentTab === 'history') {
        loadHistory();
      }
    }).catch(reportFailure('flow-action-error'));
  }

  /**
   * Заголовок экрана потока: имя, а там, где имени нет, — ярлык, выведенный из
   * документа, с прямой оговоркой, что имя не задано (UI-22).
   *
   * Ярлык собирается ЗДЕСЬ, при каждой отрисовке, из документа, лежащего в
   * `currentFlowDocument`. Хранится документ, а не ярлык, и разница не
   * словесная: документ — это то, чему ярлык обязан быть равен, и вычисленный
   * из него он равен ему всегда. Поле с готовым ярлыком было бы вторым ответом
   * на «как называется этот поток», расходящимся с первым молча.
   */
  function renderFlowHeading() {
    setText('flow-id', currentFlowId || '');
    var name = currentFlowSummary && currentFlowSummary.name;
    if (name) {
      setText('flow-title', name);
      byId('flow-title').className = '';
      hide('flow-name-derived');
      return;
    }
    var label = derivedLabelOf(currentFlowDocument);
    setText('flow-title', label || 'Поток без имени');
    // Тот же ярлык — тот же шрифт, что и в таблице: склейка одна (UI-22), и
    // разный набор говорил бы «машинное значение» на одном экране и «имя
    // человека» на другом про одну и ту же строку. «Поток без имени» — текст
    // для человека и моноширинным не набирается.
    byId('flow-title').className = label ? 'mono' : '';
    // Сказано прямо, а не подразумевается: два потока, выводящие одинаковый
    // ярлык, — не дефект, потому что уникальны только имена, заданные
    // человеком, и без этой строки одинаковые заголовки читались бы как ошибка.
    setText('flow-name-derived', 'имя не задано — показано выведенное из документа');
    show('flow-name-derived');
  }

  /**
   * Переименование потока — действие, НЕ спрятанное за остановкой (FAPI-18).
   *
   * Имя не входит в конфигурационный документ и потому не подчиняется правилу
   * «остановить → заменить → запустить» (D127): правят его ровно тогда, когда
   * потоков стало много и оператор в них путается, а это чаще всего на ходу.
   *
   * Пустой ответ — это «снять имя», и на поверхность уходит null, а не пустая
   * строка: пустая строка именем не является и была бы отклонена (FAPI-17).
   */
  function renameFlow() {
    var flowId = currentFlowId;
    if (!flowId) {
      return;
    }
    var current = currentFlowSummary && currentFlowSummary.name ? currentFlowSummary.name : '';
    var answer = window.prompt('Имя потока (пустое поле снимет имя):', current);
    if (answer === null) {
      return;
    }
    var name = answer.trim() === '' ? null : answer;
    hide('flow-action-error');
    putJson(API_BASE + '/' + flowId + '/name', JSON.stringify({name: name})).then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      if (r.status !== 200) {
        setText('flow-action-error', describeError(r.json, 'Переименование отклонено'));
        show('flow-action-error');
        return;
      }
      currentFlowSummary = r.json;
      renderFlowHeading();
    }).catch(reportFailure('flow-action-error'));
  }

  function renderFlowStateBar() {
    if (!currentFlowSummary) {
      setText('flow-state-label', 'Желаемое состояние: не прочитано');
      hide('flow-divergence');
      byId('start-flow-button').disabled = true;
      byId('stop-flow-button').disabled = true;
      updateSaveAvailability();
      return;
    }
    var active = currentFlowSummary.desiredState === 'ACTIVE';
    setText('flow-state-label', 'Желаемое состояние: ' + (active ? 'активен' : 'остановлен'));
    var diverged = active && (!currentFlowSummary.schedule || currentFlowSummary.schedule.length === 0);
    if (diverged) {
      show('flow-divergence');
    } else {
      hide('flow-divergence');
    }
    byId('start-flow-button').disabled = active;
    byId('stop-flow-button').disabled = !active;
    updateSaveAvailability();
  }

  function updateSaveAvailability() {
    if (!currentFlowSummary) {
      // Состояние неизвестно — а сохранение принимается только у остановленного
      // потока (FAPI-3). Предложить его, не зная состояния, значит предложить
      // действие, которое поверхность, скорее всего, отклонит.
      byId('save-button').disabled = true;
      setText('save-disabled-reason', 'состояние потока не прочитано — нажмите «Обновить»');
      show('save-disabled-reason');
      return;
    }
    var active = currentFlowSummary.desiredState === 'ACTIVE';
    if (active) {
      // UI-4.1: причина названа, остановка предложена отдельным действием
      // (кнопка «Остановить» уже стоит рядом, в баре состояния).
      byId('save-button').disabled = true;
      setText('save-disabled-reason', 'поток активен, остановите его');
      show('save-disabled-reason');
      return;
    }
    // Вторая причина, по которой документ неподвижен (D146, FAPI-3.5), и
    // названа она ДО нажатия: отказ, приходящий после, оставляет человека
    // гадать, почему сохранение не прошло, — а держит документ его же
    // собственное действие на соседней вкладке (UI-23.1).
    if (coverageRunning.length) {
      byId('save-button').disabled = true;
      setText('save-disabled-reason',
          'идёт перечисление покрытия (' + describeRunningCoverage()
              + ') — отмените его на вкладке «Покрытие» или дождитесь конца');
      show('save-disabled-reason');
      return;
    }
    byId('save-button').disabled = false;
    hide('save-disabled-reason');
  }

  function startFlow() {
    hide('flow-action-error');
    putJson(API_BASE + '/' + currentFlowId + '/state', JSON.stringify({state: 'ACTIVE'})).then(function (r) {
      if (r.status !== 200) {
        setText('flow-action-error', describeError(r.json));
        show('flow-action-error');
        return;
      }
      currentFlowSummary = r.json;
      renderFlowStateBar();
    }).catch(reportFailure('flow-action-error'));
  }

  function stopFlow() {
    hide('flow-action-error');
    putJson(API_BASE + '/' + currentFlowId + '/state', JSON.stringify({state: 'STOPPED'})).then(function (r) {
      if (r.status !== 200) {
        setText('flow-action-error', describeError(r.json));
        show('flow-action-error');
        return;
      }
      currentFlowSummary = r.json;
      renderFlowStateBar();
    }).catch(reportFailure('flow-action-error'));
  }

  function deleteCurrentFlow() {
    if (!window.confirm('Удалить поток ' + currentFlowId + '? Это необратимо.')) {
      return;
    }
    hide('flow-action-error');
    del(API_BASE + '/' + currentFlowId).then(function (r) {
      if (r.status !== 204) {
        setText('flow-action-error', describeError(r.json, 'Удаление отклонено'));
        show('flow-action-error');
        return;
      }
      openStartScreen();
    }).catch(reportFailure('flow-action-error'));
  }

  /** Каждая вкладка потока и то, что она подгружает при открытии. */
  var TABS = ['document', 'history', 'progress', 'incidents', 'journal', 'coverage',
    'discarded'];

  /**
   * Заметка о том, что поток не объявляет порога инцидентов, — ИЗ ОТВЕТА
   * ПОВЕРХНОСТИ (UI-20).
   *
   * Посчитать её по тексту в редакторе — одна строка: документ уже здесь, ключа
   * в нём нет. Это ровно то, что запрещено дважды: второе вычисление того, что
   * вычисляет платформа (D135), и вердикт оболочки о документе (D133) — а
   * описание документа слабее проверки по построению, так что вывод из него
   * позеленил бы документ, который сохранение отвергает.
   *
   * Места в тексте она не помечает и пометить не может: не объявленный порог
   * НАРУШЕНИЕМ НЕ ЯВЛЯЕТСЯ — документ без него поверхность принимает, и все
   * отгруженные потоки репозитория такие.
   *
   * Молчит там, где ответа нет: здоровье не прочитано — сказать нечего, и
   * догадка была бы тем самым вторым вычислением.
   */
  function renderThresholdNote() {
    var row = healthRows[currentFlowId];
    var note = byId('threshold-note');
    var undeclared = row && !thresholdDeclared(row.thresholdPairsPerCause);
    note.textContent = undeclared
        ? 'Этот поток не объявляет порога инцидентов: платформа не остановит его ни при каком'
            + ' их числе (D131). Нарушением это не является — документ без порога поверхность'
            + ' принимает, и места в тексте здесь не помечено ни одного.'
        : '';
    note.classList.toggle('hidden', !undeclared);
  }

  /**
   * Перечитать заметку о пороге после сохранения документа.
   *
   * Заметка приходит с поверхности и только с неё (UI-20), а несёт её строка
   * здоровья развёртывания (OPS-20) — объявленный порог живёт в
   * конфигурационном документе, и никакое чтение по одному потоку его не
   * отдаёт, включая ответ на само сохранение. На экране потока таймер здоровья
   * погашен, так что без этого чтения аналитик, только что объявивший
   * `incidentThreshold` и сохранивший документ, читает «этот поток не объявляет
   * порога» до возврата на дашборд и обратно — заметку о документе, которого
   * больше нет.
   *
   * Чтение — по ДЕЙСТВИЮ, а не по таймеру: сохранение и есть действие (UI-8.1),
   * а вывести заметку из текста в редакторе запрещено дважды (D133, D135).
   */
  function refreshThresholdNote() {
    var flowId = currentFlowId;
    return readHealth().then(function () {
      if (stillOpen(flowId)) {
        renderThresholdNote();
      }
    });
  }

  function switchTab(name) {
    currentTab = name;
    TABS.forEach(function (tab) {
      var active = tab === name;
      byId('tab-' + tab).classList.toggle('flow-tab-active', active);
      byId('tab-panel-' + tab).classList.toggle('hidden', !active);
    });
    if (name === 'history') {
      loadHistory();
    } else if (name === 'progress') {
      loadProgress();
    } else if (name === 'incidents') {
      loadIncidents();
    } else if (name === 'journal') {
      loadJournal();
    } else if (name === 'discarded') {
      loadFlowDiscarded();
    }
    // Вкладка покрытия ничего не подгружает при открытии: страница
    // перечисления — обращение к чужой системе, и делается оно только явным
    // действием (UI-8.1). Признак идущего перечисления уже прочитан при
    // открытии потока, потому что он нужен вкладке документа.
  }

  // ------------------------------------------------- вкладка: ход синхронизации

  /**
   * Панель без действий обновляется сама (UI-8.3).
   *
   * <p>Граница проходит по действиям, а не по экранам, и по одной причине:
   * страница, перестроившаяся под курсором, приводит к действию по строке,
   * которая только что уехала. Здесь нажимать не по чему, а наблюдение за
   * многочасовой загрузкой без обновления превращается в долбёж по кнопке —
   * тот самый сценарий, ради которого экран заведён (OPS-14).
   */
  var PROGRESS_REFRESH_MS = 5000;

  /**
   * Состояние, под которое раскрыт перечень пар, или null.
   *
   * Панель перерисовывается каждые пять секунд, и без этой памяти перечень,
   * только что раскрытый кнопкой, схлопывается под курсором оператора — тот
   * самый «ряд, который уехал», ради которого UI-8.3 вообще делит панели на
   * те, что обновляются сами, и те, что нет. Строки при этом не перечитываются:
   * перечень читается нажатием, а тянуть его по таймеру значило бы
   * перестраивать под курсором уже сами строки.
   */
  var expandedPairsState = null;

  /**
   * Тот же тип, что и у дашборда, и по той же причине (UI-19): на невидимой
   * вкладке не опрашивает ни один таймер оболочки, а два таймера с разными
   * правилами про одно и то же через полгода читаются как недосмотр в одном
   * из них.
   */
  var progressRefresh = new Refresher(PROGRESS_REFRESH_MS, function () {
    if (currentFlowId && currentTab === 'progress') {
      loadProgress();
    }
    if (currentFlowId) {
      pollForNewIncidents();
    }
  });

  function startProgressRefresh() {
    progressRefresh.want();
  }

  function stopProgressRefresh() {
    progressRefresh.forget();
  }

  function loadProgress() {
    var flowId = currentFlowId;
    return get(CONSOLE_BASE + '/flows/' + flowId + '/progress').then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      hide('progress-error');
      renderProgress(r.json || {});
    }).catch(reportFailure('progress-error'));
  }

  function renderProgress(progress) {
    var pairs = byId('pairs-tbody');
    pairs.textContent = '';
    var byState = progress.pairsByState || {};
    Object.keys(byState).forEach(function (state) {
      var row = appendRow(pairs, [state, String(byState[state])], [0]);
      // Из числа перейти некуда, а карточка адресуется идентификатором пары
      // (UI-15): перечень — то звено, без которого требование «отовсюду, где
      // пара названа, есть переход» невыполнимо (OPS-19).
      var cell = document.createElement('td');
      var show = document.createElement('button');
      show.type = 'button';
      show.textContent = 'Показать';
      show.addEventListener('click', function () {
        showPairsInState(state);
      });
      cell.appendChild(show);
      row.appendChild(cell);
    });
    // Раскрытый перечень переживает самообновление панели и гаснет, только
    // когда состояния, под которое он раскрыт, в раскладке больше нет: тогда
    // его строки уже ни о чём.
    if (expandedPairsState === null
        || !Object.prototype.hasOwnProperty.call(byState, expandedPairsState)) {
      collapsePairsInState();
    }

    var loads = byId('loads-tbody');
    loads.textContent = '';
    (progress.loads || []).forEach(function (load) {
      appendRow(loads, [
        load.selection, load.side, load.scope,
        String(load.recordsRead), String(load.recordsWritten),
        load.drained ? 'прочитана' : 'читается'], [0, 1, 2]);
    });
    byId('links-waiting').classList.toggle('hidden', !progress.linksWaitForEverySelection);

    var watermarks = byId('watermarks-tbody');
    watermarks.textContent = '';
    (progress.watermarks || []).forEach(function (mark) {
      // Сторона, которую поток не опрашивает (FC-10, OPS-14.4). Строка НЕ
      // скрывается: это единственное видимое свидетельство того, с какой
      // отметки продолжится опрос, когда признак вернут (CD-20.2). Но её время
      // замёрзло на последнем опросе, и молча показанное оно читается как
      // поток, переставший работать, — поэтому экран говорит это словом.
      //
      // Признак берётся из ответа поверхности, а не из текста документа в
      // редакторе: второе было бы вторым вычислением того, что считает
      // платформа (D135, UI-20), и разошлось бы с первым на несохранённой
      // правке. `=== false`, а не отрицание: строка без признака — ответ
      // прежнего узла, и опрашиваемой её читать правильнее, чем пометить.
      var unpolled = mark.polled === false;
      var row = appendRow(watermarks, [
        mark.selection, mark.side, mark.scope, mark.watermark,
        WATERMARK_DETECTED_STUB + ' (заглушка)', WATERMARK_SKIPPED_STUB + ' (заглушка)',
        unpolled
          ? mark.advancedAt + ' — сторона не опрашивается: опрос продолжится с этой отметки,'
            + ' когда его вернут; её возраст — не отставание'
          : mark.advancedAt], [0, 1, 2, 3]);
      if (unpolled) {
        row.classList.add('watermark-unpolled');
      }
    });
  }

  /**
   * «Обнаружено» и «пропущено» рядом с watermark — раскладка забрана из мокапа
   * как есть, а числа за ней ЗАГЛУШКИ.
   *
   * Источника у них сегодня нет: `watermark` (V17) счётчиков не несёт, а
   * `прочитано`/`записано` принадлежат первичной загрузке, а не опросу. Живые
   * числа — отдельная работа; раскладка забирается сейчас, потому что
   * переделывать её потом дороже, чем подставить числа.
   *
   * Заглушка НАЗВАНА на экране, и это не вежливость: неназванная константа
   * читается как измерение — ровно то умолчание, которое OPS-21 делает
   * требованием на соседних числах того же экрана.
   */
  var WATERMARK_DETECTED_STUB = 0;
  var WATERMARK_SKIPPED_STUB = 0;

  /**
   * Строка таблицы; вторым аргументом — номера МАШИННЫХ колонок.
   *
   * Машинное значение набирается моноширинным не ради вида: идентификаторы
   * записей, коды причин и состояний, нативные имена полей и ключи выборок
   * СВЕРЯЮТ глазами и переносят в psql, где имени потока нет и разбор идёт по
   * идентификатору и ни по чему другому (UI-22). Пропорциональный шрифт сбивает
   * и сверку — `l` против `1`, `O` против `0`, — и перенос.
   *
   * Номерами колонок, а не признаком у значения: что в колонке машинное,
   * решает КОЛОНКА, а не значение в ней. Разложенное по значениям, оно
   * разъезжается на первой строке, у которой поле пустое.
   *
   * Номера стоят на месте вызова, а не правилом `nth-child` у класса таблицы, и
   * причина в том, что класс — не таблица: под `.incidents-table` ходят четыре
   * разных набора колонок (восемь на вкладке инцидентов, пять в поиске, четыре
   * и три на карточке), под `.pairs-table` — два, под `.pair-table` — два.
   * Правило, привязанное к классу, разметило бы в трёх таблицах из четырёх
   * чужие колонки.
   *
   * Одна колонка на всю оболочку СМЕШАННАЯ — «Что» в журнале, — и размечается
   * построчно; сказано об этом там же, у её вызова.
   *
   * Разметку прикрывает `ShellMachineValuesTest`: вставка колонки без правки
   * массива сдвигает набор молча — отметка времени станет моноширинной,
   * идентификатор пропорциональным, и ошибки не будет.
   */
  function appendRow(tbody, cells, machineColumns) {
    var row = document.createElement('tr');
    var machine = machineColumns || [];
    cells.forEach(function (value, column) {
      var cell = document.createElement('td');
      cell.textContent = value === null || value === undefined ? '' : value;
      if (machine.indexOf(column) >= 0) {
        cell.className = 'mono';
      }
      row.appendChild(cell);
    });
    tbody.appendChild(row);
    return row;
  }

  // ------------------------------------------------------- вкладка: инциденты

  /** Сколько инцидентов было в последний раз, когда список действительно рисовали. */
  var incidentsShown = 0;

  /**
   * Строки последнего ответа поверхности — то, над чем работают фильтр и
   * сортировка.
   *
   * Фильтр КЛИЕНТСКИЙ: список открытых инцидентов приезжает целиком, и
   * серверная фильтрация означала бы параметры у чтения, то есть вторую дорогу
   * к тому же вопросу. Цена этого — строка «показано N из M»: молчание о
   * полноте читается как полнота (тот же довод, которым INSP-2 обязывает поиск
   * называть охват), а у потока с тысячей открытых инцидентов иного способа
   * прочитать экран нет.
   *
   * null — список не прочитан: не открывался у этого потока или последнее чтение
   * отказало. Это не пустой список: «показано 0 из 0» над непрочитанным читается
   * как «открытого нет».
   */
  var incidentsLoaded = null;

  /**
   * Условие «одна причина» — классификатор и отпечаток, выставленные переходом
   * из сводки (UI-18, UI-25), — или null.
   *
   * Принадлежность причине решает отпечаток, пришедший со строкой инцидента, а
   * не сравнение полей детали: сравнение полей — второе вычисление отпечатка,
   * которое разойдётся с настоящим при первом новом поле детали (design Р3).
   * «Обновить» условие не снимает: молча снятый фильтр показал бы весь список
   * под заголовком причины, которой уже нет.
   */
  var incidentsOneCause = null;

  /**
   * Список и сводка по причинам — одним нажатием, и перерисовка дожидается
   * обоих ответов (UI-25.4).
   *
   * Одного момента это не даёт: это два чтения, и инцидент, поднятый между
   * ними, попадает в одно и не попадает в другое. Экран говорит это постоянной
   * оговоркой, а не сверкой чисел — сверка была бы вторым подсчётом того, что
   * посчитала база (design Р8). Отказ каждого из двух показывается на его месте
   * и другой не гасит: старый узел адреса `/causes` не знает вовсе, а сводка
   * при отказавшем списке остаётся ответом на вопрос «что горит».
   */
  function loadIncidents() {
    var flowId = currentFlowId;
    return Promise.all([
      get(CONSOLE_BASE + '/flows/' + flowId + '/incidents').catch(asRefusal),
      get(CONSOLE_BASE + '/flows/' + flowId + '/causes').catch(asRefusal),
      get(CONSOLE_BASE + '/flows/' + flowId + '/latest-decisions').catch(asRefusal)
    ]).then(function (answers) {
      if (!stillOpen(flowId)) {
        return;
      }
      // Последнее решение у строки инцидента и его судьба (DEC-7, OPS-8.6) —
      // одним чтением на весь список. Не прочитано — колонка пуста, а не
      // «решений не было»: о решениях здесь тогда не сказано ничего.
      incidentDecisions = {};
      if (answers[2].status === 200 && Array.isArray(answers[2].json)) {
        answers[2].json.forEach(function (decision) {
          incidentDecisions[decision.incidentId] = decision;
        });
      }
      renderCauses(answers[1]);
      if (answers[0].status !== 200) {
        setText('incidents-error', 'Список инцидентов не прочитан: ' + refusalText(answers[0]));
        show('incidents-error');
        // Не прочитанный заново список не остаётся стоять как свежий — тот же
        // довод, что у сводки, — и не становится пустым: тело отказа не список.
        incidentsLoaded = null;
        showIncidents();
        return;
      }
      hide('incidents-error');
      renderIncidents(answers[0].json || []);
    }).catch(reportFailure('incidents-error'));
  }

  /** Промис, отказавший до ответа, — ответ без статуса, чтобы отказ показывался на своём месте. */
  function asRefusal(e) {
    return {status: 0, json: null, failure: e};
  }

  function refusalText(answer) {
    return answer.failure
        ? (answer.failure.message || String(answer.failure))
        : describeError(answer.json);
  }

  function forgetCauses() {
    incidentsOneCause = null;
    byId('incident-causes-tbody').textContent = '';
    setText('incident-causes-completeness', '');
    hide('incident-causes-error');
    hide('incidents-filter-one-cause');
    hide('incidents-cause-empty');
  }

  /**
   * Сводка по причинам — ровно числа и порядок ответа (UI-25).
   *
   * Ни одного вычисления над инцидентами: итог классификатора пришёл
   * посчитанным базой (пара под двумя причинами одного классификатора в сумме
   * строк сосчиталась бы дважды), раскладка по классификаторам — готовой, а
   * порядок — порядком ответа, с уровнем потока первым (OPS-23). Сложить,
   * сгруппировать или пересортировать здесь — второе вычисление того, что
   * считает база (N8, D135), и первое их расхождение не увидит никто.
   */
  function renderCauses(answer) {
    var tbody = byId('incident-causes-tbody');
    tbody.textContent = '';
    if (answer.status !== 200 || !answer.json) {
      setText('incident-causes-completeness', '');
      setText('incident-causes-error', 'Сводка по причинам не прочитана: ' + refusalText(answer));
      show('incident-causes-error');
      return;
    }
    hide('incident-causes-error');
    var summary = answer.json;
    var classifiers = summary.classifiers || [];
    // Молчание о полноте читается как полнота (UI-18): сказано, что это ВСЕ
    // открытые причины, а число причин названо итогом каждого классификатора.
    setText('incident-causes-completeness', classifiers.length > 0
        ? 'Показаны все открытые причины потока на момент чтения — под итогами своих'
            + ' классификаторов; числа посчитаны поверхностью.'
        : 'Открытых причин у потока на момент чтения нет.');
    classifiers.forEach(function (total) {
      tbody.appendChild(classifierTotalRow(summary, total));
      (total.rows || []).forEach(function (cause) {
        appendCauseRow(tbody, summary, cause);
      });
    });
  }

  /**
   * Итог классификатора — и то, что значат его инциденты уровня потока.
   *
   * Говорит об этом итог, а не только строка причины уровня потока, потому что
   * причина с одной деталью на обоих уровнях приходит одной строкой уровня пары
   * (OPS-23.9): её строка скажет «1 из 2», тогда как при объявленном пороге
   * инцидент уровня потока останавливает поток при любом числе пар (OPS-11.3).
   * Молчание здесь читается как «до порога далеко» (UI-25.7). Выбирается по
   * полям ответа — числу инцидентов уровня потока и порогу, — а не выводом из
   * строк причин: такой вывод был бы вторым вычислением того, что посчитала база.
   */
  function classifierTotalRow(summary, total) {
    var row = document.createElement('tr');
    row.className = 'causes-total';
    var classifier = cellOf(total.classifier);
    classifier.className = 'mono';
    row.appendChild(classifier);
    var numbers = cellOf('итог классификатора — пар: ' + total.pairs + ', причин: ' + total.causes
        + (total.flowLevelIncidents
            ? ', инцидентов уровня потока: ' + total.flowLevelIncidents
            : ''));
    numbers.colSpan = 5;
    row.appendChild(numbers);
    var note = cellOf('');
    if (total.flowLevelIncidents) {
      var declared = thresholdDeclared(summary.threshold);
      note.textContent = declared
          ? 'Инцидент уровня потока при объявленном пороге останавливает поток при любом числе'
              + ' пар (OPS-11.3) — и тогда, когда строка его причины стоит уровнем пары.'
          : 'Порог не объявлен: инцидент уровня потока поток не останавливает (D131).';
      if (declared) {
        note.className = 'signal-attention';
      }
    }
    row.appendChild(note);
    row.appendChild(cellOf(''));
    return row;
  }

  /**
   * Строка причины. Уровень — поле ответа, а не вывод из нуля пар (OPS-23).
   *
   * Окрашено по тому же выражению правила, что строка здоровья
   * (`reachesThreshold`), и сверх того — причина уровня потока при объявленном
   * пороге: она останавливает поток при любом числе пар (OPS-11.3). Без порога
   * не окрашено ничего (UI-21).
   */
  function appendCauseRow(tbody, summary, cause) {
    var flowLevel = cause.level === 'FLOW';
    var row = appendRow(tbody, [
      cause.classifier,
      detailOf(cause),
      flowLevel ? 'уровень потока' : causePairsText(cause.pairs, summary.threshold),
      String(cause.occurrences),
      cause.lastSeenAt,
      flowLevel ? '' : decisionOutcomeText(cause),
      causeNote(summary, cause)], [0, 1]);
    var signalled = flowLevel
        ? thresholdDeclared(summary.threshold)
        : reachesThreshold(cause.pairs, summary.threshold);
    if (signalled) {
      row.children[2].className = 'signal-attention';
    }
    var actions = document.createElement('td');
    var toRows = document.createElement('button');
    toRows.type = 'button';
    toRows.textContent = 'К строкам';
    toRows.addEventListener('click', function () {
      narrowToCause(cause);
    });
    actions.appendChild(toRows);
    row.appendChild(actions);
  }

  /**
   * Что стало с решением по причине — два числа ответа как есть (UI-26, OPS-23).
   *
   * Ни одно не вычисляется здесь, и третье не выводится ни из них, ни из числа
   * пар: разность смешала бы пары, ещё не перечитанные, с парами, по которым
   * причина впервые сработала уже после решения, и первое их расхождение не
   * увидел бы никто (D135). «Решения не было» — словами, а не нулём: ноль
   * читается как «подействовало».
   */
  function decisionOutcomeText(cause) {
    var owed = 'ждут перечитывания: ' + cause.pairsRereadOwed;
    if (cause.pairsRefiredAfterDecision === null || cause.pairsRefiredAfterDecision === undefined) {
      return owed + '; решения не было';
    }
    return owed + '; сработали снова после решения: ' + cause.pairsRefiredAfterDecision;
  }

  /** Порог рядом с числом пар — и «не объявлен» словами, а не пустым местом (OPS-20.2). */
  function causePairsText(pairs, threshold) {
    return thresholdDeclared(threshold)
        ? pairs + ' из ' + threshold
        : pairs + '; порог не объявлен';
  }

  /**
   * Что причина значит для потока — надписи оболочки, выбранные по полям ответа.
   *
   * У расхождения надпись постоянная, одинаковая при двух парах и при трёхстах:
   * число, при котором она менялась бы, было бы суждением оболочки о документе
   * и константой, которую никто не выбирал (UI-20, D133, design Р7).
   */
  function causeNote(summary, cause) {
    var notes = [];
    if (cause.level === 'FLOW') {
      notes.push(thresholdDeclared(summary.threshold)
          ? 'Причина уровня потока: при объявленном пороге останавливает поток при любом числе'
              + ' пар (OPS-11.3).'
          : 'Причина уровня потока; порог не объявлен: поток этим не останавливается (D131).');
    }
    if (cause.classifier === 'BOTH_SIDES_DIVERGED') {
      var fields = (cause.detail && cause.detail.fields) || {};
      notes.push('Поле ' + (fields.canonField || '(не названо)') + ': расхождение предъявляется'
          + ' и платформой не разрешается (OPS-21); много пар на одном поле — повод проверить'
          + ' маппинг этого поля.');
    }
    return notes.join(' ');
  }

  /**
   * Переход из строки сводки к строкам её причины — фильтр над уже приехавшим
   * списком, без запроса (UI-18.2, UI-25.2).
   *
   * Уровень и выборка сбрасываются: сводка считает причину по всему потоку, у
   * представления нет колонки выборки, и сохранённый фильтр показал бы меньше
   * строк, чем обещала строка сводки, — расхождение, которого нет. Порядок не
   * трогается: сортировка — не условие.
   */
  function narrowToCause(cause) {
    incidentsOneCause = {
      classifier: cause.classifier,
      fingerprint: cause.detail ? cause.detail.fingerprint : null,
      label: cause.classifier + ' — ' + detailOf(cause)
    };
    chooseOption('incidents-filter-cause', cause.classifier);
    byId('incidents-filter-level').value = '';
    byId('incidents-filter-selection').value = '';
    showIncidents();
  }

  /** Значение списка, если такой вариант в нём есть, иначе «все» — как это делает браузер. */
  function chooseOption(elementId, value) {
    var select = byId(elementId);
    var present = false;
    for (var i = 0; i < select.children.length; i++) {
      if (select.children[i].value === value) {
        present = true;
      }
    }
    select.value = present ? value : '';
  }

  /**
   * Список с действиями сам не обновляется; о новых сообщает признак (UI-8.3).
   *
   * <p>Считает, а не перерисовывает: перерисовка увела бы строку из-под
   * курсора ровно в тот момент, когда оператор по ней нажимает.
   */
  function pollForNewIncidents() {
    var flowId = currentFlowId;
    get(CONSOLE_BASE + '/flows/' + flowId + '/incidents').then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      var now = (r.json || []).length;
      var badge = byId('incidents-new-badge');
      if (now > incidentsShown) {
        badge.textContent = 'есть новые: ' + (now - incidentsShown);
        badge.classList.remove('hidden');
      } else {
        badge.classList.add('hidden');
      }
    }).catch(function () {
      // Признак «есть новые» — удобство, а не факт о потоке: его пропавший
      // опрос не должен закрашивать экран ошибкой поверх того, что оператор
      // сейчас разбирает.
    });
  }

  function renderIncidents(list) {
    incidentsShown = list.length;
    incidentsLoaded = list;
    byId('incidents-new-badge').classList.add('hidden');
    fillFilterOptions('incidents-filter-cause', list.map(function (incident) {
      return incident.classifier;
    }));
    fillFilterOptions('incidents-filter-selection', list.map(function (incident) {
      return incident.selection;
    }));
    showIncidents();
  }

  /**
   * Пересборка показанного из УЖЕ ПОЛУЧЕННОГО ответа — без единого обращения к
   * поверхности (UI-18.2).
   */
  function showIncidents() {
    var cause = byId('incidents-filter-cause').value;
    var level = byId('incidents-filter-level').value;
    var selection = byId('incidents-filter-selection').value;
    var oneCause = incidentsOneCause;
    byId('incidents-filter-one-cause').classList.toggle('hidden', !oneCause);
    setText('incidents-filter-one-cause-label', oneCause ? 'Одна причина: ' + oneCause.label : '');
    if (incidentsLoaded === null) {
      // Ни «показано N из M», ни «строк этой причины в прочитанном списке нет»:
      // обе фразы — о прочитанном списке, а его нет.
      setText('incidents-shown', '');
      hide('incidents-cause-empty');
      renderIncidentRows([]);
      return;
    }
    var shown = incidentsLoaded.filter(function (incident) {
      if (oneCause && (incident.classifier !== oneCause.classifier
          || !incident.detail || incident.detail.fingerprint !== oneCause.fingerprint)) {
        return false;
      }
      if (cause && incident.classifier !== cause) {
        return false;
      }
      if (level && (incident.pairId ? 'PAIR' : 'FLOW') !== level) {
        return false;
      }
      return !(selection && incident.selection !== selection);
    });
    sortIncidents(shown, byId('incidents-sort').value);
    setText('incidents-shown',
        'Показано ' + shown.length + ' из ' + incidentsLoaded.length + ' приехавших.'
            + ' Фильтр и порядок — над приехавшими строками; поверхность о них не спрашивается.');
    // Ноль показанных строк — то же число, что уже стоит в «показано N из M», а
    // не второй подсчёт: числа сводки со списком не сверяются (design Р8).
    //
    // И только при уровне и выборке на «все» — в том состоянии, в каком список
    // оставляет переход (UI-25.8). Уровень и выборка условие «одна причина» не
    // снимают, они его уточняют; но пусто из-за них — это условие оператора, и
    // совет «Обновить» там ничего не изменит.
    byId('incidents-cause-empty').classList.toggle('hidden',
        !(oneCause && shown.length === 0 && !level && !selection));
    renderIncidentRows(shown);
  }

  function sortIncidents(rows, order) {
    rows.sort(function (left, right) {
      if (order === 'occurrences') {
        return right.occurrences - left.occurrences;
      }
      if (order === 'cause') {
        return String(left.classifier).localeCompare(String(right.classifier));
      }
      return String(right.lastSeenAt).localeCompare(String(left.lastSeenAt));
    });
  }

  /**
   * Значения фильтра — из приехавших строк, а не перечнем в оболочке: свой
   * перечень причин был бы вторым словарём классификаторов рядом с
   * {@code IncidentClassifier}, отстающим от первого молча.
   */
  function fillFilterOptions(elementId, values) {
    var select = byId(elementId);
    var chosen = select.value;
    var distinct = [];
    values.forEach(function (value) {
      if (value && distinct.indexOf(value) < 0) {
        distinct.push(value);
      }
    });
    distinct.sort();
    select.textContent = '';
    var all = document.createElement('option');
    all.value = '';
    all.textContent = 'все';
    select.appendChild(all);
    distinct.forEach(function (value) {
      var option = document.createElement('option');
      option.value = value;
      option.textContent = value;
      select.appendChild(option);
    });
    select.value = distinct.indexOf(chosen) >= 0 ? chosen : '';
  }

  /** Последнее решение по каждому открытому инциденту потока, по идентификатору инцидента. */
  var incidentDecisions = {};

  function renderIncidentRows(list) {
    var tbody = byId('incidents-tbody');
    tbody.textContent = '';
    list.forEach(function (incident) {
      // Какая из двух колонок «запись», а какая «двойник», решает сторона, о
      // которой инцидент: строка денормализована по сторонам A и B, а оператору
      // нужна та запись, о которой речь, и та, которой может не быть.
      var subject = idOn(incident, incident.side);
      var counterpart = idOn(incident, other(incident.side));
      var row = appendRow(tbody, [
        incident.classifier,
        incident.pairId ? 'пара' : 'поток',
        subject || '',
        // Пустая сторона-двойника — не изъян денормализации, а предмет части
        // инцидентов: CREATE_UNCONFIRMED — это пара, не называющая двойника
        // (OPS-2.2).
        incident.pairId && !counterpart ? 'двойник неизвестен' : (counterpart || ''),
        String(incident.occurrences),
        incident.lastSeenAt,
        detailOf(incident),
        decisionText(incidentDecisions[incident.id])], [0, 2, 3, 6]);
      row.appendChild(actionCellFor(incident));
    });
  }

  function idOn(incident, side) {
    return side === 'A' ? incident.externalIdA : (side === 'B' ? incident.externalIdB : null);
  }

  function other(side) {
    return side === 'A' ? 'B' : (side === 'B' ? 'A' : null);
  }

  function detailOf(incident) {
    var fields = (incident.detail && incident.detail.fields) || {};
    return Object.keys(fields).map(function (key) {
      return key + '=' + fields[key];
    }).join(', ');
  }

  function actionCellFor(incident) {
    var cell = document.createElement('td');
    // Переход в карточку — отовсюду, где пара названа и сегодня вести некуда
    // (OPS-19). Инцидент УРОВНЯ ПОТОКА перехода не получает: он не относится ни
    // к одной записи, и колонка пары у него пуста по построению (OPS-3).
    if (incident.pairId) {
      cell.appendChild(cardButton(incident.pairId, 'Карточка пары', 'flow'));
    }
    // По признаку из чтения инцидента, а не по своему списку причин (OPS-26):
    // оболочка своих фактов не несёт, а кнопка, на которую поверхность всегда
    // отвечает 409, — кнопка, которая ничего не делает.
    if (incident.retryable !== false) {
      cell.appendChild(decisionButton(incident, 'RETRY_CAUSE', 'Причина устранена'));
    }
    if (incident.classifier === 'REVISION_REPLAY_BLOCKED') {
      cell.appendChild(decisionButton(incident, 'SKIP_REVISION', 'Пропустить ревизию'));
    }
    return cell;
  }

  function decisionButton(incident, action, label) {
    var button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.addEventListener('click', function () {
      decide(incident, action);
    });
    return button;
  }

  /**
   * Решение фиксирует намерение; применяет его такт потока под его локом
   * (OPS-8). Поэтому оператору говорится «принято, будет применено», а не
   * «готово», — и отдельно то, что у остановленного потока тактов нет вовсе.
   */
  function decide(incident, action) {
    var revision = null;
    if (action === 'SKIP_REVISION') {
      revision = window.prompt('Какую ревизию пропустить?');
      if (!revision) {
        return;
      }
    }
    var body = JSON.stringify({action: action, revision: revision});
    postJson(CONSOLE_BASE + '/incidents/' + incident.id + '/decisions', body).then(function (r) {
      var note = byId('incidents-decision-note');
      note.textContent = (r.json && r.json.status) || 'принято';
      note.classList.remove('hidden');
      // Результат собственного действия — из ответа на него, ничего
      // дополнительно не запрашивая (UI-8.1). Инцидент при этом не исчезает:
      // закрывает его успех повторной обработки, а не вставка решения (OPS-9).
    }).catch(reportFailure('incidents-error'));
  }

  // --------------------------------------------------------- вкладка: журнал

  /**
   * Журнал и принятые сохранения документа — одной лентой, с указанием
   * источника каждой записи (OPS-12.2).
   */
  function loadJournal() {
    var flowId = currentFlowId;
    return Promise.all([
      get(CONSOLE_BASE + '/flows/' + flowId + '/journal'),
      get(API_BASE + '/' + flowId + '/configuration/revisions')
    ]).then(function (answers) {
      if (!stillOpen(flowId)) {
        return;
      }
      hide('journal-error');
      renderJournal(answers[0].json || [], answers[1].json || []);
    }).catch(reportFailure('journal-error'));
  }

  function renderJournal(entries, revisions) {
    var rows = [];
    entries.forEach(function (entry) {
      rows.push({
        at: entry.at,
        what: entry.action,
        // Колонка «Что» СМЕШАННАЯ, и это тот случай, где решение на таблицу не
        // работает: здесь в ней стоит код `operator_journal.action` с закрытым
        // check-ограничением (`FLOW_RENAMED`, `FLOW_STOPPED`) — код состояния,
        // который докстрока `appendRow` называет первым и который в каждой
        // другой таблице этого же экрана набран моноширинным. У строк истории
        // документа в той же колонке стоит «версия N», текст для человека.
        // Молчание здесь читалось бы как «машинного тут нет».
        machine: [1],
        // Пусто там, где действовала платформа: поле не притворяется аудитом,
        // и «я остановил» от «платформа остановила» отличает именно это
        // вместе с самим действием (OPS-12.1, D128).
        who: entry.actor || '(платформа)',
        why: entry.reason || '',
        from: 'журнал'
      });
    });
    revisions.forEach(function (revision) {
      rows.push({
        at: revision.createdAt,
        what: 'версия ' + revision.version,
        machine: [],
        who: '',
        why: '',
        from: 'история документа'
      });
    });
    rows.sort(function (a, b) {
      return String(b.at).localeCompare(String(a.at));
    });
    var tbody = byId('journal-tbody');
    tbody.textContent = '';
    rows.forEach(function (row) {
      appendRow(tbody, [row.at, row.what, row.who, row.why, row.from], row.machine);
    });
  }

  // --------------------------------------------------------- вкладка: документ

  function isDirty() {
    if (!editor) {
      return false;
    }
    return editor.getValue() !== loadedDocumentText;
  }

  function loadDocument() {
    var flowId = currentFlowId;
    return get(API_BASE + '/' + flowId + '/configuration').then(function (r) {
      return ensureEditor().then(function () {
        if (!stillOpen(flowId)) {
          return;
        }
        if (r.status === 404) {
          currentFlowDocument = null;
          renderFlowHeading();
          setDocumentText('', null);
          renderCatalogNote();
          // Не руками: clearViolations вдобавок опустошает перечень нарушений и
          // снимает маркеры с модели. Спрятанная панель с чужими нарушениями
          // внутри всплыла бы при следующей проверке — красными подчёркиваниями
          // другого потока по пустому документу.
          clearViolations();
          return;
        }
        if (r.status !== 200) {
          setText('flow-action-error', describeError(r.json));
          show('flow-action-error');
          return;
        }
        var version = r.headers.get('X-Flow-Config-Version');
        // Документ, а не выведенный из него ярлык: заголовок собирает ярлык
        // сам, при каждой отрисовке (UI-22).
        currentFlowDocument = r.json;
        renderFlowHeading();
        setDocumentText(r.text, version);
        clearViolations();
        ensureFieldCatalogsOfDocument();
      });
    }).catch(reportFailure('flow-action-error'));
  }

  /** Забыть документ открытого потока: редактор, база сравнения, нарушения, подпись версии. */
  function forgetDocument() {
    loadedDocumentText = '';
    loadedDocumentVersion = null;
    setText('document-version-label', '');
    if (editor) {
      editor.setValue('');
    }
    clearViolations();
    hide('hints-note');
    hide('dry-run-error');
    hideDryRunResult();
  }

  function setDocumentText(rawText, version) {
    var formatted = rawText ? formatForDisplay(rawText) : '';
    editor.setValue(formatted);
    loadedDocumentText = formatted;
    // Какой версии документ лежит в редакторе — не подпись, а число: по нему
    // вкладка покрытия решает, про тот ли документ её указатели (UI-23.2).
    loadedDocumentVersion = version === null || version === undefined
        ? null
        : Number(version);
    setText('document-version-label', version !== null && version !== undefined
        ? 'версия документа: ' + version
        : 'документ не настроен');
  }

  function reloadDocument() {
    if (isDirty() && !window.confirm('Есть несохранённые правки — перечитать документ и потерять их?')) {
      return;
    }
    loadDocument();
  }

  function clearViolations() {
    hide('violations-panel');
    byId('violations-list').textContent = '';
    if (editor) {
      window.monaco.editor.setModelMarkers(editor.getModel(), 'flow-admin', []);
    }
  }

  /**
   * UI-5.1: нарушения показаны на своих местах в документе.
   *
   * `submittedText` — тот самый текст, который был отправлен на поверхность
   * и про который она ответила: места считаются по нему, а не по тому, что
   * когда-то было загружено, и не по содержимому редактора на момент ответа
   * (оператор мог править дальше, пока запрос шёл).
   */
  function renderViolations(violations, submittedText) {
    var positions = positionsOf(submittedText);
    var list = byId('violations-list');
    list.textContent = '';
    var markers = [];
    violations.forEach(function (violation) {
      var item = document.createElement('li');
      item.className = 'violation-item';

      var source = document.createElement('span');
      source.className = 'violation-source';
      source.textContent = '[' + violation.source + '] ';
      item.appendChild(source);

      var path = document.createElement('span');
      path.className = 'violation-path';
      path.textContent = violation.path + ' ';
      item.appendChild(path);

      item.appendChild(document.createTextNode(violation.message));

      var position = positions.get(violation.path);
      if (position) {
        item.addEventListener('click', function () {
          editor.revealLineInCenter(position.startLineNumber);
          editor.setPosition({lineNumber: position.startLineNumber, column: position.startColumn});
          editor.focus();
        });
        markers.push({
          severity: window.monaco.MarkerSeverity.Error,
          startLineNumber: position.startLineNumber,
          startColumn: position.startColumn,
          endLineNumber: position.endLineNumber,
          endColumn: position.endColumn,
          message: '[' + violation.source + '] ' + violation.message
        });
      }
      list.appendChild(item);
    });
    window.monaco.editor.setModelMarkers(editor.getModel(), 'flow-admin', markers);
    show('violations-panel');
  }

  function validateDocument() {
    hide('flow-action-error');
    var text = editor.getValue();
    postJson(API_BASE + '/' + currentFlowId + '/configuration/validate', text).then(function (r) {
      if (r.status === 200) {
        clearViolations();
        window.alert('Нарушений нет — сохранение приняло бы этот документ.');
        return;
      }
      if (r.json && r.json.reason === 'DOCUMENT_REJECTED') {
        renderViolations(r.json.violations || [], text);
        return;
      }
      setText('flow-action-error', describeError(r.json));
      show('flow-action-error');
    }).catch(reportFailure('flow-action-error'));
  }

  function saveDocument() {
    hide('flow-action-error');
    var text = editor.getValue();
    putJson(API_BASE + '/' + currentFlowId + '/configuration', text).then(function (r) {
      if (r.status === 200) {
        clearViolations();
        var version = r.headers.get('X-Flow-Config-Version');
        loadedDocumentText = text;
        loadedDocumentVersion = Number(version);
        setText('document-version-label', 'версия документа: ' + version);
        // Новое состояние берётся из ответа на само действие (UI-8.1): тело
        // успешного сохранения — то же представление потока, что отдаёт чтение,
        // поэтому перечитывать его отдельным запросом незачем.
        currentFlowSummary = r.json;
        renderFlowStateBar();
        // Документ, из которого собирается ярлык безымянного потока, — это
        // сохранённый документ, а не тот, что прочитали при открытии (UI-22.3).
        // Без этой строки ярлык материализован не сам, а его источник, с тем же
        // исходом: аналитик, правящий сторону или добавляющий выборку, до
        // повторного открытия потока читает в заголовке ПРЕЖНИЙ документ.
        // Разбор здесь безопасен — сохранение только что приняло этот текст, а
        // объект в документ не возвращается (Р8).
        currentFlowDocument = parsedOrNull(text);
        renderFlowHeading();
        // Заметка о пороге — о СОХРАНЁННОМ документе, а не о прежнем.
        refreshThresholdNote();
        return;
      }
      if (r.json && r.json.reason === 'DOCUMENT_REJECTED') {
        // UI-5.2: все нарушения сразу, на своих местах, документ остаётся в редакторе.
        renderViolations(r.json.violations || [], text);
        return;
      }
      if (r.json && r.json.reason === 'CONCURRENT_SAVE') {
        openConcurrentSaveDiff(text);
        return;
      }
      // UI-4.1 и прочие отказы: причина названа, документ остаётся в редакторе.
      setText('flow-action-error', describeError(r.json));
      show('flow-action-error');
      if (r.json && r.json.reason === 'COVERAGE_ENUMERATION_IN_PROGRESS') {
        // Предпроверка не сработала — значит, перечисление началось где-то
        // ещё (вторая вкладка, коллега), и то, что оболочка о нём знает,
        // устарело. Перечитывается именно оно: иначе рядом с отказом стоит
        // кнопка «Сохранить», утверждающая, что сохранить можно.
        refreshRunningCoverage();
      }
    }).catch(reportFailure('flow-action-error'));
  }

  function openConcurrentSaveDiff(draftText) {
    get(API_BASE + '/' + currentFlowId + '/configuration').then(function (r) {
      var storedText = r.status === 200 ? r.text : '';
      setText('diff-title', 'Сохранение отклонено: документ изменил кто-то другой');
      setText('diff-explanation',
          'Слева — ваши несохранённые правки, справа — документ, который сейчас хранится. Правки не потеряны.');
      showDiff(draftText, storedText ? formatForDisplay(storedText) : '', function () {
        showView('flow');
        // Правки остаются в редакторе как были (UI-6.1) — «подать снова» просто
        // возвращает к документу, откуда «Сохранить» повторяет попытку.
      });
    }).catch(reportFailure('flow-action-error'));
  }

  // --------------------------------------------- панель: пробный прогон

  /**
   * UI-14: что уедет из этой записи и почему именно это — рядом с редактором и
   * по тексту, который сейчас в редакторе.
   *
   * Документ вкладывается в тело <b>подстановкой текста</b>, а не через
   * JSON.parse/JSON.stringify: объект JavaScript перечисляет целочисленные
   * ключи первыми, так что круговой проход тихо переставил бы ключи документа
   * (Р8) — и поверхность считала бы прогон не по тому тексту, который аналитик
   * видит. Текст, не разбирающийся как JSON, поверхность отвергнет разбором
   * тела, что и есть правильный ответ.
   */
  function runDryRun() {
    hide('dry-run-error');
    hide('dry-run-summary');
    hide('dry-run-links');
    hide('dry-run-attachments');
    hide('dry-run-unpolled');
    var text = editor.getValue();
    var selection = byId('dry-run-selection').value;
    var side = byId('dry-run-side').value;
    var recordId = byId('dry-run-record-id').value;
    if (!selection || !recordId) {
      setText('dry-run-error', 'Назовите выборку и запись: прогон отвечает про одну запись.');
      show('dry-run-error');
      return;
    }
    var body = '{"document":' + text
        + ',"selection":' + JSON.stringify(selection)
        + ',"side":' + JSON.stringify(side)
        + ',"recordId":' + JSON.stringify(recordId) + '}';

    postJson(API_BASE + '/' + currentFlowId + '/configuration/dry-run', body)
        .then(function (r) {
          if (r.status === 200) {
            renderDryRun(r.json, text);
            return;
          }
          hideDryRunResult();
          if (r.json && r.json.reason === 'DOCUMENT_REJECTED') {
            // Вердикт о документе выносит поверхность, и показывается он там же,
            // где показывается вердикт сохранения, — а не второй раз здесь.
            renderViolations(r.json.violations || [], text);
            setText('dry-run-error',
                'Документ не прошёл проверку, поэтому считать было нечего [DOCUMENT_REJECTED]');
            show('dry-run-error');
            return;
          }
          setText('dry-run-error', describeError(r.json));
          show('dry-run-error');
        }).catch(reportFailure('dry-run-error'));
  }

  function hideDryRunResult() {
    hide('dry-run-table');
    byId('dry-run-tbody').textContent = '';
    hide('dry-run-summary');
    hide('dry-run-links');
    hide('dry-run-attachments');
    hide('dry-run-unpolled');
  }

  /**
   * Показывается из ответа на действие и само не обновляется (UI-14.2, UI-8):
   * прогон — это действие, и пересчёт по таймеру означал бы обращения к внешней
   * системе, которых никто не просил.
   *
   * `submittedText` — тот самый текст, который был отправлен: места считаются по
   * нему, а не по содержимому редактора на момент ответа, — оператор мог
   * править дальше, пока запрос шёл.
   */
  function renderDryRun(report, submittedText) {
    var positions = positionsOf(submittedText);
    var body = byId('dry-run-tbody');
    body.textContent = '';

    appendDryRunStage(body, positions, 'канон', report.canon);
    appendDryRunStage(body, positions, 'создание', report.create);
    appendDryRunStage(body, positions, 'обновление', report.update);
    show('dry-run-table');

    setText('dry-run-summary', dryRunSummary(report));
    show('dry-run-summary');

    if (report.links && report.links.length) {
      setText('dry-run-links', describeDryRunLinks(report.links));
      show('dry-run-links');
    }
    // Один раз на ответ (DRY-17). Без этой строки исправный маппинг вложений
    // читается как сломанный: аналитик видит в патче все поля, кроме
    // объявленного им `attachments`, и идёт править то, что работает.
    if (report.attachmentsTravelSeparately) {
      setText('dry-run-attachments',
          'Ссылки на вложения (kind: attachmentRef) в черновик создания и в патч обновления'
          + ' не входят по построению: байты едут своим каналом, заданием вложений.');
      show('dry-run-attachments');
    }
    // Один раз на прогон (DRY-16), и признак — из ответа поверхности, которая
    // прочла его из ПРЕДСТАВЛЕННОГО документа, а не из текста редактора в
    // браузере (D135). Прогон посчитан полностью: закрытое направление —
    // свойство потока, а не маппинга, и пустой патч отвечал бы не на тот вопрос.
    if (report.sourceUnpolled) {
      setText('dry-run-unpolled',
          'Поток сторону ' + report.side + ' не опрашивает (polled: false) и сегодня из неё'
          + ' ничего не переносит: показанное поедет после того, как опрос вернут.');
      show('dry-run-unpolled');
    }
  }

  /**
   * Одна строка сводки, и в ней сказано то, чего прогон НЕ обещает: платформа
   * не читает схем внешних систем, поэтому зелёный прогон не означает, что
   * приёмник примет патч.
   */
  function dryRunSummary(report) {
    var parts = [];
    parts.push(report.wouldBeWritten
        ? 'Запись поехала бы: ' + directionText(report.direction) + '.'
        : 'Запись НЕ поехала бы: подавлена правилом пропуска ' + suppressingRules(report) + '.');
    if (report.createdFromRevision) {
      parts.push('Черновик создания посчитан по первой ревизии ' + report.createdFromRevision
          + ' — так его строит перенос.');
    }
    if (report.revisions === 'SOURCE_KEEPS_NO_HISTORY') {
      parts.push('Эта система истории не отдаёт [SOURCE_KEEPS_NO_HISTORY].');
    } else if (report.revisions === 'RECORD_HAS_NO_HISTORY') {
      parts.push('У записи истории нет [RECORD_HAS_NO_HISTORY].');
    } else if (report.revisions === 'AVAILABLE') {
      parts.push('История записи: ' + report.revisionCount + ' ревизий.');
    }
    parts.push('Существование нативных имён приёмника прогон не проверяет:'
        + ' платформа не читает схем внешних систем.');
    return parts.join(' ');
  }

  function directionText(direction) {
    return direction === 'TO_OWN'
        ? 'в собственную систему [TO_OWN]'
        : 'во внешнюю систему [TO_EXTERNAL]';
  }

  function suppressingRules(report) {
    var matched = (report.skipRules || []).filter(function (rule) {
      return rule.verdict === 'MATCHED';
    }).map(function (rule) {
      return '№' + rule.rule;
    });
    return matched.length ? matched.join(', ') : '(правило не названо)';
  }

  /**
   * У потока, который не запускали, пар нет вовсе, поэтому все связи приходят
   * отложенными: это нормальный исход, а не поломка (DRY-7.1).
   */
  function describeDryRunLinks(links) {
    return 'Связи: ' + links.map(function (link) {
      if (link.status === 'RESOLVED') {
        return link.canonField + ' → ' + link.target + ' = ' + link.counterpart;
      }
      if (link.status === 'MATCH_AMBIGUOUS') {
        return link.canonField + ' → ' + link.target + ': идентификатор выбрал больше одной пары'
            + ' [MATCH_AMBIGUOUS], выборки ' + (link.selections || []).join(', ');
      }
      return link.canonField + ' → ' + link.target + ': двойника ещё нет, при переносе связь'
          + ' ждала бы его [' + link.status + ']';
    }).join('; ');
  }

  function appendDryRunStage(body, positions, stageLabel, fields) {
    (fields || []).forEach(function (field) {
      var row = document.createElement('tr');
      appendCell(row, stageLabel);
      appendCell(row, field.canonField);
      appendCell(row, (field.nativeFields || []).join(', ') + marksSuffix(field.marks));
      appendCell(row, field.value === null || field.value === undefined
          ? ''
          : JSON.stringify(field.value));
      // Код исхода не переводится (UI-10): по нему ветвится вызывающий, и
      // перевод здесь разошёлся бы с тем, что пишет поверхность.
      appendCell(row, field.status + (field.detail ? ' — ' + field.detail : ''));
      appendCell(row, describeProvenance(field.provenance));
      dryRunNavigation(row, positions, field.pointer);
      body.appendChild(row);
    });
  }

  /**
   * Пометка каталога — пометка, а не вердикт (D134): она говорит о каталоге и
   * о дате его снятия, а не о системе, и на исход прогона не влияет. «Каталога
   * нет» — обычное состояние развёртывания и молчит.
   */
  function marksSuffix(marks) {
    var said = (marks || []).filter(function (mark) {
      return mark.state === 'NOT_IN_CATALOG' || mark.state === 'CATALOG_UNREADABLE';
    }).map(function (mark) {
      return mark.state === 'CATALOG_UNREADABLE'
          ? ' (каталог полей не прочитан [CATALOG_UNREADABLE])'
          : ' (в каталоге от ' + mark.capturedOn + ' такого имени нет [NOT_IN_CATALOG])';
    });
    return said.join('');
  }

  function describeProvenance(provenance) {
    return (provenance || []).map(function (step) {
      if (step.kind === 'ENUM_ROW') {
        return 'соответствия поля ' + step.canonField + ': ' + step.from + ' → ' + step.to;
      }
      if (step.kind === 'USER_IDENTITY') {
        return 'реестр по ' + step.matchType + ': ' + step.from + ' → ' + step.to;
      }
      return 'поток ' + step.sourceFlow + ', ' + step.sourceSelection + ', ' + step.sourcePath;
    }).join('; ');
  }

  /**
   * Переход к месту документа по указателю — <b>переход, а не пометка</b>
   * (UI-14.3, D133): ни маркеров, ни подчёркиваний в документе панель не
   * ставит, потому что вердикт о документе выносит поверхность и только она.
   */
  function dryRunNavigation(row, positions, pointer) {
    if (!pointer) {
      return;
    }
    var position = positions.get(pointer);
    if (!position) {
      return;
    }
    row.classList.add('dry-run-row-navigable');
    row.addEventListener('click', function () {
      editor.revealLineInCenter(position.startLineNumber);
      editor.setPosition({lineNumber: position.startLineNumber, column: position.startColumn});
      editor.focus();
    });
  }

  function appendCell(row, text) {
    var cell = document.createElement('td');
    cell.textContent = text;
    row.appendChild(cell);
    return cell;
  }

  // ----------------------------------------------------- вкладка: покрытие
  //
  // Покрытие маппинга по ВЫБОРКЕ (UI-23, UI-24). Собственное правило у вкладки
  // одно — асимметрия двух утверждений: «встретилось непокрытое» верно с первой
  // страницы, «непокрытого нет» требует доведённого до конца перечисления.
  // Счётчик «перечислено N» — её форма, а не второе правило, и числа «сколько
  // всего» вкладка не называет никогда: поверхность его не сообщает, и
  // вычислить его неоткуда.
  //
  // Оболочка здесь не разрешает ни одного значения сама: и накопленное, и
  // вердикт о нём приходят с поверхности (D135, UI-5). Места в документе она
  // не помечает — непокрытое значение нарушением НЕ является (D133).

  /** Идущие перечисления этого потока, как их назвала поверхность. */
  var coverageRunning = [];

  /** Текст документа, по которому построена карта мест последнего отчёта. */
  var coverageDocumentText = null;

  function forgetCoverage() {
    coverageRunning = [];
    coverageDocumentText = null;
    // Единица принадлежит потоку: оставшаяся от прежнего, она адресует чужую
    // выборку — и мешает подставить ту, по которой идёт перечисление здесь.
    byId('coverage-selection').value = '';
    byId('coverage-side').value = 'A';
    hide('coverage-error');
    hide('coverage-running');
    hide('coverage-status');
    hide('coverage-nothing-found');
    hide('coverage-defaults');
    hide('coverage-navigation-note');
    hideCoverageTables();
    byId('coverage-caveats').textContent = '';
    hide('coverage-static-table');
    byId('coverage-static-tbody').textContent = '';
  }

  function hideCoverageTables() {
    hide('coverage-uncovered-table');
    byId('coverage-uncovered-tbody').textContent = '';
    hide('coverage-absences-table');
    hide('coverage-absences-heading');
    byId('coverage-absences-tbody').textContent = '';
    hide('coverage-sites-table');
    hide('coverage-sites-heading');
    byId('coverage-sites-tbody').textContent = '';
  }

  function coverageUnitPath() {
    var selection = byId('coverage-selection').value;
    var side = byId('coverage-side').value;
    if (!selection) {
      return null;
    }
    return API_BASE + '/' + currentFlowId + '/coverage/'
        + encodeURIComponent(selection) + '/' + encodeURIComponent(side);
  }

  function describeRunningCoverage() {
    return coverageRunning.map(function (pass) {
      return pass.selection + '/' + pass.side;
    }).join(', ');
  }

  /**
   * Какие перечисления идут по этому потоку — читается при открытии потока и
   * после каждого действия над перечислением.
   *
   * Читается, а не выводится: держит ли что-нибудь документ, знает поверхность,
   * и вкладка документа обязана назвать причину ДО нажатия «Сохранить»
   * (UI-23.1). По таймеру не читается — перечисление начинает и отменяет тот же
   * человек, который сейчас смотрит на экран (UI-8.1).
   */
  function refreshRunningCoverage() {
    var flowId = currentFlowId;
    return get(API_BASE + '/' + flowId + '/coverage').then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      coverageRunning = (r.status === 200 && r.json && r.json.running) ? r.json.running : [];
      renderRunningCoverage(r.status === 200 && r.json ? r.json.nextPageReadsAtMost : null);
      updateSaveAvailability();
    }).catch(reportFailure('coverage-error'));
  }

  /**
   * Идёт ли перечисление ровно по той единице, которая названа в форме.
   *
   * Перечисление адресуется выборкой и стороной, а идущих по потоку может быть
   * несколько: кнопки, включённые по наличию хоть одного, уходили бы на чужую
   * единицу и получали бы 404 — при баннере «идёт перечисление» прямо над
   * ними. Это и есть «кнопка, предложенная как выход, молча не делает ничего».
   */
  function runningHereNow() {
    var selection = byId('coverage-selection').value;
    var side = byId('coverage-side').value;
    return coverageRunning.some(function (pass) {
      return pass.selection === selection && pass.side === side;
    });
  }

  /** Кнопки перечисления — по той единице, которая названа в форме прямо сейчас. */
  function updateCoverageActions() {
    var here = runningHereNow();
    byId('coverage-cancel-button').disabled = !here;
    byId('coverage-page-button').disabled = !here;
  }

  function renderRunningCoverage(pageBudget) {
    // Единица, по которой идёт перечисление, подставляется в пустую форму: она
    // названа в ответе поверхности, и заставлять человека перепечатывать её с
    // баннера ради того, чтобы «Отменить» стало нажимаемым, значит оставить
    // предложенный выход за лишним шагом. Подставляется только в ПУСТОЕ поле —
    // набранное оператором оболочка не переписывает.
    if (coverageRunning.length && !byId('coverage-selection').value) {
      byId('coverage-selection').value = coverageRunning[0].selection;
      byId('coverage-side').value = coverageRunning[0].side;
    }
    updateCoverageActions();
    if (!coverageRunning.length) {
      hide('coverage-running');
      return;
    }
    setText('coverage-running', 'Идёт перечисление: ' + coverageRunning.map(function (pass) {
      return pass.selection + '/' + pass.side + ' с ' + pass.startedAt;
    }).join(', ') + '. Пока оно идёт, документ потока не сохраняется.'
        + (pageBudget ? ' Следующая страница прочитает не более ' + pageBudget + ' записей.' : ''));
    show('coverage-running');
  }

  function startCoverage() {
    coverageAction('POST', '', 'Перечисление не начато');
  }

  function pageCoverage() {
    coverageAction('POST', '/page', 'Страница не прочитана');
  }

  function cancelCoverage() {
    coverageAction('DELETE', '', 'Отмена не выполнена');
  }

  /**
   * Одно действие над перечислением: начать, пролистать, отменить.
   *
   * Отказ поверхности показывается как есть, с кодом причины: отказ внешней
   * системы означает, что курсор остался на месте и перечисление не завершено,
   * — и вкладка не вправе смягчать это до «попробуйте ещё раз» (COV-12).
   */
  function coverageAction(method, suffix, failureText) {
    var path = coverageUnitPath();
    hide('coverage-error');
    if (!path) {
      setText('coverage-error', 'Назовите выборку: перечисление адресуется выборкой и стороной.');
      show('coverage-error');
      return;
    }
    var flowId = currentFlowId;
    var request = method === 'DELETE' ? del(path + suffix) : postJson(path + suffix, '');
    request.then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      if (r.status !== 200 && r.status !== 204) {
        setText('coverage-error', describeError(r.json, failureText));
        show('coverage-error');
      }
      if (method === 'DELETE' && (r.status === 204 || r.status === 404)) {
        hideCoverageTables();
        hide('coverage-status');
        hide('coverage-nothing-found');
      }
      return refreshRunningCoverage().then(function () {
        if (method !== 'DELETE') {
          return loadCoverageReport();
        }
        return null;
      });
    }).catch(reportFailure('coverage-error'));
  }

  /**
   * Перечитать отчёт. Вердикт о покрытии берётся поверхностью в момент чтения,
   * поэтому правка словаря соответствий видна здесь без нового перечисления
   * (COV-5) — это и есть цикл, ради которого способность заведена.
   */
  function loadCoverageReport() {
    var path = coverageUnitPath();
    hide('coverage-error');
    if (!path) {
      setText('coverage-error', 'Назовите выборку: отчёт адресуется выборкой и стороной.');
      show('coverage-error');
      return null;
    }
    var flowId = currentFlowId;
    return get(path).then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      if (r.status === 200) {
        renderCoverageReport(r.json);
        return;
      }
      hideCoverageTables();
      hide('coverage-nothing-found');
      // Заметка о полях с подстановкой по умолчанию — часть ОТЧЁТА, а не
      // экрана: оставшаяся от прежней выборки, она читается как утверждение
      // про ту, о которой отчёта нет.
      hide('coverage-defaults');
      hide('coverage-navigation-note');
      byId('coverage-caveats').textContent = '';
      if (r.status === 404) {
        // «Перечисления не было» и «непокрытого нет» — разные ответы, и второй
        // здесь не произносится ни в каком виде (COV-4, COV-14).
        setText('coverage-status',
            'По этому потоку перечисление по этой выборке и стороне ещё не выполнялось.');
        show('coverage-status');
        return;
      }
      hide('coverage-status');
      setText('coverage-error', describeError(r.json, 'Отчёт не прочитан'));
      show('coverage-error');
    }).catch(reportFailure('coverage-error'));
  }

  /**
   * Отчёт на экране.
   *
   * Асимметрия двух утверждений выражена ПОЛЕМ ответа, а не выводится из
   * пустого перечня: пустой перечень на незавершённом перечислении значит «пока
   * ничего не найдено», и прочитанный как «всё покрыто» он соврал бы ровно там,
   * где ошибка дороже всего (UI-24).
   */
  function renderCoverageReport(report) {
    // Указатели отчёта адресуют СОХРАНЁННЫЙ документ той версии, против которой
    // считалось покрытие, — а в редакторе лежит то, что лежит: правки снова
    // разрешены, как только проход завершён (COV-13.3), так что расхождение
    // здесь — обычное состояние, а не край. Раскладывать указатели по чужому
    // тексту значит уводить курсор на столько строк мимо, сколько аналитик
    // вставил, — тот же класс дефекта, против которого прямо построена панель
    // пробного прогона: место считается по тому тексту, про который ответила
    // поверхность, и ни по какому другому.
    var sameDocument = loadedDocumentVersion !== null
        && report.configVersion === loadedDocumentVersion
        && !isDirty();
    coverageDocumentText = sameDocument ? loadedDocumentText : null;
    var positions = coverageDocumentText ? positionsOf(coverageDocumentText) : new Map();

    setText('coverage-status', coverageStatusText(report));
    show('coverage-status');
    if (sameDocument) {
      hide('coverage-navigation-note');
    } else {
      // Молчание здесь читалось бы как «переход просто не работает», и человек
      // искал бы дефект в оболочке вместо того, чтобы перечитать документ.
      setText('coverage-navigation-note', 'Переход к местам документа недоступен: отчёт'
          + ' посчитан против версии ' + report.configVersion + ', а в редакторе — '
          + (loadedDocumentVersion === null
              ? 'документ не прочитан'
              : (isDirty() && report.configVersion === loadedDocumentVersion
                  ? 'несохранённые правки'
                  : 'версия ' + loadedDocumentVersion))
          + '. Перечитайте документ, чтобы переходы вернулись.');
      show('coverage-navigation-note');
    }

    var uncovered = report.uncoveredValues || [];
    var body = byId('coverage-uncovered-tbody');
    body.textContent = '';
    uncovered.forEach(function (row) {
      var line = document.createElement('tr');
      appendCell(line, coverageFormText(row.form));
      appendCell(line, row.canonField);
      appendCell(line, row.side + (row.reversed ? ' (запись)' : ' (чтение)'));
      appendCell(line, row.detail ? row.nativeValue + ' [' + row.detail + ']' : row.nativeValue);
      appendCell(line, String(row.records));
      appendExampleCell(line, row);
      coverageNavigation(line, positions, row.pointer);
      body.appendChild(line);
    });
    if (uncovered.length) {
      show('coverage-uncovered-table');
      hide('coverage-nothing-found');
    } else {
      hide('coverage-uncovered-table');
      var why = whyNoAllClear(report);
      setText('coverage-nothing-found', report.noUncoveredValuesFound
          ? 'Непокрытых значений не найдено. Это не значит, что маппинг верен.'
          : (why
              ? 'Пока ничего не найдено: ' + why + ', и об отсутствии непокрытых значений'
                  + ' сказать нечего.'
              : 'Пока ничего не найдено.'));
      show('coverage-nothing-found');
    }

    renderCoverageRows('coverage-absences', report.absences || [], positions, function (line, row) {
      appendCell(line, row.canonField);
      appendCell(line, row.side);
      appendCell(line, String(row.records));
      appendCell(line, row.exampleExternalId || '');
    });
    renderCoverageRows('coverage-sites', report.documentSites || [], positions, function (line, row) {
      appendCell(line, row.pointer);
      appendCell(line, String(row.records));
    });

    var defaults = report.fieldsSubstitutingADefault || [];
    if (defaults.length) {
      setText('coverage-defaults', 'Поля с подстановкой значения по умолчанию: '
          + defaults.join(', ') + '. У работающего потока такое поле не поднимает инцидента, и'
          + ' покрытие по нему не видно ниоткуда.');
      show('coverage-defaults');
    } else {
      hide('coverage-defaults');
    }

    var caveats = byId('coverage-caveats');
    caveats.textContent = '';
    (report.caveats || []).forEach(function (caveat) {
      var item = document.createElement('li');
      item.textContent = caveat.text;
      caveats.appendChild(item);
    });
  }

  /**
   * Пример записи — и переход в пробный прогон по нему (COV-8).
   *
   * Ответ о выборке кончается там, где начинается следующий вопрос человека:
   * «покажи такую запись целиком». Отвечает на него прогон, которому нужен
   * ровно идентификатор, — так замыкается цикл авторинга: отчёт называет
   * значение, прогон показывает запись.
   */
  function appendExampleCell(row, accumulated) {
    var cell = appendCell(row, '');
    if (!accumulated.exampleExternalId) {
      return;
    }
    var button = document.createElement('button');
    button.type = 'button';
    button.textContent = accumulated.exampleExternalId;
    button.addEventListener('click', function (event) {
      // Иначе нажатие дошло бы и до строки, и оператор уехал бы в документ
      // вместо того, чтобы увидеть заполненный прогон.
      event.stopPropagation();
      byId('dry-run-selection').value = byId('coverage-selection').value;
      // Сторона прогона — та, которую перечисляли: идентификатор примера
      // принадлежит ей, какой бы стороне ни принадлежал адрес строки. Строка
      // про запись противоположной стороны адресует соответствие, а запись,
      // на которой оно встретилось, всё равно читалась здесь.
      byId('dry-run-side').value = byId('coverage-side').value;
      byId('dry-run-record-id').value = accumulated.exampleExternalId;
      switchTab('document');
    });
    cell.appendChild(button);
  }

  function renderCoverageRows(prefix, rows, positions, fill) {
    var body = byId(prefix + '-tbody');
    body.textContent = '';
    rows.forEach(function (row) {
      var line = document.createElement('tr');
      fill(line, row);
      coverageNavigation(line, positions, row.pointer);
      body.appendChild(line);
    });
    if (rows.length) {
      show(prefix + '-table');
      show(prefix + '-heading');
    } else {
      hide(prefix + '-table');
      hide(prefix + '-heading');
    }
  }

  /**
   * «Перечислено N» и никогда «N из M»: общего числа записей контракт
   * коннектора не несёт, и поверхность его не сообщает (COV-4).
   */
  function coverageStatusText(report) {
    var parts = ['Перечислено записей: ' + report.recordsEnumerated
        + ', из них отсеяно правилами пропуска: ' + report.recordsSkipped + '.'];
    if (report.recordsUnmappable) {
      // Такая запись не дала в накопление ничего, и умолчать о ней значило бы
      // предъявить ответ про выборку, часть которой никто не прочитал (COV-19).
      parts.push('Записей, которые не удалось провести через маппинг: '
          + report.recordsUnmappable + '.');
    }
    if (report.valuesRead < report.valuesAccumulated) {
      // Число накопленных СТРОК, а не записей: сколько записей в выборке,
      // поверхность не сообщает и сообщить не может (COV-4).
      parts.push('Показано значений: ' + report.valuesRead + ' (самые частые; накоплено '
          + report.valuesAccumulated + ').');
    }
    parts.push(report.enumerationComplete
        ? 'Перечисление завершено ' + (report.completedAt || '') + '.'
        : 'Перечисление НЕ завершено.');
    parts.push('Считано против версии документа ' + report.configVersion
        + ', данные прочитаны ' + report.enumeratedAt + '.');
    return parts.join(' ');
  }

  /**
   * Почему «непокрытого нет» не сказано.
   *
   * Вердикт приходит с поверхности полем (UI-24) — здесь только объяснение, и
   * собрано оно из её же чисел. Без него доведённое до конца перечисление, где
   * часть записей не прочиталась или показаны не все накопленные значения,
   * объяснялось бы незавершённостью, которой нет.
   */
  function whyNoAllClear(report) {
    if (!report.enumerationComplete) {
      return 'перечисление не доведено до конца';
    }
    if (report.recordsUnmappable) {
      return 'часть записей не удалось провести через маппинг';
    }
    if (report.valuesRead < report.valuesAccumulated) {
      return 'показаны не все накопленные значения';
    }
    return null;
  }

  function coverageFormText(form) {
    if (form === 'ENUM_VALUE') {
      return 'значение перечисления';
    }
    if (form === 'USER_IDENTIFIER') {
      return 'личность';
    }
    if (form === 'LOOKUP_KEY') {
      return 'ключ $lookup';
    }
    return form;
  }

  /**
   * Переход к месту документа — переход, а НЕ пометка (UI-23.2, D133):
   * непокрытое значение нарушением не является, и маркер от вкладки был бы
   * вторым вердиктом о документе, слабее того, который выносит поверхность.
   */
  function coverageNavigation(row, positions, pointer) {
    if (!pointer) {
      return;
    }
    var position = positions.get(pointer);
    if (!position) {
      return;
    }
    row.classList.add('dry-run-row-navigable');
    row.addEventListener('click', function () {
      editor.revealLineInCenter(position.startLineNumber);
      editor.setPosition({lineNumber: position.startLineNumber, column: position.startColumn});
      editor.focus();
    });
  }

  /** Половина покрытия ценой в ноль чтений — отдельным действием (COV-10). */
  function loadStaticCoverage() {
    var flowId = currentFlowId;
    hide('coverage-error');
    get(API_BASE + '/' + flowId + '/coverage/static').then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      if (r.status !== 200) {
        setText('coverage-error', describeError(r.json, 'Статическая половина не прочитана'));
        show('coverage-error');
        return;
      }
      var body = byId('coverage-static-tbody');
      body.textContent = '';
      (r.json.selections || []).forEach(function (selection) {
        var line = document.createElement('tr');
        appendCell(line, selection.selection);
        appendCell(line, (selection.carriedByNoDirection || []).join(', '));
        appendCell(line, (selection.notWritten || []).map(function (field) {
          return field.side + '/' + field.canonField;
        }).join(', '));
        body.appendChild(line);
      });
      show('coverage-static-table');
    }).catch(reportFailure('coverage-error'));
  }

  // ------------------------------------------------------- вкладка: история

  function loadHistory() {
    var flowId = currentFlowId;
    get(API_BASE + '/' + flowId + '/configuration/revisions').then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      if (r.status !== 200) {
        byId('revisions-tbody').textContent = '';
        setText('flow-action-error', describeError(r.json, 'История версий не прочитана'));
        show('flow-action-error');
        return;
      }
      renderHistory(r.json || []);
    }).catch(reportFailure('flow-action-error'));
  }

  function renderHistory(revisions) {
    var tbody = byId('revisions-tbody');
    tbody.textContent = '';
    // FAPI-8: перечень уже приходит от новой версии к старой.
    revisions.forEach(function (revision) {
      var row = document.createElement('tr');

      var versionCell = document.createElement('td');
      versionCell.textContent = revision.version;
      row.appendChild(versionCell);

      var createdCell = document.createElement('td');
      createdCell.textContent = new Date(revision.createdAt).toLocaleString('ru-RU');
      row.appendChild(createdCell);

      var actionsCell = document.createElement('td');
      var openButton = document.createElement('button');
      openButton.type = 'button';
      openButton.textContent = 'Открыть в редакторе';
      openButton.addEventListener('click', function () {
        openRevisionInEditor(revision.version);
      });
      actionsCell.appendChild(openButton);

      var compareButton = document.createElement('button');
      compareButton.type = 'button';
      compareButton.textContent = 'Сравнить с текущим';
      compareButton.addEventListener('click', function () {
        compareRevisionWithCurrent(revision.version);
      });
      actionsCell.appendChild(compareButton);

      row.appendChild(actionsCell);
      tbody.appendChild(row);
    });
  }

  function openRevisionInEditor(version) {
    if (isDirty() && !window.confirm('Есть несохранённые правки — открыть версию ' + version + ' и потерять их?')) {
      return;
    }
    var flowId = currentFlowId;
    get(API_BASE + '/' + flowId + '/configuration/revisions/' + version).then(function (r) {
      if (r.status !== 200) {
        setText('flow-action-error', describeError(r.json, 'Версия документа не прочитана'));
        show('flow-action-error');
        return;
      }
      return ensureEditor().then(function () {
        if (!stillOpen(flowId)) {
          return;
        }
        // UI-7.2: открытая версия подаётся обычным сохранением; отдельного
        // действия «восстановить» здесь нет — только переход к вкладке
        // документа с загруженным в редактор текстом.
        setDocumentText(r.text, null);
        setText('document-version-label',
            'версия ' + version + ' — не сохранена; нажмите «Сохранить», чтобы подать её как новую версию');
        clearViolations();
        switchTab('document');
      });
    }).catch(reportFailure('flow-action-error'));
  }

  function compareRevisionWithCurrent(version) {
    Promise.all([
      get(API_BASE + '/' + currentFlowId + '/configuration/revisions/' + version),
      get(API_BASE + '/' + currentFlowId + '/configuration')
    ]).then(function (results) {
      var older = results[0];
      var current = results[1];
      if (older.status !== 200 || current.status !== 200) {
        setText('flow-action-error',
            describeError(older.status !== 200 ? older.json : current.json, 'Сравнение не построено'));
        show('flow-action-error');
        return;
      }
      setText('diff-title', 'Сравнение версии ' + version + ' с текущим документом');
      setText('diff-explanation', '');
      // Без «подать снова»: здесь нечего подавать — это чтение двух версий.
      // Кнопка, возвращающая к вкладке документа, читалась бы как «восстановить»,
      // которого UI-7.2 не предусматривает; открыть версию в редакторе умеет
      // соседняя кнопка того же ряда.
      showDiff(formatForDisplay(older.text), formatForDisplay(current.text), null);
    }).catch(reportFailure('flow-action-error'));
  }

  // ------------------------------------------------------------- сравнение

  /**
   * @param onResubmit действие кнопки «Подать снова», или null — тогда кнопки
   *        нет вовсе: сравнение, из которого подавать нечего, не должно
   *        показывать кнопку, которая ничего не подаёт.
   */
  function showDiff(originalText, modifiedText, onResubmit) {
    return ensureDiffEditor().then(function () {
      var monaco = window.monaco;
      // Модели Monaco регистрируются глобально и живут до явного dispose():
      // без освобождения каждое сравнение оставляло бы пару моделей вместе с их
      // состоянием токенизации и зеркалами в JSON-воркере до перезагрузки
      // страницы.
      var previous = diffEditor.getModel();
      diffEditor.setModel({
        original: monaco.editor.createModel(originalText, 'json'),
        modified: monaco.editor.createModel(modifiedText, 'json')
      });
      if (previous) {
        if (previous.original) {
          previous.original.dispose();
        }
        if (previous.modified) {
          previous.modified.dispose();
        }
      }
      diffResubmitHandler = onResubmit || null;
      if (diffResubmitHandler) {
        show('diff-resubmit-button');
      } else {
        hide('diff-resubmit-button');
      }
      showView('diff');
    });
  }


  // ------------------------------------------------------- подсказки редактора
  //
  // Подсказка проверкой не является, и запрет собственных правил проверки
  // (UI-5) её не касается. Разделяет их вердикт: отмечает в документе оболочка
  // только то, что назвала поверхность, и ничего — ни по описанию документа,
  // ни по каталогу полей. Подсказки предлагают; отвергает по-прежнему только
  // поверхность.

  /** Положение в образце указателя, занятое меткой стороны потока (FAPI-15.5). */
  var SIDE_PLACEHOLDER = '{side}';

  /**
   * Описание документа (FAPI-15) — один раз на сеанс: оно относится к
   * развёртыванию, а не к потоку, и от сохранённых документов не зависит.
   *
   * Недоступность описания не мешает ничему: редактор открывается и правки
   * сохраняются как прежде, просто без подсказок (UI-11.4).
   */
  function ensureDocumentDescription(monaco) {
    if (documentDescriptionRequested) {
      return;
    }
    documentDescriptionRequested = true;
    get(ADMIN_BASE + '/configuration-schema').then(function (r) {
      if (r.status !== 200 || !r.json || !r.json.schema) {
        return;
      }
      documentDescription = r.json;
      feedTheLanguageService(monaco);
    }).catch(function () {
      // Описание не получено — подсказок по нему нет, и это всё.
    });
  }

  /**
   * Схема уходит языковому сервису JSON с ПОГАШЕННЫМ вердиктом: дополнение,
   * hover и подстановка значений перечислений он даёт из схемы независимо от
   * того, показывает ли проблемы, — а проблемы гасятся (Р1).
   *
   * `validate: true` оставлено намеренно: оно держит СИНТАКСИЧЕСКУЮ проверку —
   * незакрытую скобку, лишнюю запятую, — которая говорит о тексте, а не о
   * смысле документа, и была у оболочки до этого изменения. Гасит вердикт по
   * схеме именно `schemaValidation: 'ignore'`.
   *
   * За схемой редактор в сеть не ходит (`schemaRequest: 'ignore'`,
   * `enableSchemaRequest: false`): схему приносит поверхность, под учётными
   * данными, и второй её источник был бы вторым описанием документа.
   */
  function feedTheLanguageService(monaco) {
    if (!documentDescription || !documentDescription.schema) {
      return;
    }
    monaco.languages.json.jsonDefaults.setDiagnosticsOptions({
      validate: true,
      schemaValidation: 'ignore',
      schemaRequest: 'ignore',
      enableSchemaRequest: false,
      allowComments: false,
      schemas: [{
        uri: ADMIN_BASE + '/configuration-schema',
        fileMatch: ['*'],
        schema: documentDescription.schema
      }]
    });
  }

  /** Имя коннектора, которым документ называет эту сторону (D79). */
  function connectorOfSide(index, side) {
    return index.values.get('/sides/' + side + '/connector');
  }

  /**
   * Самый глубокий указатель, чей диапазон накрывает положение курсора, —
   * обратный ход карты, которую строит reformatPreservingOrder (Р7).
   *
   * Второе собственное правило оболочки, и класс дефекта у него тот же, что у
   * первого: подсказка, поехавшая на строку, ничего не ломает и не видна ни в
   * одном журнале.
   */
  function pointerAt(index, position) {
    var deepest = null;
    index.positions.forEach(function (place, pointer) {
      if (!covers(place, position)) {
        return;
      }
      if (deepest === null || pointer.length > deepest.length) {
        deepest = pointer;
      }
    });
    return deepest;
  }

  /**
   * Полуоткрытый слева диапазон: `startColumn` — колонка открывающей кавычки,
   * то есть курсор перед ней ещё НЕ в строке, а `endColumn` — сразу за
   * закрывающей, и курсор там — конец токена, место, где дописывают.
   *
   * Левый предел проверяется строго не для красоты: диапазон вставки —
   * нутро литерала (startColumn + 1 … endColumn - 1), так что принятая перед
   * открывающей кавычкой подсказка переписала бы значение, внутри которого
   * курсора нет.
   */
  function covers(place, position) {
    if (position.lineNumber < place.startLineNumber || position.lineNumber > place.endLineNumber) {
      return false;
    }
    if (position.lineNumber === place.startLineNumber && position.column <= place.startColumn) {
      return false;
    }
    if (position.lineNumber === place.endLineNumber && position.column > place.endColumn) {
      return false;
    }
    return true;
  }

  /**
   * Сторона потока, к системе которой относится нативное имя в этом месте, —
   * по образцам указателей, пришедшим с описанием (FAPI-15.5).
   *
   * О форме секции `mappings` оболочка не знает ничего: где ожидается нативное
   * имя, сказала схема самой секции (FC-9), а поверхность лишь передала это
   * дальше. Не совпало ни с одним образцом — подсказок по полям нет (UI-12.3).
   */
  function sideOfPointer(pointer) {
    if (!documentDescription || !documentDescription.nativeFieldLocations) {
      return null;
    }
    var actual = pointer.split('/');
    var found = null;
    documentDescription.nativeFieldLocations.forEach(function (location) {
      if (found) {
        return;
      }
      var pattern = location.split('/');
      if (pattern.length !== actual.length) {
        return;
      }
      var side = null;
      for (var segment = 0; segment < pattern.length; segment++) {
        if (pattern[segment] === SIDE_PLACEHOLDER) {
          side = actual[segment];
        } else if (pattern[segment] !== '*' && pattern[segment] !== actual[segment]) {
          return;
        }
      }
      found = side;
    });
    return found;
  }

  /** Каталог полей системы — один раз на имя коннектора (FLD-5). */
  function ensureFieldCatalog(connector) {
    if (!connector || Object.prototype.hasOwnProperty.call(fieldCatalogs, connector)) {
      return;
    }
    fieldCatalogs[connector] = {state: 'REQUESTED'};
    get(ADMIN_BASE + '/field-catalogs/' + encodeURIComponent(connector)).then(function (r) {
      fieldCatalogs[connector] = r.status === 200 && r.json ? r.json : {state: 'UNANSWERED'};
      renderCatalogNote();
    }).catch(function () {
      fieldCatalogs[connector] = {state: 'UNANSWERED'};
      renderCatalogNote();
    });
  }

  /** Каталоги обеих сторон открытого документа — по тому, что стоит в редакторе. */
  function ensureFieldCatalogsOfDocument() {
    var index = indexOf(editor ? editor.getValue() : '');
    ['A', 'B'].forEach(function (side) {
      ensureFieldCatalog(connectorOfSide(index, side));
    });
    renderCatalogNote();
  }

  /**
   * UI-12.5: «каталог не прочитан» сказано оператору. «Каталога нет» —
   * обычное состояние (FLD-1) и молчит: сообщение о нём приучало бы читать
   * отсутствие каталога как неполадку.
   */
  function renderCatalogNote() {
    if (!editor) {
      return;
    }
    var index = indexOf(editor.getValue());
    var notes = [];
    ['A', 'B'].forEach(function (side) {
      var connector = connectorOfSide(index, side);
      var catalog = connector ? fieldCatalogs[connector] : null;
      if (!catalog) {
        return;
      }
      if (catalog.state === 'UNREADABLE') {
        notes.push('Каталог полей системы «' + connector + '» не прочитан ('
            + (catalog.detail || 'причина не названа')
            + '): подсказок по её полям нет, и это не значит, что полей нет.');
      } else if (catalog.state === 'UNANSWERED') {
        notes.push('Каталог полей системы «' + connector + '» не получен с поверхности:'
            + ' подсказок по её полям нет.');
      }
    });
    setText('hints-note', notes.join(' '));
    if (notes.length === 0) {
      hide('hints-note');
    } else {
      show('hints-note');
    }
  }

  /** UI-13.1: происхождение каталога, дата снятия и признак непроверенности. */
  function catalogSignature(catalog) {
    return 'каталог: ' + catalog.origin + ', снят ' + catalog.capturedOn
        + '; против живой системы не проверен';
  }

  /**
   * Нативные имена той системы, в чьей секции стоит курсор, — и только её
   * (UI-12).
   *
   * Ни одного маркера этот путь не ставит и поставить не может (UI-5.3): имя,
   * которого в каталоге нет, — обычное имя, каталог описывает шаблоны какой-то
   * инсталляции, а не целевую коллекцию.
   */
  function nativeFieldCompletions(model, position) {
    var none = {suggestions: []};
    if (!editor || !documentDescription) {
      return none;
    }
    var index = indexOf(model.getValue());
    var pointer = pointerAt(index, position);
    if (pointer === null || !index.values.has(pointer)) {
      return none;
    }
    var side = sideOfPointer(pointer);
    if (!side) {
      return none;
    }
    var connector = connectorOfSide(index, side);
    ensureFieldCatalog(connector);
    var catalog = connector ? fieldCatalogs[connector] : null;
    if (!catalog || catalog.state !== 'READ' || !catalog.fields) {
      return none;
    }
    var place = index.positions.get(pointer);
    // Внутри кавычек: диапазон значения включает их обе.
    var range = {
      startLineNumber: place.startLineNumber,
      startColumn: place.startColumn + 1,
      endLineNumber: place.endLineNumber,
      endColumn: place.endColumn - 1
    };
    var signature = catalogSignature(catalog);
    return {
      suggestions: catalog.fields.map(function (field) {
        return {
          label: field.nativeField,
          kind: window.monaco.languages.CompletionItemKind.Field,
          insertText: field.nativeField,
          detail: (field.title ? field.title + ' — ' : '') + signature,
          documentation: signature,
          range: range
        };
      })
    };
  }

  // -------------------------------------------------------------- Monaco

  function ensureMonaco() {
    if (monacoReadyPromise) {
      return monacoReadyPromise;
    }
    monacoReadyPromise = new Promise(function (resolve, reject) {
      window.require.config({paths: {vs: MONACO_VS_PATH}});
      window.require(['vs/editor/editor.main'], function () {
        resolve(window.monaco);
      }, reject);
    });
    return monacoReadyPromise;
  }

  function ensureEditor() {
    return ensureMonaco().then(function (monaco) {
      if (editor) {
        return editor;
      }
      editor = monaco.editor.create(byId('editor-host'), {
        language: 'json',
        automaticLayout: true,
        minimap: {enabled: false}
      });
      monaco.languages.registerCompletionItemProvider('json', {
        triggerCharacters: ['"'],
        provideCompletionItems: nativeFieldCompletions
      });
      // Примечание о каталоге говорит о том, что стоит в редакторе сейчас, а не
      // о том, что когда-то было загружено (Р7): аналитик правит коннектор
      // стороны — и примечание, оставленное как есть, продолжало бы называть
      // систему, которой в документе уже нет. По правке содержимого, не по
      // таймеру: карта мест считается по самому тексту (UI-8.2).
      editor.onDidChangeModelContent(function () {
        renderCatalogNote();
      });
      ensureDocumentDescription(monaco);
      window.addEventListener('beforeunload', function (event) {
        // UI-6.2: предупреждение об уходе со страницы с несохранёнными правками.
        if (isDirty()) {
          event.preventDefault();
          event.returnValue = '';
        }
      });
      return editor;
    });
  }

  function ensureDiffEditor() {
    return ensureMonaco().then(function (monaco) {
      if (diffEditor) {
        return diffEditor;
      }
      diffEditor = monaco.editor.createDiffEditor(byId('diff-editor-host'), {
        automaticLayout: true,
        renderSideBySide: true,
        readOnly: true
      });
      return diffEditor;
    });
  }

  /**
   * Редактор ответа стороны при живом чтении — один на место, заводится при
   * первом ответе и дальше получает новый текст через setValue, так что модель
   * у него одна на всё время жизни страницы.
   *
   * <p>Только для чтения: карточка не предлагает ни одного действия (INSP-13), и
   * правка ответа системы в браузере ничего бы не значила, но читалась бы как
   * значащая. Высота — по содержимому, до предела в стилях: коротка запись —
   * короток и редактор, а у записи в сотню полей прокручивается он, а не
   * колонка.
   */
  function ensureLivePayloadEditor(hostId) {
    return ensureMonaco().then(function (monaco) {
      if (livePayloadEditors[hostId]) {
        return livePayloadEditors[hostId];
      }
      var host = byId(hostId);
      var created = monaco.editor.create(host, {
        language: 'json',
        readOnly: true,
        automaticLayout: true,
        minimap: {enabled: false},
        lineNumbers: 'off',
        wordWrap: 'on',
        scrollBeyondLastLine: false
      });
      created.onDidContentSizeChange(function () {
        host.style.height = created.getContentHeight() + 'px';
      });
      livePayloadEditors[hostId] = created;
      return created;
    });
  }

  // ------------------------------------------------- исследование пары

  /*
   * Поиск пары и её карточка (INSP-1 — INSP-13, UI-15).
   *
   * Три правила этого куска, каждое из которых ломается молча:
   *
   * 1. Ни поиск, ни карточка не заводят таймера. UI-8 требует таймера от
   *    панелей БЕЗ действий, и карточка формально ближе к ним; но карточку
   *    открывают ответить на вопрос, а перестроившись под курсором, она уводит
   *    переход на строку, которой уже нет, — и переходы отсюда ведут во внешние
   *    системы, то есть промах стоит открытой не той записи (INSP-10).
   * 2. Живое чтение не случается при открытии карточки. Карточку открывают чаще
   *    всего тогда, когда одна из систем не отвечает; открытие, идущее в обе
   *    системы, падало бы ровно на том случае, ради которого его открыли
   *    (INSP-8).
   * 3. Ни одного действия над парой (INSP-13). Здесь нет и не появится ни
   *    разрыва, ни пересоздания двойника: пара постоянна (F13), а решение
   *    оператора уже имеет единственный путь — вставку resolution (D57, D71).
   */

  var PAIRS_BASE = CONSOLE_BASE + '/pairs';

  /** Куда возвращает «Назад» с карточки — на тот экран, откуда в неё вошли. */
  var pairReturnView = 'health';

  /**
   * Куда возвращает «Назад» с экрана поиска.
   *
   * Поиск доступен из шапки НА КАЖДОМ экране (UI-15), поэтому «откуда пришли»
   * — это не один экран, а любой; возврат обязан вернуть именно тот, иначе
   * оператор, искавший с карточки другой пары, оказывается там, где его
   * разбор не начинался.
   */
  var searchReturnView = 'health';
  var searchReturnFlowId = null;

  /**
   * Поток, открытый в момент перехода в карточку.
   *
   * <p>Уход в карточку — это уход с экрана потока: showView гасит обновление
   * хода и забывает поток, и правильно гасит — таймер, переживший уход,
   * опрашивает поток, на который никто не смотрит (UI-8.3). Но «Назад» обязано
   * вернуть ровно то, что уход снял. Иначе экран потока показан, а
   * идентификатора у него нет — и запуск, остановка, удаление, сохранение,
   * проверка и пробный прогон собирают путь /api/admin/flows/null/…, причём
   * основным путём OPS-19: обе кнопки «Карточка» на экране потока возвращают
   * именно сюда.
   */
  var pairReturnFlowId = null;
  var currentPairId = null;
  /** Хранимая карточка открытой пары — её открытые инциденты называют, по чему решение подаётся. */
  var currentPairCard = null;
  /** Решения по открытой паре — последнее из них стоит у строки своего инцидента (DEC-7). */
  var currentPairDecisions = [];
  /**
   * Что блок сравнения ПОКАЗАЛ о выжившей записи — хэш, который понесёт
   * «Перенести удаление» (DEC-6). Взят из того ответа, по которому нарисован
   * блок, и гасится вместе с ним: подача не перечитывает сторону, иначе она
   * несла бы то, чего оператор не видел.
   */
  var shownSurvivor = null;

  var SEARCHED_IN_LABEL = {
    PAIRS_OF_EVERY_FLOW: 'пары всех потоков развёртывания',
    OPEN_INCIDENTS: 'открытые инциденты',
    FORMER_NUMBERS: 'прежние номера записей, пересозданных восстановлением'
  };

  /**
   * Причина восстановления рядом с кодом, а не вместо него: код ищут в журнале
   * и в журнале прежних номеров, и переведённый он перестаёт находиться (UI-10).
   */
  var RESTORE_REASON_LABEL = {
    MASTER_RESTORE: 'master правил, запись слейва удалили',
    OPERATOR_RESTORE: 'по решению оператора',
    RECORD_RETURNED: 'запись вернулась под надгробие'
  };

  var LIMITATION_LABEL = {
    FLOW_LEVEL_INCIDENTS_CARRY_NO_IDENTIFIER:
        'инцидент уровня потока по идентификатору не находится: он не относится ни к одной'
            + ' записи',
    CLOSED_INCIDENTS_ARE_NOT_SEARCHED:
        'закрытые инциденты в поиск не входят; у найденной пары они видны на её карточке'
  };

  /**
   * Исходы живого чтения. Подпись русская, а код — нет: код ищут в журнале и
   * пересылают в переписке, и переведённый он перестаёт находиться (UI-10).
   */
  var OUTCOME_LABEL = {
    ANSWERED: 'система ответила записью',
    // Не «запись удалена»: платформа удаления не обнаруживает вовсе — у обеих
    // подключённых систем удалённая запись просто пропадает из выдачи (INSP-9).
    EMPTY_ANSWER: 'система вернула пусто; удалением это не называется',
    ACCESS_DENIED: 'в доступе отказано — это не отсутствие записи',
    SYSTEM_UNAVAILABLE: 'система не ответила',
    COUNTERPART_NOT_CREATED: 'двойник не создан — читать нечего, и это не отказ системы',
    UNSERVED_CONNECTOR: 'развёртывание не обслуживает коннектор этой стороны'
  };

  function searchPairs() {
    var identifier = byId('pair-search-input').value.trim();
    // Откуда пришли — запоминается ДО ухода: showView гасит открытый поток, и
    // после ухода спрашивать currentFlowId уже поздно.
    if (currentView !== 'search') {
      searchReturnView = currentView === 'login' ? 'health' : currentView;
      searchReturnFlowId = currentFlowId;
    }
    showView('search');
    hide('pair-search-error');
    // Прошлый ответ гасится до запроса, а не после удачного: строки и «найдено
    // пар: N», оставшиеся от прошлого идентификатора, читаются как ответ на
    // новый вопрос — и читаются так же уверенно, поднят ли над ними баннер
    // отказа.
    clearSearch();
    if (identifier === '') {
      // Не искали вовсе — и сказать «не нашлось» нельзя: ответ обязан называть,
      // где искали (INSP-2), а здесь не искали ни в чём. Запрос при этом не
      // отправляется: спрашивать поверхность не о чем.
      setText('pair-search-summary', 'Идентификатор не введён — поиска не было.');
      show('pair-search-summary');
      return;
    }
    get(PAIRS_BASE + '?identifier=' + encodeURIComponent(identifier)).then(function (r) {
      if (r.status !== 200) {
        setText('pair-search-error', describeError(r.json));
        show('pair-search-error');
        return;
      }
      renderSearch(r.json || {});
    }).catch(reportFailure('pair-search-error'));
  }

  /** Экран поиска без ответа: ни строк, ни числа, ни разбора «ничего не нашлось». */
  function clearSearch() {
    byId('pair-search-tbody').textContent = '';
    byId('pair-search-incidents-tbody').textContent = '';
    byId('pair-search-table').classList.add('hidden');
    byId('pair-search-incidents-table').classList.add('hidden');
    hide('pair-search-summary');
    hide('pair-search-empty');
  }

  function renderSearch(result) {
    var pairs = result.pairs || [];
    var incidents = result.incidents || [];

    var tbody = byId('pair-search-tbody');
    tbody.textContent = '';
    pairs.forEach(function (match) {
      // Совпадение по прежнему номеру названо словами (UI-27.2): поданное как
      // обычное, оно отправило бы оператора искать запись под номером, которого
      // у неё больше нет.
      var sides = (match.matchedSides || []).concat((match.formerlyMatchedSides || [])
          .map(function (side) { return side + ' — прежний номер'; }));
      var row = appendRow(tbody, [
        match.flowId, match.selection, sides.join(', '),
        match.externalIdA || '—', match.externalIdB || '—', match.state],
        [0, 1, 2, 3, 4, 5]);
      var cell = document.createElement('td');
      cell.appendChild(cardButton(match.pairId, 'Карточка', 'search'));
      row.appendChild(cell);
    });
    byId('pair-search-table').classList.toggle('hidden', pairs.length === 0);

    var incidentRows = byId('pair-search-incidents-tbody');
    incidentRows.textContent = '';
    incidents.forEach(function (incident) {
      appendRow(incidentRows, [
        incident.classifier, incident.flowId,
        incident.externalIdA || incident.externalIdB || '',
        String(incident.occurrences), detailOf(incident)], [0, 1, 2, 4]);
    });
    byId('pair-search-incidents-table').classList.toggle('hidden', incidents.length === 0);

    // Число называется всегда: молчание о полноте читается как полнота
    // (INSP-2). Страниц нет — верхняя граница результата это потоки
    // развёртывания на две стороны.
    setText('pair-search-summary', 'Найдено пар: ' + (result.total || 0)
        + '; открытых инцидентов: ' + incidents.length
        + '. Искали: ' + labels(result.searchedIn, SEARCHED_IN_LABEL) + '.'
        + ' Не находится: ' + labels(result.limitations, LIMITATION_LABEL) + '.');
    show('pair-search-summary');

    // «Пары нет» ведёт в прогон, а правил пропуска и области выборки не
    // вычисляет: это был бы второй путь расчёта маппинга рядом с тем, который
    // D135 объявил единственным, — и заведённый на самом частом действии
    // оператора (INSP-3).
    var empty = byId('pair-search-empty');
    empty.textContent = 'Пусто здесь — не «записи нет»: платформа не нашла по этому'
        + ' идентификатору ни одной пары и ни одного открытого инцидента, а сама запись во'
        + ' внешней системе при этом может стоять на месте.'
        + ' Почему записи нет — вопрос к пробному прогону: у него тот же вход, сторона и'
        + ' идентификатор («' + (identifierOf(result)) + '»), и открывается он в потоке, на'
        + ' вкладке «Документ». Поток тут приходится выбрать: раз пары нет, назвать его некому.'
        + ' Здесь это не вычисляется: правила пропуска и область выборки считает прогон, и второй'
        + ' их расчёт разошёлся бы с первым (D135).';
    empty.classList.toggle('hidden', pairs.length > 0 || incidents.length > 0);
  }

  function identifierOf(result) {
    return result.identifier || byId('pair-search-input').value;
  }

  function labels(codes, dictionary) {
    return (codes || []).map(function (code) {
      return dictionary[code] || code;
    }).join('; ');
  }

  /** Кнопка перехода в карточку — отовсюду, где пара названа (OPS-19). */
  function cardButton(pairId, label, returnView) {
    var button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.addEventListener('click', function () {
      openPair(pairId, returnView);
    });
    return button;
  }

  function openPair(pairId, returnView) {
    currentPairId = pairId;
    pairReturnView = returnView || 'health';
    pairReturnFlowId = currentFlowId;
    showView('pair');
    setText('pair-title', 'Пара ' + pairId);
    clearLiveRead();
    loadPair();
  }

  /** Возврат с карточки — на тот экран, откуда вошли, и с тем, что уход снял. */
  function returnFromPair() {
    if (livesOnAnOpenFlow(pairReturnView)) {
      returnToFlowScreen(pairReturnView, pairReturnFlowId);
      return;
    }
    returnToView(pairReturnView);
  }

  /** Возврат с экрана поиска — туда же, откуда в него вошли (UI-15.3). */
  function returnFromSearch() {
    if (livesOnAnOpenFlow(searchReturnView)) {
      returnToFlowScreen(searchReturnView, searchReturnFlowId);
      return;
    }
    returnToView(searchReturnView);
  }

  /**
   * Экраны, живущие ОТКРЫТЫМ ПОТОКОМ, — ровно те, которым `showView` поток
   * оставляет.
   *
   * Их два, а не один, и список написан здесь один раз: поиск доступен из шапки
   * на каждом экране (UI-15), поэтому вернуться придётся на любой из них, а
   * ветка, знающая только про `flow`, возвращает сравнение без идентификатора —
   * и отказ молчит до первого действия.
   */
  function livesOnAnOpenFlow(view) {
    return view === 'flow' || view === 'diff';
  }

  /**
   * Возврат на экран, живущий открытым потоком, — и ОДНО правило на оба таких
   * экрана.
   *
   * <p>Уход снимает поток (`showView` гасит его на всяком экране, кроме `flow`
   * и `diff`) и самообновление хода, и «Назад» обязано вернуть ровно то, что
   * уход снял. Возвращённое без идентификатора сравнение закрывается кнопкой
   * «Назад» на экран потока, где «Сохранить», «Удалить», «Запустить» и пробный
   * прогон собирают путь /api/admin/flows/null/… — отказ, который оператор
   * читает как «поток не найден» про поток, который он только что смотрел.
   *
   * <p>Идентификатора нет — экран не показывается вовсе: стартовый экран
   * честнее экрана, на котором не работает ни одно действие.
   */
  function returnToFlowScreen(view, flowId) {
    if (!flowId) {
      openStartScreen();
      return;
    }
    currentFlowId = flowId;
    showView(view);
    startProgressRefresh();
  }

  function returnToView(name) {
    if (name === 'health') {
      openStartScreen();
      return;
    }
    showView(name);
  }

  function loadPair() {
    var pairId = currentPairId;
    hide('pair-error');
    get(PAIRS_BASE + '/' + pairId).then(function (r) {
      if (pairId !== currentPairId) {
        return;
      }
      if (r.status !== 200) {
        setText('pair-error', describeError(r.json));
        show('pair-error');
        return;
      }
      renderPair(r.json || {});
      loadPairDiscarded(pairId);
      loadPairDecisions(pairId);
    }).catch(reportFailure('pair-error'));
  }

  /**
   * Открытые инциденты пары — с последним решением по каждому и его судьбой
   * (DEC-7) и с формой, которая подаётся прямо со строки: «Восстановить
   * запись» хэшей не несёт, ей блок сравнения не нужен (DEC-4).
   */
  function renderPairIncidents() {
    var incidents = byId('pair-incidents-tbody');
    incidents.textContent = '';
    ((currentPairCard && currentPairCard.openIncidents) || []).forEach(function (incident) {
      var row = appendRow(incidents, [incident.classifier, String(incident.occurrences),
        formatMoment(incident.lastSeenAt), detailOf(incident),
        decisionText(lastDecisionOn(incident.id))], [0, 3]);
      var cell = document.createElement('td');
      if (incident.classifier === 'DELETE_CONTESTED') {
        cell.appendChild(pairDecisionButton('Восстановить запись', function () {
          submitPairDecision(CONSOLE_BASE + '/incidents/' + incident.id + '/restore-record', {});
        }));
      }
      row.appendChild(cell);
    });
  }

  function lastDecisionOn(incidentId) {
    var last = null;
    currentPairDecisions.forEach(function (decision) {
      if (decision.incidentId === incidentId) {
        last = decision;
      }
    });
    return last;
  }

  /** Судьба решения словами: код и, у устаревшего и отклонённого, причина кодом (DEC-7). */
  function outcomeText(decision) {
    return decision.outcome + (decision.outcomeReason ? ' (' + decision.outcomeReason + ')' : '');
  }

  /**
   * Решение словами: форма и судьба (DEC-7). Принятое и не забранное — «ждёт
   * такта», а не «готово» (OPS-8): у остановленного потока тактов нет вовсе.
   */
  function decisionText(decision) {
    if (!decision) {
      return '';
    }
    if (decision.outcome) {
      return decision.action + ': ' + outcomeText(decision);
    }
    return decision.action + ': '
        + (decision.appliedAt ? 'забрано тактом, ждёт исполнения' : 'принято, ждёт такта');
  }

  /** Решения по паре — отдельным чтением, после карточки (DEC-7). */
  function loadPairDecisions(pairId) {
    get(PAIRS_BASE + '/' + pairId + '/decisions').then(function (r) {
      if (pairId !== currentPairId) {
        return;
      }
      currentPairDecisions = r.status === 200 && Array.isArray(r.json) ? r.json : [];
      renderPairIncidents();
      var tbody = byId('pair-decisions-tbody');
      tbody.textContent = '';
      if (currentPairDecisions.length === 0) {
        hide('pair-decisions-table');
        return;
      }
      currentPairDecisions.forEach(function (decision) {
        appendRow(tbody, [decision.action, formatMoment(decision.acceptedAt),
          decision.appliedAt ? formatMoment(decision.appliedAt) : 'ждёт такта',
          decision.outcome ? outcomeText(decision) : ''], [0, 3]);
      });
      show('pair-decisions-table');
    }).catch(function () {
      // Список решений не прочитан — карточка без него остаётся верной; молчит
      // он не о паре, а о собственном чтении.
    });
  }

  function pairDecisionButton(label, action) {
    var button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.addEventListener('click', action);
    return button;
  }

  /**
   * Подача решения с карточки — вставка строки resolution и ничего больше
   * (INSP-13, OPS-8). Ответ поверхности показывается как есть: «принято»
   * говорит её статус, отказ — её код (D133).
   */
  function submitPairDecision(path, body) {
    var pairId = currentPairId;
    hide('pair-decision-error');
    hide('pair-decision-note');
    postJson(path, JSON.stringify(body)).then(function (r) {
      if (pairId !== currentPairId) {
        return;
      }
      if (r.status !== 202) {
        var message = r.json && r.json.message;
        setText('pair-decision-error', describeError(r.json) + (message ? ': ' + message : ''));
        show('pair-decision-error');
        return;
      }
      setText('pair-decision-note', (r.json && r.json.status) || 'принято');
      show('pair-decision-note');
      loadPairDecisions(pairId);
    }).catch(reportFailure('pair-decision-error'));
  }

  function decisionReason() {
    return byId('pair-decision-reason').value;
  }

  /** Открытый инцидент пары этого класса — и, для расхождения, этого поля. */
  function openIncidentOfPair(classifier, canonField) {
    var found = null;
    ((currentPairCard && currentPairCard.openIncidents) || []).forEach(function (incident) {
      var fields = (incident.detail && incident.detail.fields) || {};
      if (incident.classifier === classifier
          && (canonField === undefined || fields.canonField === canonField)) {
        found = incident;
      }
    });
    return found;
  }

  /**
   * «Оставить сторону» — с хэшами ЭТОЙ строки блока, то есть того, что
   * показано (DEC-6). Кнопка стоит только у остатка с открытым расхождением
   * этого поля: решение адресовано инциденту (DEC-2); что форма по нему
   * неприменима — закрыто направление, победа отсутствием, — скажет отказ
   * поверхности, а не список оболочки.
   */
  function takeSideCell(row) {
    var cell = document.createElement('td');
    var incident = row.verdict === 'RESIDUAL'
        ? openIncidentOfPair('BOTH_SIDES_DIVERGED', row.canonField)
        : null;
    if (!incident) {
      return cell;
    }
    ['A', 'B'].forEach(function (side) {
      cell.appendChild(pairDecisionButton('Оставить ' + side, function () {
        submitPairDecision(CONSOLE_BASE + '/incidents/' + incident.id + '/take-side', {
          side: side,
          shown: {snapshot: row.snapshotHash, a: row.hashA, b: row.hashB},
          reason: decisionReason()
        });
      }));
    });
    return cell;
  }

  function carryDeletion() {
    if (!shownSurvivor) {
      return;
    }
    submitPairDecision(CONSOLE_BASE + '/incidents/' + shownSurvivor.incidentId + '/carry-deletion', {
      survivorHash: shownSurvivor.hash,
      reason: decisionReason()
    });
  }

  function rereadPair() {
    submitPairDecision(PAIRS_BASE + '/' + currentPairId + '/reread', {});
  }

  /** Что словарь видов журнала называет человеку (V35, закрытый список). */
  var DISCARD_KIND_LABEL = {
    MASTER_RESOLUTION: 'решение master',
    MASTER_DELETION: 'перенесённое удаление',
    REPLAY_STOPPED: 'остановка переноса ревизий',
    OPERATOR_CHOICE: 'решение оператора',
    OPERATOR_DELETION: 'удаление по решению оператора'
  };

  /**
   * Отброшенное значение — как его записал журнал, каноническим. Пусто у
   * строки, которая ничего не отбрасывала (остановка пакета, RR-6.1), и у
   * стороны, которая поле удалила (CR-16.1): это разные вещи, и сказаны они
   * разными словами.
   */
  function discardedValueText(entry) {
    if (entry.value !== null && entry.value !== undefined) {
      return JSON.stringify(entry.value);
    }
    return entry.kind === 'REPLAY_STOPPED'
        ? '— (ничего не отброшено: пакет остановлен)'
        : '— (сторона удалила поле)';
  }

  /**
   * Подтверждена ли запись. Неподтверждённая строка — принятое решение, о
   * записи которого во внешнюю систему ничего не известно (CR-8.2): прочитанная
   * как состоявшееся отбрасывание, она отправит оператора восстанавливать
   * значение, которое никто не терял (OCC-1.2).
   */
  function discardedWriteText(entry) {
    return entry.confirmed
        ? 'подтверждена ' + formatMoment(entry.confirmedAt)
        : 'решение без подтверждённой записи';
  }

  /**
   * Журнал уничтоженных значений пары — отдельным чтением, после карточки
   * (OCC-1). Ответ, который не перечень, — не журнал: сказать «пусто» о нём
   * значило бы сказать о паре то, чего никто не прочитал.
   */
  function loadPairDiscarded(pairId) {
    var note = byId('pair-discarded-note');
    var tbody = byId('pair-discarded-tbody');
    tbody.textContent = '';
    hide('pair-discarded-table');
    note.textContent = '';
    get(PAIRS_BASE + '/' + pairId + '/discarded').then(function (r) {
      if (pairId !== currentPairId) {
        return;
      }
      if (r.status !== 200 || !Array.isArray(r.json)) {
        note.textContent = 'Журнал уничтоженных значений не прочитан: '
            + describeError(r.json);
        return;
      }
      if (r.json.length === 0) {
        note.textContent = 'Платформа не уничтожила ни одного значения этой пары.';
        return;
      }
      note.textContent = 'Что платформа отбросила по объявленному правилу, новейшее первым.'
          + ' Журнала каждого применения нет: на вопрос «кто последним писал поле» отвечает'
          + ' история внешней системы (D52).';
      r.json.forEach(function (entry) {
        var row = appendRow(tbody, [entry.canonField,
          DISCARD_KIND_LABEL[entry.kind] || entry.kind, formatMoment(entry.at),
          discardedValueText(entry), discardedWriteText(entry)], [0, 3]);
        if (!entry.confirmed) {
          row.className = 'discarded-unconfirmed';
        }
      });
      show('pair-discarded-table');
    }).catch(function () {
      if (pairId === currentPairId) {
        note.textContent = 'Журнал уничтоженных значений не прочитан: поверхность не ответила.';
      }
    });
  }

  /**
   * Журнал потока по полю за период (OCC-1). Строка пары, которой больше нет,
   * называет её идентификатор и перехода не даёт: карточки сверенного
   * надгробия не существует, а журнал переживает пару (CR-8.3).
   */
  function loadFlowDiscarded() {
    var flowId = currentFlowId;
    var since = byId('discarded-since').value.trim();
    var path = CONSOLE_BASE + '/flows/' + flowId + '/discarded'
        + (since ? '?since=' + encodeURIComponent(since) : '');
    hide('discarded-error');
    return get(path).then(function (r) {
      if (!stillOpen(flowId)) {
        return;
      }
      if (r.status !== 200) {
        setText('discarded-error', describeError(r.json));
        show('discarded-error');
        return;
      }
      renderFlowDiscarded(r.json || {});
    }).catch(reportFailure('discarded-error'));
  }

  function renderFlowDiscarded(journal) {
    var tbody = byId('discarded-tbody');
    tbody.textContent = '';
    var fields = journal.fields || [];
    var summary = fields.length === 0
        ? 'С ' + formatMoment(journal.since) + ' платформа не уничтожила в этом потоке ни одного'
            + ' значения.'
        : 'С ' + formatMoment(journal.since) + ' — ' + journal.totalRows + ' строк журнала: '
            + fields.map(function (field) {
              return field.canonField + ' — ' + field.rows;
            }).join(', ') + '.';
    if (journal.truncated) {
      summary += ' Показаны новейшие строки, не все: счёт по полю — за весь период.';
    }
    setText('discarded-summary', summary);
    fields.forEach(function (field) {
      (field.entries || []).forEach(function (entry) {
        var row = appendRow(tbody, [entry.canonField, formatMoment(entry.at),
          DISCARD_KIND_LABEL[entry.kind] || entry.kind, '', discardedValueText(entry),
          discardedWriteText(entry)], [0, 4]);
        var pairCell = row.children[3];
        if (entry.pairExists) {
          pairCell.appendChild(cardButton(entry.pairId, 'Карточка', 'flow'));
        } else {
          pairCell.className = 'mono';
          pairCell.textContent = entry.pairId + ' (пары больше нет)';
        }
        if (!entry.confirmed) {
          row.className = 'discarded-unconfirmed';
        }
      });
    });
  }

  function renderPair(card) {
    setText('pair-flow', 'Поток ' + card.flowId + ', выборка ' + card.selection);
    setText('pair-state', 'Состояние: ' + card.state
        + (card.deferredFrom ? ' (вернётся в ' + card.deferredFrom + ')' : '')
        + ', с ' + formatMoment(card.stateEnteredAt));
    // Своя отметка у хранимой половины: живая набирается в другой момент, и
    // общая соврала бы про обе (INSP-10).
    setText('pair-stored-at', 'хранимое прочитано ' + formatMoment(card.readAt));

    renderStateNote(card);
    renderSide('pair-side-a', card.sideA, card.addressesDeclared);
    renderSide('pair-side-b', card.sideB, card.addressesDeclared);
    renderFormerNumbers(card);

    var snapshot = byId('pair-snapshot-tbody');
    snapshot.textContent = '';
    var fields = (card.snapshot && card.snapshot.fields) || {};
    Object.keys(fields).forEach(function (field) {
      appendRow(snapshot, [field, JSON.stringify(fields[field])], [0, 1]);
    });
    setText('pair-snapshot-note', card.snapshot && card.snapshot.canonVersion
        ? 'версия канона: ' + card.snapshot.canonVersion
        : 'пара не канонизировалась ни разу: снапшота за ней нет');

    var waits = byId('pair-waits-tbody');
    waits.textContent = '';
    (card.waits || []).forEach(function (wait) {
      appendRow(waits, [wait.dependency, formatMoment(wait.recordedAt)], [0]);
    });

    renderLinks(card);
    renderAttachments(card);

    currentPairCard = card;
    renderPairIncidents();
    setText('pair-address', 'Карточка адресуется идентификатором пары: ' + card.pairId
        + '. Хранимое приезжает чтением /api/console/pairs/' + card.pairId + '. Второго адреса'
        + ' — «поток плюс запись» — у неё нет и не будет: он был бы вторым местом, где'
        + ' решается, что считать состоянием пары (UI-15).');
    setText('pair-closed-incidents', 'Закрытых инцидентов: ' + (card.closedIncidents || 0)
        + '. Инцидент закрывает успех повторной обработки, а не вставка решения (OPS-9), поэтому'
        + ' закрытый — единственное здесь доказательство, что исправление подействовало.');
    byId('pair-closed-incidents-button').classList.toggle('hidden', !card.closedIncidents);
    byId('pair-closed-table').classList.add('hidden');
  }

  /**
   * Единственное производное карточки и оба прочтения PENDING (INSP-6, INSP-7).
   */
  function renderStateNote(card) {
    var note = byId('pair-state-note');
    var text = '';
    if (card.skipReevaluation) {
      var skip = card.skipReevaluation;
      text = 'Подавлена под версией конфигурации ' + skip.suppressedUnder
          + ', поток работает под ' + skip.runningUnder + '. ';
      if (skip.willBeReevaluated) {
        text += 'Пара будет переоценена ближайшим тактом.';
      } else if (skip.waitsForTheFlowToStart) {
        // Без этой половины оператор видит «будет переоценена» и ждёт вечно:
        // у остановленного потока тактов нет вовсе (INSP-6.2).
        text += 'Переоценки не будет, пока поток не запустят: решения и переоценку двигает такт,'
            + ' а у остановленного потока тактов нет.';
      } else {
        text += 'Правило с тех пор не менялось, поэтому переоценка ничего не изменит.';
      }
    }
    // Долг перечитывания — в том же месте и той же формой, что переоценка
    // подавленной пары, с той же второй половиной для остановленного потока
    // (INSP-16, UI-26.3). Колонка хранит ответ: нет долга — нечего и сказать.
    (card.rereadsOwed || []).forEach(function (owed) {
      text += (text === '' ? '' : ' ') + 'Сторона ' + owed.side
          + ' ждёт перечитывания по решению с ' + owed.since + '. ';
      if (owed.willBeReread) {
        text += 'Ближайшие такты перечитают запись в пределах своего бюджета.';
      } else {
        text += 'Перечитывания не будет, пока поток не запустят: перечитывает такт, а у'
            + ' остановленного потока тактов нет.';
      }
    });
    if (text === '' && (card.pendingReadings || []).length > 0) {
      // Оба прочтения сразу и никогда по одному: догадка по косвенным
      // признакам неполна по построению, а выданная за факт — дороже честного
      // «неизвестно» (INSP-7).
      text = 'Пара в PENDING читается двояко, и платформа эти два случая не различает:'
          + ' создание, прерванное между записью строки и подтверждением двойника, — или пара,'
          + ' посеянная заранее.';
    }
    note.textContent = text;
    note.classList.toggle('hidden', text === '');
  }

  /**
   * Прежние номера пары — как их отдала поверхность, из журнала прежних номеров
   * (UI-27, INSP-17). Не выводятся ни из инцидентов, ни из истории документа:
   * это было бы второе вычисление рядом с единственным (D135).
   */
  function renderFormerNumbers(card) {
    var host = byId('pair-former-numbers');
    var numbers = card.formerNumbers || [];
    host.textContent = numbers.length === 0 ? '' : 'Прежние номера (запись пересоздана под новым,'
        + ' без истории): ' + numbers.map(function (number) {
          return 'сторона ' + number.side + ' — ' + number.externalId + ', ' + number.at + ', '
              + number.reason + ' (' + (RESTORE_REASON_LABEL[number.reason] || number.reason) + ')';
        }).join('; ') + '.';
    host.classList.toggle('hidden', numbers.length === 0);
  }

  function renderSide(elementId, side, addressesDeclared) {
    var host = byId(elementId);
    host.textContent = 'Сторона ' + (side && side.side ? side.side : '') + ': '
        + (side && side.externalId ? side.externalId : 'двойник не создан');
    if (!side || !side.externalId) {
      return;
    }
    if (side.url) {
      host.appendChild(document.createTextNode(' '));
      host.appendChild(link(side.url, 'открыть запись'));
    } else {
      // Пустое место читается как «адреса нет»; сказать надо, ПОЧЕМУ его нет
      // (INSP-11.2).
      host.appendChild(document.createTextNode(addressesDeclared
          ? ' — адрес не отрисован: для этой стороны шаблон не объявлен'
          : ' — адрес не отрисован: поток не объявляет секции адресов записей'));
    }
    if (side.urlAtIncident) {
      // Показывается только когда отличается от текущего: расхождение означает,
      // что шаблон правили после поднятия инцидента, и старая ссылка могла
      // перестать работать (INSP-11.1).
      host.appendChild(document.createTextNode(' '));
      host.appendChild(link(side.urlAtIncident, 'адрес на момент инцидента'));
    }
  }

  function link(href, label) {
    var anchor = document.createElement('a');
    anchor.href = href;
    anchor.textContent = label;
    return anchor;
  }

  /**
   * Связи пары и то, что паре причитается, — РАЗНЫЕ вещи, и названы разными
   * словами (INSP-5). Первое лежит в снапшоте: последнее взаимно согласованное
   * состояние, целями-парами. Второе — незакрытые строки носителя: набор,
   * который ещё не записан на противоположной стороне.
   *
   * NULL первого означает «ещё не записаны», а не «связей нет»: показанный
   * пустым набором, он повторил бы ту самую ошибку, ради которой карточка
   * отказалась показывать пустые version_a/version_b (INSP-5.3).
   */
  function renderLinks(card) {
    var note = byId('pair-links-note');
    var snapshot = card.snapshot || {};
    var lines = [];
    if (!snapshot.linksWritten) {
      lines.push('Связи пары ещё не записаны: платформа про них пока ничего не знает —'
          + ' это не то же самое, что «связей нет».');
    } else {
      var targets = (snapshot.links && snapshot.links.targets) || {};
      var named = Object.keys(targets).map(function (field) {
        return field + ' → ' + targets[field].join(', ');
      }).join('; ');
      lines.push('Связи пары (парами-целями): ' + (named || 'связей нет') + '.');
    }
    var owed = card.links || [];
    if (!owed.length) {
      lines.push('Паре по связям ничего не причитается.');
    } else {
      owed.forEach(function (row) {
        var fields = row.owed || {};
        var named = Object.keys(fields).map(function (field) {
          return field + ' → ' + fields[field].join(', ');
        }).join('; ');
        lines.push('Причитается (' + (row.origin === 'LOAD' ? 'от загрузки' : 'от переноса')
            + ', в идентификаторах стороны ' + row.sourceSide + '): ' + (named || '—') + '.');
      });
    }
    note.textContent = lines.join(' ');
  }

  /**
   * Вложения пары — СТОРОНАМИ (INSP-15). Три состояния различаются, потому что
   * ведут оператора в разные места: «ждёт переноса» переедет само,
   * «отсечено инцидентом» не переедет, пока инцидент не решён, а «закрыто
   * пределом» не переедет, пока предел РАЗВЁРТЫВАНИЯ не поднимут выше
   * наблюдённого размера, и решением оператора это не чинится. Показанные
   * одинаково, они отправляют ждать того, чего не будет.
   *
   * Показ, а не действие (INSP-13): перенести, снять или перехешировать
   * вложение отсюда нельзя.
   */
  function renderAttachments(card) {
    var rows = card.attachments || [];
    var tbody = byId('pair-attachments-tbody');
    tbody.textContent = '';
    if (!rows.length) {
      byId('pair-attachments-table').classList.add('hidden');
      byId('pair-attachments-note').textContent = 'Вложений за парой не числится.';
      return;
    }
    rows.forEach(function (row) {
      // Сторона, имя файла и идентификатор — машинные (UI-22): их сверяют с
      // тем, что показывает внешняя система, и переносят в psql, где строка
      // `attachment_ref` ищется по стороне и идентификатору. Размер и
      // состояние — текст для человека: «система не сообщила» и «закрыто
      // пределом развёртывания» переносить некуда.
      appendRow(tbody, [row.side, row.fileName, row.externalId,
        describeAttachmentSize(row), describeAttachmentState(row)], [0, 1, 2]);
    });
    byId('pair-attachments-table').classList.remove('hidden');
    byId('pair-attachments-note').textContent =
        'Соответствие сторон вычисляется по хэшу содержимого и нигде не хранится,'
        + ' поэтому строки показаны сторонами, а не парами.';
  }

  function describeAttachmentSize(row) {
    if (row.state === 'CLOSED_BY_THE_LIMIT' && row.observedSize != null) {
      return row.observedSize + ' Б (наблюдённый)';
    }
    return row.sizeBytes >= 0 ? row.sizeBytes + ' Б' : 'система не сообщила';
  }

  function describeAttachmentState(row) {
    if (row.state === 'CLOSED_BY_THE_LIMIT') {
      return 'закрыто пределом развёртывания — переедет, только если предел поднимут';
    }
    if (row.state === 'HELD_BY_AN_INCIDENT') {
      return 'отсечено открытым инцидентом — не переедет, пока он не решён';
    }
    return row.sha256 ? 'ждёт переноса' : 'ждёт опознания содержимого';
  }

  function loadClosedIncidents() {
    var pairId = currentPairId;
    get(PAIRS_BASE + '/' + pairId + '/incidents/closed').then(function (r) {
      if (pairId !== currentPairId || r.status !== 200) {
        return;
      }
      var tbody = byId('pair-closed-tbody');
      tbody.textContent = '';
      (r.json || []).forEach(function (incident) {
        appendRow(tbody, [incident.classifier, formatMoment(incident.closedAt),
          detailOf(incident)], [0, 2]);
      });
      byId('pair-closed-table').classList.remove('hidden');
    }).catch(reportFailure('pair-error'));
  }

  /**
   * Номер последнего живого чтения. Ответ и редактор приезжают не сразу, и за
   * это время могли прочитать ещё раз или открыть другую пару: запоздавший
   * ответ прошлого чтения, показанный поверх, выдал бы себя за последний.
   */
  var liveReadSequence = 0;

  /** Исход трёхстороннего сравнения — словами (OCC-5). */
  var COMPARISON_OUTCOME_LABEL = {
    IN_AGREEMENT: 'не изменилось',
    CHANGED_ON_ONE_SIDE: 'двинулась одна сторона',
    CONVERGED: 'обе одинаково',
    DIVERGED: 'разошлись'
  };

  var COMPARISON_CLOSURE_LABEL = {
    DIRECTION_CLOSED: 'направление закрыто документом',
    SKIP_RULE: 'направление подавлено правилом пропуска',
    NO_WRITE: 'принимающая сторона не пишет это поле'
  };

  var COMPARISON_REASON_LABEL = {
    SIDE_NOT_READ: 'не все стороны ответили записью',
    RECORD_NOT_SERVED: 'сторона не отдаёт запись — что с ней будет, решает путь удаления и'
        + ' восстановления, а не сравнение полей',
    NO_SNAPSHOT: 'у пары нет снапшота: она ни разу не канонизировалась',
    NO_SUCH_SELECTION: 'выборки пары нет в документе потока',
    MAPPING_UNREADABLE: 'маппинг документа не разбирается',
    NO_SUCH_PAIR: 'такой пары нет',
    NOT_OFFERED: 'развёртывание не считает сравнения'
  };

  /** Вердикт такта по полю — словами, из ответа поверхности (D135). */
  function comparisonVerdictText(row) {
    switch (row.verdict) {
      case 'NOTHING':
        return 'ничего';
      case 'CARRY':
        return 'перенесёт ' + row.from + ' → ' + row.to;
      case 'NOT_CARRIED':
        return 'не перенесёт ' + row.from + ' → ' + row.to + ': '
            + (COMPARISON_CLOSURE_LABEL[row.closure] || row.closure);
      case 'CATCH_UP':
        return 'ничего не пишет, снапшот догоняет';
      case 'LEFT_TO_DELETIONS':
        return 'оставит: перенос отсутствия — дело удалений';
      case 'RESOLVED_BY_MASTER':
        return 'master ' + row.from + ' перевесит: ' + row.from + ' → ' + row.to;
      case 'MASTER_WAITS':
        return 'master ждёт пар для своих целей связи';
      case 'RESIDUAL':
        return 'остаток: ' + row.because
            + (row.presented ? '' : ' (не предъявляется: подавлены все направления)');
      default:
        return row.verdict;
    }
  }

  /**
   * Блок сравнения — как его посчитала поверхность (OCC-5). Ни исход, ни
   * вердикт оболочка не выводит: второе вычисление того, что считает такт
   * (D135), разошлось бы с ним молча.
   */
  function renderComparison(comparison) {
    var note = byId('pair-comparison-note');
    var tbody = byId('pair-comparison-tbody');
    tbody.textContent = '';
    hide('pair-comparison-table');
    if (!comparison) {
      note.textContent = 'Поверхность не прислала сравнения.';
      return;
    }
    shownSurvivor = null;
    hide('pair-carry-deletion-button');
    if (comparison.status !== 'COMPARED') {
      var contested = comparison.survivorHash ? openIncidentOfPair('DELETE_CONTESTED') : null;
      if (contested) {
        // Хэш выжившей записи — из этого ответа, и только из него (DEC-6).
        shownSurvivor = {incidentId: contested.id, hash: comparison.survivorHash};
        show('pair-carry-deletion-button');
      }
      var unanswered = comparison.unanswered || {};
      var sides = Object.keys(unanswered).map(function (side) {
        return 'сторона ' + side + ' — ' + unanswered[side];
      }).join('; ');
      note.textContent = 'Ничего не сравнивалось: '
          + (COMPARISON_REASON_LABEL[comparison.reason] || comparison.reason)
          + (sides ? ' (' + sides + ')' : '') + '.';
      return;
    }
    var text = 'Исход сравнения снапшота с обеими сторонами и что сделает следующий такт,'
        + ' посчитанные тем же кодом, что и такт (D135). '
        + (comparison.master ? 'Master — сторона ' + comparison.master + '. '
            : 'Master не объявлен. ');
    if (!comparison.carriedByTheTick) {
      text += 'Пара в ' + comparison.pairState + ': такт её не несёт, пока её не отпустят;'
          + ' вердикт — то, что он сделает тогда.';
    }
    note.textContent = text;
    (comparison.fields || []).forEach(function (row) {
      var shown = appendRow(tbody, [row.canonField + (row.link ? ' (связь)' : ''),
        (COMPARISON_OUTCOME_LABEL[row.outcome] || row.outcome)
            + (row.movedSide ? ' (' + row.movedSide + ')' : ''),
        comparisonVerdictText(row)], [0]);
      shown.appendChild(takeSideCell(row));
    });
    show('pair-comparison-table');
  }

  function clearLiveRead() {
    liveReadSequence++;
    shownSurvivor = null;
    hide('pair-carry-deletion-button');
    hide('pair-decision-note');
    hide('pair-decision-error');
    setText('pair-comparison-note', 'Сравнение со снапшотом считается из живого чтения:'
        + ' «Прочитать обе стороны».');
    byId('pair-comparison-tbody').textContent = '';
    hide('pair-comparison-table');
    setText('pair-live-at', '');
    setText('pair-live-a', '');
    setText('pair-live-b', '');
    hide('pair-live-a-payload');
    hide('pair-live-b-payload');
    hide('pair-live-error');
  }

  /** Одно действие читает обе стороны; исходы по сторонам независимы (INSP-8). */
  function readLive() {
    var pairId = currentPairId;
    var sequence = ++liveReadSequence;
    hide('pair-live-error');
    get(PAIRS_BASE + '/' + pairId + '/live').then(function (r) {
      if (sequence !== liveReadSequence) {
        return;
      }
      if (r.status !== 200) {
        setText('pair-live-error', describeError(r.json));
        show('pair-live-error');
        return;
      }
      var read = r.json || {};
      setText('pair-live-at', 'системы прочитаны ' + formatMoment(read.readAt));
      renderComparison(read.comparison);
      return Promise.all([
        renderLiveSide('pair-live-a', read.sideA, r.text, '/sideA/payload', sequence),
        renderLiveSide('pair-live-b', read.sideB, r.text, '/sideB/payload', sequence)
      ]);
    }).catch(reportFailure('pair-live-error'));
  }

  /**
   * Исход стороны — текстом сразу, её ответ — редактором только для чтения.
   *
   * <p>Место ответа гасится ДО всего остального: ответ прошлого чтения, оставшийся
   * под исходом «в доступе отказано», читается как то, что система отдала
   * сейчас.
   */
  function renderLiveSide(elementId, side, responseText, payloadPointer, sequence) {
    var hostId = elementId + '-payload';
    hide(hostId);
    if (!side) {
      setText(elementId, '');
      return null;
    }
    var text = 'Сторона ' + side.side + ': ' + side.outcome
        + ' — ' + (OUTCOME_LABEL[side.outcome] || '');
    if (side.detail) {
      text += ' (' + side.detail + ')';
    }
    if (side.connector) {
      text += ' (' + side.connector + ')';
    }
    setText(elementId, text);
    if (side.payload === undefined || side.payload === null) {
      return null;
    }
    var payloadText = jsonTextAt(responseText, payloadPointer);
    return ensureLivePayloadEditor(hostId).then(function (payloadEditor) {
      if (sequence !== liveReadSequence) {
        return;
      }
      show(hostId);
      payloadEditor.setValue(payloadText);
    });
  }

  /**
   * Значение под указателем — куском ИСХОДНОГО текста ответа, с отступами.
   *
   * <p>Не из разобранного ответа: объект JavaScript выносит вперёд ключи,
   * похожие на целые числа, и округляет целые длиннее 2^53, — и то и другое
   * показало бы не то, что отдала система, ровно там, куда смотрят сверить
   * её ответ со снапшотом (UI-9, по той же причине).
   */
  function jsonTextAt(text, pointer) {
    var place = reformatPreservingOrder(text).positions.get(pointer);
    return formatForDisplay(text.slice(
        offsetAt(text, place.startLineNumber, place.startColumn),
        offsetAt(text, place.endLineNumber, place.endColumn)));
  }

  /** Смещение в тексте по строке и колонке, как их считает reformatPreservingOrder (с единицы). */
  function offsetAt(text, lineNumber, column) {
    var offset = 0;
    for (var line = 1; line < lineNumber; line++) {
      offset = text.indexOf('\n', offset) + 1;
    }
    return offset + column - 1;
  }

  function formatMoment(moment) {
    return moment ? new Date(moment).toLocaleString('ru-RU') + ' (' + moment + ')' : '—';
  }

  /**
   * Перечень пар одного состояния — то, из чего ведёт переход в карточку
   * (OPS-19): раскладка называет числа, а карточка адресуется идентификатором
   * пары.
   */
  function showPairsInState(state) {
    var flowId = currentFlowId;
    get(CONSOLE_BASE + '/flows/' + flowId + '/pairs?state=' + encodeURIComponent(state)
        + '&limit=50').then(function (r) {
      if (!stillOpen(flowId) || r.status !== 200) {
        return;
      }
      expandedPairsState = state;
      setText('state-pairs-note', 'Пары в состоянии ' + state + ' — не больше пятидесяти,'
          + ' старейшие первыми. Перечень прочитан этим нажатием и обновляется им же:'
          + ' числа над ним тянутся каждые пять секунд, строки — нет, поэтому пара,'
          + ' сменившая состояние, останется здесь до следующего «Показать».');
      show('state-pairs-note');
      var tbody = byId('state-pairs-tbody');
      tbody.textContent = '';
      (r.json || []).forEach(function (pair) {
        var row = appendRow(tbody, [
          pair.pairId, pair.selection, pair.externalIdA || '—', pair.externalIdB || '—',
          formatMoment(pair.stateEnteredAt),
          // Строка застрявшего ожидания — та же строка: у отложенной пары
          // назван момент, с которого она ждёт дольше всего (OPS-19).
          pair.waitingSince ? formatMoment(pair.waitingSince) : '—'], [0, 1, 2, 3]);
        var cell = document.createElement('td');
        cell.appendChild(cardButton(pair.pairId, 'Карточка', 'flow'));
        row.appendChild(cell);
      });
      byId('state-pairs-table').classList.remove('hidden');
    }).catch(reportFailure('progress-error'));
  }

  /** Перечень закрыт: ни строк, ни подписи над ними. */
  function collapsePairsInState() {
    expandedPairsState = null;
    byId('state-pairs-tbody').textContent = '';
    byId('state-pairs-table').classList.add('hidden');
    hide('state-pairs-note');
  }

  // -------------------------------------------------------------- запуск

  document.addEventListener('DOMContentLoaded', function () {
    initLogin();

    on('refresh-flows-button', 'click', function () {
      refreshStartScreen(true);
    });
    on('refresh-health-button', 'click', function () {
      refreshStartScreen(true);
    });
    // Тот же предохранитель, что и у «← К здоровью потоков»: уйти со вкладки
    // документа — значит потерять несохранённые правки, и раздел навигации
    // отличается от кнопки возврата только тем, где он нарисован.
    on('nav-health', 'click', function () {
      if (isDirty() && !window.confirm('Есть несохранённые правки — уйти и потерять их?')) {
        return;
      }
      openStartScreen();
    });
    on('back-from-search-button', 'click', returnFromSearch);
    ['incidents-filter-level', 'incidents-filter-selection',
      'incidents-sort'].forEach(function (control) {
      // Пересборка из уже полученного ответа: смена условия фильтра не
      // выполняет запроса (UI-18.2).
      on(control, 'change', showIncidents);
    });
    on('incidents-filter-cause', 'change', function () {
      // Другой классификатор снимает условие «одна причина»: оставленное, оно
      // дало бы пустой список, который читается как отказ фильтра (UI-18).
      if (incidentsOneCause && byId('incidents-filter-cause').value !== incidentsOneCause.classifier) {
        incidentsOneCause = null;
      }
      showIncidents();
    });
    on('incidents-filter-one-cause-clear', 'click', function () {
      incidentsOneCause = null;
      showIncidents();
    });
    // Видимость вкладки — правило для ВСЕХ таймеров оболочки (UI-19), поэтому
    // подписка одна и стоит здесь, а не в каждой панели.
    document.addEventListener('visibilitychange', visibilityChanged);
    on('rename-flow-button', 'click', renameFlow);
    on('copy-flow-id-button', 'click', function () {
      copyToClipboard(currentFlowId, byId('flow-id'), 'flow-action-error');
    });
    on('pair-search-button', 'click', searchPairs);
    on('back-from-pair-button', 'click', returnFromPair);
    // Обновление — явное действие оператора, а его результат показывается из
    // ответа на это действие: таймера ни у поиска, ни у карточки нет (INSP-10).
    on('pair-refresh-button', 'click', loadPair);
    on('pair-live-button', 'click', readLive);
    on('pair-carry-deletion-button', 'click', carryDeletion);
    on('pair-reread-button', 'click', rereadPair);
    on('pair-closed-incidents-button', 'click', loadClosedIncidents);
    on('create-flow-button', 'click', createFlow);

    on('back-to-flows-button', 'click', function () {
      if (isDirty() && !window.confirm('Есть несохранённые правки — уйти и потерять их?')) {
        return;
      }
      openStartScreen();
    });
    on('refresh-flow-button', 'click', refreshFlowSummary);
    on('start-flow-button', 'click', startFlow);
    on('stop-flow-button', 'click', stopFlow);
    on('delete-flow-button', 'click', deleteCurrentFlow);

    on('tab-document', 'click', function () {
      switchTab('document');
    });
    on('tab-history', 'click', function () {
      switchTab('history');
    });
    on('tab-progress', 'click', function () {
      switchTab('progress');
    });
    on('tab-incidents', 'click', function () {
      switchTab('incidents');
    });
    on('tab-discarded', 'click', function () {
      switchTab('discarded');
    });
    on('discarded-refresh-button', 'click', loadFlowDiscarded);
    on('tab-journal', 'click', function () {
      switchTab('journal');
    });
    on('tab-coverage', 'click', function () {
      switchTab('coverage');
    });
    // Правка выборки или стороны меняет единицу, по которой действуют кнопки, —
    // и ничего не запрашивает: идущие проходы уже прочитаны, сопоставление с
    // ними местное (UI-8.1).
    on('coverage-selection', 'input', updateCoverageActions);
    on('coverage-side', 'change', updateCoverageActions);
    on('coverage-start-button', 'click', startCoverage);
    on('coverage-page-button', 'click', pageCoverage);
    on('coverage-cancel-button', 'click', cancelCoverage);
    on('coverage-refresh-button', 'click', loadCoverageReport);
    on('coverage-static-button', 'click', loadStaticCoverage);
    on('refresh-incidents-button', 'click', loadIncidents);

    on('validate-button', 'click', validateDocument);
    on('save-button', 'click', saveDocument);
    on('reload-document-button', 'click', reloadDocument);
    on('dry-run-button', 'click', runDryRun);

    on('close-diff-button', 'click', function () {
      // Тот же предохранитель: экран потока без идентификатора не показывается
      // вовсе, откуда бы сравнение ни закрывалось.
      returnToFlowScreen('flow', currentFlowId);
    });
    on('diff-resubmit-button', 'click', function () {
      var handler = diffResubmitHandler;
      diffResubmitHandler = null;
      if (handler) {
        handler();
      }
    });

    restoreSignIn();
  });
})();
