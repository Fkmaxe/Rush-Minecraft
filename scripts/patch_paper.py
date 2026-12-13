"""Build the patched Paper 1.9.4 server jar the plugin compiles against (.cache/legacy/patched_1.9.4.jar).

artifacts/paper.jar is Paper's paperclip: on first run it downloads the vanilla 1.9.4 server and
patches it into cache/patched_1.9.4.jar. It runs here in an empty folder without eula.txt, so the
server stops right after its EULA check. The result is checked against the digest pinned in
config/artifacts.lock.json ("patched_sha256"). Run scripts/download.py first.
"""
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
TARGET=ROOT/'.cache'/'legacy'/'patched_1.9.4.jar'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest() if path.is_file() else None


def main():
    expected=json.loads((ROOT/'config/artifacts.lock.json').read_text())['paper.jar']['patched_sha256']
    if digest(TARGET)==expected:
        print('patched_1.9.4.jar verified (cached)')
        return
    java=os.environ.get('JAVA8') or str(ROOT/'artifacts'/'jre8'/'bin'/'java')
    if not shutil.which(java):
        sys.exit('Java 8 introuvable : lancer scripts/download.py ou définir JAVA8')
    TARGET.parent.mkdir(parents=True,exist_ok=True)
    work=Path(tempfile.mkdtemp(prefix='paperclip-',dir=TARGET.parent))
    try:
        run=subprocess.run([java,'-Dpaperclip.patchonly=true','-jar',str(ROOT/'artifacts'/'paper.jar'),'--nojline'],cwd=work,
                           stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=600)
        patched=work/'cache'/'patched_1.9.4.jar'
        if digest(patched)!=expected:
            sys.exit('Jar Paper 1.9.4 patché absent ou différent du jar épinglé :\n'+run.stdout.decode(errors='replace')[-2000:])
        patched.replace(TARGET)
        print('patched_1.9.4.jar built and verified')
    finally:
        shutil.rmtree(work,ignore_errors=True)


if __name__=='__main__':main()
