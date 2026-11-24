"""Offline N12 evidence tools. Never executes Gradle, servers, or network calls."""
import argparse
import csv
from collections import defaultdict
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import stat
import zipfile

CONFIGS = ('runtimeClasspath', 'compileClasspath', 'testRuntimeClasspath')
MAX_MEMBER = 128 * 1024 * 1024
MAX_TOTAL = 512 * 1024 * 1024
COORD = re.compile(r'[A-Za-z0-9_.+\-]+')


class AuditInputError(ValueError):
    """Fixed, path-free input diagnostics safe for CLI output."""


def require(condition, message):
    if not condition:
        raise AuditInputError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def sha_stream(stream):
    digest = hashlib.sha256()
    for chunk in iter(lambda: stream.read(65536), b''):
        digest.update(chunk)
    return digest.hexdigest()


def sha_file(path):
    with open(path, 'rb') as stream:
        return sha_stream(stream)


def checked_zip(source):
    """Validate all entries before reading; never extract or write archive paths."""
    z = zipfile.ZipFile(source)
    try:
        seen, total = set(), 0
        require(len(z.infolist()) <= 20000, 'ZIP member limit')
        for entry in z.infolist():
            name = entry.orig_filename
            parts = PurePosixPath(name).parts
            require(name and '\\' not in name and '\x00' not in name and ':' not in name,
                    'Unsafe ZIP path')
            require(not name.startswith('/') and '..' not in parts and '.' not in name.split('/'),
                    'Unsafe ZIP path')
            require(name not in seen, 'Duplicate ZIP path')
            seen.add(name)
            require(not stat.S_ISLNK(entry.external_attr >> 16), 'ZIP symlink refused')
            require(not entry.flag_bits & 1, 'Encrypted ZIP refused')
            total += entry.file_size
            require(entry.file_size <= MAX_MEMBER and total <= MAX_TOTAL, 'ZIP size limit')
            require(entry.file_size <= max(entry.compress_size, 1) * 1000, 'ZIP expansion limit')
        # Bounded reads reach EOF and check CRC without loading an entire member.
        for entry in z.infolist():
            if not entry.is_dir():
                with z.open(entry) as stream:
                    sha_stream(stream)
        return z
    except Exception:
        z.close()
        raise


def component(row):
    require(set(row) == {'id', 'kind', 'group', 'name', 'version'}, 'Invalid component fields')
    require(type(row['id']) is str and row['id'], 'Invalid component ID')
    require(row['kind'] in ('module', 'project', 'unknown'), 'Invalid component kind')
    if row['kind'] == 'module':
        require(all(type(row[k]) is str and COORD.fullmatch(row[k]) for k in ('group', 'name', 'version')),
                'Invalid module coordinate')
        require(row['id'] == 'module:' + ':'.join(row[k] for k in ('group', 'name', 'version')),
                'Inconsistent module ID')
    else:
        require(all(row[k] is None for k in ('group', 'name', 'version')), 'Non-module coordinate invented')
    return row


def validate_graph(graph):
    require(set(graph) == {'schema', 'configuration', 'root', 'components', 'edges'}, 'Invalid graph fields')
    require(type(graph['schema']) is int and graph['schema'] == 1, 'Invalid graph schema')
    require(graph['configuration'] in CONFIGS, 'Unsupported configuration')
    require(type(graph['components']) is list and type(graph['edges']) is list, 'Invalid graph arrays')
    nodes = {}
    for row in graph['components']:
        component(row)
        require(row['id'] not in nodes or nodes[row['id']] == row, 'Conflicting component identity')
        nodes[row['id']] = row
    require(graph['root'] in nodes and nodes[graph['root']]['kind'] == 'project', 'Invalid graph root')
    for edge in graph['edges']:
        require(set(edge) == {'from', 'requested', 'direct', 'constraint', 'selected', 'failure'}, 'Invalid edge fields')
        require(edge['from'] in nodes, 'Missing edge source')
        require(type(edge['requested']) is str and edge['requested'], 'Invalid requested selector')
        require(type(edge['direct']) is bool and type(edge['constraint']) is bool, 'Invalid edge flags')
        require(edge['direct'] == (edge['from'] == graph['root']), 'Incorrect direct edge')
        resolved = edge['selected'] is not None
        require((resolved and edge['selected'] in nodes and edge['failure'] is None) or
                (not resolved and type(edge['failure']) is str and bool(edge['failure'])), 'Invalid resolution edge')
    adjacent = {key: set() for key in nodes}
    for edge in graph['edges']:
        if edge['selected'] is not None:
            adjacent[edge['from']].add(edge['selected'])
    visited, pending = set(), [graph['root']]
    while pending:
        current = pending.pop()
        if current in visited:
            continue
        visited.add(current)
        pending.extend(adjacent[current] - visited)
    require(visited == set(nodes), 'Orphan component outside root reachability')
    return nodes


