#!/usr/bin/env python3
"""Shape-preserving replacement of the values a real collection carries (D-T23).

Used as a filter: original bytes on stdin, the bytes to store on stdout.

The collection this set was taken from carries real people — display names,
logins, e-mail addresses and Windows SIDs — while the recorded payloads are
kept as *illustrations of shape* (D-T16). So every value below is replaced by a
value **of the same kind and construction**, never by a marker: a SID becomes a
SID, a ``MACHINE\\User`` pair becomes such a pair, a GUID becomes a GUID. A
replacement that turned an identity into ``"redacted"`` would destroy the one
property the payload is stored for.

Replacement is a function of the original value, so one person is one pseudonym
across the whole set and a relation URL still names the project GUID its
sibling payloads carry. It is salted from ``MS_TFS_SCRUB_SALT`` when the
environment sets one — stable across re-records — and from fresh randomness
when it does not, so the mapping cannot be undone by hashing a guess.

What is deliberately *not* touched: reference names (``System.Title``), field
display names in the catalogue, work item types, states, and every other value
that is structure rather than a person.
"""

import base64
import binascii
import hashlib
import os
import re
import secrets
import sys

SALT = os.environ.get("MS_TFS_SCRUB_SALT") or secrets.token_hex(16)
COLLECTION_URL = os.environ.get("MS_TFS_COLLECTION_URL", "").rstrip("/")


def digest(value, purpose):
    return hashlib.sha256(("%s\0%s\0%s" % (SALT, purpose, value)).encode("utf-8")).digest()


def number(value, purpose, modulo):
    return int.from_bytes(digest(value, purpose)[:8], "big") % modulo


# A pseudonym this filter already issued, in any of the three forms it writes
# them: ``User 956``, ``TFSSRV\\User956``, ``user956@example.org``.
PSEUDONYM = re.compile(r"[Uu]ser ?(\d{3})\Z")


def person(value):
    """A stable small ordinal per distinct person, so payloads stay readable.

    Keyed on the account name alone — ``WIN-HOST\\User2``, ``User2`` and
    ``user2@example.org`` are one person, and an identity whose display name and
    logon name disagreed about which pseudonym they carry would be a worse
    illustration than the original.

    **Idempotent on a pseudonym this filter itself wrote.** One value can be
    reached by two rules — a display name carrying a logon is rewritten here and
    then read again by ``DOWN_LEVEL`` — and an ordinal derived from an ordinal
    would give the same person two pseudonyms in one file.
    """
    account = value.rsplit("\\", 1)[-1].split("@", 1)[0].strip()
    issued = PSEUDONYM.match(account)
    if issued:
        return int(issued.group(1))
    return 100 + number(account.lower(), "person", 900)


def as_guid(value):
    raw = digest(value.lower(), "guid").hex()
    return "%s-%s-%s-%s-%s" % (raw[0:8], raw[8:12], raw[12:16], raw[16:20], raw[20:32])


def as_sid(value):
    """A SID keeps its authority and its arity; only the identifiers move."""
    parts = value.split("-")
    head = parts[:4]                   # S-1-5-21, the NT authority and its sub-authority
    middle = [str(number(value + ":" + str(i), "sid", 4294967295))
              for i in range(len(parts) - 5)]
    rid = str(1000 + number(value, "rid", 9000))
    return "-".join(head + middle + [rid])


GUID = r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"

# A JSON string's two-backslash escape of one literal backslash; the down-level
# logon name TFS serves is written that way in the bytes on the wire. Both
# halves may be non-Latin — this collection's are.
DOWN_LEVEL = re.compile(r'(?<=")([^\s"\\/@]{1,20})\\\\([^\s"\\/@]{1,30})(?=")')

EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")

SID = re.compile(r"S-1-5-21(?:-\d+){3,}")

# The Windows SID again, base64 of its string form — how an identity carries it
# in `descriptor` and in an avatar URL. Decoded, replaced as a SID, re-encoded,
# so what is stored is still a base64 SID and not a base64 anything-else.
ENCODED_SID = re.compile(r"\bwin\.([A-Za-z0-9+/=_-]{40,})")


def scrub_encoded_sid(match):
    encoded = match.group(1)
    padded = encoded.replace("-", "+").replace("_", "/")
    padded += "=" * (-len(padded) % 4)
    try:
        decoded = base64.b64decode(padded, validate=True).decode("ascii")
    except (binascii.Error, UnicodeDecodeError, ValueError):
        return match.group(0)
    if not SID.fullmatch(decoded):
        return match.group(0)
    return "win." + base64.b64encode(as_sid(decoded).encode("ascii")).decode("ascii").rstrip("=")


# Free text naming a person. Only `displayName` — `name` in this API is a field
# label or a link type, and `uniqueName` is a logon name the rule above keeps
# in shape.
DISPLAY_NAME = re.compile(r'("displayName"\s*:\s*")([^"]{1,200})(")')

# The same down-level logon as DOWN_LEVEL, unanchored: inside a display name it
# is one part of the value rather than the whole of it. Its character class is
# narrower for that reason — the brackets a name frames a logon with are not
# part of the logon, and a Windows account name cannot contain them anyway.
EMBEDDED_LOGON = re.compile(r'([^\s"\\/@()<>\[\]]{1,20})\\\\([^\s"\\/@()<>\[\]]{1,30})')


