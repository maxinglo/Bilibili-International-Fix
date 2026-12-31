from pathlib import Path
import argparse
import hashlib
import zipfile

root = Path(__file__).resolve().parent
parser = argparse.ArgumentParser()
parser.add_argument('--output', type=Path, default=root / 'dist')
out = parser.parse_args().output.resolve()
out.mkdir(parents=True, exist_ok=True)
props = dict(line.split('=', 1) for line in (root / 'module.prop').read_text(encoding='utf-8').splitlines() if '=' in line)
archive = out / f"Bilibili-International-Fix-v{props['version']}.zip"

files = [
    'module.prop', 'customize.sh', 'choose.sh', 'control.sh', 'watch.sh',
    'service.sh', 'uninstall.sh', 'action.sh', 'README.md', 'LICENSE',
    'notices/Apache-2.0.txt', 'notices/DEPENDENCIES.txt',
    'notices/smali-NOTICE.txt', 'notices/jsr305.pom',
]
with zipfile.ZipFile(archive, 'w') as z:
    for name in files + ['skip_mount', 'patcher.dex']:
        if name == 'skip_mount':
            data = b''
        elif name == 'patcher.dex':
            data = (root / 'dex/classes.dex').read_bytes()
        else:
            data = (root / name).read_bytes().replace(b'\r\n', b'\n')
        entry = zipfile.ZipInfo(name)
        entry.create_system = 3
        entry.external_attr = (0o100755 if name.endswith('.sh') else 0o100644) << 16
        z.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)

digest = hashlib.sha256(archive.read_bytes()).hexdigest()
archive.with_suffix('.zip.sha256').write_text(f'{digest}  {archive.name}\n', encoding='ascii', newline='\n')
print(archive.name, digest)
