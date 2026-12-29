"""Public downloads must not distribute workstation resource forks or metadata."""
from pathlib import Path, PurePosixPath
import zipfile


ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / 'frontend/public/help/assets'


def test_help_skill_archive_exposes_only_functional_content():
    archive_path = ASSETS / 'auto-wonder.zip'
    with zipfile.ZipFile(archive_path) as archive:
        entries = archive.infolist()
        assert [entry.filename for entry in entries] == ['auto-wonder/SKILL.md']
        assert archive.comment == b''
        assert all(entry.extra == b'' and entry.comment == b'' for entry in entries)
        content = archive.read('auto-wonder/SKILL.md')
        assert content.startswith(b'---\n')
        assert b'name: auto-wonder' in content
        assert b'com.alibaba.security' not in content


def test_guide_downloads_are_shared_and_free_of_workstation_metadata():
    for name in ('AutoWonder-E2E-customer-kit', 'initialize-autowonder-harness'):
        path = ASSETS / f'{name}.zip'
        assert (ROOT / 'website/docs/assets' / path.name).read_bytes() == path.read_bytes()
        with zipfile.ZipFile(path) as archive:
            assert archive.testzip() is None
            assert archive.namelist() and not archive.comment
            for entry in archive.infolist():
                parts = PurePosixPath(entry.filename).parts
                assert parts[0] == name and '..' not in parts
                assert not any(part.startswith('._') or part in {'.DS_Store', '__MACOSX'} for part in parts)
                assert not entry.extra and not entry.comment