def scrub_display_name(match):
    """Replace the whole value, whatever identifier it was written with.

    A ``displayName`` is not always a bare name: TFS also writes
    ``Name (MACHINE\\User)`` and ``Name <address>`` into this field, and the
    name half of those is as real as a bare one. Neither of the rules below
    reaches it — ``DOWN_LEVEL`` is anchored on the whole JSON string and
    ``EMAIL`` rewrites only the address — so handing such a value on unchanged
    would commit a real person's name. The identifier is replaced in place, the
    punctuation that framed it is kept, and the name is replaced with the
    ordinal that identifier resolves to (D-T23).
    """
    value = match.group(2)
    found = EMBEDDED_LOGON.search(value) or EMAIL.search(value)
    ordinal = person(found.group(0) if found else value)
    if found is None:
        replaced = "User %d" % ordinal
    else:
        identifier = ("TFSSRV\\\\User%d" % ordinal if found.re is EMBEDDED_LOGON
                      else "user%d@example.org" % ordinal)
        head, tail = value[:found.start()].strip(), value[found.end():].strip()
        opening = head[-1:] if head[-1:] in "(<[" else ""
        closing = tail[:1] if tail[:1] in ")>]" else ""
        name = "User %d " % ordinal if head.strip("(<[ ") else ""
        replaced = "%s%s%s%s" % (name, opening, identifier, closing)
    return "%s%s%s" % (match.group(1), replaced, match.group(3))


# What a person wrote, as opposed to who they are. A comment's `text`, and the
# `System.History` a revision carries the same text in, is somebody's discussion
# of real work — and the recording keeps it for its *shape*: the markup TFS
# wraps it in, the entities it escapes, its length. So markup, entities and JSON
# escapes stay exactly as they are, and every letter and digit between them is
# replaced by one of its own script: Latin by `x`, Cyrillic by `ж`, a digit by
# `0`. Nothing about the connector's work depends on which letters they were.
WRITTEN_TEXT = re.compile(r'("(?:text|renderedText|System\.History)"\s*:\s*")((?:[^"\\]|\\.)*)(")')
# An update names the History of both revisions — `{"oldValue": …, "newValue": …}` —
# and every string inside that object is written text.
HISTORY_UPDATE = re.compile(r'("System\.History"\s*:\s*)(\{[^{}]*\})')
HISTORY_VALUE = re.compile(r'("(?:old|new)Value"\s*:\s*")((?:[^"\\]|\\.)*)(")')
KEPT_INSIDE_TEXT = re.compile(r'<[^>]*>|&[#\w]+;|\\u[0-9a-fA-F]{4}|\\.')


def scrub_written_text(match):
    value, out, last = match.group(2), [], 0
    for kept in KEPT_INSIDE_TEXT.finditer(value):
        out.append(letters_replaced(value[last:kept.start()]))
        out.append(kept.group(0))
        last = kept.end()
    out.append(letters_replaced(value[last:]))
    return "%s%s%s" % (match.group(1), "".join(out), match.group(3))


def letters_replaced(segment):
    return "".join("x" if ("a" <= ch <= "z" or "A" <= ch <= "Z")
                   else "ж" if ("а" <= ch <= "я" or "А" <= ch <= "Я" or ch in "ёЁ")
                   else "0" if ch.isdigit()
                   else ch
                   for ch in segment)


# The identity reference the `updates` resource writes: `revisedBy.name` is
# ``Name <MACHINE\\User>``. Elsewhere in this API `name` is a field label or a
# link type, which is why DISPLAY_NAME leaves the key alone — so this rule
# touches a `name` only when a down-level logon or an e-mail address sits
# inside it, which no field label carries.
IDENTITY_NAME = re.compile(r'("name"\s*:\s*")([^"]{1,200})(")')


def scrub_identity_name(match):
    if EMBEDDED_LOGON.search(match.group(2)) or EMAIL.search(match.group(2)):
        return scrub_display_name(match)
    return match.group(0)


def collection_urls():
    """The collection's address as given, and as the server writes it back.

    TFS spells its own host with the default port made explicit in some links
    (a comment page's ``nextPage`` is ``http://host:80/…``), and a replacement
    of the exact address alone leaves those naming the real host.
    """
    if not COLLECTION_URL:
        return []
    found = re.match(r"^(https?)://([^/:]+)(/.*)?$", COLLECTION_URL)
    if not found:
        return [COLLECTION_URL]
    scheme, host, path = found.group(1), found.group(2), found.group(3) or ""
    port = "80" if scheme == "http" else "443"
    return ["%s://%s:%s%s" % (scheme, host, port, path), COLLECTION_URL]


def main():
    # Explicitly UTF-8 in both directions. The payloads of this collection are
    # largely Cyrillic, and the platform encoding a CI or cron shell hands a
    # process is routinely ``C`` — decoded or written under that, this filter
    # dies on the first non-ASCII byte of what it is meant to protect.
    text = sys.stdin.buffer.read().decode("utf-8")
    for url in collection_urls():
        text = text.replace(url, "{collectionUrl}")
    text = WRITTEN_TEXT.sub(scrub_written_text, text)
    text = HISTORY_UPDATE.sub(
        lambda m: m.group(1) + HISTORY_VALUE.sub(scrub_written_text, m.group(2)), text)
    text = DISPLAY_NAME.sub(scrub_display_name, text)
    text = IDENTITY_NAME.sub(scrub_identity_name, text)
    text = ENCODED_SID.sub(scrub_encoded_sid, text)
    text = SID.sub(lambda m: as_sid(m.group(0)), text)
    text = EMAIL.sub(lambda m: "user%d@example.org" % person(m.group(0)), text)
    text = DOWN_LEVEL.sub(lambda m: "TFSSRV\\\\User%d" % person(m.group(0)), text)
    text = re.compile(GUID).sub(lambda m: as_guid(m.group(0)), text)
    sys.stdout.buffer.write(text.encode("utf-8"))


if __name__ == "__main__":
    main()
