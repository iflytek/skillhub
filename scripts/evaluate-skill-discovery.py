#!/usr/bin/env python3
"""Replay frozen task judgments against one isolated SkillHub registry. See the v1 fixture README."""

import argparse
import csv
import hashlib
import io
import json
import math
import os
import sys
import time
from collections import Counter
from pathlib import Path
from statistics import mean
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


DIRECTIONS = {f'{q}->{t}' for q in ('en', 'zh') for t in ('en', 'zh')}
TOPICS = {'office', 'translation', 'pdf', 'data', 'development', 'communication'}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read_fixture(manifest, root, name):
    entry = manifest['files'][name]
    raw = (root / entry['name']).read_bytes()
    require(hashlib.sha256(raw).hexdigest() == entry['sha256'], f'{name} checksum mismatch')
    return raw.decode('utf-8')


def read_table(manifest, root, name):
    return list(csv.DictReader(io.StringIO(read_fixture(manifest, root, name)), delimiter='\t'))


def coordinate(item):
    return f"{item['namespace']}/{item['slug']}"


def eligible(row, manifest):
    visible = row['visibility'] == 'PUBLIC' or (
        row['visibility'] == 'NAMESPACE_ONLY' and row['namespace'] in manifest['memberNamespaces'])
    return (visible and manifest['source'] in ('all', row['source'])
            and manifest['namespace'] in (None, row['namespace']))


def dataset(path):
    manifest = json.loads(path.read_text(encoding='utf-8'))
    require(manifest['source'] in {'all', 'platform', 'github'}, 'invalid source')
    manifest['prompt'] = read_fixture(manifest, path.parent, 'prompt')
    raw = read_table(manifest, path.parent, 'catalog')
    catalog = {coordinate(row): row for row in raw}
    require(len(catalog) == len(raw) and catalog, 'missing or duplicate catalog coordinates')
    splits = {name: read_table(manifest, path.parent, name) for name in ('holdout', 'development')}
    seen_ids, seen_tasks = set(), set()
    for rows in splits.values():
        for row in rows:
            key, task = row['id'], row['task'].strip()
            require(key and key not in seen_ids and task not in seen_tasks and 1 <= len(task) <= 1000,
                    f'{key}: duplicate or invalid case')
            seen_ids.add(key)
            seen_tasks.add(task)
            gold = row['acceptable'].split()
            kind = row['kind']
            require(kind in {'positive', 'ambiguous', 'none'} and row['queryLanguage'] in {'en', 'zh'},
                    f'{key}: invalid kind or language')
            require(len(set(gold)) == len(gold) and (kind == 'none') == (not gold), f'{key}: invalid labels')
            require(kind != 'ambiguous' or len(gold) >= 2, f'{key}: ambiguity requires multiple labels')
            for label in gold:
                require(label in catalog and eligible(catalog[label], manifest), f'{key}: ineligible {label}')
                if kind == 'positive':
                    require(catalog[label]['language'] == row['targetLanguage'], f'{key}: wrong target language')
            row['gold'] = set(gold)
            row['direction'] = f"{row['queryLanguage']}->{row['targetLanguage']}"
    positives = [row for row in splits['holdout'] if row['kind'] == 'positive']
    require(Counter(row['direction'] for row in positives) == {d: 10 for d in DIRECTIONS},
            'holdout requires ten positives per direction')
    require(TOPICS <= {row['topic'] for row in positives}, 'missing holdout topic')
    require(len(splits['holdout']) == 48 and {r['kind'] for r in splits['holdout']} == {'positive', 'ambiguous', 'none'},
            'expected eight negative or ambiguous cases')
    require({'none', 'positive'} <= {r['kind'] for r in splits['development']}, 'development needs positives and negatives')
    return manifest, catalog, splits


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class DiscoveryUnavailable(ValueError):
    def __init__(self, elapsed_ms):
        super().__init__('discovery returned HTTP 503')
        self.elapsed_ms = elapsed_ms


class Registry:
    def __init__(self, url, token):
        target = urlsplit(url)
        local = target.hostname in {'localhost', '127.0.0.1', '::1'}
        require(target.hostname and not (target.username or target.password or target.query or target.fragment)
                and (target.scheme == 'https' or (local and target.scheme == 'http')), 'expected HTTPS or loopback registry')
        self.url, self.token = url.rstrip('/'), token
        self.opener = build_opener(NoRedirect())
        self.next_request = 0

    def request(self, path, *, params=None, payload=None):
        url = self.url + path + ('?' + urlencode(params) if params else '')
        headers = {'Authorization': 'Bearer ' + self.token, 'Accept': 'application/json'}
        body = None
        if payload is not None:
            body = json.dumps(payload).encode()
            headers['Content-Type'] = 'application/json'
        # The search bucket permits 60 authenticated requests per minute.
        time.sleep(max(0, self.next_request - time.monotonic()))
        start = time.monotonic()
        self.next_request = start + 1.05
        try:
            with self.opener.open(Request(url, body, headers), timeout=30) as response:
                envelope = json.load(response)
        except HTTPError as err:
            if path == '/api/v1/skills/discover' and err.code == 503:
                raise DiscoveryUnavailable((time.monotonic() - start) * 1000) from None
            raise ValueError(f'{path}: HTTP {err.code}') from None
        except (URLError, TimeoutError) as err:
            raise ValueError(f'{path}: {type(err).__name__}') from None
        require(envelope['code'] == 0 and isinstance(envelope['data'], dict), f'{path}: invalid success envelope')
        return envelope['data'], (time.monotonic() - start) * 1000


