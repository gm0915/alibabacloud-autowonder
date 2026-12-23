"""Regression coverage for the Community upgrade environment contract."""
from pathlib import Path
import runpy
import unittest


PLAN = runpy.run_path(str(Path(__file__).resolve().parents[1] / 'scripts/upgrade_plan.py'))
YAML = 'src/main/resources/application.yml'
EXAMPLE = 'docs/community/application.env.example'
HOSTS = ('AUTOWONDER_FEDERATION_ALLOWED_ENDPOINT_HOSTS', 'AUTOWONDER_FEDERATION_DIRECTORY_ALLOWED_HOSTS')
RUNTIME = tuple('AUTOWONDER_RUNTIME_' + suffix for suffix in (
    'EXECUTION_SIGNING_KEY_FILE', 'RESULT_VERIFICATION_KEY_FILES', 'MANAGED_BOOTSTRAP_CATALOG',
    'MANAGED_RELEASE_CATALOG', 'MANAGED_SIGNING_KEY_FILE', 'MANAGED_SIGNING_PUBLIC_KEY_FILE',
    'MANAGED_ARTIFACT_BASE_URL',
))


class OptionalSettingsTest(unittest.TestCase):
    def test_default_install_uses_empty_identity_lists_and_built_in_runtime_sources(self):
        keys = HOSTS + RUNTIME
        config = ''.join('  ' + key.lower() + ': ${' + key + ':}\n' for key in keys)
        files = {YAML: (config + '  other: ${UNKNOWN_REQUIRED:}\n').encode(),
                 EXAMPLE: (HOSTS[0] + '=\n').encode()}
        result = PLAN['analyze']({}, {}, files, {})
        self.assertTrue(set(keys) <= set(result['environment']['added']))
        self.assertEqual(['UNKNOWN_REQUIRED'], result['environment']['required'])
        self.assertEqual(['required environment value missing: UNKNOWN_REQUIRED'], result['blockedReasons'])

    def test_sts_role_required_only_when_enabled(self):
        key = 'OSS_PRESIGN_STS_ROLE_ARN'
        files = {YAML: b'enabled: ${OSS_PRESIGN_STS_ENABLED:false}\nrole: ${OSS_PRESIGN_STS_ROLE_ARN:}\n'}
        for flag, required in (({}, []), ({'OSS_PRESIGN_STS_ENABLED': 'true'}, [key]),
                               ({'OSS_PRESIGN_STS_ENABLED': 'false'}, [])):
            with self.subTest(flag=flag):
                result = PLAN['analyze']({}, {}, files, flag)
                self.assertEqual(required, result['environment']['required'])

    def test_explicit_release_catalog_requires_signing_and_verification_keys(self):
        keys = ['AUTOWONDER_RUNTIME_MANAGED_SIGNING_KEY_FILE', 'AUTOWONDER_RUNTIME_MANAGED_SIGNING_PUBLIC_KEY_FILE']
        files = {YAML: b'sign: ${AUTOWONDER_RUNTIME_MANAGED_SIGNING_KEY_FILE:}\n'
                       b'verify: ${AUTOWONDER_RUNTIME_MANAGED_SIGNING_PUBLIC_KEY_FILE:}\n'
                       b'catalog: ${AUTOWONDER_RUNTIME_MANAGED_RELEASE_CATALOG:}\n'}
        values = {'AUTOWONDER_RUNTIME_MANAGED_RELEASE_CATALOG': '/protected/releases.json'}
        result = PLAN['analyze']({}, {}, files, values)
        self.assertEqual(keys, result['environment']['required'])
        self.assertEqual(2, len(result['blockedReasons']))

    def test_missing_spring_default_stays_required(self):
        key = HOSTS[0]
        files = {YAML: ('hosts: ${' + key + '}\n').encode()}
        self.assertEqual([key], PLAN['analyze']({}, {}, files, {})['environment']['required'])
