"""Mostra na página da execução do GitHub cada teste que falhou e o motivo."""
import pathlib
import sys
import xml.etree.ElementTree as ET

sys.stdout.reconfigure(encoding="utf-8")
for f in pathlib.Path(sys.argv[1]).glob("*.xml"):
    for case in ET.parse(f).getroot().iter("testcase"):
        for bad in [*case.findall("failure"), *case.findall("error")]:
            text = " | ".join((bad.text or "").splitlines()[:3])[:3000].replace("%", "%25")
            print(f"::error::{case.get('classname')}.{case.get('name')}: {text}")
