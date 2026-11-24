"""Synthetic N12 tests: no Gradle, network, Docker or database access."""
import copy
import importlib.util
import io
import json
from pathlib import Path
import stat
import tempfile
import unittest
import zipfile

SPEC = importlib.util.spec_from_file_location('n12_audit', Path(__file__).resolve().parents[2] / 'infra/scripts/n12_audit.py')
audit = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(audit)


def node(name='one', version='1'):
    return dict(id=f'module:example:{name}:{version}', kind='module', group='example', name=name, version=version)


def edge(source, target, direct=False, constraint=False, failure=None):
    return dict(**{'from': source}, requested='example:requested:0', selected=target,
                direct=direct, constraint=constraint, failure=failure)


def graph(config='runtimeClasspath'):
    return dict(schema=1, configuration=config, root='project::',
                components=[dict(id='project::', kind='project', group=None, name=None, version=None), node(), node('two')],
                edges=[edge('project::', node()['id'], True), edge(node()['id'], node('two')['id'])])


def archive(entries):
    b = io.BytesIO()
    with zipfile.ZipFile(b, 'w') as z:
        for name, data in entries:
            entry = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            z.writestr(entry, data)
    return b.getvalue()


def jar(group='example', name='one', version='1', notice=True):
    entries = [(f'META-INF/maven/{group}/{name}/pom.properties', f'groupId={group}\nartifactId={name}\nversion={version}\n')]
    if notice:
        entries.append(('META-INF/NOTICE', 'Synthetic notice; not a real license'))
    return archive(entries)


class GraphTests(unittest.TestCase):
    def test_duplicate_components_and_union(self):
        a, b = graph(), graph('compileClasspath')
        a['components'].append(node())
        self.assertEqual(audit.summarize([a, b], full_audit=False)['union_module_count'], 2)

    def test_direct_transitive_and_constraints(self):
        g = graph()
        g['edges'] += [edge('project::', node('two')['id'], True, True), copy.deepcopy(g['edges'][0])]
        r = audit.summarize([g], full_audit=False)['configurations']['runtimeClasspath']
        self.assertEqual((r['direct_edges'], r['transitive_edges'], r['constraint_edges']), (1, 1, 1))
        self.assertEqual(r['transitive_only_module_ids'], [node('two')['id']])

    def test_direct_and_transitive_overlap(self):
        g = graph(); g['edges'].append(edge('project::', node('two')['id'], True))
        r = audit.summarize([g], full_audit=False)['configurations']['runtimeClasspath']
        self.assertEqual(r['direct_and_transitive_module_ids'], [node('two')['id']])
        self.assertEqual(r['transitive_only_module_ids'], [])

    def test_unresolved_preserved(self):
        g = graph(); g['edges'].append(edge('project::', None, True, failure='ModuleVersionResolveException'))
        self.assertEqual(len(audit.summarize([g], full_audit=False)['configurations']['runtimeClasspath']['unresolved']), 1)

    def test_invalid_schema_types(self):
        for value in (True, False, 1.0, '1', None, 0, 2):
            with self.subTest(value=value), self.assertRaises(ValueError):
                g = graph(); g['schema'] = value; audit.validate_graph(g)

    def test_bad_reference_flag_and_identity(self):
        for mutate in (lambda g: g['edges'][0].update(selected='absent'),
                       lambda g: g['edges'][0].update(direct=False),
                       lambda g: g['components'].append(dict(node(), version='2')),
                       lambda g: g['edges'][0].update(constraint=1)):
            with self.assertRaises(ValueError):
                g = graph(); mutate(g); audit.validate_graph(g)

    def test_duplicate_configuration_refused(self):
        with self.assertRaises(ValueError): audit.summarize([graph(), graph()], full_audit=False)

    def test_inventory_versions(self):
        rows = [dict(group='example', name='one', version='0')]
        result = audit.compare_inventory([node(), node('two')], rows)
        self.assertEqual([r['status'] for r in result], ['version_mismatch', 'missing_from_direct_inventory'])
        self.assertTrue(all(r['license_verification'] == '미확인' for r in result))


