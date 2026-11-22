#!/usr/bin/env python3
"""Собирает каталог нативных полей для коннектора `msTfs` (FLD-1, Р8).

Источник — [docs/tfs-workitem-field-registry.md](../../docs/tfs-workitem-field-registry.md):
706 уникальных полей, разобранных из 21 XML-шаблона рабочих элементов **одной
инсталляции**. Отсюда и обязательная подпись каталога: он описывает состояние
какой-то инсталляции на какой-то момент, и платформа проверить его не может —
схему внешней системы она не читает (D9 и D10 сняты).

Подпись называет реестр и дату его снятия, а не «TFS»: реестр — это то, что
действительно разобрано, а «TFS» подразумевало бы знание о целевой коллекции.

    python3 config/field-catalog/build-ms-tfs-catalog.py > config/field-catalog/msTfs.json

Дата снятия по умолчанию — дата последнего изменения самого реестра в git;
задать другую можно ключом --captured-on.
"""

import argparse
import json
import pathlib
import re
import subprocess
import sys

REGISTRY = pathlib.Path("docs/tfs-workitem-field-registry.md")

# Заголовки колонок, из которых собирается каталог. Ищутся по заголовку, а не по
# номеру: у основной таблицы реестра и у таблицы полей readOnly разное число
# колонок, и номер, подошедший одной, молча взял бы из другой соседнюю.
NATIVE_FIELD_COLUMN = "Поле TFS (`refname`)"
TITLE_COLUMN = "Название"

BACKTICKED = re.compile(r"^`(.+)`$")


def cells(line):
    stripped = line.strip()
    if not stripped.startswith("|"):
        return None
    return [cell.strip() for cell in stripped.strip("|").split("|")]


def unquote(cell):
    match = BACKTICKED.match(cell)
    return match.group(1) if match else cell


def fields_of(registry_text):
    """Каждая строка каждой таблицы, объявившей обе нужные колонки."""
    found = {}
    native_at = title_at = None
    for line in registry_text.splitlines():
        row = cells(line)
        if row is None:
            native_at = title_at = None
            continue
        if NATIVE_FIELD_COLUMN in row and TITLE_COLUMN in row:
            native_at = row.index(NATIVE_FIELD_COLUMN)
            title_at = row.index(TITLE_COLUMN)
            continue
        if native_at is None or len(row) <= max(native_at, title_at):
            continue
        native = unquote(row[native_at])
        if not native or set(native) <= {"-", ":"}:
            continue
        # Реестр перечисляет уникальные поля, но два его раздела читаются
        # подряд: имя, встреченное дважды, — одно поле, а не два.
        found.setdefault(native, unquote(row[title_at]))
    return found


def captured_on(argument):
    if argument:
        return argument
    return subprocess.run(
        ["git", "log", "-1", "--format=%ad", "--date=short", "--", str(REGISTRY)],
        capture_output=True, text=True, check=True).stdout.strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--captured-on", default=None,
                        help="дата снятия реестра, ISO-8601 (по умолчанию — дата его"
                             " последнего изменения в git)")
    arguments = parser.parse_args()

    if not REGISTRY.exists():
        sys.exit(f"нет {REGISTRY}: запускать из корня репозитория")

    fields = fields_of(REGISTRY.read_text(encoding="utf-8"))
    if not fields:
        sys.exit("в реестре не нашлось ни одного поля — изменился формат таблиц?")

    catalog = {
        "connector": "msTfs",
        "origin": f"{REGISTRY}: 706 полей из 21 XML-шаблона рабочих элементов одной"
                  f" инсталляции TFS. Против живой коллекции не проверено.",
        "capturedOn": captured_on(arguments.captured_on),
        "fields": [{"nativeField": native, "title": title}
                   for native, title in fields.items()],
    }
    json.dump(catalog, sys.stdout, ensure_ascii=False, indent=2)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()
