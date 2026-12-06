#!/usr/bin/env python3
"""Fills the TEST environment with a believable working history on top of what is already there.

    deploy/seed/seed_demo.py            photos, team, customers, ~60 days of bookings, payments, refunds, expenses,
                                        marketplace bookings with commission, travel requests with offers
    deploy/seed/seed_demo.py --photos   photos only
    deploy/seed/seed_demo.py --force    add the history even if it already looks filled

Everything goes through the public and business HTTP API (real validation, real side effects such as notifications and
commissions); only the dates are moved back in time with SQL afterwards, because the API always stamps "now".
All names, phones and amounts are fictional. It refuses to run against anything but Test.

Needs SSH access by key (DEPLOY_HOST, default aztrip-deploy@185.176.254.76) and python3 with Pillow not required.
"""
import atexit, json, os, random, subprocess, sys, time, urllib.error, urllib.request, uuid
from datetime import date, datetime, timedelta, timezone

HOST = os.environ.get('DEPLOY_HOST', 'aztrip-deploy@185.176.254.76')
SSH = ['ssh', '-o', 'BatchMode=yes', *os.environ.get('DEPLOY_SSH_OPTS', '').split(), HOST]
ENV_DIR = '/opt/aztrip-test'
PORT = 18211
API = f'http://127.0.0.1:{PORT}/api/v1'
PHOTOS = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'photos')
rnd = random.Random(20261201)
TODAY = date.today()

if any(a in ('prod', 'production') for a in sys.argv[1:]):
    sys.exit('This seed is for Test only.')

# ----------------------------------------------------------------------------------------------------------- plumbing
def ssh(cmd, stdin=None):
    return subprocess.run([*SSH, cmd], input=stdin, text=True, capture_output=True, check=True).stdout.strip()

subprocess.run([*SSH[:-1], '-f', '-N', '-L', f'{PORT}:127.0.0.1:8211', HOST], check=True)
atexit.register(lambda: subprocess.run(['pkill', '-f', f'{PORT}:127.0.0.1:8211']))
time.sleep(1)

def sql(text):
    subprocess.run([*SSH, 'docker exec -i aztrip-test-postgres-1 psql -U aztrip -d aztrip -v ON_ERROR_STOP=1 -q'], input=text, text=True, check=True)

def query(text):
    return ssh(f'docker exec -i aztrip-test-postgres-1 psql -U aztrip -d aztrip -At -c "{text}"')

def call(method, path, body=None, token=None, raw=None, ctype='application/json', ok=(200, 201, 202, 204)):
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    headers = {'Content-Type': ctype} if data is not None else {}
    if token: headers['Authorization'] = 'Bearer ' + token
    for attempt in range(3):
        try:
            with urllib.request.urlopen(urllib.request.Request(API + path, data=data, method=method, headers=headers), timeout=60) as r:
                txt = r.read(); return r.status, (json.loads(txt) if txt else None)
        except urllib.error.HTTPError as e:
            txt = e.read()
            if e.code == 429 and attempt < 2:
                ssh('docker exec aztrip-test-redis-1 sh -c "redis-cli --scan --pattern \'rl:*\' | xargs -r redis-cli del" >/dev/null'); continue
            try: return e.code, json.loads(txt)
            except Exception: return e.code, None
    return 0, None

def must(res, what):
    st, body = res
    if not (200 <= st < 300):
        raise SystemExit(f'{what} failed: {st} {json.dumps(body, ensure_ascii=False)[:300]}')
    return body

def soft(res):
    st, body = res
    return body if 200 <= st < 300 else None