def check_snapshot(client, manifest, catalog):
    principal, _ = client.request('/api/cli/v1/auth/whoami')
    require(principal['handle'] == manifest['principal'], 'principal mismatch')
    expected = {key: row for key, row in catalog.items() if eligible(row, manifest)}
    received = set()
    page = 0
    while True:
        data, _ = client.request('/api/web/skills', params={**filters(manifest), 'page': page, 'size': 20})
        require(data['total'] == len(expected) and data['page'] == page, 'catalog size or page mismatch')
        for item in data['items']:
            key = coordinate(item)
            require(key in expected and key not in received, f'unexpected catalog coordinate {key}')
            row = expected[key]
            require(item['publishedVersion']['version'] == row['latestVersion'] and
                    all(item[field] == row[field] for field in ('displayName', 'summary', 'visibility')) and
                    item['source'].lower() == row['source'], f'catalog metadata mismatch at {key}')
            received.add(key)
        if len(received) == len(expected):
            return
        require(data['items'], 'catalog enumeration ended early')
        page += 1


def filters(manifest):
    result = {'source': manifest['source']}
    if manifest['namespace'] is not None:
        result['namespace'] = manifest['namespace']
    return result


def load_trace(path, manifest, cases):
    trace = json.loads(path.read_text(encoding='utf-8'))
    for field in ('snapshot', 'principal', 'source', 'namespace'):
        require(trace[field] == manifest[field], f'DSH trace {field} mismatch')
    require(trace['source'] == 'all' and trace['namespace'] is None, 'existing DSH search only supports all sources and namespaces')
    require(trace['modelRevision'] and trace['prompt'] == manifest['prompt'], 'missing model revision or frozen prompt mismatch')
    require(trace['caseFileSha256'] == manifest['files'][cases[0]]['sha256'], 'DSH trace case digest mismatch')
    require(set(trace['turns']) == {row['id'] for row in cases[1]}, 'DSH trace cases mismatch')
    for turn in trace['turns'].values():
        require(isinstance(turn['queries'], list) and all(isinstance(q, str) and len(q.encode('utf-16-le')) <= 2000
                for q in turn['queries']), 'invalid search calls')
        require(math.isfinite(turn['elapsedMs']) and turn['elapsedMs'] >= 0, 'invalid recorded turn duration')
    return trace


def run_case(client, manifest, catalog, row, mode, turn):
    queries = turn['queries'] if turn is not None else [row['task']]
    first_seen, calls, elapsed = {}, [], 0.0
    for query in queries:
        status = 200
        if mode == 'discover':
            try:
                data, ms = client.request('/api/v1/skills/discover', payload={**filters(manifest), 'task': query,
                                          'locale': row['queryLanguage'], 'limit': 10})
            except DiscoveryUnavailable as error:
                data, ms, status = {'items': []}, error.elapsed_ms, 503
        elif mode == 'lexical':
            data, ms = client.request('/api/web/skills', params={**filters(manifest), 'q': query,
                                      'sort': 'relevance', 'page': 0, 'size': 10})
        else:
            data, ms = client.request('/api/cli/v1/skills/search', params={'q': query.strip(), 'limit': 20})
        elapsed += ms
        items = data['items']
        require(isinstance(items, list) and len(items) <= (20 if mode == 'dsh' else 10), 'invalid candidate list')
        coords = []
        for rank, item in enumerate(items, 1):
            key = coordinate(item)
            require(key in catalog and eligible(catalog[key], manifest), f"{row['id']}: ineligible result {key}")
            version = item['publishedVersion']['version'] if mode == 'lexical' else item['latestVersion']
            require(version == catalog[key]['latestVersion'], f"{row['id']}: stale result {key}")
            if mode == 'discover':
                require(item['rank'] == rank and item['fitReason'] and item['source'] == catalog[key]['source'] and
                        item['matchType'] in {'lexical', 'exact', 'hybrid', 'semantic'}, 'invalid discovery item')
            require(key not in coords, 'duplicate candidate within a response')
            coords.append(key)
            first_seen.setdefault(key, version)
        calls.append({'coordinates': [f'{key}@{first_seen[key]}' for key in coords], 'ms': round(ms, 2)})
        if mode == 'discover':
            calls[-1]['status'] = status
    keys = list(first_seen)
    gold = row['gold']
    result = {'id': row['id'], 'kind': row['kind'], 'direction': row['direction'], 'calls': calls,
              'coordinates': [f'{k}@{v}' for k, v in first_seen.items()], 'requestMs': elapsed}
    if turn is not None:
        result['recordedTurnMs'] = turn['elapsedMs']
    if row['kind'] == 'positive':
        for k in (5, 10):
            hits = gold.intersection(keys[:k])
            result[f'recall@{k}'] = len(hits) / len(gold)
        result['hit@5'] = bool(gold.intersection(keys[:5]))
    if row['kind'] == 'ambiguous':
        result['multiplePlausible'] = len(gold.intersection(keys)) >= 2
    return result


