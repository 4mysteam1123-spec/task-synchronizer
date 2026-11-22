/*
 * Окружение, в котором app.js исполняется без браузера: столько DOM, fetch и
 * Monaco, сколько оболочка действительно трогает, — и ни строкой больше.
 *
 * Элементы заводятся не по требованию, а по разметке: их идентификаторы и
 * классы приходят из index.html. Поэтому обращение к идентификатору, которого
 * в разметке нет, здесь падает так же, как упало бы в браузере (byId вернул бы
 * null), — а не молча создаёт элемент, которого на странице не будет.
 */
(function () {
  'use strict';

  var shell = {
    requests: [],
    routes: [],
    confirmAnswer: true,
    promptAnswer: 'r3',
    timers: [],
    lastTimerId: 0,
    alerts: [],
    copied: [],
    clipboardGrants: true,
    copyCommandWorks: true,
    models: [],
    editors: {},
    unmatched: [],
    fallbacks: [],
    completionProviders: [],
    diagnosticsOptions: null
  };

  // ------------------------------------------------------------------ DOM

  function ClassList(initial) {
    this.names = initial ? initial.split(/\s+/).filter(Boolean) : [];
  }

  ClassList.prototype.contains = function (name) {
    return this.names.indexOf(name) >= 0;
  };

  ClassList.prototype.add = function (name) {
    if (!this.contains(name)) {
      this.names.push(name);
    }
  };

  ClassList.prototype.remove = function (name) {
    this.names = this.names.filter(function (n) {
      return n !== name;
    });
  };

  ClassList.prototype.toggle = function (name, force) {
    var on = force === undefined ? !this.contains(name) : !!force;
    if (on) {
      this.add(name);
    } else {
      this.remove(name);
    }
  };

  function Element(id, className, tagName) {
    this.id = id || '';
    this.tagName = tagName || 'div';
    this.className = className || '';
    this.classList = new ClassList(className);
    this.children = [];
    this.ownText = '';
    this.value = '';
    this.type = '';
    this.title = '';
    this.disabled = false;
    this.listeners = {};
    this.style = {};
  }

  /*
   * Как в настоящем DOM, и это здесь принципиально: чтение возвращает текст
   * элемента вместе с потомками, а запись потомков УДАЛЯЕТ. Оболочка опустошает
   * этим и перечень нарушений, и тела таблиц; стенд, оставлявший потомков на
   * месте, показывал бы очищенное непустым — то есть проходил бы там, где
   * оболочка ничего не очистила.
   */
  Object.defineProperty(Element.prototype, 'textContent', {
    get: function () {
      return this.children.reduce(function (text, child) {
        return text + child.textContent;
      }, this.ownText);
    },
    set: function (value) {
      this.children = [];
      this.ownText = value === null || value === undefined ? '' : String(value);
    }
  });

  Element.prototype.appendChild = function (child) {
    this.children.push(child);
    // Родитель нужен всплытию — см. dispatch ниже. Без него нажатие по кнопке
    // внутри строки таблицы не дошло бы до строки, и стенд был бы зелёным на
    // оболочке, у которой одно нажатие делает два дела.
    child.parent = this;
    return child;
  };

  Element.prototype.addEventListener = function (event, handler) {
    (this.listeners[event] = this.listeners[event] || []).push(handler);
  };

  /**
   * Как в настоящем DOM: событие идёт от элемента вверх по родителям, пока
   * обработчик не остановит его.
   *
   * <p>Всплытие здесь не украшение. Кнопка внутри строки, у которой свой
   * обработчик, — обычная форма (пример записи внутри навигируемой строки
   * отчёта о покрытии), и без всплытия стенд был бы зелёным на оболочке, где
   * одно нажатие делает два дела разом: уводит в документ И заполняет прогон.
   */
  Element.prototype.dispatch = function (event) {
    var fired = {defaultPrevented: false, returnValue: undefined, propagationStopped: false};
    fired.preventDefault = function () {
      fired.defaultPrevented = true;
    };
    fired.stopPropagation = function () {
      fired.propagationStopped = true;
    };
    var node = this;
    while (node) {
      (node.listeners[event] || []).forEach(function (handler) {
        handler(fired);
      });
      if (fired.propagationStopped) {
        break;
      }
      node = node.parent;
    }
    return fired;
  };

  var byId = {};

  globalThis.document = {
    getElementById: function (id) {
      return Object.prototype.hasOwnProperty.call(byId, id) ? byId[id] : null;
    },
    createElement: function (tagName) {
      return new Element('', '', tagName);
    },
    createTextNode: function (text) {
      var node = new Element('', '', '#text');
      node.textContent = text;
      return node;
    },
    listeners: {},
    addEventListener: function (event, handler) {
      (this.listeners[event] = this.listeners[event] || []).push(handler);
    },
    currentScript: null
  };

  // ---------------------------------------------------------------- window

  globalThis.window = globalThis;
  globalThis.location = {href: 'http://localhost/ui/index.html'};
  globalThis.addEventListener = function (event, handler) {
    (document.listeners[event] = document.listeners[event] || []).push(handler);
  };
  globalThis.confirm = function (question) {
    shell.alerts.push({kind: 'confirm', text: question});
    return shell.confirmAnswer;
  };
  globalThis.alert = function (text) {
    shell.alerts.push({kind: 'alert', text: text});
  };
  /*
   * Буфер обмена. Отдельно от текста элемента: «идентификатор показан» и
   * «идентификатор можно скопировать» — разные утверждения, и второе есть
   * половина смысла требования (UI-22) — идентификаторы руками не переписывают.
   *
   * Объект стоит в защищённом контексте, и ТОЛЬКО в нём: по обычному http
   * `navigator.clipboard` не определён вовсе, а обычный http для этой
   * платформы — не исключение, а норма (TLS она не терминирует). Сцена без него
   * заводится `insecureContext()`.
   */
  globalThis.navigator = {
    clipboard: {
      writeText: function (text) {
        if (!shell.clipboardGrants) {
          return Promise.reject(new Error('нет разрешения на запись в буфер обмена'));
        }
        shell.copied.push(text);
        return Promise.resolve();
      }
    }
  };

  /*
   * Выделение. Настоящий DOM выделяет содержимое узла, и на этом держится
   * запасной путь копирования: `execCommand('copy')` копирует ВЫДЕЛЕННОЕ, а не
   * то, что ему передали, — заглушка, копирующая свой аргумент, доказывала бы
   * работоспособность пути, которого нет.
   */
  var selection = {node: null};
  globalThis.getSelection = function () {
    return {
      removeAllRanges: function () {
        selection.node = null;
      },
      addRange: function (range) {
        selection.node = range.node;
      }
    };
  };
  document.createRange = function () {
    return {
      node: null,
      selectNodeContents: function (node) {
        this.node = node;
      }
    };
  };
  document.execCommand = function (command) {
    if (command !== 'copy' || !shell.copyCommandWorks || !selection.node) {
      return false;
    }
    shell.copied.push(selection.node.textContent);
    return true;
  };

  /** Что сейчас выделено — то, что оператор может скопировать клавиатурой. */
  shell.selectedText = function () {
    return selection.node ? selection.node.textContent : '';
  };

  /** Незащищённый контекст: обычный http, где `navigator.clipboard` не существует. */
  shell.insecureContext = function () {
    delete globalThis.navigator.clipboard;
  };

  /** Ни одного работающего пути копирования — ни современного, ни запасного. */
  shell.refuseEveryCopy = function () {
    shell.clipboardGrants = false;
    shell.copyCommandWorks = false;
  };
  /*
   * Видимость вкладки. Настоящая, а не признак: `document.visibilityState`
   * читают, а на `visibilitychange` подписываются, и оболочка обязана делать
   * оба — UI-19 требует и прекращения опроса, и его возобновления, а признак,
   * который некому прочитать при возврате, доказал бы только половину.
   */
  document.visibilityState = 'visible';

  shell.hideTab = function () {
    document.visibilityState = 'hidden';
    (document.listeners.visibilitychange || []).forEach(function (handler) {
      handler({});
    });
  };

  shell.showTab = function () {
    document.visibilityState = 'visible';
    (document.listeners.visibilitychange || []).forEach(function (handler) {
      handler({});
    });
  };

  /*
   * Хранилище вкладки. Настоящий интерфейс — getItem/setItem/removeItem,
   * строки на входе и на выходе, — а не признак стенда: перезагрузка страницы
   * переносит в новую оболочку именно его содержимое и ничего больше, и вход,
   * переживший её, должен пережить её этим путём (UI-3.3).
   *
   * Закрытое хранилище бросает на доступе — так отвечает браузер в приватном
   * режиме или при запрете сайта; сцена `storageRefused()` это воспроизводит.
   */
  var sessionEntries = {};
  var storageRefused = false;

  function touchStorage() {
    if (storageRefused) {
      throw new Error('SecurityError: хранилище закрыто');
    }
  }

  globalThis.sessionStorage = {
    getItem: function (key) {
      touchStorage();
      return Object.prototype.hasOwnProperty.call(sessionEntries, key) ? sessionEntries[key] : null;
    },
    setItem: function (key, value) {
      touchStorage();
      sessionEntries[key] = String(value);
    },
    removeItem: function (key) {
      touchStorage();
      delete sessionEntries[key];
    }
  };

  shell.sessionStorageEntries = function () {
    return JSON.stringify(sessionEntries);
  };

  shell.restoreSessionStorage = function (entriesJson) {
    sessionEntries = JSON.parse(entriesJson);
  };

  shell.refuseStorage = function () {
    storageRefused = true;
  };

  globalThis.prompt = function (question) {
    shell.alerts.push({kind: 'prompt', text: question});
    return shell.promptAnswer;
  };

  /*
   * Таймеры не идут сами: тест решает, когда «прошёл интервал», — иначе он либо
   * ждёт настоящие секунды, либо гоняется с планировщиком. Регистрация и снятие
   * при этом настоящие, так что таймер, переживший уход с экрана, здесь виден
   * (UI-8.3).
   */
  globalThis.setInterval = function (handler, ms) {
    shell.timers.push({id: ++shell.lastTimerId, handler: handler, ms: ms});
    return shell.lastTimerId;
  };
  globalThis.clearInterval = function (id) {
    shell.timers = shell.timers.filter(function (timer) {
      return timer.id !== id;
    });
  };
  if (typeof globalThis.btoa !== 'function') {
    globalThis.btoa = function (raw) {
      var alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
      var out = '';
      for (var i = 0; i < raw.length; i += 3) {
        var a = raw.charCodeAt(i);
        var b = raw.charCodeAt(i + 1);
        var c = raw.charCodeAt(i + 2);
        out += alphabet[a >> 2];
        out += alphabet[((a & 3) << 4) | (isNaN(b) ? 0 : b >> 4)];
        out += isNaN(b) ? '=' : alphabet[((b & 15) << 2) | (isNaN(c) ? 0 : c >> 6)];
        out += isNaN(c) ? '=' : alphabet[c & 63];
      }
      return out;
    };
  }
  if (typeof globalThis.unescape !== 'function') {
    globalThis.unescape = decodeURIComponent;
  }

  // ----------------------------------------------------------------- fetch

  globalThis.fetch = function (path, options) {
    var request = {
      method: (options && options.method) || 'GET',
      path: path,
      body: options && options.body,
      headers: (options && options.headers) || {}
    };
    shell.requests.push(request);
    // По окончанию пути, а не по вхождению: `/api/admin/flows` — начало всякого
    // другого пути поверхности, и совпадение по вхождению делало бы результат
    // зависящим от порядка, в котором тест объявил ответы.
    var matches = function (candidate) {
      return candidate.method === request.method && path.endsWith(candidate.path);
    };
    // Объявленные сценой — первыми, запасные — после: запасной ответ существует
    // затем, чтобы сцена, которую он не интересует, могла о нём не писать, и не
    // должен перебивать ответ, который сцена объявила сама.
    var route = shell.routes.find(matches) || shell.fallbacks.find(matches);
    if (!route) {
      shell.unmatched.push(request.method + ' ' + path);
      // Не отказ промиса: непрописанный маршрут — упущение теста, и оно должно
      // читаться списком unmatched, а не отказом оболочки где-то дальше.
      route = {status: 599, body: '', headers: {}};
    }
    var headers = route.headers || {};
    return Promise.resolve({
      status: route.status,
      headers: {
        get: function (name) {
          return Object.prototype.hasOwnProperty.call(headers, name) ? headers[name] : null;
        }
      },
      text: function () {
        return Promise.resolve(route.body === undefined || route.body === null ? '' : route.body);
      }
    });
  };

  // ---------------------------------------------------------------- Monaco

  function Model(text, language) {
    this.text = text;
    this.language = language;
    this.markers = [];
    this.disposed = false;
    shell.models.push(this);
  }

  Model.prototype.dispose = function () {
    this.disposed = true;
  };

  Model.prototype.getValue = function () {
    return this.text;
  };

  function Editor(options) {
    this.options = options || {};
    this.model = new Model('', this.options.language);
    this.position = null;
    this.revealed = null;
  }

  Editor.prototype.getValue = function () {
    return this.model.text;
  };

  Editor.prototype.setValue = function (text) {
    this.model.text = text;
    (this.contentListeners || []).forEach(function (handler) {
      handler({});
    });
    (this.sizeListeners || []).forEach(function (handler) {
      handler({});
    });
  };

  /** Высота содержимого — по строке на девятнадцать пикселей, как у редактора по умолчанию. */
  Editor.prototype.getContentHeight = function () {
    return this.model.text.split('\n').length * 19;
  };

  Editor.prototype.onDidContentSizeChange = function (handler) {
    (this.sizeListeners = this.sizeListeners || []).push(handler);
    return {dispose: function () {}};
  };

  /*
   * Правка содержимого. Оболочка вешается на неё, чтобы примечание о каталоге
   * говорило о том, что стоит в редакторе сейчас, а не о том, что когда-то
   * было загружено (Р7), — поэтому setValue выше её и порождает.
   *
   * Что здесь описано — поведение НАСТОЯЩЕГО редактора, а не оболочки:
   * подписка проверяется тестом (ShellHintsTest), иначе заглушка осталась бы
   * описанием того, чего нет.
   */
  Editor.prototype.onDidChangeModelContent = function (handler) {
    (this.contentListeners = this.contentListeners || []).push(handler);
    return {dispose: function () {}};
  };

  Editor.prototype.getModel = function () {
    return this.model;
  };

  Editor.prototype.revealLineInCenter = function (line) {
    this.revealed = line;
  };

  Editor.prototype.setPosition = function (position) {
    this.position = position;
  };

  Editor.prototype.focus = function () {
  };

  function DiffEditor() {
    this.model = null;
  }

  DiffEditor.prototype.setModel = function (model) {
    this.model = model;
  };

  DiffEditor.prototype.getModel = function () {
    return this.model;
  };

  globalThis.require = function (dependencies, onReady) {
    onReady();
  };
  globalThis.require.config = function (configuration) {
    shell.requireConfig = configuration;
  };

  globalThis.monaco = {
    MarkerSeverity: {Error: 8},
    /*
     * Языковой сервис JSON — ровно те две его точки, которых оболочка
     * касается: приём схем с погашенным вердиктом и регистрация собственного
     * провайдера дополнения. Что редактор делает с этими опциями дальше,
     * стенд не воспроизводит и не проверяет — это записано ограничением в Р1.
     */
    languages: {
      CompletionItemKind: {Field: 3, Property: 10, Value: 12},
      json: {
        jsonDefaults: {
          setDiagnosticsOptions: function (options) {
            shell.diagnosticsOptions = options;
          }
        }
      },
      registerCompletionItemProvider: function (language, provider) {
        shell.completionProviders.push({language: language, provider: provider});
        return {dispose: function () {}};
      }
    },
    editor: {
      /*
       * Редакторов на странице больше одного — документ и ответы сторон при
       * живом чтении, — и в браузере это разные редакторы. Поэтому каждый
       * запоминается по месту, в которое создан, а редактором документа
       * остаётся тот, что создан в его месте: заглушка, отдававшая за него
       * последний созданный, проверяла бы документ по ответу системы.
       */
      create: function (host, options) {
        var created = new Editor(options);
        shell.editors[host.id] = created;
        if (host.id === 'editor-host') {
          shell.editor = created;
        }
        return created;
      },
      createDiffEditor: function () {
        shell.diffEditor = new DiffEditor();
        return shell.diffEditor;
      },
      createModel: function (text, language) {
        return new Model(text, language);
      },
      setModelMarkers: function (model, owner, markers) {
        model.markers = markers;
      }
    }
  };

  // -------------------------------------------------- управление из теста

  shell.buildDom = function (elementsJson, scriptSource) {
    byId = {};
    JSON.parse(elementsJson).forEach(function (declared) {
      var element = new Element(declared.id, declared.className, declared.tagName);
      // Собственный текст, объявленный разметкой: часть того, что оболочка
      // обязана сказать, стоит в странице, а не подставляется из JavaScript.
      element.ownText = declared.text || '';
      byId[declared.id] = element;
    });
    document.currentScript = {src: scriptSource};
  };

  shell.start = function () {
    (document.listeners.DOMContentLoaded || []).forEach(function (handler) {
      handler({});
    });
  };

  shell.route = function (routeJson) {
    shell.routes.push(JSON.parse(routeJson));
  };

  /**
   * Ответ, который стенд даёт, если сцена своего не объявила.
   *
   * Заведён ради чтений, которые оболочка выполняет НА ВХОДЕ, — здоровья
   * развёртывания прежде всего (OPS-20): его выполняет всякая сцена, дошедшая
   * до любого экрана, и требовать от сцены про документ объявлять его — значит
   * писать один и тот же ответ в каждом файле и сверять их руками. Запасной
   * ответ при этом перебить сцену не может: объявленные ищутся первыми.
   */
  shell.routeFallback = function (routeJson) {
    shell.fallbacks.push(JSON.parse(routeJson));
  };

  /** Сервер за страницей — то, что перезагрузка страницы не меняет. */
  shell.serverRoutes = function () {
    return JSON.stringify({routes: shell.routes, fallbacks: shell.fallbacks});
  };

  shell.restoreServerRoutes = function (serverJson) {
    var server = JSON.parse(serverJson);
    shell.routes = server.routes;
    shell.fallbacks = server.fallbacks;
  };

  /*
   * Ответ, заменяющий объявленный ранее: маршруты ищутся первым совпадением,
   * поэтому «поверхность стала отвечать иначе» — это объявление в начало
   * списка, а не в конец. Отдельно от route, чтобы порядок уже написанных
   * сцен не менялся.
   */
  shell.rerouteFirst = function (routeJson) {
    shell.routes.unshift(JSON.parse(routeJson));
  };

  /** Что оболочка положила в буфер обмена, в порядке нажатий. */
  shell.copiedTexts = function () {
    return JSON.stringify(shell.copied);
  };

  /*
   * Нажатие. По выключенной кнопке события click браузер не порождает вовсе —
   * без этого стенд позволял бы «нажать» то, что оператору недоступно, и
   * проверка «действие не сработало» проходила бы, ничего не значив.
   */
  shell.click = function (id) {
    var element = document.getElementById(id);
    if (element.disabled) {
      return false;
    }
    element.dispatch('click');
    return true;
  };

  shell.submit = function (id) {
    document.getElementById(id).dispatch('submit');
  };

  /** Выбор в списке — значение и событие, которое браузер по нему порождает. */
  shell.choose = function (id, value) {
    var element = document.getElementById(id);
    element.value = value;
    element.dispatch('change');
  };

  /** Классы, которыми оболочка разметила ячейки таблицы, — в порядке разметки. */
  shell.classesIn = function (tableBodyId) {
    var classes = [];
    (function walk(element) {
      if (element.className) {
        classes.push(element.className);
      }
      element.children.forEach(walk);
    })(document.getElementById(tableBodyId));
    return JSON.stringify(classes);
  };

  /** Классы одной ячейки строки — с вложенными элементами, в порядке разметки. */
  shell.classesInCell = function (tableBodyId, rowIndex, column) {
    var classes = [];
    (function walk(element) {
      if (element.className) {
        classes.push(element.className);
      }
      element.children.forEach(walk);
    })(document.getElementById(tableBodyId).children[rowIndex].children[column]);
    return JSON.stringify(classes);
  };

  /**
   * Тексты того, что оболочка пометила машинным, — в порядке разметки.
   *
   * Читается по классу `mono`, который ставит САМА оболочка, а не по тому, что
   * в браузере окажется моноширинным: `code` и `.flow-id` набирает таким
   * таблица стилей, и решения оболочки в них нет.
   */
  shell.monoTextsIn = function (elementId) {
    var texts = [];
    (function walk(element) {
      if ((' ' + element.className + ' ').indexOf(' mono ') >= 0) {
        texts.push(element.textContent);
      }
      element.children.forEach(walk);
    })(document.getElementById(elementId));
    // Склейка нулевым знаком, а не JSON: машинное значение — это ровно то, что
    // приходит из внешней системы как есть, кавычки снапшота в том числе, и
    // разбор ответа стенда по кавычкам разорвал бы такое значение пополам.
    return texts.join('\u0000');
  };

  /**
   * Набрать в поле — со своими событиями, как в браузере.
   *
   * Без них стенд зелен на оболочке, которая на правку поля не реагирует ничем:
   * поле покрытия решает, по какой единице действуют кнопки, и «набрал другую
   * выборку — кнопки остались от прежней» — ровно тот дефект, который виден
   * только через событие.
   */
  shell.type = function (id, value) {
    var element = document.getElementById(id);
    element.value = value;
    element.dispatch('input');
    element.dispatch('change');
  };

  shell.hidden = function (id) {
    return document.getElementById(id).classList.contains('hidden');
  };

  shell.disabled = function (id) {
    return document.getElementById(id).disabled;
  };

  shell.text = function (id) {
    return document.getElementById(id).textContent;
  };

  /** Что стоит в поле ввода — то, что оператор в нём видит. */
  shell.value = function (id) {
    return document.getElementById(id).value;
  };

  shell.rowCount = function (id) {
    return document.getElementById(id).children.length;
  };

  /** Весь текст строки таблицы — то, что оператор в ней видит. */
  /** Адреса ссылок внутри элемента — сверху вниз, включая вложенные. */
  shell.hrefsIn = function (elementId) {
    var hrefs = [];
    (function walk(element) {
      if (element.href) {
        hrefs.push(element.href);
      }
      element.children.forEach(walk);
    })(document.getElementById(elementId));
    return JSON.stringify(hrefs);
  };

  shell.rowText = function (tableBodyId, rowIndex) {
    return document.getElementById(tableBodyId).children[rowIndex].textContent;
  };

  /**
   * Уход со страницы. Возвращает true, если оболочка его задержала, — так
   * браузер решает, показывать ли предупреждение о несохранённых правках.
   */
  /** «Прошёл интервал»: срабатывают все зарегистрированные таймеры, по разу. */
  shell.tick = function () {
    shell.timers.slice().forEach(function (timer) {
      timer.handler();
    });
    return shell.timers.length;
  };

  /** Сколько таймеров сейчас зарегистрировано — снятые исчезают отсюда. */
  shell.liveTimers = function () {
    return shell.timers.length;
  };

  shell.leavePage = function () {
    var event = {defaultPrevented: false, returnValue: undefined};
    event.preventDefault = function () {
      event.defaultPrevented = true;
    };
    (document.listeners.beforeunload || []).forEach(function (handler) {
      handler(event);
    });
    return event.defaultPrevented || event.returnValue !== undefined;
  };

  /** «Метод путь» каждого запроса, в порядке отправки. */
  shell.requestPaths = function () {
    return JSON.stringify(shell.requests.map(function (request) {
      return request.method + ' ' + request.path;
    }));
  };

  /**
   * Нажать саму строку таблицы. Отдельно от нажатия кнопки в строке: строка,
   * ведущая к месту документа, кнопки не несёт — переход есть свойство строки,
   * а не отдельного действия в ней (UI-14.3).
   */
  shell.clickRow = function (tableBodyId, rowIndex) {
    document.getElementById(tableBodyId).children[rowIndex].dispatch('click');
  };

  /** Нажать кнопку в строке таблицы — по подписи, как это делает оператор. */
  shell.clickInRow = function (tableBodyId, rowIndex, label) {
    var row = document.getElementById(tableBodyId).children[rowIndex];
    var found = null;
    row.children.forEach(function (cell) {
      cell.children.forEach(function (child) {
        if (child.textContent === label) {
          found = child;
        }
      });
    });
    if (!found) {
      throw new Error('в строке ' + rowIndex + ' нет кнопки «' + label + '»');
    }
    found.dispatch('click');
  };

  shell.editorValue = function () {
    return shell.editor ? shell.editor.getValue() : null;
  };

  /** Опции, которыми оболочка настроила языковой сервис JSON. */
  shell.diagnostics = function () {
    return JSON.stringify(shell.diagnosticsOptions);
  };

  /** Сколько провайдеров дополнения зарегистрировала оболочка. */
  shell.completionProviderCount = function () {
    return shell.completionProviders.length;
  };

  /**
   * Дополнение с курсором внутри первого вхождения `needle` в текст
   * редактора, смещённым на `offsetInNeedle` символов от его начала.
   *
   * Место называется куском текста, а не строкой и колонкой: числа,
   * посчитанные тестом руками, перестают что-либо значить при первой же
   * правке документа-примера — а именно «подсказка, поехавшая на строку»
   * (Р7) и есть тот дефект, ради которого этот стенд существует.
   */
  shell.completeInside = function (needle, offsetInNeedle) {
    var text = shell.editor.getValue();
    var offset = text.indexOf(needle);
    if (offset < 0) {
      throw new Error('в редакторе нет текста «' + needle + '»');
    }
    offset += offsetInNeedle;
    var lineNumber = 1;
    var lineStart = 0;
    for (var i = 0; i < offset; i++) {
      if (text[i] === '\n') {
        lineNumber++;
        lineStart = i + 1;
      }
    }
    var position = {lineNumber: lineNumber, column: offset - lineStart + 1};
    var suggestions = [];
    shell.completionProviders.forEach(function (registered) {
      var answer = registered.provider.provideCompletionItems(shell.editor.getModel(), position);
      if (answer && answer.suggestions) {
        suggestions = suggestions.concat(answer.suggestions);
      }
    });
    return JSON.stringify(suggestions);
  };

  /** Текст редактора, созданного в этом месте страницы, или null, если редактора там нет. */
  shell.editorTextIn = function (hostId) {
    var found = shell.editors[hostId];
    return found ? found.getValue() : null;
  };

  /** Опции, с которыми редактор в этом месте создан, — объектом JSON, или null. */
  shell.editorOptionsIn = function (hostId) {
    var found = shell.editors[hostId];
    return found ? JSON.stringify(found.options) : null;
  };

  shell.editorMarkers = function () {
    return JSON.stringify(shell.editor ? shell.editor.getModel().markers : []);
  };

  /**
   * Куда редактор переведён — строка, которую он вывел в центр. Переход и
   * пометка наблюдаются порознь намеренно: панель прогона обязана уметь первое
   * и не имеет права на второе (UI-14.3, D133), а один общий признак сделал бы
   * эти два случая неотличимыми.
   */
  shell.revealedLine = function () {
    return shell.editor && shell.editor.revealed !== null ? shell.editor.revealed : -1;
  };

  shell.requestLog = function () {
    return JSON.stringify(shell.requests);
  };

  shell.unmatchedRoutes = function () {
    return JSON.stringify(shell.unmatched);
  };

  shell.diffTexts = function () {
    var model = shell.diffEditor && shell.diffEditor.getModel();
    return JSON.stringify(model ? {original: model.original.text, modified: model.modified.text} : null);
  };

  shell.liveModelCount = function () {
    return shell.models.filter(function (model) {
      return !model.disposed;
    }).length;
  };

  globalThis.__shell = shell;
})();