def summarize(graphs, *, full_audit=True):
    require(type(graphs) is list and bool(graphs), 'Empty graph input')
    for graph in graphs:
        require(type(graph) is dict, 'Graph must be a JSON object')
        validate_graph(graph)
    names = [g['configuration'] for g in graphs]
    require(len(set(names)) == len(names), 'Duplicate configuration')
    if full_audit:
        require(set(names) == set(CONFIGS), 'Full audit requires exactly three configurations')
    union, result = {}, {}
    for graph in graphs:
        nodes = validate_graph(graph)
        modules = {k: v for k, v in nodes.items() if v['kind'] == 'module'}
        for key, row in modules.items():
            require(key not in union or union[key] == row, 'Conflicting union identity')
            union[key] = row
        edges = {json.dumps(e, sort_keys=True): e for e in graph['edges']}.values()
        edges = list(edges)
        regular = [e for e in edges if not e['constraint']]
        direct = {e['selected'] for e in regular if e['direct'] and e['selected'] in modules}
        reached = {e['selected'] for e in regular if not e['direct'] and e['selected'] in modules}
        result[graph['configuration']] = {
            'module_components': len(modules), 'project_components_excluding_root': sum(v['kind'] == 'project' for k, v in nodes.items() if k != graph['root']),
            'unknown_components': sum(v['kind'] == 'unknown' for v in nodes.values()),
            'direct_edges': sum(e['direct'] for e in regular),
            'transitive_edges': sum(not e['direct'] for e in regular),
            'constraint_edges': sum(e['constraint'] for e in edges),
            'direct_module_ids': sorted(direct), 'transitive_only_module_ids': sorted(reached - direct),
            'direct_and_transitive_module_ids': sorted(direct & reached),
            'unresolved': [e for e in edges if e['failure'] is not None]}
    return {'schema': 1, 'audit_mode': 'full' if full_audit else 'partial', 'configurations': result, 'union_module_count': len(union),
            'union_modules': sorted(union.values(), key=lambda x: x['id']), 'license_review_complete': False}


def load_graphs(paths, *, full_audit=True):
    require(type(paths) is list and bool(paths), 'Empty graph input')
    graphs = []
    for path in paths:
        path = Path(path)
        require(path.suffix == '.json' and path.stem in CONFIGS, 'Unexpected graph filename')
        graph = json.loads(path.read_text(encoding='utf-8-sig'))
        require(type(graph) is dict, 'Graph must be a JSON object')
        require(graph.get('configuration') == path.stem, 'Graph filename and configuration mismatch')
        graphs.append(graph)
    summarize(graphs, full_audit=full_audit)
    return graphs


def valid_digest(value):
    return type(value) is str and re.fullmatch(r'[0-9a-f]{64}', value) is not None


def safe_label(value):
    return type(value) is str and re.fullmatch(r'[A-Za-z0-9_.+@() =,\-]{1,256}', value) is not None