def latencies(values):
    ordered = sorted(values)
    return {f'p{p}': round(ordered[math.ceil(len(ordered) * p / 100) - 1], 2) for p in (50, 95)}


def summarize(results):
    groups = {}
    for direction in sorted(DIRECTIONS):
        rows = [r for r in results if r['kind'] == 'positive' and r['direction'] == direction]
        if rows:
            groups[direction] = {'n': len(rows), 'hits@5': sum(r['hit@5'] for r in rows),
                                 **{m: mean(r[m] for r in rows) for m in ('hit@5', 'recall@5', 'recall@10')}}
    unavailable = sum(any(call.get('status') == 503 for call in r['calls']) for r in results)
    return {'directions': groups, 'empty': sum(not r['coordinates'] for r in results) - unavailable,
            'unavailable': unavailable,
            'negativeFalsePositives': sum(bool(r['coordinates']) for r in results if r['kind'] == 'none'),
            'ambiguousMisses': sum(not r['multiplePlausible'] for r in results if r['kind'] == 'ambiguous'),
            'requests': sum(len(r['calls']) for r in results), 'requestMs': latencies(r['requestMs'] for r in results)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dataset', required=True, type=Path)
    parser.add_argument('--base-url')
    parser.add_argument('--mode', choices=['lexical', 'dsh', 'discover'], default='discover')
    parser.add_argument('--split', choices=['holdout', 'development'], default='holdout')
    parser.add_argument('--trace', type=Path, help='Fixed-model DSH keyword invocation capture')
    parser.add_argument('--generation', default=os.getenv('DISCOVERY_GENERATION'), help='Deployed discovery model/index generation')
    parser.add_argument('--validate-only', action='store_true', help='Check frozen inputs offline')
    args = parser.parse_args()
    manifest, catalog, splits = dataset(args.dataset)
    rows = splits[args.split]
    trace = load_trace(args.trace, manifest, (args.split, rows)) if args.trace else None
    if args.validate_only:
        print(json.dumps({'snapshot': manifest['snapshot'], 'catalog': len(catalog), 'labelStatus': manifest['labelStatus'],
                          'cases': {key: len(val) for key, val in splits.items()}}))
        return 0
    if args.split == 'holdout':
        require(manifest['labelStatus'] == 'model-reviewed' and manifest.get('labelModel'),
                'freeze model relevance judgments before measuring holdout rankings')
    token = os.getenv('SKILLHUB_TOKEN')
    require(args.base_url and token, '--base-url and SKILLHUB_TOKEN are required')
    require(args.mode != 'dsh' or trace is not None, 'DSH baseline requires --trace')
    require(args.mode != 'discover' or args.generation, 'set DISCOVERY_GENERATION to the deployed generation (lexical for lexical discovery)')
    client = Registry(args.base_url, token)
    check_snapshot(client, manifest, catalog)
    results = [run_case(client, manifest, catalog, row, args.mode,
                        trace['turns'][row['id']] if args.mode == 'dsh' else None) for row in rows]
    summary = summarize(results)
    report = {'snapshot': manifest['snapshot'], 'digests': manifest['files'], 'catalogSize': len(catalog),
              'labelStatus': manifest['labelStatus'],
              'principal': manifest['principal'], **filters(manifest), 'mode': args.mode, 'split': args.split,
              'generation': args.generation if args.mode == 'discover' else None, 'concurrency': 1,
              'summary': summary, 'results': results}
    if args.mode == 'dsh':
        report['modelRevision'] = trace['modelRevision']
        report['traceSha256'] = hashlib.sha256(args.trace.read_bytes()).hexdigest()
        summary['recordedTurnMs'] = latencies(r['recordedTurnMs'] for r in results)
    if args.mode == 'discover' and args.split == 'holdout':
        report['qualityGatePassed'] = (not summary['unavailable'] and
                                       all(g['hits@5'] >= 8 for g in summary['directions'].values()) and
                                       not summary['negativeFalsePositives'] and not summary['ambiguousMisses'])
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report.get('qualityGatePassed', True) and not summary['unavailable'] else 1


if __name__ == '__main__':
    try:
        sys.exit(main())
    except (ValueError, KeyError, TypeError, OSError) as error:
        sys.exit(f'evaluation failed: {error}')
