#!/usr/bin/env python3
"""Gives the commission pages something to show on TEST: completes a few confirmed marketplace bookings (commission becomes
"accrued"), then, as platform admin, generates a settlement per company, issues it and records a payment on some of them.

    ADMIN_EMAIL=... ADMIN_PASSWORD=... deploy/seed/seed_commissions.py
"""
import atexit, json, os, subprocess, sys, time, urllib.error, urllib.request
from datetime import date, timedelta

HOST = os.environ.get('DEPLOY_HOST', 'aztrip-deploy@185.176.254.76')
SSH = ['ssh', '-o', 'BatchMode=yes', *os.environ.get('DEPLOY_SSH_OPTS', '').split(), HOST]
subprocess.run([*SSH[:-1], '-f', '-N', '-L', '18211:127.0.0.1:8211', HOST], check=True)
atexit.register(lambda: subprocess.run(['pkill', '-f', '18211:127.0.0.1:8211']))
time.sleep(1)
API = 'http://127.0.0.1:18211/api/v1'

def call(method, path, body=None, token=None):
    r = urllib.request.Request(API + path, data=json.dumps(body).encode() if body is not None else None, method=method,
                               headers={'Content-Type': 'application/json', **({'Authorization': 'Bearer ' + token} if token else {})})
    try:
        with urllib.request.urlopen(r, timeout=60) as x: return x.status, json.loads(x.read() or b'null')
    except urllib.error.HTTPError as e:
        try: return e.code, json.loads(e.read())
        except Exception: return e.code, None

def ssh(cmd): return subprocess.run([*SSH, cmd], capture_output=True, text=True, check=True).stdout.strip()

pw = ssh("grep '^SEED_PASSWORD=' /opt/aztrip-test/.env | cut -d= -f2")
admin = call('POST', '/admin/auth/login', {'email': os.environ['ADMIN_EMAIL'], 'password': os.environ['ADMIN_PASSWORD']})[1]['accessToken']
today = date.today()
companies = {}
for i in range(1, 6):
    me = call('POST', '/business/auth/login', {'email': f'owner{i}@aztrip.example', 'password': pw})[1]
    token = me['accessToken']; cid = me['me']['company']['id']
    rows = call('GET', '/business/bookings?source=MARKETPLACE&status=CONFIRMED&size=50', token=token)[1]['items']
    done = 0
    for row in rows[: max(2, len(rows) // 2)]:
        st, _ = call('POST', f'/business/bookings/{row["id"]}/actions', {'action': 'COMPLETE'}, token)
        done += st == 200
    companies[i] = cid
    print(f'owner{i}: completed {done} marketplace bookings')

for i, cid in list(companies.items())[:4]:
    st, s = call('POST', '/admin/settlements/generate', {'periodStart': (today - timedelta(days=90)).isoformat(), 'periodEnd': today.isoformat(), 'companyId': cid}, admin)
    created = s if isinstance(s, list) else ([s] if s else [])
    print(f'settlement company {i}: {st} ({len(created)})')
    for x in created:
        sid = (x.get('settlement') or x).get('id')
        if not sid: continue
        call('POST', f'/admin/settlements/{sid}/issue', token=admin)
        if i in (1, 2):
            total = float((x.get('settlement') or x).get('total') or 0)
            st, _ = call('POST', f'/admin/settlements/{sid}/payments', {'amount': round(total * (1 if i == 2 else .5), 2), 'method': 'BANK_TRANSFER', 'paidAt': (today - timedelta(days=2)).isoformat() + 'T10:00:00Z', 'reference': 'Bank köçürməsi'}, admin)
            print(f'  payment on {sid[:8]}: {st}')
