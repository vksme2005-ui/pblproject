#!/usr/bin/env python3
"""Static checks for the Android module that don't need the Android SDK:
  * every XML file is well-formed
  * every @type/name and R.type.name reference resolves to a resource in this module
  * every view-binding property used in Kotlin exists in the matching layout
  * nav graph fragments exist, navigate() targets exist, required args are passed, bundle keys are declared
  * manifest components and bottom-nav menu ids resolve
  * every `import com.twinview.app.*` resolves to a declaration in this module
Exit code 1 on any problem. Usage: python3 scripts/validate_android.py
"""
import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "android", "app", "src", "main")
RES = os.path.join(ROOT, "res")
JAVA = os.path.join(ROOT, "java")
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
APP_NS = "{http://schemas.android.com/apk/res-auto}"
problems = []


def err(msg):
    problems.append(msg)


def camel(name):
    parts = name.split("_")
    return parts[0] + "".join(p[:1].upper() + p[1:] for p in parts[1:])


def binding_class(layout):
    return "".join(p[:1].upper() + p[1:] for p in layout.split("_")) + "Binding"


# ---------------------------------------------------------------- collect resources
resources = {t: set() for t in ["string", "color", "dimen", "style", "drawable", "layout", "menu", "navigation", "xml", "mipmap", "id", "anim"]}
xml_files = []
for d in sorted(os.listdir(RES)):
    rtype = d.split("-")[0]
    for f in sorted(os.listdir(os.path.join(RES, d))):
        path = os.path.join(RES, d, f)
        name, ext = os.path.splitext(f)
        if rtype in ("drawable", "mipmap", "layout", "menu", "navigation", "xml", "color", "anim"):
            resources.setdefault(rtype if rtype != "color" else "color", set()).add(name)
        if ext == ".xml":
            xml_files.append(path)

trees = {}
for path in xml_files:
    try:
        trees[path] = ET.parse(path)
    except ET.ParseError as e:
        err(f"XML not well-formed: {os.path.relpath(path, ROOT)}: {e}")

for path, tree in trees.items():
    if os.path.basename(os.path.dirname(path)).startswith("values"):
        for el in tree.getroot():
            n = el.get("name")
            if el.tag in ("string", "color", "dimen", "style"):
                resources[el.tag].add(n)
                if el.tag == "style":
                    resources["style"].add(n)
            elif el.tag == "item" and el.get("type"):
                resources.setdefault(el.get("type"), set()).add(n)
    for el in tree.iter():
        for v in el.attrib.values():
            m = re.match(r"@\+id/(\w+)", v)
            if m:
                resources["id"].add(m.group(1))

# styles defined as TwinView.X are referenced from Kotlin as R.style.TwinView_X
style_kotlin = {s.replace(".", "_") for s in resources["style"]}

# ---------------------------------------------------------------- XML references
LIB_STYLE_PREFIXES = ("Widget.", "Theme.", "ThemeOverlay.", "TextAppearance.", "ShapeAppearance.")
for path, tree in trees.items():
    rel = os.path.relpath(path, ROOT)
    for el in tree.iter():
        for k, v in el.attrib.items():
            for m in re.finditer(r"@(?!android:)(\w+)/([\w.]+)", v):
                rtype, name = m.group(1), m.group(2)
                if rtype == "null":
                    continue
                if rtype == "style" and name.startswith(LIB_STYLE_PREFIXES):
                    continue
                if rtype not in resources:
                    err(f"{rel}: unknown resource type @{rtype}/{name}")
                elif name not in resources[rtype]:
                    err(f"{rel}: missing @{rtype}/{name}")
        if el.tag == "style" and el.get("parent") is None and "." in el.get("name", ""):
            implicit = el.get("name").rsplit(".", 1)[0]
            if implicit not in resources["style"]:
                err(f"{rel}: style {el.get('name')} implicitly inherits missing style {implicit} (add parent=\"\" or a real parent)")
        if el.tag == "style" and el.get("parent"):
            p = el.get("parent")
            if not p.startswith(LIB_STYLE_PREFIXES) and p not in resources["style"]:
                err(f"{rel}: style parent {p} not found")
        if el.tag == "item" and el.text:
            for m in re.finditer(r"@(?!android:)(\w+)/([\w.]+)", el.text):
                rtype, name = m.group(1), m.group(2)
                if rtype == "style" and name.startswith(LIB_STYLE_PREFIXES):
                    continue
                if name not in resources.get(rtype, set()):
                    err(f"{rel}: missing @{rtype}/{name} in <item>")