def validate_artifact_map(value):
    require(type(value) is dict, 'Artifact-map must be a JSON object')
    schema = value.get('schema')
    require(type(schema) is int and schema in (1, 2), 'Invalid artifact-map schema')
    fields = {'schema', 'artifacts'} | ({'provenance'} if schema == 2 else set())
    require(set(value) == fields, 'Invalid artifact-map fields')
    require(type(value['artifacts']) is list, 'Artifact-map artifacts must be an array')
    ids = set()
    for row in value['artifacts']:
        expected = {'component', 'sha256'}
        if schema == 2:
            expected |= {'artifact_id', 'filename', 'size', 'type', 'classifier', 'variant'}
        require(type(row) is dict and set(row) == expected, 'Invalid artifact-map entry')
        require(type(row['component']) is dict, 'Invalid artifact-map component')
        component(row['component'])
        require(valid_digest(row['sha256']), 'Invalid artifact digest')
        if schema == 2:
            require(valid_digest(row['artifact_id']) and row['artifact_id'] not in ids, 'Invalid or duplicate artifact ID')
            ids.add(row['artifact_id'])
            require(safe_label(row['filename']) and row['filename'] not in ('.', '..'), 'Invalid artifact filename')
            require(type(row['size']) is int and row['size'] >= 0, 'Invalid artifact size')
            require(all(row[k] is None or safe_label(row[k]) for k in ('type', 'classifier')), 'Invalid artifact metadata')
            v = row['variant']
            require(type(v) is dict and set(v) == {'id', 'attributes'}, 'Invalid variant')
            require(valid_digest(v['id']) and type(v['attributes']) is dict, 'Invalid variant identity')
            allowed = {'org.gradle.usage', 'org.gradle.category', 'org.gradle.libraryelements',
                       'org.gradle.dependency.bundling', 'org.gradle.jvm.version', 'artifactType'}
            require(set(v['attributes']) <= allowed and all(safe_label(x) for x in v['attributes'].values()), 'Unsafe variant metadata')
    if schema == 2:
        scope = value['provenance']
        require(type(scope) is dict and set(scope) == {'commit', 'runtime_graph_sha256', 'gradle_version'}, 'Invalid artifact provenance')
        require(type(scope['commit']) is str and re.fullmatch(r'[0-9a-f]{40}', scope['commit']), 'Invalid source commit')
        require(valid_digest(scope['runtime_graph_sha256']) and scope['gradle_version'] == '9.9.1', 'Invalid artifact provenance values')
    return value


def inventory(path):
    with open(path, encoding='utf-8-sig', newline='') as stream:
        return list(csv.DictReader(stream))


def compare_inventory(modules, rows):
    by_ga = {}
    for row in rows:
        by_ga.setdefault((row['group'], row['name']), set()).add(row['version'])
    return [{'group': r['group'], 'name': r['name'], 'selected_version': r['version'],
             'inventory_versions': sorted(by_ga.get((r['group'], r['name']), ())),
             'status': 'missing_from_direct_inventory' if (r['group'], r['name']) not in by_ga else
                       ('version_match' if r['version'] in by_ga[(r['group'], r['name'])] else 'version_mismatch'),
             'inventory_spdx_expressions': sorted({x.get('spdx_expression', '') for x in rows if (x['group'], x['name']) == (r['group'], r['name'])} - {''}),
             'spdx_status': 'existing_inventory_declaration_only_not_reverified',
             'license_verification': '미확인'} for r in modules]


def analyze_reports(path, rows):
    with checked_zip(path) as z:
        expected = {'scope.json', 'result.json'} | {c + suffix for c in CONFIGS for suffix in ('.txt', '-unresolved.json')}
        require(set(z.namelist()) == expected, 'Unexpected dependency-report inventory')
        scope, results = (json.loads(z.read(n)) for n in ('scope.json', 'result.json'))
        require(type(results) is list and len(results) == 3, 'Incomplete results')
        require({r['configuration'] for r in results} == set(CONFIGS), 'Invalid result configurations')
        require(scope['configurations'] == list(CONFIGS), 'Scope configurations mismatch')
        require(all(re.fullmatch(r'[0-9a-f]{40}', scope[k]) for k in ('commit', 'pr_head_commit')), 'Invalid commit metadata')
        observed = {}
        for c in CONFIGS:
            unresolved = json.loads(z.read(c + '-unresolved.json'))
            row = next(r for r in results if r['configuration'] == c)
            require(row['passed'] is True and type(row['exit_code']) is int and row['exit_code'] == 0 and row['guard'] is None
                    and row['unresolved_lines'] == 0 and row['rejected_tree_lines'] == 0 and unresolved == [], 'Artifact contains unsuccessful resolution')
            selected = set()
            for line in z.read(c + '.txt').decode('utf-8').splitlines()[1:]:
                m = re.fullmatch(r'[ |]*(?:\+---|\\---) ([A-Za-z0-9_.+\-]+):([A-Za-z0-9_.+\-]+)(?::([^ ]+))?(?: -> ([^ ]+))?(?: \(\*\)| \(c\))*', line)
                require(m is not None, 'Unrecognized text dependency; do not silently discard')
                group, name, requested, chosen = m.groups()
                version = chosen or requested
                require(version is not None and COORD.fullmatch(version), 'Unconfirmed text selection')
                selected.add((group, name, version))
            # Observation set only: text constraints/repeats are not a ResolutionResult census.
            observed[c] = compare_inventory([{'group': g, 'name': n, 'version': v} for g, n, v in sorted(selected)], rows)
        return {'sha256': sha_file(path), 'files': sorted(expected), 'scope': scope,
                'results': results, 'text_observations_not_component_counts': observed, 'license_review_complete': False}