class ZipTests(unittest.TestCase):
    def test_safe_zip_crc_and_read_only(self):
        data = archive([('safe/file.txt', b'synthetic')])
        with audit.checked_zip(io.BytesIO(data)) as z: self.assertEqual(z.read('safe/file.txt'), b'synthetic')

    def test_unsafe_paths(self):
        for name in ('../escape', '/absolute', 'C:/drive', 'a\\b', 'a/./b'):
            with self.subTest(name=name), self.assertRaises(ValueError):
                audit.checked_zip(io.BytesIO(archive([('axb' if name == 'a\\b' else name, b'x')]).replace(b'axb', b'a\\b')))

    def test_duplicates(self):
        import warnings
        with warnings.catch_warnings():
            warnings.simplefilter('ignore')
            data = archive([('same', b'1'), ('same', b'2')])
        with self.assertRaises(ValueError): audit.checked_zip(io.BytesIO(data))

    def test_symlink(self):
        b = io.BytesIO()
        with zipfile.ZipFile(b, 'w') as z:
            entry = zipfile.ZipInfo('link'); entry.create_system = 3; entry.external_attr = (stat.S_IFLNK | 0o777) << 16
            z.writestr(entry, '../outside')
        with self.assertRaises(ValueError): audit.checked_zip(io.BytesIO(b.getvalue()))

    def test_size_limit_and_corruption(self):
        from unittest.mock import patch
        data = archive([('file', b'abcdef')])
        with patch.object(audit, 'MAX_MEMBER', 2), self.assertRaises(ValueError): audit.checked_zip(io.BytesIO(data))
        damaged = data.replace(b'abcdef', b'broken')
        with self.assertRaises(zipfile.BadZipFile): audit.checked_zip(io.BytesIO(damaged))


class BootJarTests(unittest.TestCase):
    def inspect(self, entries, mapping=None):
        with tempfile.TemporaryDirectory(prefix='n12-test-') as d:
            path = Path(d) / 'app.jar'; path.write_bytes(archive(entries))
            return audit.inspect_bootjar(path, graph(), [], mapping)

    def test_coordinate_and_notice_evidence(self):
        r = self.inspect([('BOOT-INF/lib/arbitrary-name.jar', jar())])
        self.assertEqual(r['both'], [('example', 'one', '1')])
        self.assertEqual(r['runtime_only'], [('example', 'two', '1')])
        self.assertEqual(r['libraries'][0]['license_notice_entries'][0]['status'], 'text_present_not_legally_verified')
        self.assertFalse(r['license_review_complete'])

    def test_filename_never_confirms_coordinate(self):
        r = self.inspect([('BOOT-INF/lib/one-1.jar', archive([('resource', 'x')]))])
        self.assertEqual(r['unknown_jars'], ['BOOT-INF/lib/one-1.jar'])

    def test_ambiguous_metadata_and_boot_only(self):
        ambiguous = archive([(f'META-INF/maven/example/{n}/pom.properties', f'groupId=example\nartifactId={n}\nversion=1\n') for n in ('one', 'two')])
        r = self.inspect([('BOOT-INF/lib/ambiguous.jar', ambiguous), ('BOOT-INF/lib/extra.jar', jar(name='extra'))])
        self.assertEqual(r['bootjar_only'], [('example', 'extra', '1')])
        self.assertEqual(r['unknown_jars'], ['BOOT-INF/lib/ambiguous.jar'])

    def test_digest_mapping_and_conflict(self):
        data = archive([('resource', 'x')])
        mapping = dict(schema=1, artifacts=[dict(component=node(), sha256=audit.sha(data))])
        r = self.inspect([('BOOT-INF/lib/unknown.jar', data)], mapping)
        self.assertEqual(r['libraries'][0]['coordinate_evidence'], 'artifact_sha256')
        with self.assertRaises(ValueError):
            self.inspect([('BOOT-INF/lib/conflict.jar', jar())], dict(schema=1, artifacts=[dict(component=node('other'), sha256=audit.sha(jar()))]))

    def test_properties_escapes_unknown(self):
        self.assertIsNone(audit.property_coordinate(b'groupId=example\nartifactId=one\nversion=\\u0031\n'))