# ---------------------------------------------------------------- layouts → binding fields
binding_fields = {}   # BindingClass -> {field: nested BindingClass or None}
for path, tree in trees.items():
    if os.path.basename(os.path.dirname(path)) != "layout":
        continue
    layout = os.path.splitext(os.path.basename(path))[0]
    fields = {"root": None}
    for el in tree.iter():
        vid = el.get(ANDROID_NS + "id")
        if vid and vid.startswith("@+id/"):
            nested = None
            if el.tag == "include":
                nested = binding_class(el.get("layout").split("/")[1])
            fields[camel(vid[5:])] = nested
    binding_fields[binding_class(layout)] = fields

# ---------------------------------------------------------------- duplicate ids across <include>
# View binding resolves each id with findViewById on the root, which returns the FIRST match in
# tree order. If a layout and a layout it includes both declare the same id, the binding field
# can point at the wrong view (TwinView 2.0 Add Asset crash: ClassCastException
# CircularProgressIndicator -> LinearProgressIndicator for id "progress").
layout_trees = {os.path.splitext(os.path.basename(p))[0]: t for p, t in trees.items()
                if os.path.basename(os.path.dirname(p)) == "layout"}

def layout_ids(name, seen=()):
    """All (id, owner) pairs in a layout including nested includes; include ids replace the root id."""
    out = []
    tree = layout_trees.get(name)
    if tree is None or name in seen:
        return out
    root = tree.getroot()
    for el in tree.iter():
        vid = el.get(ANDROID_NS + "id")
        if el.tag == "include":
            inc = el.get("layout", "").split("/")[-1]
            nested = layout_ids(inc, seen + (name,))
            inc_root = layout_trees[inc].getroot().get(ANDROID_NS + "id") if inc in layout_trees else None
            out += [(i, o) for i, o in nested if not (vid and inc_root and i == inc_root[5:])]
            if vid and vid.startswith("@+id/"):
                out.append((vid[5:], name))
        elif vid and vid.startswith("@+id/"):
            out.append((vid[5:], name))
    return out

for name in sorted(layout_trees):
    seen_ids = {}
    for vid, owner in layout_ids(name):
        if vid in seen_ids and seen_ids[vid] != owner:
            err(f"res/layout/{name}.xml: id '{vid}' is declared in both {seen_ids[vid]}.xml and {owner}.xml "
                f"(view binding would bind the wrong view)")
        seen_ids.setdefault(vid, owner)

# ---------------------------------------------------------------- Kotlin sources
kt_files = []
for dp, _, fs in os.walk(JAVA):
    for f in fs:
        if f.endswith(".kt"):
            kt_files.append(os.path.join(dp, f))

declared = set()  # fully qualified names
for p in kt_files:
    src = open(p).read()
    pkg = re.search(r"^package ([\w.]+)", src, re.M).group(1)
    for m in re.finditer(r"^(?:[ \t]*)(?:(?:private|internal|public|data|sealed|enum|abstract|open|inline|const|operator|suspend|override|companion)\s+)*"
                         r"(?:class|interface|object|fun|val|var|typealias)\s+(?:<[^>]+>\s+)?(?:[\w.<>?, ]+\.)?(\w+)", src, re.M):
        declared.add(f"{pkg}.{m.group(1)}")

for p in kt_files:
    rel = os.path.relpath(p, ROOT)
    src = open(p).read()
    # imports of our own symbols
    for m in re.finditer(r"^import (com\.twinview\.app\.[\w.]+)", src, re.M):
        fq = m.group(1)
        if fq.endswith(".") or fq.endswith(".*"):
            continue
        if fq in ("com.twinview.app.R", "com.twinview.app.BuildConfig"):
            continue
        if fq.startswith("com.twinview.app.databinding."):
            if fq.rsplit(".", 1)[1] not in binding_fields:
                err(f"{rel}: binding class {fq} has no layout")
            continue
        if fq not in declared:
            err(f"{rel}: unresolved import {fq}")
    # R references
    for m in re.finditer(r"(?<![\w.])R\.(\w+)\.(\w+)", src):
        rtype, name = m.group(1), m.group(2)
        if rtype == "style":
            if name not in style_kotlin:
                err(f"{rel}: missing R.style.{name}")
        elif rtype in resources:
            if name not in resources[rtype]:
                err(f"{rel}: missing R.{rtype}.{name}")
    # binding property access, analysed per top-level class so each Fragment's `b` maps to its own binding
    chunks = re.split(r"(?m)^(?=(?:(?:private|internal|abstract|open|data|sealed)\s+)*(?:class|object|fun)\s)", src)
    for chunk in chunks:
        var_types = {}
        for m in re.finditer(r"(?:val|var)\s+(_?\w+)\s*(?::\s*(\w+Binding)\??|=\s*(\w+Binding)\.inflate)", chunk):
            var_types[m.group(1).lstrip("_")] = m.group(2) or m.group(3)
        for m in re.finditer(r"class VH\(val (\w+): (\w+Binding)\)", chunk):
            var_types[m.group(1)] = m.group(2)
        for m in re.finditer(r"fun \w+\((\w+): (\w+Binding)\b", chunk):
            var_types.setdefault(m.group(1), m.group(2))
        for var, cls in var_types.items():
            fields = binding_fields.get(cls)
            if fields is None:
                continue
            prefix = r"(?:holder\.)?" if var == "b" else ""
            pattern = r"(?<![\w.])" + prefix + re.escape(var) + r"\.(\w+)(?:\.(\w+)(\()?)?"
            for m in re.finditer(pattern, chunk):
                f1, f2, call = m.group(1), m.group(2), m.group(3)
                if f1 not in fields:
                    err(f"{rel}: {cls} has no view '{f1}' (used as {var}.{f1})")
                elif fields[f1] and f2 and f2[0].islower() and not call:
                    nested = binding_fields.get(fields[f1], {})
                    if f2 not in nested and f2 not in ("visibility", "isVisible"):
                        err(f"{rel}: included {fields[f1]} has no view '{f2}' ({var}.{f1}.{f2})")

