# AzTrip Backend: memarlıq və qaydalar

## Quruluş

Modul monolit, paketlər domen üzrə (`online.aztrip.*`):
`identity` (auth, MFA, sessiyalar), `security` (JWT, icazə yükləmə, rate limit), `company` (qeydiyyat, status axını, sənəd, bank), `team` (əməkdaş və rollar), `catalog` (turlar, tarixlər, qiymət, moderasiya, axtarış),
`booking` (rezervasiya, yer rezervi, ödəniş qeydi, komissiya), `crm` (müştəri, müraciət, pipeline, tapşırıq), `quotation`, `request` (səyahət sorğusu), `finance` (xərc, hesabat, dashboard),
`settlement` (komissiya qaydaları və hesablaşma), `platform` (dəstək, məzmun, premium, audit, admin siyahıları), `notification`, `file`, `reference`, `jobs`, `seed`.

Məlumat qatı: yazma tərəfində JPA yalnız böyük aqreqatlarda (`Company`, `Tour`); qalan hər şey `JdbcClient` ilə açıq SQL-dir. Siyahı və axtarışlar bir sorğu ilə DTO qaytarır (N+1 yoxdur).

## Giriş və tenant izolyasiyası

- Üç user tipi: `CUSTOMER`, `BUSINESS`, `ADMIN` (eyni e-poçt hər tipdə ayrıca hesabdır). Access token 15 dəq (HS256), refresh token 30 gün, bir dəfəlik və rotasiya olunur; istifadə olunmuş token yenidən təqdim edilsə bütün sessiya bağlanır.
- Token yalnız `userId`, `company/member` və sessiya id daşıyır. İcazələr hər sorğuda canlı yoxlanır (30 saniyəlik lokal keş, rol/status dəyişəndə dərhal təmizlənir), ona görə əməkdaşı deaktiv etmək dərhal qüvvəyə minir.
- **`company_id` heç vaxt sorğudan götürülmür.** Business endpoint-lərində yalnız `CurrentUser.companyId()` istifadə olunur; hər SQL `company_id` ilə süzülür. Başqa şirkətin qeydi həmişə `404` qaytarır (mövcudluq belə açıqlanmır). Testlər bunu yoxlayır.
- Rollar şirkətə aiddir (şablonlardan kopyalanır, rəhbər rolu sistem rolu və dəyişməzdir). Rol yaradan şəxs özündə olmayan icazəni verə bilməz.
- Admin: ayrıca rol və icazələr (`platform.*`), TOTP MFA (`/admin/auth/mfa/*`, `ADMIN_MFA_REQUIRED` ilə məcburiləşdirilir). Şirkətlərin daxili (marketplace olmayan) rezervasiyalarına yalnız `platform.private_data.access` ilə və audit qeydi ilə baxmaq olar.

## Status axınları

- **Şirkət:** DRAFT → PENDING_REVIEW → UNDER_REVIEW → APPROVED / REJECTED / REVISION_REQUIRED; APPROVED ⇄ SUSPENDED, → DEACTIVATED. Mənfi qərar üçün səbəb məcburidir. Tarixçə `company_status_history`-də.
- **Elan (tur):** DRAFT → PENDING_REVIEW → PUBLISHED (və ya REVISION_REQUIRED / REJECTED); PAUSED, SOLD_OUT, EXPIRED, ARCHIVED. SOLD_OUT/EXPIRED/PUBLISHED arasında keçid boş yerə və tarixlərə görə avtomatikdir. Yayımdakı elanın mühüm sahəsi (ad, təsvir, istiqamət, otel, proqram, şərtlər) dəyişərsə elan təkrar moderasiyaya düşür.
- **Rezervasiya:** NEW → PENDING_CONFIRMATION → CONFIRMED → IN_PROGRESS → COMPLETED; CANCELLED, REJECTED, EXPIRED. Ödəniş statusu ayrıdır və yalnız pul qeydlərindən hesablanır (UNPAID, PARTIALLY_PAID, PAID, REFUND_PENDING, PARTIALLY_REFUNDED, REFUNDED).
- **Müraciət (lead):** NEW → CONTACTED → REQUIREMENTS_DEFINED → OFFER_SENT → NEGOTIATION → WON / LOST (itirilmə səbəbi məcburi).
- **Təklif:** DRAFT → SENT → VIEWED → ACCEPTED / REJECTED / EXPIRED → CONVERTED. Qəbul ödəniş və ya avtomatik rezervasiya deyil.
- **Səyahət sorğusu:** OPEN → OFFERS_RECEIVED → CONVERTED (təklif seçiləndə rezervasiya yaranır) / CLOSED / EXPIRED.
- **Komissiya:** PENDING (rezervasiya) → ACCRUED (xidmət tamamlananda) → PARTIALLY_PAID / PAID; OVERDUE, DISPUTED, REVERSED.