class CompletenessTests(unittest.TestCase):
    def test_full_three_configurations(self):
        r = audit.summarize([graph(c) for c in audit.CONFIGS])
        self.assertEqual(r['audit_mode'], 'full'); self.assertEqual(r['union_module_count'], 2)

    def test_missing_configuration(self):
        with self.assertRaises(ValueError): audit.summarize([graph(c) for c in audit.CONFIGS[:2]])

    def test_full_duplicate_configuration(self):
        with self.assertRaises(ValueError): audit.summarize([graph(), graph(), graph('compileClasspath')])

    def test_unexpected_configuration(self):
        with self.assertRaises(ValueError): audit.summarize([graph('unexpected')])

    def test_empty_input(self):
        with self.assertRaises(ValueError): audit.summarize([])

    def test_explicit_partial(self):
        self.assertEqual(audit.summarize([graph()], full_audit=False)['audit_mode'], 'partial')

    def test_filename_configuration_mismatch(self):
        with tempfile.TemporaryDirectory(prefix='n12-test-') as d:
            p = Path(d) / 'compileClasspath.json'; p.write_text(json.dumps(graph()), encoding='utf-8')
            with self.assertRaises(ValueError): audit.load_graphs([p], full_audit=False)

    def test_graph_files_full(self):
        with tempfile.TemporaryDirectory(prefix='n12-test-') as d:
            paths = []
            for c in audit.CONFIGS:
                p = Path(d) / (c + '.json'); p.write_text(json.dumps(graph(c)), encoding='utf-8'); paths.append(p)
            self.assertEqual(len(audit.load_graphs(paths)), 3)

    def test_orphan_refused(self):
        g = graph(); g['components'].append(node('orphan'))
        with self.assertRaises(ValueError): audit.validate_graph(g)

    def test_cycle_terminates(self):
        g = graph(); g['edges'].append(edge(node('two')['id'], node()['id']))
        self.assertEqual(len(audit.validate_graph(g)), 3)

    def test_missing_reference(self):
        g = graph(); g['edges'][0]['selected'] = 'absent'
        with self.assertRaises(ValueError): audit.validate_graph(g)

    def test_duplicate_edges_not_counted(self):
        g = graph(); g['edges'].append(copy.deepcopy(g['edges'][0]))
        self.assertEqual(audit.summarize([g], full_audit=False)['configurations']['runtimeClasspath']['direct_edges'], 1)

    def test_array_artifact_map(self):
        with self.assertRaisesRegex(ValueError, 'JSON object'): audit.validate_artifact_map([])

    def test_missing_artifact_map_fields(self):
        for v in ({}, {'schema': 1}, {'artifacts': []}):
            with self.subTest(value=v), self.assertRaises(ValueError): audit.validate_artifact_map(v)

    def test_invalid_artifact_map_types(self):
        for v in ({'schema': True, 'artifacts': []}, {'schema': 1, 'artifacts': {}}, {'schema': 1, 'artifacts': [None]}):
            with self.subTest(value=v), self.assertRaises(ValueError): audit.validate_artifact_map(v)

    def test_streaming_hash(self):
        from unittest.mock import patch
        data = b'synthetic-data' * 100000
        with tempfile.TemporaryDirectory(prefix='n12-test-') as d:
            p = Path(d) / 'large.bin'; p.write_bytes(data)
            with patch.object(Path, 'read_bytes', side_effect=AssertionError('whole file read')):
                self.assertEqual(audit.sha_file(p), audit.sha(data))

    def test_streaming_hash_read_failure(self):
        with tempfile.TemporaryDirectory(prefix='n12-test-') as d:
            with self.assertRaises(OSError): audit.sha_file(Path(d) / 'absent')

    def test_invalid_json_cli_failure(self):
        from unittest.mock import patch
        import contextlib
        with tempfile.TemporaryDirectory(prefix='n12-test-') as d:
            p = Path(d) / 'runtimeClasspath.json'; p.write_text('{invalid', encoding='utf-8'); out = io.StringIO()
            with patch('sys.argv', ['n12_audit.py', 'summary', '--partial', str(p)]), contextlib.redirect_stdout(out):
                self.assertEqual(audit.main(), 1)
            self.assertNotIn(str(p), out.getvalue()); self.assertNotIn('Traceback', out.getvalue())


