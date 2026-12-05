# Mühitlər: Test və Production

İki ayrı mühit eyni serverdə (`185.176.254.76`) iki müstəqil stack kimi işləyir. Köhnə AzTrip (`/opt/aztrip`) bunlardan asılı deyil və keçid gününə qədər toxunulmaz qalır.

| | Test | Production |
|---|---|---|
| Marketplace | `test.aztrip.online` | `aztrip.online` |
| Business | `testbusiness.aztrip.online` | `business.aztrip.online` |
| Admin | `testadmin.aztrip.online` | `admin.aztrip.online` |
| API | `testapi.aztrip.online` | `api.aztrip.online` |
| Qovluq | `/opt/aztrip-test` | `/opt/aztrip-prod` |
| API portu (yalnız 127.0.0.1) | 8211 | 8212 |
| Frontend faylları | `/var/www/aztrip/test/<app>` | `/var/www/aztrip/prod/<app>` |
| Verilənlər bazası | öz Postgres və Redis-i | öz Postgres və Redis-i |
| Nümunə şirkət və turlar | var (`SEED_SAMPLE_DATA=true`) | yoxdur |
| `AUTO_APPROVE` (moderasiyanı keç) | açıq | bağlı |
| Swagger (`/swagger-ui.html`) | açıq | bağlı |
| E-poçt göndərişi | söndürülüb | provayder qoşulandan sonra |
| Axtarış mühərrikləri | `noindex` | açıq |

Test və Prod arasında heç nə paylaşılmır: ayrı `.env` (ayrı JWT açarı və şifrələmə açarı), ayrı baza, ayrı fayl həcmi. Test-də olan token Prod-da keçmir. Business panelin Test versiyasında yuxarıda "Test mühiti" nişanı görünür.

## Branch və deploy axını

```
feature/* ──► develop ──► (push) Test-ə avtomatik deploy
                 │
                 └──► release ──► (push) Prod-a deploy (approval ilə)
```

- `main` köhnə canlı AzTrip-dir və bu axına qoşulmayıb. Keçid günü ayrıca qərar verilir.
- `develop`-a push: testlər keçir → jar → Test-ə deploy. `release`-ə push: eyni, Prod-a.
- Prod deploy-u GitHub-da `production` environment-ində "required reviewers" ilə təsdiqə bağlana bilər.
- Frontend repo-su eyni qaydadır (`.github/workflows/deploy.yml`); `scripts/deploy-web.sh` hər tətbiqi mühitə uyğun API ünvanı ilə build edib yeni buraxılış qovluğuna yükləyir, sonra `current` simvolik linkini bir addımda dəyişir.
- GitHub secrets (hər iki repo): `DEPLOY_HOST`, `DEPLOY_SSH_KEY` (yalnız deploy üçün ayrıca açar), `DEPLOY_KNOWN_HOSTS`.

## Əl ilə deploy

```sh
ADMIN_EMAIL=siz@example.com deploy/deploy.sh init test   # yalnız ilk dəfə: .env və gizli açarlar serverdə yaranır
deploy/deploy.sh backend test                            # build, image, restart, sağlamlıq yoxlaması, uğursuzdursa geri qaytarma
deploy/deploy.sh status test
deploy/deploy.sh rollback test                           # əvvəlki image-ə qayıt
scripts/deploy-web.sh test                               # frontend (frontend repo-sunda)
scripts/deploy-web.sh rollback test business
```

Gizli açarlar lokal maşında yaranır və birbaşa serverdəki `.env`-ə yazılır (`chmod 600`); heç yerdə çap olunmur və repo-ya düşmür. İlk super admin parolunu serverdə oxuyursunuz: `grep BOOTSTRAP /opt/aztrip-test/.env`.

## Nginx və sertifikat

`deploy/nginx/render.sh test|prod` bir mühitin bütün saytlarını (API və üç SPA) yaradır. İlk qurulum:

