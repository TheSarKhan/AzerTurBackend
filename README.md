# AzTrip Backend

AzTrip marketplace, Business paneli və Super Admin üçün vahid API. Java 21, Spring Boot 4, PostgreSQL 17, Redis, Flyway.

Üç tətbiq (marketplace, business, admin) eyni API-ni istifadə edir; giriş nöqtələri ayrıdır:

| İstifadəçi | Prefiks | Giriş |
|---|---|---|
| Qonaq və müştəri | `/api/v1/public/**`, `/api/v1/auth/**`, `/api/v1/me/**` | qonaq üçün açıq, hesab üçün JWT |
| Şirkət (Business) | `/api/v1/business/**` | JWT + şirkət daxili icazələr |
| Platforma admini | `/api/v1/admin/**` | JWT + platforma icazələri |

OpenAPI: `docs/openapi.json` (işləyən serverdə `OPENAPI_ENABLED=true` ilə `/swagger-ui.html`). Memarlıq və qaydalar üçün [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## İşə salmaq

```sh
cp .env.example .env          # DATABASE_PASSWORD, JWT_SECRET, FIELD_ENCRYPTION_KEY doldurun
docker compose up -d postgres redis
set -a; . ./.env; set +a
DATABASE_URL=jdbc:postgresql://localhost:5432/aztrip ./mvnw spring-boot:run
```

İlk super admin `BOOTSTRAP_ADMIN_EMAIL` / `BOOTSTRAP_ADMIN_PASSWORD` ilə yalnız platformada admin olmayanda yaradılır.
Development üçün `SEED_SAMPLE_DATA=true` uydurma şirkətlər və turlar əlavə edir (`owner1..owner5@aztrip.example`, parol `SEED_PASSWORD` və ya `Aztrip12345`); bu yalnız boş bazada işləyir.

## Mühitlər və deploy

Test (`testapi.aztrip.online`) və Production (`api.aztrip.online`) ayrı stack-lərdir; qaydalar, deploy və keçid planı üçün [docs/ENVIRONMENTS.md](docs/ENVIRONMENTS.md).

## Testlər

```sh
./mvnw verify
```

İnteqrasiya testləri Testcontainers ilə real PostgreSQL və Redis qaldırır (Docker lazımdır). Əhatə: auth və token rotasiyası, şirkət təsdiqi → elan təsdiqi → axtarış → rezervasiya → təsdiq → ödəniş → komissiya, paralel rezervasiyada overbooking-in qarşısı, tenantlar arası giriş qadağası, rollar və icazə artırılmasının qarşısı, təklif və səyahət sorğusu axınları, müddət bitməsi, hesablaşma.

## Konvensiyalar

- **Səhifələmə:** `page` (1-dən), `size` (default 20, maksimum 100). Cavab: `{items, page, size, totalElements, totalPages, hasNext}`.
- **Sıralama:** `sort=sahə,asc|desc`; yalnız hər endpoint-in icazə siyahısındakı sahələr qəbul olunur.
- **Xəta:** RFC 7807 `application/problem+json` + sabit `code` (frontend tərcüməni koda görə edir) və `fields` (sahə xətaları).
- **İdempotentlik:** `POST /public/bookings` `Idempotency-Key` başlığını qəbul edir.
- **Pul:** valyuta hər qeyddə saxlanır (AZN, USD, EUR); yekunlar valyuta üzrə ayrıca verilir, avtomatik çevirmə yoxdur.
- **Vaxt:** hamısı UTC `Instant`; tarixlər `yyyy-MM-dd`.
