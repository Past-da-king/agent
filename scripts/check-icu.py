"""Compile phone patterns with native ICU on Linux. Run from the repository root."""
import ctypes as c
import ctypes.util
import json
import re
from pathlib import Path

lib = c.CDLL(ctypes.util.find_library("icui18n"))
suffix = lib._name.split(".so.")[-1]
compile_icu = getattr(lib, "uregex_openC_" + suffix)
compile_icu.restype = c.c_void_p
close = getattr(lib, "uregex_close_" + suffix)
close.argtypes = [c.c_void_p]


def accepts(pattern):
    status = c.c_int()
    handle = compile_icu(pattern.encode(), 512, None, c.byref(status))  # ERROR_ON_UNKNOWN_ESCAPES
    if handle:
        close(handle)
    return bool(handle) and status.value <= 0


literal = re.compile(r'""".*?"""|"(?:\\.|[^"\\])*"', re.S)
call = re.compile(r'\b(?:Regex|Pattern\.compile|toRegex)\s*\(\s*')
escaped = re.compile(r'\s*\+\s*Regex\.escape\(\w+(?:\.lowercase\(\))?\)\s*\+\s*')
glob = '''p.split('*').joinToString(".*") { Regex.escape(it) }'''


def extract(source, start):
    # All runtime inputs are quoted. Exercise the surrounding grammar with a sample.
    if source.startswith(glob, start):
        return r"\Qa\E.*\Qb\E"
    parts = []
    while True:
        match = literal.match(source, start)
        if not match:
            raise ValueError("unhandled regex expression")
        raw = match[0]
        part = raw[3:-3] if raw.startswith('"""') else json.loads(raw.replace("\\$", "$"))
        if "$INNER" in part:
            part = part.replace("$INNER", re.search(r'const val INNER = "([^"]+)"', source)[1])
        if re.search(r'\$[\w{]', part):
            raise ValueError("unhandled interpolation")
        parts.append(part)
        more = escaped.match(source, match.end())
        if not more:
            if source[match.end():].lstrip()[0] not in ",)":
                raise ValueError("unhandled pattern suffix")
            return "".join(parts)
        parts.append(r"\Qsample\E")
        start = more.end()


assert not accepts(r"\{\{vault:x}}") and accepts(r"\{\{vault:x\}\}")
count = errors = 0
for root in ("app/src/main", "app/src/debug", "wearproto/src/main"):
    for path in Path(root).rglob("*"):
        if path.suffix not in (".kt", ".java"):
            continue
        source = path.read_text()
        for match in call.finditer(source):
            count += 1
            try:
                pattern = extract(source, match.end())
                if not accepts(pattern):
                    raise ValueError(f"ICU rejected {pattern!r}")
            except ValueError as error:
                errors += 1
                print(path, source.count("\n", 0, match.start()) + 1, error)
print(f"ICU {suffix}: {count} calls, {errors} errors")
raise SystemExit(bool(errors or not count))