1. `deploy/nginx/aztrip-spa.conf` → `/etc/nginx/snippets/`. Şablon serverin mövcud qlobal qaydalarına arxalanır (Cloudflare real-IP, təhlükəsizlik başlıqları, `security-restrictions.conf`); Swagger və `/actuator/env` kimi yollar həmin snippet tərəfindən ictimai girişdən bağlanır.
2. Cloudflare-də dörd subdomen üçün DNS qeydi serverin IP-sinə (proxied).
3. Sertifikat alınmamışdan əvvəl nginx faylı yüklənmir, ona görə əvvəl yalnız 80-ci portlu müvəqqəti blok qoyulur. `certbot certonly --webroot -w /var/www/aztrip-acme --cert-name aztrip-test -d testapi.aztrip.online -d test.aztrip.online -d testbusiness.aztrip.online -d testadmin.aztrip.online`
4. `deploy/nginx/render.sh test > /etc/nginx/sites-available/aztrip-test.conf`, `sites-enabled`-ə link, `nginx -t && systemctl reload nginx`.

Prod üçün eyni addımlar yalnız **keçid günü** edilir, çünki `aztrip.online` və `api.aztrip.online` hazırda köhnə AzTrip-ə aiddir.

## Prod-un hazırkı vəziyyəti (keçid edilib)

2026-12-02-də köhnə AzTrip söndürüldü və silindi (konteynerlər, baza volumu, image-lər); yeni sistem onun yerinə keçdi.

| Ünvan | İndi nə verir |
|---|---|
| `aztrip.online` | Marketplace (`/api` eyni domendən Prod stack-ə) |
| `api.aztrip.online` | Prod API |
| `business.aztrip.online` | Business panel |
| `www.`, `admin.`, `app.aztrip.online` | `aztrip.online`-a yönləndirilir |

Nginx faylları: `deploy/nginx/prod-main.conf` və `prod-business.conf` (`render.sh prod` hazırda istifadə olunmur; Admin tətbiqi gələndə `admin.` bloku dəyişəcək).
Köhnənin ehtiyat nüsxəsi serverdə `/root/backups/aztrip-old-20261202` (baza dump-ı, `/opt/aztrip` arxivi, nginx faylları).
Prod-da hələ yoxdur: gündəlik baza yedəyi, e-poçt göndərişi, Admin paneli (`AUTO_APPROVE=false`), yayımlanmış hüquqi mətnlər.

Backend-in yeni workflow-u `.github/workflows/deploy-env.yml`-dir. Köhnə cədvəlli `deploy.yml` (main) GitHub-da **söndürülüb** (geri açmaq: `gh workflow enable 403812887 -R TheSarKhan/AzerTurBackend`).

**Diqqət:** frontend repo-sunda köhnə `main` deploy-u aktivdir və yalnız `main`-ə push olanda işləyir. `main`-ə yeni kod keçənə qədər ora push etməyin.

## Kəsilməsiz deploy (blue-green)

Hər stack-də bir kiçik `gateway` (nginx) və iki API yuvası var: `api-blue`, `api-green`. Yalnız gateway port açır (`127.0.0.1:8211` / `8212`), serverin nginx-i ona baxır.
Deploy: yeni versiya boş yuvada qalxır → sağlam olanda gateway ona yönəlir (`nginx -s reload`, işləyən sorğular tamamlanır) → köhnə yuva dayanır. Yeni versiya sağlam olmasa, heç nə dəyişmir.
Aktiv yuva `/opt/aztrip-<env>/active` faylındadır. `sudo` və ya host nginx dəyişikliyi tələb olunmur.
**Diqqət:** keçid zamanı köhnə və yeni versiya eyni bazada qısa müddət birlikdə işləyir, ona görə sxem dəyişikliyi geriyə uyğun olmalıdır.

## Verilənlər və təhlükəsizlik qaydaları

- Prod bazası yalnız Prod `.env`-dəki parolla açılır, port xaricə açıq deyil (yalnız `127.0.0.1`).
- Test-ə Prod məlumatı kopyalanmır. Lazım olarsa, müştəri adları və telefonlar anonimləşdirilməklə.
- Hər deploy əvvəlki image-i saxlayır (son 3), `deploy.sh rollback` ilə dərhal qayıdılır. Flyway miqrasiyaları irəliyə doğrudur: sxemi pozan dəyişiklik iki mərhələdə (əvvəl əlavə et, sonra köhnəni sil) edilməlidir ki, geri qaytarma mümkün qalsın.
- Prod baza yedəyi: gündəlik `pg_dump` (cron), son 14 gün. Bu hələ qurulmayıb, Prod qurulanda ilk iş olaraq edilir.
