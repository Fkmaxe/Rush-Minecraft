"""Download pinned upstream artifacts and verify SHA-256 before installing.

An entry with "extract" is a .tar.gz unpacked into artifacts/<extract> (its single top-level folder
removed), again whenever its digest changes. An entry with "platform" is only fetched on that
platform (e.g. the Java 8 runtime of Paper 1.9.4, built for linux-x86_64).
"""
import hashlib
import json
import os
import platform
import shutil
import tarfile
from pathlib import Path
import subprocess

ROOT=Path(__file__).resolve().parents[1]


def current_platform():
    return f'{platform.system().lower()}-{platform.machine().lower()}'


def safe_members(tar, root):
    """Every member stays inside root: no absolute path, no '..', no device, links pointing inside."""
    members=tar.getmembers()
    for m in members:
        path=os.path.normpath(os.path.join(root,m.name))
        if os.path.isabs(m.name) or not path.startswith(root+os.sep) or not (m.isfile() or m.isdir() or m.issym() or m.islnk()):
            raise RuntimeError('Archive refusée : '+m.name)
        if m.issym():
            target=os.path.normpath(os.path.join(os.path.dirname(path),m.linkname))
        elif m.islnk():
            target=os.path.normpath(os.path.join(root,m.linkname))
        else:
            continue
        if os.path.isabs(m.linkname) or not target.startswith(root+os.sep):
            raise RuntimeError('Lien refusé : '+m.name+' -> '+m.linkname)
    return members


def extract(archive, target, digest):
    marker=target/'.sha256'
    if marker.is_file() and marker.read_text().strip()==digest:
        return False
    temp=target.with_name(target.name+'.tmp')
    shutil.rmtree(temp,ignore_errors=True)
    temp.mkdir()
    with tarfile.open(archive,'r:gz') as tar:
        members=safe_members(tar,str(temp.resolve()))
        if hasattr(tarfile,'data_filter'):
            tar.extractall(temp,members=members,filter='data')
        else:
            tar.extractall(temp,members=members)
    tops=list(temp.iterdir())
    if len(tops)!=1 or not tops[0].is_dir():
        raise RuntimeError('Archive sans dossier racine unique : '+archive.name)
    shutil.rmtree(target,ignore_errors=True)
    tops[0].replace(target)
    temp.rmdir()
    marker.write_text(digest+'\n')
    return True


def main():
    folder=ROOT/'artifacts'
    folder.mkdir(exist_ok=True)
    for name, artifact in json.loads((ROOT/'config/artifacts.lock.json').read_text()).items():
        if artifact.get('platform') not in (None,current_platform()):
            print(name, 'skipped: built for', artifact['platform'], '(java_legacy must then name a Java 8)')
            continue
        dest=folder/name
        if dest.exists() and hashlib.sha256(dest.read_bytes()).hexdigest()==artifact['sha256']:
            print(name, 'verified (cached)')
        else:
            temp=dest.with_suffix('.tmp')
            subprocess.run(['curl','--fail','--location','--silent','--show-error','--retry','3','--max-time','600',
                            '--user-agent','RushTraining/1.0 (local development)',artifact['url'],'--output',str(temp)],check=True)
            data=temp.read_bytes()
            if hashlib.sha256(data).hexdigest()!=artifact['sha256']:
                raise RuntimeError('SHA-256 mismatch: '+name)
            temp.replace(dest)
            print(name, artifact['version'], 'verified', flush=True)
        if artifact.get('extract') and extract(dest, folder/artifact['extract'], artifact['sha256']):
            print(name, 'extracted to', 'artifacts/'+artifact['extract'], flush=True)


if __name__=='__main__':main()
