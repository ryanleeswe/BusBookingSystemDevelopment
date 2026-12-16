"""Embed the benchmark and both buildable source snapshots in one Kaggle notebook."""

import argparse
import base64
import io
import json
from pathlib import Path
import subprocess
import textwrap
import zipfile


NOTEBOOK_DIR = Path(__file__).resolve().parent
ROOT = NOTEBOOK_DIR.parents[1]
PHASE1_REF = '4183e276faf49aea1961bcfab1a063c47ba6461f'
BENCHMARK_FILES = (
    'load-tests/scripts/phase1_replay.py',
    'load-tests/scripts/get_trip_locust.py',
    'load-tests/scripts/post_booking_locust.py',
    'load-tests/datasets/busbooking_seed.sql',
)


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT)


def package(output):
    payload = io.BytesIO()
    phase2_source = io.BytesIO()
    paths = git('ls-files', '--cached', '--others', '--exclude-standard', '-z', '--',
                'src', 'pom.xml', 'mvnw', '.mvn').decode('utf-8').split('\0')
    with zipfile.ZipFile(phase2_source, mode='w', compression=zipfile.ZIP_DEFLATED) as snapshot:
        for name in sorted(set(filter(None, paths))):
            path = ROOT / name
            if path.is_file():
                content = path.read_bytes()
                snapshot.writestr(name, content.replace(b'\r\n', b'\n') if name == 'mvnw' else content)
    with zipfile.ZipFile(payload, mode='w', compression=zipfile.ZIP_DEFLATED) as bundle:
        for name in BENCHMARK_FILES:
            bundle.write(ROOT / name, name)
        bundle.writestr('phase1-source.zip', git('archive', '--format=zip', PHASE1_REF, 'src', 'pom.xml', 'mvnw', '.mvn'))
        bundle.writestr('phase2-source.zip', phase2_source.getvalue())
        bundle.writestr('phase2-head.txt', git('rev-parse', 'HEAD'))

    notebook = json.loads((NOTEBOOK_DIR / 'busbooking-kaggle-phase2-replay.ipynb').read_text(encoding='utf-8'))
    encoded = base64.b64encode(payload.getvalue()).decode('ascii')
    source = ['# Benchmark scripts, synthetic fixture and current Phase 2 source changes.\n',
              'import base64, io, zipfile\n', 'encoded_payload = (\n']
    source.extend(f'    {part!r}\n' for part in textwrap.wrap(encoded, 100))
    source.extend([')\n', 'with zipfile.ZipFile(io.BytesIO(base64.b64decode(encoded_payload))) as bundle:\n',
                   '    bundle.extractall(payload_dir)\n'])
    notebook['cells'].insert(2, dict(cell_type='code', execution_count=None, id='benchmark-inputs',
                                     metadata={'jupyter': {'source_hidden': True}}, outputs=[], source=source))
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(notebook, ensure_ascii=False, indent=1) + '\n', encoding='utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=ROOT / 'target/busbooking-kaggle-phase2-standalone.ipynb')
    args = parser.parse_args()
    package(args.output)
    print(args.output.resolve())


if __name__ == '__main__':
    main()