def iso(dt): return dt.astimezone(timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
def at(days_ago, hour=None):
    d = datetime.combine(TODAY - timedelta(days=days_ago), datetime.min.time(), tzinfo=timezone.utc)
    return d + timedelta(hours=hour if hour is not None else rnd.randint(8, 18), minutes=rnd.randint(0, 59))

# ----------------------------------------------------------------------------------------------------------- login
ssh('docker exec aztrip-test-redis-1 sh -c "redis-cli --scan --pattern \'rl:*\' | xargs -r redis-cli del" >/dev/null || true')
seed_pw = ssh(f"grep '^SEED_PASSWORD=' {ENV_DIR}/.env | cut -d= -f2")
OWNERS = {}
for i in range(1, 6):
    body = must(call('POST', '/business/auth/login', {'email': f'owner{i}@aztrip.example', 'password': seed_pw}), f'login owner{i}')
    OWNERS[i] = {'token': body['accessToken'], 'company': body['me']['company']['name'], 'companyId': body['me']['company']['id']}
print('signed in:', ', '.join(o['company'] for o in OWNERS.values()))

# ----------------------------------------------------------------------------------------------------------- photos
PHOTO_KEYS = [('Qəbələdə təbiət', 'qebele'), ('Quba, Qusar', 'quba'), ('Xınalıq', 'xinaliq'), ('Şəki xan', 'seki'), ('Lənkəran', 'lenkeran'), ('Naxçıvan', 'naxcivan'),
              ('İstanbul', 'istanbul'), ('Antalya', 'antalya'), ('Dubay', 'dubay'), ('Tbilisi', 'tbilisi'), ('Şarm', 'sharm')]
ALTS = {
    'qebele': ['Qəbələ dağ vadisi', 'Qəbələ payız meşəsi', 'Qəbələ gölü', 'Qəbələ meşə cığırı'],
    'quba': ['Quba dağları', 'Quba kəndi vadisi', 'Quba rayonu mənzərəsi', 'Quba dağ yolu'],
    'xinaliq': ['Xınalıq kəndi', 'Xınalıq ətrafı mənzərə', 'Xınalıq yolu', 'Xınalıq dağları'],
    'seki': ['Şəki xan sarayı', 'Xan sarayının naxışlı fasadı', 'Karvansaray həyəti', 'Karvansaray binası'],
    'lenkeran': ['Hirkan gölü', 'Hirkan çayı', 'Hirkan dumanlı vadi', 'Hirkan meşə yolu'],
    'naxcivan': ['Ordubad dağları', 'Naxçıvan mənzərəsi', 'Əshabi-Kəhf mağaraları', 'Əshabi-Kəhf qayaları'],
    'istanbul': ['Ayasofya', 'Sultanəhməd məscidi axşam', 'Sultanəhməd məscidi', 'Qalata qülləsi və bərə'],
    'antalya': ['Düden şəlaləsi', 'Kurort hovuzu', 'Antalya şəlaləsi', 'Kurort axşam'],
    'dubay': ['Dubay panoraması', 'Səhrada cip safari', 'Dubay Marina axşam', 'Dubay səhrası qürub'],
    'tbilisi': ['Tbilisi şəhər görünüşü', 'Nərikala qalası', 'Tbilisinin köhnə şəhəri', 'Batumi sahil xiyabanı'],
    'sharm': ['Şarm əl-Şeyx körpüsü', 'Qırmızı dəniz mərcan rifi', 'Naama Bay çimərliyi', 'Naama Bay sahili'],
}

def multipart(path, purpose):
    b = uuid.uuid4().hex
    with open(path, 'rb') as f: content = f.read()
    parts = [f'--{b}\r\nContent-Disposition: form-data; name="purpose"\r\n\r\n{purpose}\r\n'.encode(),
             f'--{b}\r\nContent-Disposition: form-data; name="file"; filename="{os.path.basename(path)}"\r\nContent-Type: image/jpeg\r\n\r\n'.encode(), content, f'\r\n--{b}--\r\n'.encode()]
    return b''.join(parts), f'multipart/form-data; boundary={b}'

TOURS = {}  # title -> {id, owner, slug}
for i, o in OWNERS.items():
    page = must(call('GET', '/business/tours?size=50', token=o['token']), 'tours')
    for t in page['items']: TOURS[t['title']] = {'id': t['id'], 'owner': i, 'slug': t.get('slug')}
done = 0
for title, t in TOURS.items():
    key = next((k for prefix, k in PHOTO_KEYS if title.startswith(prefix)), None)
    if not key: continue
    token = OWNERS[t['owner']]['token']
    detail = must(call('GET', f'/business/tours/{t["id"]}', token=token), 'tour')
    if detail.get('media'): continue
    media = []
    for n in range(1, 5):
        raw, ct = multipart(f'{PHOTOS}/{key}-{n}.jpg', 'TOUR_MEDIA')
        f = must(call('POST', '/business/files', token=token, raw=raw, ctype=ct), f'upload {key}-{n}')
        media.append({'fileId': f['id'], 'alt': ALTS[key][n - 1]})
    must(call('PUT', f'/business/tours/{t["id"]}/media', media, token), f'media {key}')
    done += 1
print(f'photos added to {done} tours')
if '--photos' in sys.argv: sys.exit(0)

def pay(owner, bid, amount, method, when, ref=None):
    return soft(call('POST', f'/business/bookings/{bid}/payments', {'amount': round(amount, 2), 'method': method, 'paidAt': iso(when), 'reference': ref}, OWNERS[owner]['token']))

METHODS = ['CASH', 'CASH', 'BANK_TRANSFER', 'CARD_POS']

VENDORS = {
    'HOTEL': ['Qafqaz Riverside Hotel', 'Şahdağ Hotel', 'Karvansaray Hotel', 'Lənkəran Resort', 'Duzdağ Otel'], 'FLIGHT': ['AZAL', 'Pegasus Airlines', 'Turkish Airlines', 'flydubai'],
    'TRANSFER': ['Bakı Transfer MMC', 'Qafqaz Avtobus', 'Yol Tur Nəqliyyat', 'VIP Taksi'], 'GUIDE': ['Bələdçi Rauf Əliyev', 'Bələdçi Səbinə Nəbiyeva', 'Bələdçi Anar Rzayev'],
    'VISA_INSURANCE': ['Ergo Sığorta', 'Paşa Sığorta', 'Viza mərkəzi'], 'ADVERTISING': ['Instagram reklamı', 'Google reklamı', 'Çap xidməti'], 'SALARY': ['Əmək haqqı'], 'RENT': ['Ofis icarəsi'], 'OTHER': ['Ofis ləvazimatları', 'Rabitə', 'Bank komissiyası']}
RANGE = {'HOTEL': (200, 900), 'FLIGHT': (250, 1100), 'TRANSFER': (80, 320), 'GUIDE': (40, 120), 'VISA_INSURANCE': (30, 140), 'ADVERTISING': (60, 220), 'SALARY': (1400, 1400), 'RENT': (500, 500), 'OTHER': (20, 90)}
WEIGHTS = ['HOTEL'] * 5 + ['FLIGHT'] * 3 + ['TRANSFER'] * 4 + ['GUIDE'] * 3 + ['VISA_INSURANCE'] * 2 + ['ADVERTISING'] * 3 + ['OTHER'] * 3
def expenses_for(i, n):
    made = 0
    for k in range(n):
        cat = rnd.choice(WEIGHTS); lo, hi = RANGE[cat]; day = rnd.randint(0, 58)
        body = {'category': cat, 'amount': round(rnd.uniform(lo, hi), 2), 'currency': 'USD' if cat == 'FLIGHT' and i in (2, 4, 5) else 'AZN', 'incurredOn': (TODAY - timedelta(days=day)).isoformat(), 'vendor': rnd.choice(VENDORS[cat]), 'description': None}
        made += bool(soft(call('POST', '/business/finance/expenses', body, OWNERS[i]['token'])))
    if i == 1:  # fixed monthly costs
        for months_ago in (0, 1):
            first = date(TODAY.year, TODAY.month, 1) - timedelta(days=30 * months_ago)
            for cat in ('SALARY', 'RENT'):
                made += bool(soft(call('POST', '/business/finance/expenses', {'category': cat, 'amount': RANGE[cat][0], 'currency': 'AZN', 'incurredOn': first.replace(day=min(5, 28)).isoformat(), 'vendor': VENDORS[cat][0]}, OWNERS[1]['token'])))
    print(f'expenses: {OWNERS[i]["company"]}: {made}')


# ----------------------------------------------------------------------------------------------------------- rebalance (existing history)
if '--rebalance' in sys.argv:
    sql("DELETE FROM expenses;")
    for i, n in {1: 22, 2: 8, 3: 7, 4: 7, 5: 6}.items():
        expenses_for(i, n)
    topped = 0
    for i, o in OWNERS.items():
        rows = must(call('GET', '/business/bookings?size=100', token=o['token']), 'bookings')['items']
        for row in rows:
            d = soft(call('GET', f'/business/bookings/{row["id"]}', token=o['token']))
            if not d or float(d['outstanding'] or 0) <= 0: continue
            when = at(rnd.randint(1, 25))
            if d['status'] == 'COMPLETED' and rnd.random() < .88:
                topped += bool(pay(i, d['id'], float(d['outstanding']), rnd.choice(METHODS), when))
            elif d['status'] == 'CONFIRMED' and float(d['paid'] or 0) == 0 and rnd.random() < .6:
                topped += bool(pay(i, d['id'], float(d['total']) * rnd.choice([.3, .4, .5]), rnd.choice(METHODS), when))
    print(f'payments added: {topped}')
    sys.exit(0)

# ----------------------------------------------------------------------------------------------------------- guard
c1 = OWNERS[1]
existing = int(query(f"select count(*) from customers where company_id = '{c1['companyId']}'") or 0)
if existing >= 25 and '--force' not in sys.argv:
    print(f'Qafqaz Tur already has {existing} customers: history looks filled (use --force to add more)'); sys.exit(0)

# ----------------------------------------------------------------------------------------------------------- team
roles = {r['code']: r['id'] for r in (lambda x: x if isinstance(x, list) else x['items'])(must(call('GET', '/business/roles', token=c1['token']), 'roles'))}
staff = [('orxan@aztrip.example', 'Orxan Babayev', 'SALES', 'Satış meneceri'), ('aynur@aztrip.example', 'Aynur Səfərova', 'OPERATOR', 'Operator')]
for email, name, role, title in staff:
    soft(call('POST', '/business/employees', {'email': email, 'fullName': name, 'roleId': roles[role], 'jobTitle': title}, c1['token']))
owner_hash = query("select password_hash from users where lower(email) = 'owner1@aztrip.example'")
for email, *_ in staff:
    sql(f"UPDATE users SET password_hash='{owner_hash}', status='ACTIVE', email_verified_at=now() WHERE lower(email)='{email}' AND user_type='BUSINESS'; "
        f"UPDATE company_members SET status='ACTIVE', joined_at=now() WHERE user_id IN (SELECT id FROM users WHERE lower(email)='{email}' AND user_type='BUSINESS');")
print('team: sales and operator staff added to Qafqaz Tur')

# ----------------------------------------------------------------------------------------------------------- people
MALE = ['Elnur', 'Rəşad', 'Kamran', 'Tural', 'Orxan', 'Samir', 'Vüsal', 'Emil', 'Nicat', 'Fərid', 'Anar', 'Rauf', 'Cavid', 'Ruslan', 'Elçin', 'Rövşən', 'Ilkin', 'Murad']
FEMALE = ['Aysel', 'Nigar', 'Səbinə', 'Leyla', 'Günel', 'Fidan', 'Aynur', 'Lalə', 'Nərmin', 'Ülviyyə', 'Xədicə', 'Səidə', 'Arzu', 'Könül', 'Zəhra', 'Sevinc', 'Aytən', 'Məryəm']
SUR = ['Əliyev', 'Məmmədov', 'Hüseynov', 'Quliyev', 'Hacıyev', 'Əhmədov', 'Rzayev', 'Babayev', 'Səfərov', 'Nəbiyev', 'Mikayılov', 'Ismayılov', 'Cəfərov', 'Abbasov', 'Sultanov', 'Vəliyev']
TRANSLIT = str.maketrans('əöüışçğİƏÖÜŞÇĞ', 'eouiscgIEOUSCG')

def person_list(n):
    out, seen = [], set()
    while len(out) < n:
        fem = rnd.random() < .5
        first = rnd.choice(FEMALE if fem else MALE); sur = rnd.choice(SUR) + ('a' if fem else '')
        if (first, sur) in seen: continue
        seen.add((first, sur))
        out.append((f'{first} {sur}', f'{first}.{sur}'.translate(TRANSLIT).lower() + '@example.com'))
    return out

PHONES = set()
def phone():
    while True:
        p = f'0{rnd.choice(["50", "51", "55", "70", "77", "99"])}{rnd.randint(1000000, 9999999)}'
        if p not in PHONES: PHONES.add(p); return p

SOURCES = ['PHONE', 'WHATSAPP', 'INSTAGRAM', 'OFFICE']
CUSTOMERS = {}  # owner -> [{id, name, phone, email}]
for i, count in {1: 30, 2: 10, 3: 9, 4: 9, 5: 8}.items():
    CUSTOMERS[i] = []
    for name, email in person_list(count):
        ph = phone()
        body = {'fullName': name, 'phone': ph, 'email': email if rnd.random() < .55 else None, 'source': rnd.choice(SOURCES), 'notes': None}
        c = soft(call('POST', '/business/customers?force=true', body, OWNERS[i]['token']))
        if c: CUSTOMERS[i].append({'id': c['id'], 'name': name, 'phone': ph, 'email': body['email']})
    print(f'customers: {OWNERS[i]["company"]}: {len(CUSTOMERS[i])}')

# ----------------------------------------------------------------------------------------------------------- bookings
BACKDATE = []   # (booking id, created datetime, confirmed?, completed datetime or None)
tour_info = {}
for title, t in TOURS.items():
    pub = soft(call('GET', f'/public/tours/{t["slug"]}')) if t.get('slug') else None
    if pub: tour_info[title] = {**t, 'pub': pub}

def adult_price(info):
    for d in info['pub']['departures']:
        for p in d['prices']:
            if p['passengerType'] == 'ADULT' and p['roomOptionId'] is None: return p['amount']
    return info['pub']['price']

CANCEL_REASONS = ['Müştəri tarixləri dəyişdi', 'Səyahətçi xəstələndi', 'Viza alınmadı', 'Müştəri başqa şirkəti seçdi']

def manual(owner, customer, title, adults, children, svc_start, days, unit, source, initial='CONFIRMED', departure=None, tour=None, note=None):
    body = {'source': source, 'customerId': customer['id'], 'adults': adults, 'children': children, 'infants': 0, 'internalNote': note, 'initialStatus': initial}
    if tour:
        body.update({'tourId': tour['pub']['id'], 'departureId': departure['id']})
    else:
        body.update({'serviceTitle': title, 'serviceDate': svc_start.isoformat(), 'serviceEndDate': (svc_start + timedelta(days=days - 1)).isoformat(), 'currency': 'AZN',
                     'items': [{'description': 'Böyük', 'quantity': adults, 'unitPrice': unit}] + ([{'description': 'Uşaq', 'quantity': children, 'unitPrice': round(unit * .7)}] if children else [])})
    r = soft(call('POST', '/business/bookings', body, OWNERS[owner]['token']))
    return r

def act(owner, bid, action, reason=None):
    return soft(call('POST', f'/business/bookings/{bid}/actions', {'action': action, 'reason': reason}, OWNERS[owner]['token']))

def history(owner, plan):
    """plan: counts of completed / upcoming / new / cancelled bookings for one company."""
    people = CUSTOMERS[owner]; infos = [v for v in tour_info.values() if v['owner'] == owner]
    if not infos: return
    made = 0
    for n in range(plan['completed']):
        info = rnd.choice(infos); cust = rnd.choice(people); created = rnd.randint(18, 58); start = TODAY - timedelta(days=created - rnd.randint(6, 12))
        adults = rnd.choice([1, 2, 2, 2, 3, 4]); children = rnd.choice([0, 0, 0, 1, 2]); unit = adult_price(info); days = info['pub']['durationDays']
        b = manual(owner, cust, info['pub']['title'], adults, children, start, days, unit, rnd.choice(SOURCES), note='Səyahət tamamlandı')
        if not b: continue
        bid = b['id']; total = float(b.get('total') or unit * adults)
        when = at(created)
        pay(owner, bid, total * .5, rnd.choice(METHODS), when)
        if rnd.random() < .9: pay(owner, bid, total * .5, rnd.choice(METHODS), at(max(created - rnd.randint(2, 8), 1)))
        act(owner, bid, 'COMPLETE'); BACKDATE.append((bid, when, start + timedelta(days=days)))
        made += 1
    for n in range(plan['upcoming']):
        info = rnd.choice(infos); cust = rnd.choice(people); dep = rnd.choice([d for d in info['pub']['departures'] if d['available'] >= 2] or [None])
        if not dep: continue
        adults = rnd.choice([1, 2, 2, 3]); created = rnd.randint(0, 24)
        b = manual(owner, cust, None, adults, rnd.choice([0, 0, 1]), None, 0, 0, rnd.choice(SOURCES), tour=info, departure=dep)
        if not b: continue
        bid = b['id']; total = float(b.get('total') or 0); r = rnd.random(); when = at(created)
        if total and r < .4: pay(owner, bid, total, rnd.choice(METHODS), when)
        elif total and r < .85: pay(owner, bid, total * rnd.choice([.3, .4, .5]), rnd.choice(METHODS), when)
        BACKDATE.append((bid, when, None)); made += 1
    for n in range(plan['new']):
        info = rnd.choice(infos); cust = rnd.choice(people); dep = rnd.choice([d for d in info['pub']['departures'] if d['available'] >= 2] or [None])
        if not dep: continue
        b = manual(owner, cust, None, rnd.choice([2, 3]), 0, None, 0, 0, rnd.choice(SOURCES), initial='NEW', tour=info, departure=dep)
        if b: BACKDATE.append((b['id'], at(rnd.randint(0, 3)), None)); made += 1
    for n in range(plan['cancelled']):
        info = rnd.choice(infos); cust = rnd.choice(people); created = rnd.randint(10, 40); start = TODAY + timedelta(days=rnd.randint(10, 30))
        unit = adult_price(info); adults = rnd.choice([2, 3])
        b = manual(owner, cust, info['pub']['title'], adults, 0, start, info['pub']['durationDays'], unit, rnd.choice(SOURCES))
        if not b: continue
        bid = b['id']; total = float(b.get('total') or unit * adults); when = at(created)
        deposit = total * .4
        pay(owner, bid, deposit, rnd.choice(METHODS), when) if n % 4 != 3 else None
        act(owner, bid, 'CANCEL', rnd.choice(CANCEL_REASONS))
        if n % 4 != 3:
            ref = soft(call('POST', f'/business/bookings/{bid}/refunds', {'amount': round(deposit, 2), 'reason': 'Ləğv: ödənilmiş avans geri qaytarılır'}, OWNERS[owner]['token']))
            pending = (ref or {}).get('refunds') or []
            if pending and n % 4 != 2:  # one in four stays pending so the refund queue is not empty
                soft(call('POST', f'/business/bookings/{bid}/refunds/{pending[-1]["id"]}/complete', {'method': 'BANK_TRANSFER', 'refundedAt': iso(at(max(created - 3, 0)))}, OWNERS[owner]['token']))
        BACKDATE.append((bid, when, None)); made += 1
    print(f'bookings: {OWNERS[owner]["company"]}: {made}')

history(1, {'completed': 16, 'upcoming': 12, 'new': 5, 'cancelled': 4})
history(2, {'completed': 4, 'upcoming': 4, 'new': 1, 'cancelled': 1})
history(3, {'completed': 4, 'upcoming': 4, 'new': 1, 'cancelled': 1})
history(4, {'completed': 3, 'upcoming': 3, 'new': 1, 'cancelled': 1})
history(5, {'completed': 3, 'upcoming': 2, 'new': 1, 'cancelled': 0})

# ----------------------------------------------------------------------------------------------------------- marketplace bookings (these carry commission)
market = 0
# booking needs a signed-in customer
shopper = soft(call('POST', '/auth/register', {'email': f'seed.musteri{TODAY:%m%d}@example.com', 'password': seed_pw, 'fullName': 'Seed Müştəri'}))
shopper = shopper or must(call('POST', '/auth/login', {'email': f'seed.musteri{TODAY:%m%d}@example.com', 'password': seed_pw}), 'seed customer')
for n in range(14):
    info = rnd.choice(list(tour_info.values())); person = person_list(1)[0]
    deps = [d for d in info['pub']['departures'] if d['available'] >= 3]
    if not deps: continue
    adults = rnd.choice([1, 2, 2, 3]); created = rnd.randint(0, 50)
    body = {'tourId': info['pub']['id'], 'departureId': rnd.choice(deps)['id'], 'adults': adults, 'children': rnd.choice([0, 0, 1]), 'infants': 0,
            'contact': {'name': person[0], 'phone': phone(), 'email': person[1]},
            'travelers': [{'fullName': person[0], 'passengerType': 'ADULT', 'lead': True}], 'note': rnd.choice([None, None, 'Mərkəzə yaxın yerləşmə istərdik', 'Uşaq üçün əlavə yer lazımdır']), 'acceptTerms': True}
    r = soft(call('POST', '/public/bookings', body, shopper['accessToken']))
    if not r: continue
    bid = query(f"select id from bookings where code = '{r['code']}'")
    owner = info['owner']; when = at(created)
    state = n % 7
    if state in (1, 2, 3, 4): act(owner, bid, 'CONFIRM')
    if state in (2, 3): pay(owner, bid, float(r['total']) * rnd.choice([.3, .5, 1]), rnd.choice(METHODS), when)
    if state in (3, 4) and created > 12: act(owner, bid, 'COMPLETE')
    if state == 6: act(owner, bid, 'REJECT', 'Seçilən tarixdə yer qalmayıb')
    BACKDATE.append((bid, when, None)); market += 1
print(f'marketplace bookings: {market}')

# ----------------------------------------------------------------------------------------------------------- expenses
for i, n in {1: 22, 2: 8, 3: 7, 4: 7, 5: 6}.items():
    expenses_for(i, n)

# ----------------------------------------------------------------------------------------------------------- travel requests with offers
cats = {c['code']: c['id'] for c in must(call('GET', '/public/reference/categories'), 'categories')}
REQUESTS = [
    ('INTERNATIONAL_TOUR', 'İstanbul', 'Ailə ilə 5 gecəlik şəhər turu', 1400, 2, 2), ('HOTEL', 'Dubay', '5 ulduzlu otel, 7 gecə', 2200, 2, 0),
    ('FLIGHT', 'Roma', 'Bakıdan Romaya gediş-dönüş', 900, 1, 0), ('CUSTOM_TOUR', 'Qəbələ', 'Dostlarla həftəsonu, 8 nəfər', 1200, 8, 0), ('VISA', 'Almaniya', 'Turist vizası', 300, 1, 0)]
created_requests = []
for k, (cat, dest, notes, budget, adults, children) in enumerate(REQUESTS):
    person = person_list(1)[0]
    r = soft(call('POST', '/public/travel-requests', {'categoryId': cats[cat], 'destinationText': dest, 'originText': 'Bakı', 'dateFrom': (TODAY + timedelta(days=30 + k * 9)).isoformat(), 'dateTo': (TODAY + timedelta(days=36 + k * 9)).isoformat(),
                                                    'flexibleDays': 3, 'adults': adults, 'children': children, 'budgetMax': budget, 'currency': 'AZN', 'notes': notes, 'contactName': person[0], 'contactPhone': phone(), 'contactEmail': person[1], 'consentShare': True}, shopper['accessToken']))
    if r: created_requests.append((r['code'], r['accessToken'], dest))
offered = 0
for idx, (code, token, dest) in enumerate(created_requests[:3]):
    rid = query(f"select id from travel_requests where code = '{code}'")
    for owner in rnd.sample(list(OWNERS), 3):
        o = soft(call('PUT', f'/business/requests/{rid}/offer', {'title': f'{dest}: {rnd.choice(["Rahat paket", "Geniş proqram", "Sərfəli variant"])}', 'description': 'Transfer, yerləşmə və müşayiət daxildir.', 'price': rnd.choice([980, 1150, 1290, 1480, 1720]),
                                                               'currency': 'AZN', 'hotelName': rnd.choice(['Sultan Palace', 'City Inn', 'Marina Stay']), 'nights': rnd.choice([4, 5, 7]), 'inclusions': 'Uçuş, otel, transfer, ekskursiya', 'validUntil': (TODAY + timedelta(days=10)).isoformat()}, OWNERS[owner]['token']))
        offered += bool(o)
if created_requests:
    code, token, _ = created_requests[0]
    view = soft(call('GET', f'/public/travel-requests/{token}', None, shopper['accessToken']))
    if view and view['offers']:
        soft(call('POST', f'/public/travel-requests/{token}/offers/{view["offers"][0]["id"]}/select', None, shopper['accessToken']))
print(f'travel requests: {len(created_requests)} with {offered} offers (one offer selected)')

# ----------------------------------------------------------------------------------------------------------- move history back in time
lines = []
for bid, created, completed in BACKDATE:
    ts = iso(created)
    lines.append(f"UPDATE bookings SET created_at='{ts}', updated_at='{ts}', confirmed_at=CASE WHEN confirmed_at IS NOT NULL THEN LEAST('{ts}'::timestamptz + interval '3 hours', now()) END, "
                 f"completed_at=CASE WHEN completed_at IS NOT NULL THEN '{iso(datetime.combine(completed, datetime.min.time(), tzinfo=timezone.utc) + timedelta(hours=18)) if completed else ts}'::timestamptz END WHERE id='{bid}';")
    lines.append(f"UPDATE booking_events SET created_at=LEAST('{ts}'::timestamptz + (random() * interval '10 hours'), now() - interval '5 minutes') WHERE booking_id='{bid}';")
lines.append("""WITH recent AS (SELECT id, row_number() OVER (ORDER BY created_at DESC) rn FROM bookings WHERE created_at > now() - interval '40 hours')
UPDATE bookings b SET created_at = now() - (r.rn * interval '7 hours') - random() * interval '3 hours', updated_at = now() - (r.rn * interval '7 hours') FROM recent r WHERE b.id = r.id AND r.rn > 3;
UPDATE booking_events e SET created_at = b.created_at + random() * interval '2 hours' FROM bookings b WHERE e.booking_id = b.id AND e.created_at > b.created_at + interval '1 day';""")
lines.append("UPDATE customers c SET created_at = LEAST(c.created_at, COALESCE((SELECT min(b.created_at) FROM bookings b WHERE b.customer_id = c.id), c.created_at) - interval '1 day') WHERE true;")
sql('\n'.join(lines))
print(f'history dated across the last 60 days ({len(BACKDATE)} bookings)')
