#!/usr/bin/env python3
"""Fill the keys a locale is missing, by machine translation (the repo's convention
for every locale except values/, values-en and values-es, which people write).

  python3 tools/i18n_fill.py                      # every values-<locale> with missing keys
  python3 tools/i18n_fill.py --only values-af --dry-run

It reads the English values from app/src/main/res/values/, asks the model (DeepSeek via
~/leadgen/llm.py) for one JSON object per locale with exactly those keys, escapes them for
Android, and appends them to that locale's strings.xml just above </resources>.
Existing values are never changed: only keys that are absent get a line.
"""
import argparse
import importlib.util
import sys as _sys
_sys.dont_write_bytecode = True
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / "app" / "src" / "main" / "res"
sys.path.insert(0, "/home/impetix/leadgen")


def load_checker():
    spec = importlib.util.spec_from_file_location("ck", ROOT / "scripts" / "check-translations.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


CK = load_checker()

LANGUAGES = {
    "af": "Afrikaans", "am": "Amharic", "ar": "Arabic", "bn": "Bengali", "ca": "Catalan",
    "cs": "Czech", "da": "Danish", "de": "German", "el": "Greek", "es": "Spanish",
    "fa": "Persian (Farsi)", "fi": "Finnish", "fil": "Filipino (Tagalog)", "fr": "French",
    "gu": "Gujarati", "ha": "Hausa", "hi": "Hindi", "hu": "Hungarian", "ig": "Igbo",
    "in": "Indonesian", "it": "Italian", "iw": "Hebrew", "ja": "Japanese", "km": "Khmer",
    "kn": "Kannada", "ko": "Korean", "ml": "Malayalam", "mr": "Marathi", "ms": "Malay",
    "nb": "Norwegian Bokmal", "ne": "Nepali", "nl": "Dutch", "pa": "Punjabi (Gurmukhi script)",
    "pl": "Polish", "pt-rBR": "Brazilian Portuguese", "pt-rPT": "European Portuguese",
    "ro": "Romanian", "ru": "Russian", "st": "Sesotho", "sv": "Swedish", "sw": "Swahili",
    "ta": "Tamil", "te": "Telugu", "th": "Thai", "tn": "Setswana", "tr": "Turkish",
    "uk": "Ukrainian", "ur": "Urdu", "vi": "Vietnamese", "xh": "isiXhosa", "yo": "Yoruba",
    "zh-rCN": "Simplified Chinese", "zh-rTW": "Traditional Chinese (Taiwan)",
    "zu": "isiZulu",
}


def language_of(folder):
    return LANGUAGES.get(folder[len("values-"):], folder[len("values-"):])


def brands():
    out = []
    for line in (ROOT / "scripts" / "translation-allowlist.txt").read_text(encoding="utf-8").splitlines():
        line = line.split("#")[0].strip()
        if line and " " not in line:
            out.append(line)
    return out


BRANDS = brands()


def source_values():
    problems = []
    return CK.read_folder(str(RES), "values", problems)


def locale_values(folder):
    return CK.read_folder(str(RES), folder, [])


# --- Android escaping -------------------------------------------------------------------------

def sanitize(text):
    s = text.strip()
    s = s.replace("\u00a0", " ")
    # keep only the escapes aapt knows; a stray backslash is doubled
    s = re.sub(r"\\(?![nt'\"@?\\u])", lambda m: "\\\\", s)
    # < > & would be XML structure; these strings carry no markup
    s = re.sub(r"<(?![/a-zA-Z])", "&lt;", s)
    s = s.replace(">", "&gt;") if ">" in s and "<" not in s else s
    s = re.sub(r"&(?!(?:amp|lt|gt|quot|apos|#\d+|#x[0-9A-Fa-f]+);)", "&amp;", s)
    # aapt: an unescaped ' or " ends the run, so escape both
    s = re.sub(r"(?<!\\)'", lambda m: "\\'", s)
    s = re.sub(r'(?<!\\)"', lambda m: '\\"', s)
    if s[:1] in ("@", "?"):
        s = "\\" + s
    return s


# --- the model ---------------------------------------------------------------------------------

def ask(prompt, system):
    from llm import chat
    return chat(prompt, system=system, temperature=0.2)


FENCE = re.compile(r"^```(?:json)?|```$", re.M)


def parse_json(raw):
    raw = FENCE.sub("", raw).strip()
    start, end = raw.find("{"), raw.rfind("}")
    if start < 0 or end < 0:
        raise ValueError("no JSON object in the answer: %r" % raw[:200])
    return json.loads(raw[start:end + 1])


SYSTEM = ("You translate the user interface strings of an Android phone app. "
          "You answer with one JSON object and nothing else: no markdown, no commentary.")

RULES = """Rules:
- Answer with ONE JSON object and nothing else: {"<key>": "<translation>", ...}
- Exactly the keys listed. No extra keys, none left out.
- Keep every placeholder exactly as written, with the same index and type: %1$s, %2$d, %% stay as they are.
- Keep these names in English exactly: __BRANDS__
- It is phone UI: short and natural, the way a native speaker writes an app. No trailing full stop unless the English one has it.
- Write the language exactly as a native writer does, with its own apostrophes and accents: Afrikaans 'n and sê, French l'agent, Spanish años. Never drop an accent or an apostrophe, and do not escape anything.
- Never use the characters < > & or a double quote.
- Translate everything: no English left behind except the names above."""


def translate_strings(lang, items, extra=""):
    lines = "\n".join("%s\t%s" % (k, v) for k, v in items)
    prompt = ("Translate these Android UI strings into %s.\n\n%s\n\nStrings (key TAB English text):\n%s\n%s"
              % (lang, RULES.replace("__BRANDS__", ", ".join(BRANDS)), lines, extra))
    return parse_json(ask(prompt, SYSTEM))


PLURAL_RULES = """Rules:
- Answer with ONE JSON object whose keys are exactly these plural categories: __CATS__
- Each value is the sentence the app shows for that category, with its own grammar.
- Keep every placeholder exactly as written: %1$d stays %1$d and must appear in the categories that take the count.
- Keep these names in English exactly: __BRANDS__
- Write the language exactly as a native writer does, with its own apostrophes and accents: Afrikaans 'n and sê, French l'agent, Spanish años. Never drop an accent or an apostrophe, and do not escape anything.
- Never use the characters < > & or a double quote."""


def translate_plurals(lang, key, english, categories, extra=""):
    prompt = ("Translate this Android plurals entry into %s. It shows a count in the app.\n\n%s\n"
              "The English entry is: %s\n%s"
              % (lang, PLURAL_RULES.replace("__CATS__", ", ".join(categories)).replace("__BRANDS__", ", ".join(BRANDS)),
                 json.dumps(english, ensure_ascii=False), extra))
    return parse_json(ask(prompt, SYSTEM))


# --- writing -----------------------------------------------------------------------------------

def strip_keys(text, keys, plural_keys):
    for k in keys:
        text = re.sub(r'^[ \t]*<string name="%s">.*?</string>\r?\n?' % re.escape(k), "", text, flags=re.M | re.S)
    for k in plural_keys:
        text = re.sub(r'^[ \t]*<plurals name="%s">.*?</plurals>\r?\n?' % re.escape(k), "", text, flags=re.M | re.S)
    return text


def append(path, strings, plurals):
    text = path.read_text(encoding="utf-8")
    block = []
    for k, v in strings:
        block.append('    <string name="%s">%s</string>' % (k, v))
    for k, cats in plurals:
        block.append('    <plurals name="%s">' % k)
        for q in cats:
            block.append('        <item quantity="%s">%s</item>' % (q, cats[q]))
        block.append("    </plurals>")
    if not block:
        return text
    cut = text.rfind("</resources>")
    head = text[:cut]
    if not head.endswith("\n"):
        head += "\n"
    path.write_text(head + "\n".join(block) + "\n" + text[cut:], encoding="utf-8")
    return text


def plan(folder):
    """(missing strings [(key, english)], missing plurals [(key, english dict, categories)])"""
    src = source_values()
    have = locale_values(folder)
    lang = CK.lang_of(folder)
    req, _allowed = CK.PLURALS.get(lang, (None, None))
    strings, plurals = [], []
    for k in sorted(src):
        if k in have:
            continue
        kind, name = k
        if kind == "string":
            strings.append((name, src[k]))
        elif kind == "plurals":
            cats = [q for q in ("one", "other", "few", "many", "two", "zero") if q in (req or {"other"})]
            cats = [q for q in ("zero", "one", "two", "few", "many", "other") if q in set(cats)]
            plurals.append((name, src[k], cats))
        else:
            raise SystemExit("%s: missing a %s '%s', which this tool does not fill" % (folder, kind, name))
    return strings, plurals


def fill(folder, dry_run=False, extra=""):
    strings, plurals = plan(folder)
    if not strings and not plurals:
        return 0, 0, []
    lang = language_of(folder)
    got_strings, got_plurals, notes = [], [], []
    ask_items = [s for s in strings if s[0] != "vg_eyebrow"]
    # vg_eyebrow is the word "Vault" (a brand): a single word needs no model call
    if len(ask_items) != len(strings):
        got_strings.append(("vg_eyebrow", "Vault"))
    if ask_items:
        data = translate_strings(lang, ask_items, extra)
        for k, _en in ask_items:
            val = data.get(k)
            if not isinstance(val, str) or not val.strip():
                notes.append("no value for %s" % k)
                continue
            got_strings.append((k, sanitize(val)))
    for key, english, cats in plurals:
        data = translate_plurals(lang, key, english, cats, extra)
        got = {}
        for q in cats:
            val = data.get(q) or data.get("other")
            if not isinstance(val, str) or not val.strip():
                notes.append("no %s category for %s" % (q, key))
                continue
            got[q] = sanitize(val)
        got_plurals.append((key, got))
    if dry_run:
        for k, v in got_strings:
            print("%s\t%s\t%s" % (folder, k, v))
        for k, cats in got_plurals:
            for q, v in cats.items():
                print("%s\t%s[%s]\t%s" % (folder, k, q, v))
        return len(got_strings), sum(len(c) for _, c in got_plurals), notes
    path = RES / folder / "strings.xml"
    text = path.read_text(encoding="utf-8")
    text = strip_keys(text, [k for k, _ in got_strings], [k for k, _ in got_plurals])
    path.write_text(text, encoding="utf-8")
    append(path, got_strings, got_plurals)
    return len(got_strings), sum(len(c) for _, c in got_plurals), notes


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", nargs="*", default=None)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args(argv)
    folders = sorted(d for d in __import__("os").listdir(RES)
                     if d.startswith("values-") and re.match(r"values-[a-z]{2,3}(-r[A-Z]{2})?$", d))
    if args.only:
        folders = [d for d in folders if d in args.only]
    total = 0
    for folder in folders:
        n, p, notes = fill(folder, args.dry_run)
        if n or p:
            print("%-16s +%d strings, %d plurals%s" % (folder, n, p, (" " + "; ".join(notes)) if notes else ""))
            total += n + p
        sys.stdout.flush()
    print("%d value(s) written" % total)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