def property_coordinate(data):
    # Conservative Java-properties subset; escapes/continuations remain unknown.
    values = {}
    for line in data.decode('iso-8859-1').splitlines():
        line = line.strip()
        if not line or line.startswith(('#', '!')):
            continue
        if '\\' in line or '=' not in line:
            return None
        key, value = line.split('=', 1)
        if key.strip() in values:
            return None
        values[key.strip()] = value.strip()
    if not all(COORD.fullmatch(values.get(k, '')) for k in ('groupId', 'artifactId', 'version')):
        return None
    return tuple(values[k] for k in ('groupId', 'artifactId', 'version'))


def notice_entries(z):
    result = []
    for info in z.infolist():
        if not info.is_dir() and re.fullmatch(r'(LICENSE|LICENCE|NOTICE|COPYING|COPYRIGHT)([._-].*)?', PurePosixPath(info.filename).name, re.I):
            with z.open(info) as stream:
                result.append({'entry': info.filename, 'sha256': sha_stream(stream), 'bytes': info.file_size,
                               'status': 'text_present_not_legally_verified'})
    return result


def inspect_jar(source):
    candidates = set()
    with checked_zip(io.BytesIO(source) if isinstance(source, bytes) else source) as jar:
        for info in jar.infolist():
            if re.fullmatch(r'META-INF/maven/[^/]+/[^/]+/pom.properties', info.filename):
                require(info.file_size <= 1024 * 1024, 'Maven metadata size limit')
                coord = property_coordinate(jar.read(info))
                if coord:
                    require(tuple(info.filename.split('/')[2:4]) == coord[:2], 'Contradictory Maven metadata')
                    candidates.add(coord)
        return candidates, notice_entries(jar)


def provenance_status(path, artifact_map, graph_scope, boot_scope, graph_digest, map_digest):
    scopes = [s for s in (graph_scope, boot_scope,
              artifact_map.get('provenance') if artifact_map else None) if s is not None]
    for scope in scopes:
        require(type(scope) is dict and type(scope.get('commit')) is str and
                re.fullmatch(r'[0-9a-f]{40}', scope['commit']), 'Invalid source provenance')
    require(len({s['commit'] for s in scopes}) <= 1, 'Mixed source commits')
    # A manifest is evidence supplied by the future trusted CI, not a signature.
    for scope in scopes:
        if 'runtime_graph_sha256' in scope:
            require(valid_digest(graph_digest) and scope['runtime_graph_sha256'] == graph_digest,
                    'Runtime graph provenance mismatch')
    if boot_scope is not None:
        require(boot_scope.get('bootjar_sha256') == sha_file(path), 'bootJar provenance mismatch')
        require(valid_digest(map_digest) and boot_scope.get('artifact_map_sha256') == map_digest,
                'Artifact-map provenance mismatch')
    complete = (artifact_map is not None and artifact_map['schema'] == 2 and
                graph_scope is not None and boot_scope is not None and
                all(s.get('runtime_graph_sha256') == graph_digest for s in scopes) and
                valid_digest(graph_digest) and valid_digest(map_digest))
    return 'verified' if complete else 'unverified'