class RuntimeArtifactTests(unittest.TestCase):
    COMMIT = 'a' * 40

    def record(self, data, name='one', filename='one.jar', index=0):
        return dict(component=node(name), sha256=audit.sha(data), artifact_id=audit.sha(str(index).encode()),
                    filename=filename, size=len(data), type='jar', classifier=None,
                    variant=dict(id=audit.sha(b'variant'), attributes={'org.gradle.category': 'library'}))

    def mapping(self, records, g=None):
        g = g or graph()
        return dict(schema=2, artifacts=records,
                    provenance=dict(commit=self.COMMIT, runtime_graph_sha256=audit.sha(json.dumps(g).encode()), gradle_version='9.9.1'))

    def inspect(self, entries, records, *, g=None, mutate_scope=None, complete=True):
        g = g or graph()
        mapping = self.mapping(records, g)
        gd = audit.sha(json.dumps(g).encode())
        md = audit.sha(json.dumps(mapping).encode())
        with tempfile.TemporaryDirectory(prefix='n12-stage3-') as d:
            path = Path(d) / 'app.jar'
            path.write_bytes(archive(entries))
            gs = dict(commit=self.COMMIT, runtime_graph_sha256=gd)
            bs = dict(commit=self.COMMIT, runtime_graph_sha256=gd, artifact_map_sha256=md, bootjar_sha256=audit.sha_file(path))
            if mutate_scope:
                mutate_scope(gs, bs)
            return audit.inspect_bootjar(path, g, [], mapping, graph_scope=gs if complete else None,
                                         boot_scope=bs if complete else None, graph_digest=gd, map_digest=md)

    def test_verified_coordinate_hash_and_counts(self):
        data = jar()
        r = self.inspect([('BOOT-INF/lib/renamed.jar', data)], [self.record(data)])
        self.assertEqual(r['verification_status'], 'verified')
        self.assertEqual((r['runtime_artifact_count'], r['runtime_artifact_component_count'], r['bootjar_jar_count']), (1, 1, 1))
        self.assertEqual(r['libraries'][0]['coordinate_status'], 'match')
        self.assertEqual(r['libraries'][0]['hash_status'], 'match')
        self.assertFalse(r['license_review_complete'])

    def test_notice_obligation_remains_unreviewed(self):
        for notice in (True, False):
            for complete in (True, False):
                with self.subTest(notice=notice, complete=complete):
                    data = jar(notice=notice)
                    result = self.inspect([('BOOT-INF/lib/a.jar', data)], [self.record(data)], complete=complete)
                    self.assertEqual(result['libraries'][0]['notice_obligation'], '\uBBF8\uD655\uC778')
                    self.assertFalse(result['license_review_complete'])
                    self.assertEqual(result['verification_status'], 'verified' if complete else 'unverified')

    def test_notice_obligation_utf8_json_roundtrip(self):
        data = jar()
        result = self.inspect([('BOOT-INF/lib/a.jar', data)], [self.record(data)])
        serialized = json.dumps(result, ensure_ascii=False)
        payload = serialized.encode('utf-8')
        self.assertIn('\uBBF8\uD655\uC778'.encode('utf-8'), payload)
        decoded = json.loads(payload.decode('utf-8'))
        self.assertEqual(decoded['libraries'][0]['notice_obligation'], '\uBBF8\uD655\uC778')
        self.assertFalse(decoded['license_review_complete'])

    def test_same_coordinate_different_hash(self):
        r = self.inspect([('BOOT-INF/lib/one.jar', jar(notice=False))], [self.record(jar())])
        self.assertEqual(r['verification_status'], 'mismatch')
        self.assertEqual(r['libraries'][0]['comparison_status'], 'coordinate_match_hash_mismatch')
        self.assertEqual(r['libraries'][0]['hash_status'], 'mismatch')
        self.assertEqual(len(r['runtime_only_artifacts']), 1)

    def test_multiple_artifacts_same_component(self):
        a, b = jar(), jar(notice=False)
        r = self.inspect([('BOOT-INF/lib/main.jar', a), ('BOOT-INF/lib/secondary.jar', b)],
                         [self.record(a), self.record(b, filename='secondary.jar', index=1)])
        self.assertEqual(r['verification_status'], 'verified')
        self.assertEqual((r['runtime_artifact_count'], r['runtime_artifact_component_count']), (2, 1))
        self.assertEqual(len(r['duplicates']['runtime_coordinates']), 1)
        self.assertEqual(r['duplicates']['runtime_hashes'], [])

    def test_duplicate_runtime_filename_not_identity(self):
        a, b = jar(), jar(name='two')
        r = self.inspect([('BOOT-INF/lib/a.jar', a), ('BOOT-INF/lib/b.jar', b)],
                         [self.record(a), self.record(b, name='two', index=1)])
        self.assertEqual(r['verification_status'], 'verified')
        self.assertEqual(len(r['duplicates']['runtime_filenames']), 1)
        self.assertEqual(r['duplicates']['runtime_coordinates'], [])

    def test_duplicate_digest_and_coordinate_ambiguous(self):
        a = jar()
        r = self.inspect([('BOOT-INF/lib/a.jar', a), ('BOOT-INF/lib/b.jar', a)],
                         [self.record(a), self.record(a, filename='secondary.jar', index=1)])
        self.assertEqual(r['verification_status'], 'unverified')
        self.assertEqual(len(r['duplicates']['runtime_hashes']), 1)
        self.assertEqual(len(r['duplicates']['bootjar_hashes']), 1)
        self.assertEqual(r['libraries'][0]['comparison_status'], 'ambiguous_runtime_artifacts')

    def test_duplicate_bootjar_bytes_not_consumed_twice(self):
        a = jar()
        r = self.inspect([('BOOT-INF/lib/a.jar', a), ('BOOT-INF/lib/b.jar', a)], [self.record(a)])
        self.assertEqual(r['verification_status'], 'mismatch')
        self.assertEqual(r['libraries'][1]['comparison_status'], 'duplicate_bootjar_artifact')

    def test_runtime_only_artifact(self):
        a, b = jar(), jar(name='two')
        r = self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a), self.record(b, name='two', index=1)])
        self.assertEqual(len(r['runtime_only_artifacts']), 1)
        self.assertNotEqual(r['verification_status'], 'verified')

    def test_bootjar_only_jar(self):
        a, b = jar(), jar(name='two')
        r = self.inspect([('BOOT-INF/lib/a.jar', a), ('BOOT-INF/lib/b.jar', b)], [self.record(a)])
        self.assertEqual(r['bootjar_only_jars'], ['BOOT-INF/lib/b.jar'])
        self.assertEqual(r['verification_status'], 'mismatch')

    def test_unknown_coordinate_not_filename_inference(self):
        unknown = archive([('resource', 'unidentified')])
        r = self.inspect([('BOOT-INF/lib/one-1.jar', unknown)], [])
        self.assertEqual(r['unknown_jars'], ['BOOT-INF/lib/one-1.jar'])
        self.assertEqual(r['verification_status'], 'unverified')

    def test_platform_without_artifact_is_separate(self):
        a = jar()
        g = graph(); g['edges'][1]['constraint'] = True
        r = self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a)], g=g)
        missing = r['components_without_artifacts']
        self.assertEqual(len(missing), 1)
        self.assertEqual(missing[0]['component'], node('two'))
        self.assertEqual(missing[0]['status'], 'no_resolved_artifact')
        self.assertEqual(missing[0]['category'], 'unknown_not_inferred_from_constraint')
        self.assertEqual(r['verification_status'], 'verified')

    def test_missing_provenance_unverified(self):
        a = jar()
        r = self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a)], complete=False)
        self.assertEqual(r['provenance_status'], 'unverified')
        self.assertEqual(r['verification_status'], 'unverified')

    def test_legacy_mapping_is_never_verified(self):
        a = jar()
        r = BootJarTests().inspect([('BOOT-INF/lib/a.jar', a)], dict(schema=1, artifacts=[dict(component=node(), sha256=audit.sha(a))]))
        self.assertEqual(r['verification_status'], 'unverified')

    def test_mixed_commits_rejected(self):
        a = jar()
        with self.assertRaisesRegex(ValueError, 'Mixed source commits'):
            self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a)], mutate_scope=lambda g, b: b.update(commit='b' * 40))

    def test_graph_digest_mismatch_rejected(self):
        a = jar()
        with self.assertRaisesRegex(ValueError, 'graph provenance mismatch'):
            self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a)], mutate_scope=lambda g, b: g.update(runtime_graph_sha256='0' * 64))

    def test_bootjar_digest_mismatch_rejected(self):
        a = jar()
        with self.assertRaisesRegex(ValueError, 'bootJar provenance mismatch'):
            self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a)], mutate_scope=lambda g, b: b.update(bootjar_sha256='0' * 64))

    def test_map_digest_mismatch_rejected(self):
        a = jar()
        with self.assertRaisesRegex(ValueError, 'Artifact-map provenance mismatch'):
            self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a)], mutate_scope=lambda g, b: b.update(artifact_map_sha256='0' * 64))

    def test_bad_map_structure_types_and_duplicate_id(self):
        a = jar()
        for mutate in (lambda m: m['artifacts'][0].update(size=True),
                       lambda m: m['artifacts'][0].update(filename='../secret'),
                       lambda m: m['artifacts'][0].update(variant=[]),
                       lambda m: m['artifacts'].append(copy.deepcopy(m['artifacts'][0])),
                       lambda m: m['provenance'].update(commit='not-a-commit')):
            m = self.mapping([self.record(a)])
            mutate(m)
            with self.assertRaises(ValueError): audit.validate_artifact_map(m)

    def test_artifact_component_not_in_graph(self):
        a = jar(name='absent')
        with self.assertRaisesRegex(ValueError, 'absent from runtime graph'):
            self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a, name='absent')])

    def test_empty_bootjar_rejected(self):
        with self.assertRaisesRegex(ValueError, 'No BOOT-INF/lib JARs'):
            self.inspect([('BOOT-INF/classes/resource', b'x')], [])

    def test_corrupted_nested_zip_rejected(self):
        bad = archive([('resource', b'abcdef')]).replace(b'abcdef', b'broken')
        with self.assertRaises(zipfile.BadZipFile):
            self.inspect([('BOOT-INF/lib/a.jar', bad)], [])

    def test_unresolved_graph_rejected(self):
        a = jar(); g = graph(); g['edges'].append(edge('project::', None, True, failure='Unresolved'))
        with self.assertRaisesRegex(ValueError, 'Unresolved runtime graph'):
            self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a)], g=g)

    def test_large_nested_jar_streaming(self):
        from unittest.mock import patch
        a = archive([('large-resource', b'x' * (4 * 1024 * 1024)), ('META-INF/NOTICE', b'y' * (2 * 1024 * 1024))])
        read = zipfile.ZipFile.read
        def guarded(z, name, *args, **kwargs):
            info = name if isinstance(name, zipfile.ZipInfo) else z.getinfo(name)
            if info.file_size > 65536:
                raise AssertionError('whole large member read')
            return read(z, name, *args, **kwargs)
        with patch.object(zipfile.ZipFile, 'read', guarded), patch.object(Path, 'read_bytes', side_effect=AssertionError('whole outer JAR read')):
            r = self.inspect([('BOOT-INF/lib/a.jar', a)], [self.record(a)])
        self.assertEqual(r['verification_status'], 'verified')

    def test_verified_cli_uses_actual_file_hashes(self):
        from unittest.mock import patch
        import contextlib
        with tempfile.TemporaryDirectory(prefix='n12-stage3-') as d:
            root = Path(d)
            jp = root / 'app.jar'; jp.write_bytes(archive([('BOOT-INF/lib/a.jar', jar())]))
            gp = root / 'runtimeClasspath.json'; gp.write_text(json.dumps(graph()), encoding='utf-8')
            mp = root / 'runtime-artifacts.json'; mp.write_text(json.dumps(self.mapping([self.record(jar())])), encoding='utf-8')
            gs = root / 'graph-scope.json'; gs.write_text(json.dumps(dict(commit=self.COMMIT, runtime_graph_sha256=audit.sha_file(gp))), encoding='utf-8')
            bs = root / 'bootjar-scope.json'
            bs.write_text(json.dumps(dict(commit=self.COMMIT, runtime_graph_sha256=audit.sha_file(gp),
                                         artifact_map_sha256=audit.sha_file(mp), bootjar_sha256=audit.sha_file(jp))), encoding='utf-8')
            inv = root / 'inventory.csv'; inv.write_text('group,name,version\n', encoding='utf-8')
            argv = ['n12_audit.py', 'bootjar', str(jp), '--runtime', str(gp), '--artifact-map', str(mp),
                    '--inventory', str(inv), '--graph-scope', str(gs), '--bootjar-scope', str(bs)]
            output = io.StringIO()
            with patch('sys.argv', argv), contextlib.redirect_stdout(output):
                self.assertEqual(audit.main(), 0)
            result = json.loads(output.getvalue())
            self.assertIn('\uBBF8\uD655\uC778', output.getvalue())
            self.assertEqual(result['libraries'][0]['notice_obligation'], '\uBBF8\uD655\uC778')
            self.assertEqual(result['verification_status'], 'verified')
            self.assertFalse(result['license_review_complete'])
            self.assertNotIn(str(root), output.getvalue())

    def test_missing_json_and_unknown_result_cli_failure(self):
        from unittest.mock import patch
        import contextlib
        with tempfile.TemporaryDirectory(prefix='n12-stage3-') as d:
            root = Path(d); path = root / 'app.jar'; path.write_bytes(archive([('BOOT-INF/lib/a.jar', jar())]))
            gp = root / 'runtimeClasspath.json'; gp.write_text(json.dumps(graph()), encoding='utf-8')
            inv = root / 'inventory.csv'; inv.write_text('group,name,version\n', encoding='utf-8')
            base = ['n12_audit.py', 'bootjar', str(path), '--runtime', str(gp), '--inventory', str(inv)]
            for extra in ([], ['--artifact-map', str(root / 'missing.json')]):
                output = io.StringIO()
                with patch('sys.argv', base + extra), contextlib.redirect_stdout(output):
                    self.assertEqual(audit.main(), 1)
                self.assertNotIn(str(root), output.getvalue())


if __name__ == '__main__':
    unittest.main()