## Yer rezervi (overbooking qarşısı)

Yer sayı `tour_departures.held/confirmed`-də saxlanır. Rezerv tək şərtli `UPDATE ... WHERE capacity - held - confirmed >= :seats` ilə edilir; bundan əlavə bazada `CHECK (held + confirmed <= capacity)` var. Paralel testdə 12 sorğu 3 yerə gələndə dəqiq 3-ü uğurlu olur. Təsdiq olunmayan sorğunun yeri şirkətin saxlama müddəti (default 24 saat, `companies.hold_hours`) bitəndə iş (job) tərəfindən azad edilir.

## Pul və komissiya

- Qiymət `PricingService`-də hesablanır və rezervasiyada dəyişməz snapshot kimi saxlanır (sətirlər, endirim, yekun, komissiya faizi).
- Komissiya faizi rezervasiyada dondurulur. Prioritet: şirkət+kateqoriya > şirkət > kateqoriya > standart (`system_config`). Şirkətin öz kanallarından (telefon, ofis, təklif və s.) komissiya yoxdur; yalnız `MARKETPLACE` və `TRAVEL_REQUEST` mənbəli rezervasiyalar komissiyalıdır.
- Hesablaşma: admin dövr üzrə ACCRUED qeydləri şirkət+valyuta üzrə toplayır, təqdim edir, ödənişi qeyd edir (ödəniş qeydlər üzrə köhnədən yeniyə bölünür). Geri qaytarma komissiya bazasını azaldır və audit olunur.

## Fon işləri (`jobs`)

Hər iş PostgreSQL advisory lock götürür, bir neçə instansiya olsa da eyni iş eyni anda iki dəfə işləmir: rezervasiya müddətinin bitməsi (dəqiqədə bir), bitməyə qalan xəbərdarlıq, gündəlik həyat dövrü (xidmət günü başlayan rezervasiyalar, köhnəlmiş elanlar, təkliflər, gecikmiş hesablaşmalar), səyahət sorğusunun bitməsi, müraciət və tapşırıq xatırlatmaları, təmizlik, e-poçt outbox göndərişi.

## Təhlükəsizlik

BCrypt(12), uğursuz girişlərdə müvəqqəti kilid, istifadəçi mövcudluğunu gizlədən vahid cavab və sabit vaxt, Redis ilə rate limit (login, qeydiyyat, rezervasiya, izləmə, əlaqə və s.), CORS yalnız tənzimlənmiş origin-lər, yüklənən fayllar məzmuna görə yoxlanır (uzantıya yox), şəxsi sənədlər açıq ünvanda yoxdur, pasport nömrələri AES-GCM ilə şifrələnir və yalnız ayrıca, auditli əməliyyatla açılır, CSV ixracında formula inyeksiyasından qorunma, bütün dəyişikliklər `audit_logs`-da.

## Performans (30 000 tur, 100 000 müştəri, 200 000 rezervasiya ilə ölçülüb)

Axtarış 5–40 ms, 500-cü səhifə 35 ms, rezervasiya siyahısı 20 ms (5000-ci səhifə 70 ms), müştəri axtarışı 14 ms, dashboard 75 ms. Əsas: axtarış sahələri `tours`-da denormalizə olunur (ən ucuz qiymət, ən yaxın tarix, boş yer), Azərbaycan hərflərini qatlayan `search_text` üzərində trigram indeks, `LIMIT size+1` ilə `count` sorğusunun çox hallarda atılması, hər siyahı üçün uyğun indekslər.

## Qəbul olunmuş fərziyyələr (açıq qərarlar)

Brief-də qərarsız qalan məsələlər üçün aşağıdakı ilkin dəyərlər `system_config` və ya kodda tənzimlənə bilər: saxlama müddəti 24 saat (şirkət özü dəyişə bilər), standart komissiya 15%, hesablaşma ödəniş müddəti 10 gün, körpə yer tutmur, təklif etibarlılığı 7 gün, səyahət sorğusu 14 gün və ən çox 10 şirkətə göndərilir, valyuta məzənnəsi yalnız sıralama və büdcə filtri üçündür.

## Hələ olmayanlar (Phase 2+)

S3 uyğun saxlama (hazırda lokal disk; `StorageService` interfeysi dəyişməyə hazırdır), onlayn ödəniş, WhatsApp/SMS, rəy və reytinqlər, filiallar, Excel import, server tərəfdə PDF (təklif PDF-i brauzerdə hazırlanır; məlumat `QuotationView.brand` ilə verilir), tam EN/RU məzmunu.