def duplicates(records, key):
    groups = defaultdict(list)
    for index, row in enumerate(records):
        value = key(row)
        if value is not None:
            groups[value].append(index)
    return [{'value': value, 'indexes': indexes} for value, indexes in sorted(groups.items()) if len(indexes) > 1]


def inspect_bootjar(path, graph, rows, artifact_map=None, *, graph_scope=None, boot_scope=None,
                    graph_digest=None, map_digest=None):
    nodes = validate_graph(graph)
    require(graph['configuration'] == 'runtimeClasspath', 'bootJar requires runtimeClasspath')
    require(not any(e['failure'] for e in graph['edges']), 'Unresolved runtime graph')
    runtime = {tuple(v[k] for k in ('group', 'name', 'version')) for v in nodes.values() if v['kind'] == 'module'}
    artifacts = validate_artifact_map(artifact_map)['artifacts'] if artifact_map is not None else []
    for a in artifacts:
        require(a['component']['id'] in nodes and nodes[a['component']['id']] == a['component'],
                'Artifact component absent from runtime graph')
    provenance = provenance_status(path, artifact_map, graph_scope, boot_scope, graph_digest, map_digest)
    by_digest = defaultdict(set)
    for a in artifacts:
        c = a['component']
        if c['kind'] == 'module':
            by_digest[a['sha256']].add(tuple(c[k] for k in ('group', 'name', 'version')))
    jars, confirmed, consumed = [], set(), set()
    with checked_zip(path) as boot:
        outer_notices = notice_entries(boot)
        for info in boot.infolist():
            name = info.filename
            if not re.fullmatch(r'BOOT-INF/lib/[^/]+\.jar', name):
                continue
            with boot.open(info) as stream:
                digest = sha_stream(stream)
            # ZipExtFile is seekable; nested ZIP seeks/decompression stay bounded-memory.
            with boot.open(info) as stream:
                candidates, notices = inspect_jar(stream)
            mapped = by_digest.get(digest, set())
            if mapped and candidates:
                require(bool(mapped & candidates), 'Artifact-map and Maven metadata conflict')
            choices = (mapped & candidates if candidates else mapped) if mapped else candidates
            coordinate = next(iter(choices)) if len(choices) == 1 else None
            if coordinate:
                confirmed.add(coordinate)
            indexes = [i for i, a in enumerate(artifacts) if a['component']['kind'] == 'module' and
                       tuple(a['component'][k] for k in ('group', 'name', 'version')) == coordinate]
            exact = [i for i in indexes if artifacts[i]['sha256'] == digest and
                     ('size' not in artifacts[i] or artifacts[i]['size'] == info.file_size)]
            available = [i for i in exact if i not in consumed]
            if not coordinate:
                status = 'unknown_coordinate'
            elif not indexes:
                status = 'bootjar_only' if artifact_map is not None else 'unverified'
            elif not exact:
                status = 'coordinate_match_hash_mismatch'
            elif len(exact) > 1:
                status = 'ambiguous_runtime_artifacts'
            elif not available:
                status = 'duplicate_bootjar_artifact'
            else:
                status = 'coordinate_and_hash_match'
                consumed.add(available[0])
            jars.append({'entry': name, 'sha256': digest, 'size': info.file_size, 'coordinate': coordinate,
                         'coordinate_evidence': 'artifact_sha256' if mapped and coordinate else ('pom.properties' if coordinate else 'unknown'),
                         'coordinate_status': 'match' if coordinate in runtime else ('unknown' if not coordinate else 'not_in_graph'),
                         'hash_status': 'match' if exact else ('mismatch' if indexes else 'unverified'),
                         'comparison_status': status, 'runtime_artifact_indexes': exact,
                         'license_notice_entries': notices, 'notice_obligation': '미확인'})
    require(jars, 'No BOOT-INF/lib JARs')
    represented = {a['component']['id'] for a in artifacts}
    no_artifacts = [{'component': c, 'status': 'no_resolved_artifact' if artifact_map is not None and artifact_map['schema'] == 2
                    and provenance == 'verified' else 'unverified', 'category': 'unknown_not_inferred_from_constraint'}
                    for k, c in sorted(nodes.items()) if k != graph['root'] and k not in represented]
    statuses = {j['comparison_status'] for j in jars}
    runtime_only = [dict(index=i, **a) for i, a in enumerate(artifacts) if i not in consumed]
    mismatch = bool(statuses & {'coordinate_match_hash_mismatch', 'bootjar_only', 'duplicate_bootjar_artifact'})
    verified = (provenance == 'verified' and statuses == {'coordinate_and_hash_match'} and not runtime_only)
    return {'verification_status': 'mismatch' if mismatch else ('verified' if verified else 'unverified'),
            'provenance_status': provenance, 'bootjar_sha256': sha_file(path),
            'runtime_artifact_count': len(artifacts), 'runtime_artifact_component_count': len(represented),
            'runtime_graph_module_count': len(runtime), 'bootjar_jar_count': len(jars), 'libraries': jars,
            'duplicates': {
                'runtime_coordinates': duplicates(artifacts, lambda a: a['component']['id']),
                'runtime_filenames': duplicates(artifacts, lambda a: a.get('filename')),
                'runtime_hashes': duplicates(artifacts, lambda a: a['sha256']),
                'bootjar_coordinates': duplicates(jars, lambda j: ':'.join(j['coordinate']) if j['coordinate'] else None),
                'bootjar_filenames': duplicates(jars, lambda j: PurePosixPath(j['entry']).name),
                'bootjar_hashes': duplicates(jars, lambda j: j['sha256'])},
            'runtime_only_artifacts': runtime_only,
            'bootjar_only_jars': [j['entry'] for j in jars if j['comparison_status'] == 'bootjar_only'],
            'components_without_artifacts': no_artifacts,
            # Compatibility fields are explicitly coordinate sets, never artifact/hash equality.
            'coordinate_sets_only': True, 'both': sorted(runtime & confirmed), 'runtime_only': sorted(runtime - confirmed),
            'bootjar_only': sorted(confirmed - runtime),
            'inventory_comparison': compare_inventory([dict(zip(('group', 'name', 'version'), c)) for c in sorted(confirmed)], rows),
            'unknown_jars': [j['entry'] for j in jars if j['coordinate'] is None],
            'outer_notice_entries': outer_notices, 'license_review_complete': False,
            'scope': 'BOOT-INF/lib only; loader, application classes, shaded code and OS packages require separate review'}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest='command', required=True)
    a = sub.add_parser('reports'); a.add_argument('zip'); a.add_argument('--inventory', required=True)
    a = sub.add_parser('summary'); a.add_argument('graphs', nargs='+'); a.add_argument('--partial', action='store_true')
    a = sub.add_parser('bootjar'); a.add_argument('jar'); a.add_argument('--runtime', required=True); a.add_argument('--inventory', required=True); a.add_argument('--artifact-map'); a.add_argument('--graph-scope'); a.add_argument('--bootjar-scope')
    args = p.parse_args()
    try:
        if args.command == 'reports':
            result = analyze_reports(args.zip, inventory(args.inventory))
        elif args.command == 'summary':
            result = summarize(load_graphs(args.graphs, full_audit=not args.partial), full_audit=not args.partial)
        else:
            result = inspect_bootjar(args.jar, json.loads(Path(args.runtime).read_text(encoding='utf-8-sig')),
                                     inventory(args.inventory), json.loads(Path(args.artifact_map).read_text(encoding='utf-8-sig')) if args.artifact_map else None,
                                     graph_scope=json.loads(Path(args.graph_scope).read_text(encoding='utf-8-sig')) if args.graph_scope else None,
                                     boot_scope=json.loads(Path(args.bootjar_scope).read_text(encoding='utf-8-sig')) if args.bootjar_scope else None,
                                     graph_digest=sha_file(args.runtime), map_digest=sha_file(args.artifact_map) if args.artifact_map else None)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        if args.command == 'summary' and any(c['unresolved'] for c in result['configurations'].values()):
            return 1
        if args.command == 'bootjar' and result['verification_status'] != 'verified':
            return 1
        return 0
    except AuditInputError as error:
        print('N12 input rejected: ' + str(error))
        return 1
    except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile, RuntimeError):
        # Do not print exception text: it can contain absolute paths or raw diagnostics.
        print('N12 evidence validation failed; no success claim. Inspect inputs privately.')
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