# ---------------------------------------------------------------- navigation
nav_dest_args = {}
action_ids = set()
for path, tree in trees.items():
    if os.path.basename(os.path.dirname(path)) != "navigation":
        continue
    for frag in tree.getroot():
        fid = frag.get(ANDROID_NS + "id", "")[5:]
        cls = frag.get(ANDROID_NS + "name")
        if cls and cls not in declared:
            err(f"nav: fragment class {cls} not found")
        args = {}
        for child in frag:
            if child.tag == "argument":
                required = child.get(APP_NS + "nullable") != "true" and child.get(ANDROID_NS + "defaultValue") is None
                args[child.get(ANDROID_NS + "name")] = required
            if child.tag == "action":
                action_ids.add(child.get(ANDROID_NS + "id")[5:])
                dest = child.get(APP_NS + "destination", "")[4:]
                if dest and dest not in resources["id"]:
                    err(f"nav: action destination {dest} missing")
        nav_dest_args[fid] = args

for p in kt_files:
    rel = os.path.relpath(p, ROOT)
    for line in open(p):
        m = re.search(r"navigate\(\s*R\.id\.(\w+)(.*)", line)
        if not m:
            continue
        dest, rest = m.group(1), m.group(2)
        if dest in action_ids:
            continue
        if dest not in nav_dest_args:
            err(f"{rel}: navigate to unknown destination {dest}")
            continue
        keys = set(re.findall(r'"(\w+)" to ', rest))
        uses_var = re.match(r"\s*,\s*(args|e\.args|bundle)\b", rest) is not None
        for k in keys:
            if k not in nav_dest_args[dest]:
                err(f"{rel}: argument '{k}' not declared on {dest}")
        if not uses_var:
            for k, req in nav_dest_args[dest].items():
                if req and k not in keys:
                    err(f"{rel}: navigate to {dest} without required argument '{k}'")

menu_tree = trees.get(os.path.join(RES, "menu", "menu_bottom_nav.xml"))
if menu_tree:
    for item in menu_tree.getroot():
        iid = item.get(ANDROID_NS + "id")[5:]
        if iid not in nav_dest_args:
            err(f"bottom nav item {iid} is not a nav_main destination")

# ---------------------------------------------------------------- manifest
man = ET.parse(os.path.join(ROOT, "AndroidManifest.xml")).getroot()
for el in man.iter():
    name = el.get(ANDROID_NS + "name")
    if el.tag in ("activity", "application") and name and name.startswith("."):
        if "com.twinview.app" + name not in declared:
            err(f"manifest: {el.tag} {name} not found")
    for k, v in el.attrib.items():
        for m in re.finditer(r"@(\w+)/([\w.]+)", v):
            if m.group(1) != "android" and m.group(2) not in resources.get(m.group(1), set()):
                err(f"manifest: missing @{m.group(1)}/{m.group(2)}")

# ---------------------------------------------------------------- strings with format args used via setText(R.string.x)
fmt = set()
for path, tree in trees.items():
    if path.endswith(os.path.join("values", "strings.xml")):
        for el in tree.getroot():
            if el.text and re.search(r"%\d\$[sd]", el.text):
                fmt.add(el.get("name"))
for p in kt_files:
    for m in re.finditer(r"setText\(R\.string\.(\w+)\)", open(p).read()):
        if m.group(1) in fmt:
            err(f"{os.path.relpath(p, ROOT)}: setText(R.string.{m.group(1)}) needs format arguments")

print(f"Checked {len(xml_files)} XML files, {len(kt_files)} Kotlin files, {len(binding_fields)} layouts, "
      f"{sum(len(v) for v in resources.values())} resources.")
if problems:
    print(f"\n{len(problems)} problem(s):")
    for p in problems:
        print("  - " + p)
    sys.exit(1)
print("OK: no problems found")
