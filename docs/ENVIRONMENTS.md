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

## Keçid günü (köhnədən yeniyə)

1. Prod stack artıq qurulub, `release` deploy olunub, `127.0.0.1:8212` sağlamdır, baza boşdur və bootstrap admin yaranıb.
2. Köhnə nginx faylları (`aztrip.online.conf`: aztrip, www, api, operator, admin) yedəklənib kənara çıxarılır; `render.sh prod` çıxışı qoşulur; sertifikat alınır.
3. Cloudflare DNS dəyişmir (eyni IP), yalnız nginx hansı stack-ə yönləndirdiyini dəyişir; geri qayıtmaq üçün köhnə fayllar yenidən qoşulur.
4. `/opt/aztrip` konteynerləri bir müddət dayandırılmış halda saxlanılır, sonra silinir.

## Prod-un hazırkı vəziyyəti (keçiddən əvvəl)

2026-12-02-dən **Prod Business paneli açıqdır: `business.aztrip.online`**. Stack `/opt/aztrip-prod` (port 8212), baza təmizdir (yalnız bootstrap super admin).
`api.aztrip.online` hələ köhnə AzTrip-ə aid olduğu üçün panel API-ni öz domenindəki `/api` ilə çağırır (`deploy/nginx/prod-business.conf`, `deploy-web.sh prod` boş API ünvanı ilə build edir).
Keçid günü bu fayl `render.sh prod` çıxışı ilə əvəz olunur və `deploy-web.sh`-da Prod API ünvanı `https://api.aztrip.online` edilir; Prod `.env`-də `API_URL` və `STORAGE_PUBLIC_URL` də ona qaytarılır.
Prod-da hələ yoxdur: e-poçt göndərişi, şirkət təsdiqi üçün Admin paneli (`AUTO_APPROVE=false`), gündəlik baza yedəyi.

## Verilənlər və təhlükəsizlik qaydaları

- Prod bazası yalnız Prod `.env`-dəki parolla açılır, port xaricə açıq deyil (yalnız `127.0.0.1`).
- Test-ə Prod məlumatı kopyalanmır. Lazım olarsa, müştəri adları və telefonlar anonimləşdirilməklə.
- Hər deploy əvvəlki image-i saxlayır (son 3), `deploy.sh rollback` ilə dərhal qayıdılır. Flyway miqrasiyaları irəliyə doğrudur: sxemi pozan dəyişiklik iki mərhələdə (əvvəl əlavə et, sonra köhnəni sil) edilməlidir ki, geri qaytarma mümkün qalsın.
- Prod baza yedəyi: gündəlik `pg_dump` (cron), son 14 gün. Bu hələ qurulmayıb, Prod qurulanda ilk iş olaraq edilir.
