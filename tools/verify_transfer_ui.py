"""Offline import/export panel checks for COUI 16 and 17. No device is used."""
import argparse
import re
from pathlib import Path

from dex_contracts import read_apk
from verify_host_apks import command


def check(apk, aapt2):
    index = read_apk(apk)
    resources = command([aapt2, "dump", "resources", apk])
    names = set(re.findall(r"resource 0x[0-9a-f]+ ([\w.]+/[\w.]+)", resources))
    package = command([aapt2, "dump", "badging", apk]).splitlines()[0]
    if "name='com.coloros.calendar'" not in package:
        raise ValueError(f"Expected calendar APK: {apk}")
    version = re.search(r"versionName='([^']+)'", package)[1]
    required = {
        "style/AppNoTitleTheme.PreferenceFragment", "style/COUIFitContentBottomSheetDialog",
        "style/textAppearanceSecondTitle", "drawable/icon_cloose", "drawable/coui_back_arrow",
        "layout/coui_preference", "layout/activity_preference", "id/design_bottom_sheet",
        "attr/couiButtonColorfulWhiteStyle", "attr/couiTinyTranslateButtonColorStyle",
    }
    missing = sorted(required - names)
    card = next((size for size in (20, 16) if f"drawable/bg_shape_white_round_{size}" in names), None)
    if not card:
        missing.append("card drawable")
    layout = re.search(r"resource 0x[0-9a-f]+ layout/coui_preference\s+\(\) \(file\) (\S+)", resources)
    if not layout:
        raise ValueError(f"{version}: cannot resolve coui_preference")
    xml = command([aapt2, "dump", "xmltree", apk, "--file", layout[1]])
    row = re.search(r"E: (\S+)", xml)[1]

    def has(cls, name, params):
        while cls in index:
            if any(n == name and d.startswith(f"({params})") and not (flags & 8)
                   for n, d, flags in index[cls]["methods"]):
                return True
            if name == "<init>":
                break
            cls = index[cls]["super"]
        return False

    prefix = "com.coui.appcompat."
    context, text = "Landroid/content/Context;", "Ljava/lang/CharSequence;"
    panel = prefix + "panel.COUIBottomSheetDialog"
    checks = {
        panel: {"<init>": context + "I", "setPanelBackground": "Landroid/graphics/drawable/Drawable;"},
        row: {"setMarginHorizontal": "I", "setPositionInGroup": "I", "refreshCardBg": "I"},
        prefix + "toolbar.COUIToolbar": {"<init>": context, "setTitle": text, "getMenu": "",
                                       "setTitleTextAppearance": context + "I", "setNavigationIcon": "I"},
        prefix + "button.COUIButton": {"<init>": context + "Landroid/util/AttributeSet;I"},
        prefix + "checkbox.COUICheckBox": {"<init>": context, "setChecked": "Z"},
        prefix + "edittext.COUIInputView": {"<init>": context, "setHint": text, "setTitle": text,
                                           "getEditText": "", "setPasswordType": "I", "setEnablePassword": "Z"},
        prefix + "searchview.COUISearchBar": {"<init>": context, "getSearchEditText": "", "getFunctionalButton": "",
                                             "getSearchState": "", "changeStateImmediately": "I"},
    }
    for cls, methods in checks.items():
        for name, params in methods.items():
            if not has(cls, name, params):
                missing.append(f"{cls}#{name}({params})")
    if missing:
        raise ValueError(f"{version}: missing {missing}")
    blur = [s for s in ("ZZ", "Z") if has(panel, "setBackgroundBlur", s)]
    print(version, "PASS", "card:", card, "native blur signatures:", blur, "COUI-Kit panel: available")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--aapt2", required=True, type=Path)
    parser.add_argument("--apk", action="append", required=True, type=Path)
    args = parser.parse_args()
    for host in args.apk:
        check(host, args.aapt2)
