#!/usr/bin/env python3
"""Publishes the legal pages and the FAQ from docs/legal through the admin API.

    ADMIN_EMAIL=... ADMIN_PASSWORD=... deploy/seed/seed_content.py [test|prod]

The texts are drafts of the platform's real behaviour (request-based booking, payment directly to the company, data sharing rules).
Have a lawyer review them before they are published on Production; on Test they can be used as they are.
"""
import atexit, json, os, subprocess, sys, time, urllib.error, urllib.request

env = sys.argv[1] if len(sys.argv) > 1 else 'test'
if env not in ('test', 'prod'): sys.exit('usage: seed_content.py [test|prod]')
HOST = os.environ.get('DEPLOY_HOST', 'aztrip-deploy@185.176.254.76')
PORT, REMOTE = (18211, 8211) if env == 'test' else (18212, 8212)
LEGAL = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'docs', 'legal')
subprocess.run(['ssh', '-o', 'BatchMode=yes', *os.environ.get('DEPLOY_SSH_OPTS', '').split(), '-f', '-N', '-L', f'{PORT}:127.0.0.1:{REMOTE}', HOST], check=True)
atexit.register(lambda: subprocess.run(['pkill', '-f', f'{PORT}:127.0.0.1:{REMOTE}']))
time.sleep(1)
API = f'http://127.0.0.1:{PORT}/api/v1'

def call(method, path, body=None, token=None):
    r = urllib.request.Request(API + path, data=json.dumps(body).encode() if body is not None else None, method=method,
                               headers={'Content-Type': 'application/json', **({'Authorization': 'Bearer ' + token} if token else {})})
    try:
        with urllib.request.urlopen(r, timeout=30) as x: return x.status, json.loads(x.read() or b'null')
    except urllib.error.HTTPError as e:
        try: return e.code, json.loads(e.read())
        except Exception: return e.code, None

st, auth = call('POST', '/admin/auth/login', {'email': os.environ['ADMIN_EMAIL'], 'password': os.environ['ADMIN_PASSWORD']})
if st != 200: sys.exit(f'admin login failed: {st}')
token = auth['accessToken']
TITLES = {'terms': 'İstifadə şərtləri', 'privacy': 'Məxfilik siyasəti', 'cancellation': 'Ləğv və geri qaytarma'}
st, pages = call('GET', '/admin/content/pages', token=token)
pages = pages if isinstance(pages, list) else (pages or {}).get('items', [])
for slug, title in TITLES.items():
    body = open(os.path.join(LEGAL, f'{slug}.md'), encoding='utf-8').read().strip()
    payload = {'kind': 'LEGAL', 'slug': slug, 'locale': 'az', 'title': title, 'body': body, 'position': list(TITLES).index(slug), 'published': True}
    existing = next((p for p in pages if p['kind'] == 'LEGAL' and p['slug'] == slug), None)
    st, _ = call('PUT', f'/admin/content/pages/{existing["id"]}', payload, token) if existing else call('POST', '/admin/content/pages', payload, token)
    print(f'legal page {slug}: {st}')

existing = {x['question']: x for x in (call('GET', '/public/content/faq')[1] or [])}
for item in json.load(open(os.path.join(LEGAL, 'faq.json'), encoding='utf-8')):
    payload = {**item, 'locale': 'az', 'published': True}
    old = existing.get(item['question'])
    if old and old['answer'] == item['answer']:
        continue
    st, _ = call('PUT', f'/admin/content/faq/{old["id"]}', payload, token) if old else call('POST', '/admin/content/faq', payload, token)
    print('faq:', 'updated' if old else 'added', st, item['question'][:40])
